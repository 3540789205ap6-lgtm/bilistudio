package com.bilistudio.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** 设置与导出记录 */
public class Store {

    private static final String PREF = "bilistudio";
    private static final String OUT_ROOT = "/storage/emulated/0";

    private final SharedPreferences sp;
    private final File dataDir;
    public JSONObject outputs = new JSONObject();

    public Store(Context context) {
        sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        dataDir = new File(context.getFilesDir(), "data");
        if (!dataDir.exists()) dataDir.mkdirs();
        loadOutputs();
    }

    public String mp4Dir() { return sp.getString("mp4Dir", OUT_ROOT + "/Movies/BiliStudio"); }
    public String mp3Dir() { return sp.getString("mp3Dir", OUT_ROOT + "/Music/BiliStudio"); }
    public String nameTemplate() { return sp.getString("nameTemplate", "{title}"); }
    public boolean autoScan() { return sp.getBoolean("autoScan", true); }
    public boolean disclaimerAccepted() { return sp.getBoolean("disclaimer", false); }
    public boolean lyricsEnabled() { return sp.getBoolean("lyrics", false); }
    public boolean profileShown() { return sp.getBoolean("profileShown", false); }
    public String cacheRoot() {
        String v = sp.getString("cacheRoot", "");
        return v == null || v.isEmpty() ? Library.DEFAULT_ROOT : v;
    }
    public String audioFormat() { return sp.getString("audioFormat", "mp3"); }
    public boolean subfolderByUp() { return sp.getBoolean("subfolderByUp", false); }
    public boolean subfolderByDate() { return sp.getBoolean("subfolderByDate", false); }

    public void set(String key, String value) { sp.edit().putString(key, value).apply(); }
    public void set(String key, boolean value) { sp.edit().putBoolean(key, value).apply(); }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("mp4Dir", mp4Dir());
            o.put("mp3Dir", mp3Dir());
            o.put("nameTemplate", nameTemplate());
            o.put("autoScan", autoScan());
            o.put("disclaimerAccepted", disclaimerAccepted());
            o.put("lyrics", lyricsEnabled());
            o.put("profileShown", profileShown());
            o.put("cacheRoot", cacheRoot());
            o.put("audioFormat", audioFormat());
            o.put("subfolderByUp", subfolderByUp());
            o.put("subfolderByDate", subfolderByDate());
        } catch (Exception ignored) { }
        return o;
    }

    public File file(String name) { return new File(dataDir, name); }

    public void loadOutputs() {
        try {
            File f = file("outputs.json");
            if (!f.exists()) return;
            String text = readAll(f);
            if (text != null && text.trim().startsWith("{")) outputs = new JSONObject(text);
        } catch (Throwable ignored) { }
    }

    public synchronized void recordOutput(String cid, String type, String path, long size) {
        try {
            JSONObject rec = outputs.optJSONObject(cid);
            if (rec == null) rec = new JSONObject();
            JSONObject one = new JSONObject();
            one.put("file", path);
            one.put("size", size);
            one.put("at", System.currentTimeMillis());
            rec.put(type, one);
            outputs.put(cid, rec);
            writeOutputs();
        } catch (Exception ignored) { }
    }

    public void writeOutputs() {
        try {
            FileOutputStream fos = new FileOutputStream(file("outputs.json"));
            fos.write(outputs.toString(2).getBytes(StandardCharsets.UTF_8));
            fos.close();
        } catch (Throwable ignored) { }
    }

    public static String readAll(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) f.length()];
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            in.close();
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String readAsset(Context ctx, String path) {
        try {
            InputStream in = ctx.getAssets().open(path);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }
}
