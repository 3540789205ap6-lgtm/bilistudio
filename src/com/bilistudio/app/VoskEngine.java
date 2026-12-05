package com.bilistudio.app;

import android.content.Context;

import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 离线语音识别（Vosk）：把 PCM 转成文字，写进 MP3 歌词。
 * 语言模型不随安装包走，用户第一次开启歌词功能时再下载（43MB）。
 */
public class VoskEngine {

    public static final String MODEL_NAME = "vosk-model-small-cn-0.22";
    public static final long MODEL_BYTES = 43898754L;

    /** 优先国内可访问的镜像，失败再回官方 */
    private static final String[] MIRRORS = {
            "https://hf-mirror.com/localstack/vosk-models/resolve/main/" + MODEL_NAME + ".zip",
            "https://alphacephei.com/vosk/models/" + MODEL_NAME + ".zip",
    };

    public interface Progress {
        void onProgress(int percent, String message);
    }

    private final Context context;
    private final File baseDir;
    private volatile boolean downloading = false;
    private volatile int progress = 0;
    private volatile String message = "";
    private volatile String error = "";
    private static Model cachedModel;

    public VoskEngine(Context ctx) {
        this.context = ctx.getApplicationContext();
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        this.baseDir = new File(base, "vosk");
    }

    public File modelDir() {
        return new File(baseDir, MODEL_NAME);
    }

    public boolean ready() {
        return new File(modelDir(), "am/final.mdl").exists()
                && new File(modelDir(), "graph/Gr.fst").exists();
    }

