package com.bilistudio.app;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 应用内预览：把缓存的 m4s 快速封装成普通 MP4 放到应用私有目录，
 * 再通过本地 HTTP 流给 WebView 播放。不做任何重编码，几秒就好。
 */
public class PreviewManager {

    private final Context context;
    private final Library library;
    private final ShizukuBridge bridge;
    private final File dir;
    private final Map<String, JSONObject> states = new HashMap<>();
    private final Set<String> running = new HashSet<>();
    private static final int KEEP = 8;

    public PreviewManager(Context ctx, Library library, ShizukuBridge bridge) {
        this.context = ctx.getApplicationContext();
        this.library = library;
        this.bridge = bridge;
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        this.dir = new File(base, "preview");
        if (!dir.exists()) dir.mkdirs();
        cleanup();
    }

    public File fileFor(String cid) {
        return new File(dir, cid + ".mp4");
    }

    private void cleanup() {
        try {
            File[] files = dir.listFiles();
            if (files == null) return;
            List<File> list = new ArrayList<>();
            for (File f : files) if (f.isFile()) list.add(f);
            if (list.size() <= KEEP) return;
            list.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (int i = KEEP; i < list.size(); i++) {
                //noinspection ResultOfMethodCallIgnored
                list.get(i).delete();
            }
        } catch (Throwable ignored) { }
    }

    private JSONObject state(String cid) {
        JSONObject o = states.get(cid);
        if (o == null) {
            o = new JSONObject();
            try {
                o.put("state", fileFor(cid).exists() ? "ready" : "idle");
                o.put("progress", fileFor(cid).exists() ? 100 : 0);
                o.put("message", "");
            } catch (Exception ignored) { }
            states.put(cid, o);
        }
        return o;
    }

    public JSONObject status(String cid) {
        synchronized (states) {
            JSONObject o = state(cid);
            try {
                if (fileFor(cid).exists() && !"working".equals(o.optString("state"))) {
                    o.put("state", "ready");
                    o.put("progress", 100);
                }
                o.put("url", "/api/stream?cid=" + cid);
                o.put("size", fileFor(cid).exists() ? fileFor(cid).length() : 0);
            } catch (Exception ignored) { }
            return o;
        }
    }

    public void ensure(final String cid) {
        synchronized (states) {
            if (running.contains(cid)) return;
            if (fileFor(cid).exists() && fileFor(cid).length() > 1024) {
                JSONObject o = state(cid);
                try { o.put("state", "ready"); o.put("progress", 100); } catch (Exception ignored) { }
                return;
            }
            running.add(cid);
            JSONObject o = state(cid);
            try { o.put("state", "working"); o.put("progress", 1); o.put("message", "正在取出缓存…"); } catch (Exception ignored) { }
        }
        new Thread(() -> {
            File base = context.getExternalFilesDir(null);
            if (base == null) base = context.getFilesDir();
            File stage = new File(base, "preview-stage/" + cid);
            try {
                work(cid, stage);
            } catch (Throwable t) {
                synchronized (states) {
                    JSONObject o = state(cid);
                    try {
                        o.put("state", "error");
                        o.put("message", t.getMessage() == null ? t.toString() : t.getMessage());
                    } catch (Exception ignored) { }
                }
            } finally {
                Jobs.deleteRecursive(stage);
                synchronized (states) { running.remove(cid); }
                cleanup();
            }
        }, "preview-" + cid).start();
    }

    private void work(String cid, File stage) throws Exception {
        Library.Item item = library.get(cid);
        if (item == null) throw new Exception("索引里没有这个视频");
        if (item.videoFile.isEmpty() && item.audioFile.isEmpty()) throw new Exception("缓存里没有可播放的文件");
        Jobs.deleteRecursive(stage);
        if (!stage.mkdirs() && !stage.exists()) throw new Exception("无法创建临时目录");

        StringBuilder cmd = new StringBuilder("cp");
        if (!item.videoFile.isEmpty()) cmd.append(' ').append(ShizukuBridge.quote(item.videoFile));
        if (!item.audioFile.isEmpty()) cmd.append(' ').append(ShizukuBridge.quote(item.audioFile));
        cmd.append(' ').append(ShizukuBridge.quote(stage.getAbsolutePath()));
        String cp = bridge.exec(cmd.toString());
        if (Library.code(cp) != 0) throw new Exception("读取缓存失败：" + firstLine(Library.body(cp)));

        setState(cid, 15, "准备播放…");
        File video = new File(stage, "video.m4s");
        File audio = new File(stage, "audio.m4s");
        if (!video.exists() && !audio.exists()) throw new Exception("没有取到可播放的轨道");

        File out = new File(stage, "out.mp4");
        Converter.muxMp4(video.exists() ? video : null, audio.exists() ? audio : null, out,
                item.durationMs, (pct, msg) -> setState(cid, 15 + (int) (pct * 0.8), "封装中…"));
        if (!out.exists() || out.length() < 1024) throw new Exception("封装失败");

        File target = fileFor(cid);
        if (target.exists()) target.delete();
        if (!out.renameTo(target)) {
            java.io.FileInputStream fis = new java.io.FileInputStream(out);
            java.io.FileOutputStream fos = new java.io.FileOutputStream(target);
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
            fis.close();
            fos.close();
            //noinspection ResultOfMethodCallIgnored
            out.delete();
        }
        synchronized (states) {
            JSONObject o = state(cid);
            o.put("state", "ready");
            o.put("progress", 100);
            o.put("message", "");
        }
    }

    private void setState(String cid, int progress, String message) {
        synchronized (states) {
            JSONObject o = state(cid);
            try {
                o.put("state", "working");
                o.put("progress", progress);
                o.put("message", message);
            } catch (Exception ignored) { }
        }
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return (i < 0 ? s : s.substring(0, i)).trim();
    }
}
