package com.bilistudio.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** B 站缓存索引：shell 端 find/cat，本地解析成列表。 */
public class Library {

    public static final String DEFAULT_ROOT = "/storage/emulated/0/Android/data/tv.danmaku.bili/download";
    public static final String ROOT = DEFAULT_ROOT;

    public static class Item {
        public String cid = "";
        public String avid = "";
        public String title = "";
        public String part = "";
        public String up = "";
        public String bvid = "";
        public String cover = "";
        public String quality = "";
        public String qualityLabel = "";
        public String deviceDir = "";
        public String videoFile = "";
        public String audioFile = "";
        public long durationMs = 0;
        public long size = 0;
        public long created = 0;
        public boolean completed = true;
        public int page = 0;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("cid", cid); o.put("avid", avid); o.put("title", title); o.put("part", part); o.put("up", up);
                o.put("bvid", bvid); o.put("cover", cover); o.put("quality", quality);
                o.put("qualityLabel", qualityLabel); o.put("deviceDir", deviceDir);
                o.put("videoFile", videoFile); o.put("audioFile", audioFile);
                o.put("durationMs", durationMs); o.put("size", size); o.put("created", created);
                o.put("completed", completed);
                o.put("page", page);
            } catch (Exception ignored) { }
            return o;
        }

        public static Item fromJson(JSONObject o) {
            Item it = new Item();
            it.cid = o.optString("cid");
            it.avid = o.optString("avid");
            it.title = o.optString("title");
            it.part = o.optString("part");
            it.up = o.optString("up");
            it.bvid = o.optString("bvid");
            it.cover = o.optString("cover");
            it.quality = o.optString("quality");
            it.qualityLabel = o.optString("qualityLabel");
            it.deviceDir = o.optString("deviceDir");
            it.videoFile = o.optString("videoFile");
            it.audioFile = o.optString("audioFile");
            it.durationMs = o.optLong("durationMs");
            it.size = o.optLong("size");
            it.created = o.optLong("created");
            it.completed = o.optBoolean("completed", true);
            it.page = o.optInt("page", 0);
            return it;
        }
    }

    private final ShizukuBridge bridge;
    private final Store store;

    public final List<Item> items = new ArrayList<>();
    public final Map<String, Item> byCid = new LinkedHashMap<>();
    public volatile long scannedAt = 0;
    public volatile boolean scanning = false;
    public volatile String phase = "";
    public volatile String message = "";
    public volatile int done = 0;
    public volatile int total = 0;
    public volatile String root = DEFAULT_ROOT;

    public Library(ShizukuBridge bridge, Store store) {
        this.bridge = bridge;
        this.store = store;
        this.root = store.cacheRoot();
        load();
    }

    public String root() { return root; }

    public Item get(String cid) { return byCid.get(cid); }

    public synchronized void removeItem(String cid) {
        Item it = byCid.remove(cid);
        if (it != null) items.remove(it);
        persist();
    }

    public void load() {
        try {
            File f = store.file("library.json");
            if (!f.exists()) return;
            String text = Store.readAll(f);
            if (text == null) return;
            JSONObject root = new JSONObject(text);
            scannedAt = root.optLong("scannedAt");
            JSONArray arr = root.optJSONArray("items");
            items.clear();
            byCid.clear();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    Item it = Item.fromJson(arr.getJSONObject(i));
                    if (!it.cid.isEmpty()) { items.add(it); byCid.put(it.cid, it); }
                }
            }
        } catch (Throwable ignored) { }
    }

    private void persist() {
        try {
            JSONObject root = new JSONObject();
            root.put("scannedAt", scannedAt);
            JSONArray arr = new JSONArray();
            for (Item it : items) arr.put(it.toJson());
            root.put("items", arr);
            java.io.FileOutputStream fos = new java.io.FileOutputStream(store.file("library.json"));
            fos.write(root.toString().getBytes(StandardCharsets.UTF_8));
            fos.close();
        } catch (Throwable ignored) { }
    }

    /** 去掉 "OK:<code>\n" 头，返回正文 */
    public static String body(String raw) {
        if (raw == null) return "";
        int nl = raw.indexOf('\n');
        if (nl < 0) return "";
        return raw.substring(nl + 1);
    }

    public static int code(String raw) {
        if (raw == null || !raw.startsWith("OK:")) return -1;
        try {
            int nl = raw.indexOf('\n');
            return Integer.parseInt(raw.substring(3, nl < 0 ? raw.length() : nl).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    /** 拼接的 JSON 文档流，逐个取出 */
    public static List<JSONObject> parseConcat(String text) {
        List<JSONObject> out = new ArrayList<>();
        int i = 0, n = text.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(text.charAt(i))) i++;
            if (i >= n || text.charAt(i) != '{') break;
            int start = i, depth = 0;
            boolean inStr = false, esc = false, closed = false;
            for (; i < n; i++) {
                char c = text.charAt(i);
                if (inStr) {
                    if (esc) esc = false;
                    else if (c == '\\') esc = true;
                    else if (c == '"') inStr = false;
                } else if (c == '"') {
                    inStr = true;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) { i++; closed = true; break; }
                }
            }
            if (!closed) break;
            try { out.add(new JSONObject(text.substring(start, i))); } catch (Throwable t) { break; }
        }
        return out;
    }

    public static String cidOf(String path) {
        String[] segs = path.split("/");
        for (int i = segs.length - 1; i >= 0; i--) {
            if (segs[i].length() > 2 && segs[i].startsWith("c_") && isDigits(segs[i].substring(2))) {
                return segs[i].substring(2);
            }
        }
        return null;
    }

    private static boolean isDigits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    private static String nicePart(String part, String title) {
        if (part == null || part.isEmpty() || part.equals(title)) return "";
        if (part.matches("^lv_\\d+_\\d+$")) return "";
        if (part.matches("^[a-zA-Z0-9_.\\-]+$")) return "";
        return part;
    }

    public static String thumbUrl(String url) {
        if (url == null || url.isEmpty()) return "";
        String https = url.startsWith("http://") ? "https://" + url.substring(7) : url;
        if (https.contains("@")) return https;
        return https + "@720w.jpg";
    }

    public synchronized void scan(Runnable onProgress) {
        if (scanning) return;
        scanning = true;
        try {
            phase = "listing"; message = "正在读取缓存目录…"; done = 0; total = 0;
            if (onProgress != null) onProgress.run();

            root = store.cacheRoot();
            String listRaw = bridge.exec("find " + ShizukuBridge.quote(root) + " -name entry.json");
            List<String> paths = new ArrayList<>();
            for (String line : body(listRaw).split("\n")) {
                String p = line.trim();
                if (p.startsWith("/") && p.endsWith("entry.json")) paths.add(p);
            }
            total = paths.size();
            message = "发现 " + paths.size() + " 个缓存条目";
            phase = "entries";
            if (onProgress != null) onProgress.run();

            Map<String, JSONObject> entries = new HashMap<>();
            int batchSize = 60;
            for (int i = 0; i < paths.size(); i += batchSize) {
                List<String> batch = paths.subList(i, Math.min(i + batchSize, paths.size()));
                StringBuilder cmd = new StringBuilder("cat");
                for (String p : batch) cmd.append(' ').append(ShizukuBridge.quote(p));
                String raw;
                try {
                    raw = bridge.exec(cmd.toString());
                } catch (Throwable t) {
                    raw = "OK:1\n";
                }
                for (JSONObject o : parseConcat(body(raw))) {
                    JSONObject page = o.optJSONObject("page_data");
                    String cid = page != null ? page.optString("cid") : "";
                    if (cid == null || cid.isEmpty()) cid = o.optString("cid");
                    if (cid != null && !cid.isEmpty()) entries.put(cid, o);
                }
                done = Math.min(paths.size(), i + batch.size());
                message = "读取缓存信息 " + done + "/" + paths.size();
                if (onProgress != null) onProgress.run();
            }

            phase = "media";
            message = "正在检测音视频文件…";
            if (onProgress != null) onProgress.run();
            String m4sRaw = bridge.exec("find " + ShizukuBridge.quote(root) + " -name '*.m4s'");
            Map<String, String[]> media = new HashMap<>();   // cid -> [video, audio]
            for (String line : body(m4sRaw).split("\n")) {
                String p = line.trim();
                if (!p.startsWith("/") || !p.endsWith(".m4s")) continue;
                String cid = cidOf(p);
                if (cid == null) continue;
                String[] slot = media.get(cid);
                if (slot == null) { slot = new String[]{"", ""}; media.put(cid, slot); }
                if (p.endsWith("/video.m4s")) slot[0] = p;
                else if (p.endsWith("/audio.m4s")) slot[1] = p;
            }

            List<Item> result = new ArrayList<>();
            for (Map.Entry<String, JSONObject> e : entries.entrySet()) {
                String cid = e.getKey();
                JSONObject o = e.getValue();
                Item it = new Item();
                it.cid = cid;
                it.avid = o.optString("avid", "");
                JSONObject page = o.optJSONObject("page_data");
                JSONObject ep = o.optJSONObject("ep");
                String title = o.optString("title", "");
                if (title.isEmpty() && ep != null) title = ep.optString("title", "");
                if (title.isEmpty() && page != null) title = page.optString("part", "");
                if (title.isEmpty()) title = "视频 " + cid;
                it.title = title;
                String part = page != null ? page.optString("part", "") : "";
                it.part = nicePart(part, it.title);
                it.up = o.optString("owner_name", "");
                if (it.up.isEmpty() && ep != null) {
                    JSONObject upObj = ep.optJSONObject("up");
                    if (upObj != null) it.up = upObj.optString("name", "");
                }
                it.bvid = o.optString("bvid", "");
                it.cover = o.optString("cover", "");
                if (it.cover.isEmpty() && ep != null) it.cover = ep.optString("cover", "");
                it.quality = o.optString("type_tag", o.optString("video_quality", ""));
                it.qualityLabel = o.optString("quality_pithy_description", "");
                it.durationMs = o.optLong("total_time_milli", 0);
                long totalBytes = o.optLong("total_bytes", 0);
                long downloaded = o.optLong("downloaded_bytes", 0);
                it.size = totalBytes > 0 ? totalBytes : downloaded;
                it.created = o.optLong("time_create_stamp", 0);
                if (page != null) it.page = page.optInt("page", 0);
                boolean isCompleted = o.optBoolean("is_completed", true);
                it.completed = isCompleted && (totalBytes <= 0 || downloaded <= 0 || downloaded >= totalBytes * 0.999);
                it.deviceDir = root + "/" + (cid.isEmpty() ? "?" : "c_" + cid);
                // 目录用 find 得到的真实路径修正
                String[] slot = media.get(cid);
                if (slot != null) {
                    it.videoFile = slot[0];
                    it.audioFile = slot[1];
                    String any = !slot[0].isEmpty() ? slot[0] : slot[1];
                    if (!any.isEmpty()) {
                        int idx = any.lastIndexOf('/');
                        it.deviceDir = any.substring(0, any.lastIndexOf('/', idx - 1));
                    }
                }
                if (it.videoFile.isEmpty() && it.audioFile.isEmpty()) continue;
                result.add(it);
            }

            // 按缓存时间倒序
            java.util.Collections.sort(result, (a, b) -> Long.compare(b.created, a.created));
            items.clear();
            items.addAll(result);
            byCid.clear();
            for (Item it : items) byCid.put(it.cid, it);
            scannedAt = System.currentTimeMillis();
            persist();
            phase = "done";
            message = "索引完成：" + items.size() + " 个视频";
            done = total = items.size();
        } catch (Throwable t) {
            phase = "error";
            message = (t.getMessage() == null ? t.toString() : t.getMessage());
            throw new RuntimeException(message);
        } finally {
            scanning = false;
            if (onProgress != null) onProgress.run();
        }
    }

    public JSONObject stateJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("running", scanning);
            o.put("phase", phase);
            o.put("done", done);
            o.put("total", total);
            o.put("message", message);
        } catch (Exception ignored) { }
        return o;
    }
}