    public boolean downloading() {
        return downloading;
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long total = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) total += dirSize(k);
        return total;
    }

    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("ready", ready());
            o.put("downloading", downloading);
            o.put("progress", progress);
            o.put("message", message);
            o.put("error", error);
            o.put("size", dirSize(modelDir()));
            o.put("total", MODEL_BYTES);
        } catch (Exception ignored) { }
        return o;
    }

    public void startDownload() {
        if (downloading) return;
        if (ready()) {
            progress = 100;
            message = "模型已就绪";
            return;
        }
        downloading = true;
        progress = 0;
        error = "";
        message = "正在连接…";
        new Thread(this::downloadWorker, "vosk-download").start();
    }

    private void downloadWorker() {
        File zip = new File(baseDir, "model.zip");
        try {
            if (!baseDir.exists()) baseDir.mkdirs();
            boolean ok = false;
            String lastError = "";
            for (String url : MIRRORS) {
                try {
                    message = "正在下载模型…";
                    fetch(url, zip);
                    ok = true;
                    break;
                } catch (Throwable t) {
                    lastError = t.getMessage() == null ? t.toString() : t.getMessage();
                }
            }
            if (!ok) throw new Exception("下载失败：" + lastError);

            message = "正在解压模型…";
            progress = 92;
            unzip(zip, baseDir);
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
            if (!ready()) throw new Exception("解压后没找到模型文件");
            progress = 100;
            message = "模型已就绪";
        } catch (Throwable t) {
            error = t.getMessage() == null ? t.toString() : t.getMessage();
            message = error;
            try { zip.delete(); } catch (Throwable ignored) { }
        } finally {
            downloading = false;
        }
    }

    private void fetch(String spec, File out) throws Exception {
        HttpURLConnection conn = null;
        String current = spec;
        for (int hop = 0; hop < 6; hop++) {
            conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) BiliStudio");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null) throw new Exception("重定向异常");
                current = loc.startsWith("http") ? loc : new URL(new URL(current), loc).toString();
                continue;
            }
            if (code != 200 && code != 206) throw new Exception("HTTP " + code);
            break;
        }
        if (conn == null) throw new Exception("无响应");
        long total = conn.getContentLengthLong();
        if (total <= 0) total = MODEL_BYTES;

        InputStream in = conn.getInputStream();
        FileOutputStream fos = new FileOutputStream(out);
        byte[] buf = new byte[128 * 1024];
        long done = 0;
        int n;
        int lastPct = -1;
        try {
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                done += n;
                int pct = (int) Math.min(90, done * 90 / total);
                if (pct != lastPct) {
                    lastPct = pct;
                    progress = pct;
                    message = String.format(Locale.CHINA, "正在下载模型 %.1f / %.1f MB",
                            done / 1048576.0, total / 1048576.0);
                }
            }
        } finally {
            try { fos.close(); } catch (Throwable ignored) { }
            try { in.close(); } catch (Throwable ignored) { }
            try { conn.disconnect(); } catch (Throwable ignored) { }
        }
        if (out.length() < 1024 * 1024) throw new Exception("下载的文件不完整");
    }

    private void unzip(File zip, File target) throws Exception {
        ZipInputStream zis = new ZipInputStream(new FileInputStream(zip));
        byte[] buf = new byte[128 * 1024];
        ZipEntry entry;
        try {
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                if (name.contains("..")) continue;
                File out = new File(target, name);
                if (entry.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream fos = new FileOutputStream(out);
                int n;
                try {
                    while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                } finally {
                    fos.close();
                }
            }
        } finally {
            zis.close();
        }
    }

    public void deleteModel() {
        closeModel();
        deleteRecursive(modelDir());
        deleteRecursive(new File(baseDir, "model.zip"));
        progress = 0;
        message = "";
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private synchronized Model ensureModel() {
        if (cachedModel != null) return cachedModel;
        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS);
            cachedModel = new Model(modelDir().getAbsolutePath());
            return cachedModel;
        } catch (Throwable t) {
            return null;
        }
    }

    private synchronized void closeModel() {
        try { if (cachedModel != null) cachedModel.close(); } catch (Throwable ignored) { }
        cachedModel = null;
    }

    /** 把 16k 单声道 PCM 转成文字，失败返回 null */
    public String recognize(File pcm, Progress cb) {
        if (!ready()) return null;
        Model model = ensureModel();
        if (model == null) return null;
        Recognizer recognizer = null;
        FileInputStream fis = null;
        try {
            recognizer = new Recognizer(model, 16000.0f);
            recognizer.setWords(false);
            fis = new FileInputStream(pcm);
            long total = Math.max(1, pcm.length());
            long done = 0;
            byte[] buf = new byte[8000];
            int n;
            StringBuilder text = new StringBuilder();
            int lastPct = -1;
            while ((n = fis.read(buf)) > 0) {
                done += n;
                if (recognizer.acceptWaveForm(buf, n)) {
                    text.append(extract(recognizer.getResult()));
                }
                int pct = (int) Math.min(99, done * 100 / total);
                if (cb != null && pct != lastPct && pct % 2 == 0) {
                    lastPct = pct;
                    cb.onProgress(pct, "识别歌词 " + pct + "%");
                }
            }
            text.append(extract(recognizer.getFinalResult()));
            return format(text.toString());
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (fis != null) fis.close(); } catch (Throwable ignored) { }
            try { if (recognizer != null) recognizer.close(); } catch (Throwable ignored) { }
        }
    }

    private static String extract(String json) {
        if (json == null) return "";
        try {
            JSONObject o = new JSONObject(json);
            String t = o.optString("text", "");
            return t == null ? "" : t.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 去掉空格，按标点断行 */
    private static String format(String raw) {
        if (raw == null) return null;
        String s = raw.replaceAll("[ \\t]+", "");
        if (s.isEmpty()) return null;
        s = s.replace("，", "，\n").replace("。", "。\n").replace("！", "！\n")
                .replace("？", "？\n").replace("；", "；\n");
        s = s.replaceAll("\n{2,}", "\n").trim();
        StringBuilder sb = new StringBuilder();
        for (String line : s.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            sb.append(t).append('\n');
            if (sb.length() > 6000) break;
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? null : out;
    }
}
