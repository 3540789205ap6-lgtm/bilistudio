package com.bilistudio.app;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 转码任务队列 */
public class Jobs {

    public interface Listener {
        void onJobChanged(Job job);
    }

    public static class Job {
        public String id;
        public String cid;
        public String type;
        public String title = "";
        public String up = "";
        public String status = "queued";
        public int progress = 0;
        public String message = "排队中";
        public String outPath = "";
        public long startedAt, endedAt, size;
        public Library.Item item;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id); o.put("cid", cid); o.put("type", type);
                o.put("title", title); o.put("up", up); o.put("status", status);
                o.put("progress", progress); o.put("message", message);
                o.put("outPath", outPath); o.put("startedAt", startedAt);
                o.put("endedAt", endedAt); o.put("size", size);
            } catch (Exception ignored) { }
            return o;
        }
    }

    private final Context context;
    private final Library library;
    private final Store store;
    private final ShizukuBridge bridge;
    private final VoskEngine vosk;
    private final List<Job> jobs = new ArrayList<>();
    private final LinkedList<Job> queue = new LinkedList<>();
    private final Set<String> cancelled = new HashSet<>();
    private int active = 0;
    private int seq = 0;
    private Listener listener;

    public Jobs(Context ctx, Library library, Store store, ShizukuBridge bridge, VoskEngine vosk) {
        this.context = ctx.getApplicationContext();
        this.library = library;
        this.store = store;
        this.bridge = bridge;
        this.vosk = vosk;
    }

    public void setListener(Listener l) { this.listener = l; }

    private void notify(Job j) {
        Listener l = listener;
        if (l != null) {
            try { l.onJobChanged(j); } catch (Throwable ignored) { }
        }
    }

    public synchronized List<Job> snapshot() {
        List<Job> copy = new ArrayList<>(jobs);
        return copy;
    }

    public synchronized JSONObject stats() {
        int running = 0, queued = 0, done = 0, error = 0;
        for (Job j : jobs) {
            if ("running".equals(j.status)) running++;
            else if ("queued".equals(j.status)) queued++;
            else if ("done".equals(j.status)) done++;
            else if ("error".equals(j.status)) error++;
        }
        JSONObject o = new JSONObject();
        try {
            o.put("running", running); o.put("queued", queued);
            o.put("done", done); o.put("error", error);
        } catch (Exception ignored) { }
        return o;
    }

    public synchronized int enqueue(List<String> cids, String type) {
        int created = 0;
        Set<String> seen = new HashSet<>();
        for (String cid : cids) {
            if (cid == null || cid.isEmpty() || !seen.add(cid)) continue;
            Library.Item item = library.get(cid);
            if (item == null) continue;
            boolean busy = false;
            for (Job j : jobs) {
                if (j.cid.equals(cid) && j.type.equals(type)
                        && ("queued".equals(j.status) || "running".equals(j.status))) busy = true;
            }
            if (busy) continue;
            Job job = new Job();
            job.id = "j" + (++seq) + "-" + Long.toString(System.currentTimeMillis() % 100000, 36);
            job.cid = cid;
            job.type = type;
            job.title = item.title;
            job.up = item.up;
            job.item = item;
            jobs.add(0, job);
            queue.add(job);
            created++;
            notify(job);
        }
        persistQueue();
        pump();
        return created;
    }

    public synchronized boolean cancel(String id) {
        for (Job j : jobs) {
            if (j.id.equals(id)) {
                if ("queued".equals(j.status)) {
                    j.status = "canceled";
                    j.message = "已取消";
                    j.endedAt = System.currentTimeMillis();
                    queue.remove(j);
                    notify(j);
                    persistQueue();
                    return true;
                }
                if ("running".equals(j.status)) {
                    cancelled.add(j.id);
                    return true;
                }
            }
        }
        return false;
    }

    /** 重跑一个失败/取消的任务 */
    public synchronized boolean retry(String id) {
        Job target = null;
        for (Job j : jobs) {
            if (j.id.equals(id)) { target = j; break; }
        }
        if (target == null) return false;
        if (!"error".equals(target.status) && !"canceled".equals(target.status)) return false;
        List<String> one = new ArrayList<>();
        one.add(target.cid);
        return enqueue(one, target.type) > 0;
    }

    private File queueFile() {
        return new File(context.getFilesDir(), "pending-jobs.json");
    }

    private synchronized void persistQueue() {
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (Job j : jobs) {
                if ("queued".equals(j.status)) {
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("cid", j.cid);
                    o.put("type", j.type);
                    arr.put(o);
                }
            }
            File f = queueFile();
            if (arr.length() == 0) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                return;
            }
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            fos.write(arr.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            fos.close();
        } catch (Throwable ignored) { }
    }

    /** 应用重启后把没跑完的任务捡回来 */
    public synchronized void restoreQueue() {
        try {
            File f = queueFile();
            if (!f.exists()) return;
            String text = Store.readAll(f);
            if (text == null || text.trim().isEmpty()) return;
            org.json.JSONArray arr = new org.json.JSONArray(text);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                List<String> one = new ArrayList<>();
                one.add(o.optString("cid"));
                enqueue(one, o.optString("type", "mp4"));
            }
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        } catch (Throwable ignored) { }
    }

    public synchronized void clearFinished() {
        List<Job> keep = new ArrayList<>();
        for (Job j : jobs) {
            if ("running".equals(j.status) || "queued".equals(j.status)) keep.add(j);
        }
        jobs.clear();
        jobs.addAll(keep);
    }

    private synchronized void pump() {
        while (active < 1 && !queue.isEmpty()) {
            final Job job = queue.poll();
            if (job == null) return;
            active++;
            new Thread(() -> {
                try {
                    run(job);
                } catch (Throwable ignored) {
                } finally {
                    synchronized (Jobs.this) {
                        active--;
                    }
                    pump();
                }
            }, "job-" + job.id).start();
        }
    }

    private void run(Job job) {
        job.status = "running";
        ConvertService.start(context);
        job.startedAt = System.currentTimeMillis();
        job.progress = 1;
        job.message = "正在从缓存取出文件…";
        notify(job);

        File storageBase = context.getExternalFilesDir(null);
        if (storageBase == null) storageBase = context.getFilesDir();
        File stage = new File(storageBase, "stage/" + job.id);
        try {
            Library.Item item = job.item;
            if (item == null) throw new Exception("索引里找不到这个视频");
            if (item.videoFile.isEmpty() && item.audioFile.isEmpty()) throw new Exception("缓存里没有 m4s 文件");
            if ("mp3".equals(job.type) && item.audioFile.isEmpty()) throw new Exception("这条缓存没有独立音轨，无法转 MP3");

            deleteRecursive(stage);
            if (!stage.mkdirs() && !stage.exists()) throw new Exception("无法创建临时目录");

            StringBuilder cmd = new StringBuilder("cp");
            if ("mp4".equals(job.type) && !item.videoFile.isEmpty()) {
                cmd.append(' ').append(ShizukuBridge.quote(item.videoFile));
            }
            if (!item.audioFile.isEmpty()) cmd.append(' ').append(ShizukuBridge.quote(item.audioFile));
            if ("mp3".equals(job.type)) {
                cmd.append(' ').append(ShizukuBridge.quote(item.deviceDir + "/cover.jpg"));
            }
            cmd.append(' ').append(ShizukuBridge.quote(stage.getAbsolutePath()));
            String cp = bridge.exec(cmd.toString());
            if (Library.code(cp) != 0) {
                // 有些缓存没有封面，去掉封面再来一次
                StringBuilder cmd2 = new StringBuilder("cp");
                if ("mp4".equals(job.type) && !item.videoFile.isEmpty()) {
                    cmd2.append(' ').append(ShizukuBridge.quote(item.videoFile));
                }
                if (!item.audioFile.isEmpty()) cmd2.append(' ').append(ShizukuBridge.quote(item.audioFile));
                cmd2.append(' ').append(ShizukuBridge.quote(stage.getAbsolutePath()));
                String cp2 = bridge.exec(cmd2.toString());
                if (Library.code(cp2) != 0) throw new Exception("拷贝缓存失败：" + firstLine(Library.body(cp2)));
            }
            if (cancelled.contains(job.id)) throw new Exception("已取消");

            File video = new File(stage, "video.m4s");
            File audio = new File(stage, "audio.m4s");
            String outExt = "mp3".equals(job.type) ? "mp3" : ("m4a".equals(job.type) ? "m4a" : "mp4");
            File out = new File(stage, "out." + outExt);
            job.progress = 12;
            job.message = "准备转码…";
            notify(job);

            long size;
            if ("mp3".equals(job.type)) {
                if (!audio.exists()) throw new Exception("没取到音频文件");
                String lyrics = null;
                if (store.lyricsEnabled()) {
                    job.progress = 6;
                    job.message = "准备识别歌词…";
                    notify(job);
                    File pcm = new File(stage, "lyrics.pcm");
                    if (Lyrics.extractPcm(audio, pcm, Lyrics.SAMPLE_RATE) != null) {
                        if (vosk != null && vosk.ready()) {
                            lyrics = vosk.recognize(pcm, (pct, msg) -> {
                                job.progress = 6 + (int) (pct * 0.12);
                                job.message = msg;
                                notify(job);
                            });
                        } else if (Lyrics.supported(context)) {
                            job.message = "识别歌词…";
                            notify(job);
                            lyrics = Lyrics.recognize(context, pcm, Lyrics.SAMPLE_RATE, 180000);
                        }
                    }
                    //noinspection ResultOfMethodCallIgnored
                    pcm.delete();
                    if (lyrics == null) {
                        job.message = "没识别到歌词，继续转码…";
                        notify(job);
                    }
                }
                size = Converter.toMp3(audio, out, item.durationMs, new File(stage, "cover.jpg"),
                        item.title, item.up, lyrics, (pct, msg) -> {
                            job.progress = 12 + (int) (pct * 0.86);
                            job.message = msg;
                            notify(job);
                        });
            } else if ("m4a".equals(job.type)) {
                if (!audio.exists()) throw new Exception("这条缓存没有独立音轨，无法导出 M4A");
                job.message = "封装无损音频…";
                notify(job);
                size = Converter.muxMp4(null, audio, out, item.durationMs, (pct, msg) -> {
                    job.progress = 12 + (int) (pct * 0.86);
                    job.message = "封装中 " + pct + "%";
                    notify(job);
                });
            } else {
                if (!video.exists() && !audio.exists()) throw new Exception("没取到音视频文件");
                size = Converter.muxMp4(video.exists() ? video : null, audio.exists() ? audio : null,
                        out, item.durationMs, (pct, msg) -> {
                            job.progress = 12 + (int) (pct * 0.86);
                            job.message = msg;
                            notify(job);
                        });
            }
            if (cancelled.contains(job.id)) throw new Exception("已取消");
            if (!out.exists() || out.length() < 1024) throw new Exception("转码结果为空");

            boolean isAudio = "mp3".equals(job.type) || "m4a".equals(job.type);
            String dir = isAudio ? store.mp3Dir() : store.mp4Dir();
            if (store.subfolderByUp() && item.up != null && !item.up.isEmpty()) {
                dir = dir + "/" + sanitize(item.up, "UP主");
            }
            if (store.subfolderByDate() && item.created > 0) {
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM", Locale.CHINA);
                dir = dir + "/" + f.format(new java.util.Date(item.created));
            }
            String mk = bridge.exec("mkdir -p " + ShizukuBridge.quote(dir));
            if (Library.code(mk) != 0) throw new Exception("无法创建输出目录：" + dir);

            job.progress = 96;
            job.message = "写入输出目录…";
            notify(job);

            String base = sanitize(buildName(item, store.nameTemplate()), item.cid);
            String ext = "mp3".equals(job.type) ? ".mp3" : ("m4a".equals(job.type) ? ".m4a" : ".mp4");
            String target = uniqueTarget(dir, base, ext);
            String mv = bridge.exec("cp " + ShizukuBridge.quote(out.getAbsolutePath()) + " " + ShizukuBridge.quote(target));
            if (Library.code(mv) != 0) throw new Exception("写入失败：" + firstLine(Library.body(mv)));

            try {
                android.media.MediaScannerConnection.scanFile(context, new String[]{target}, null, null);
            } catch (Throwable ignored) { }
            store.recordOutput(job.cid, job.type, target, size);
            job.outPath = target;
            job.size = size;
            job.status = "done";
            job.progress = 100;
            job.message = "完成";
            job.endedAt = System.currentTimeMillis();
            notify(job);
        } catch (Throwable t) {
            boolean wasCancelled = cancelled.contains(job.id);
            job.status = wasCancelled ? "canceled" : "error";
            job.message = wasCancelled ? "已取消" : (t.getMessage() == null ? t.toString() : t.getMessage());
            if (job.message != null && job.message.length() > 240) job.message = job.message.substring(0, 240);
            job.endedAt = System.currentTimeMillis();
            notify(job);
        } finally {
            cancelled.remove(job.id);
            try { deleteRecursive(stage); } catch (Throwable ignored) { }
            persistQueue();
            if (stats().optInt("queued", 0) == 0 && stats().optInt("running", 0) == 0) {
                ConvertService.stop(context);
            }
        }
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return (i < 0 ? s : s.substring(0, i)).trim();
    }

    private String uniqueTarget(String dir, String base, String ext) throws Exception {
        String name = base + ext;
        int n = 2;
        while (exists(dir + "/" + name)) {
            name = base + " (" + n + ")" + ext;
            n++;
            if (n > 500) break;
        }
        return dir + "/" + name;
    }

    private boolean exists(String path) {
        try {
            String r = bridge.exec("if [ -e " + ShizukuBridge.quote(path) + " ]; then echo Y; else echo N; fi");
            return "Y".equals(Library.body(r).trim());
        } catch (Throwable t) {
            return false;
        }
    }

    public static String sanitize(String input, String fallback) {
        if (input == null) input = "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c < 0x20 || c == 0x7f) continue;
            if ("\\/:*?\"<>|".indexOf(c) >= 0) sb.append(' ');
            else sb.append(c);
        }
        String s = sb.toString().replaceAll("\\s+", " ").trim();
        s = s.replaceAll("^\\.+", "").replaceAll("\\.+$", "");
        if (s.isEmpty()) s = fallback == null ? "未命名" : fallback;
        if (s.length() > 90) s = s.substring(0, 90).trim();
        return s;
    }

    public static String buildName(Library.Item item, String template) {
        String tpl = template == null || template.isEmpty() ? "{title}" : template;
        String date = "";
        if (item.created > 0) {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
            date = f.format(new java.util.Date(item.created));
        }
        String out = tpl
                .replace("{title}", item.title == null ? "" : item.title)
                .replace("{part}", item.part == null ? "" : item.part)
                .replace("{up}", item.up == null ? "" : item.up)
                .replace("{date}", date)
                .replace("{quality}", item.qualityLabel == null || item.qualityLabel.isEmpty() ? item.quality : item.qualityLabel);
        return sanitize(out, item.cid);
    }

    public static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
