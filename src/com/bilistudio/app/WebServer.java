package com.bilistudio.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 本地 HTTP 服务：给 WebView 提供界面与接口 */
public class WebServer {

    public interface UiHost {
        void applyTheme(boolean dark);
        void onJobStarted();
    }

    private final Context context;
    private final ShizukuBridge bridge;
    private final Library library;
    private final Store store;
    private final Jobs jobs;
    private final PreviewManager preview;
    private final VoskEngine vosk;
    private volatile UiHost uiHost;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Set<OutputStream> sseClients = new HashSet<>();

    private ServerSocket server;
    private volatile int port = 0;
    private volatile boolean running = false;
    private String lastScanError = "";

    public void setUiHost(UiHost host) { this.uiHost = host; }

    public WebServer(Context ctx, ShizukuBridge bridge, Library library, Store store, Jobs jobs,
                     PreviewManager preview, VoskEngine vosk) {
        this.preview = preview;
        this.vosk = vosk;
        this.context = ctx.getApplicationContext();
        this.bridge = bridge;
        this.library = library;
        this.store = store;
        this.jobs = jobs;
        jobs.setListener(job -> broadcast("job", job.toJson().toString()));
    }

    public int getPort() { return port; }

    public void start() throws IOException {
        IOException last = null;
        for (int p = 8787; p < 8800; p++) {
            try {
                server = new ServerSocket(p, 40, InetAddress.getByName("127.0.0.1"));
                port = p;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (server == null) throw last != null ? last : new IOException("端口被占用");
        running = true;
        Thread t = new Thread(() -> {
            while (running) {
                try {
                    final Socket socket = server.accept();
                    pool.execute(() -> handle(socket));
                } catch (Throwable ignored) {
                    if (!running) break;
                }
            }
        }, "http-accept");
        t.setDaemon(true);
        t.start();
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ 请求处理

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(120000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) { socket.close(); return; }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) { socket.close(); return; }
            String method = parts[0];
            String rawPath = parts[1];
            String path = rawPath;
            String query = "";
            int qi = rawPath.indexOf('?');
            if (qi >= 0) { path = rawPath.substring(0, qi); query = rawPath.substring(qi + 1); }

            Map<String, String> headers = new HashMap<>();
            String line;
            int guard = 0;
            while ((line = readLine(in)) != null && !line.isEmpty() && guard++ < 100) {
                int c = line.indexOf(':');
                if (c > 0) headers.put(line.substring(0, c).trim().toLowerCase(), line.substring(c + 1).trim());
            }
            byte[] body = new byte[0];
            String cl = headers.get("content-length");
            if (cl != null) {
                try {
                    int len = Integer.parseInt(cl.trim());
                    if (len > 0 && len < 4 * 1024 * 1024) {
                        body = new byte[len];
                        int off = 0;
                        while (off < len) {
                            int n = in.read(body, off, len - off);
                            if (n < 0) break;
                            off += n;
                        }
                    }
                } catch (Throwable ignored) { }
            }

            Map<String, String> q = parseQuery(query);
            if (path.equals("/api/events")) {
                serveEvents(socket, out);
                return;
            }
            if (path.startsWith("/api/")) {
                handleApi(method, path, q, headers, body, out);
            } else {
                serveAsset(path, out);
            }
            socket.close();
        } catch (Throwable ignored) {
            try { socket.close(); } catch (Throwable ignored2) { }
        }
    }

    private void handleApi(String method, String path, Map<String, String> q, Map<String, String> headers, byte[] body, OutputStream out) throws IOException {
        try {
            switch (path) {
                case "/api/status": {
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    JSONObject dev = new JSONObject();
                    dev.put("bridge", "Shizuku shell");
                    dev.put("available", bridge.available());
                    dev.put("granted", bridge.granted());
                    dev.put("connected", bridge.connected());
                    dev.put("shizukuVersion", bridge.version());
                    o.put("device", dev);
                    o.put("root", library.root());
                    o.put("settings", store.toJson());
                    JSONObject lib = new JSONObject();
                    lib.put("count", library.items.size());
                    lib.put("scannedAt", library.scannedAt);
                    lib.put("scanning", library.scanning);
                    lib.put("state", library.stateJson());
                    o.put("library", lib);
                    JSONObject jb = new JSONObject();
                    jb.put("stats", jobs.stats());
                    JSONArray list = new JSONArray();
                    for (Jobs.Job j : jobs.snapshot()) {
                        if (list.length() >= 12) break;
                        list.put(j.toJson());
                    }
                    jb.put("list", list);
                    o.put("jobs", jb);
                    JSONObject media = new JSONObject();
                    media.put("ok", true);
                    media.put("version", "Android MediaMuxer");
                    o.put("ffmpeg", media);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/shizuku": {
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    JSONObject s = new JSONObject();
                    s.put("available", bridge.available());
                    s.put("granted", bridge.granted());
                    s.put("connected", bridge.connected());
                    s.put("version", bridge.version());
                    s.put("uid", bridge.connected() ? bridge.shellUid() : -1);
                    s.put("error", bridge.lastError());
                    o.put("shizuku", s);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/shizuku/request": {
                    main.post(bridge::requestPermission);
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("requested", true);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/preview": {
                    String cid = q.get("cid") == null ? (body.length > 0 ? new org.json.JSONObject(new String(body, StandardCharsets.UTF_8)).optString("cid") : "") : q.get("cid");
                    if (cid == null || cid.isEmpty()) {
                        send(out, 400, "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"缺少 cid\"}".getBytes(StandardCharsets.UTF_8));
                        return;
                    }
                    if ("POST".equals(method)) preview.ensure(cid);
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("preview", preview.status(cid));
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/stream": {
                    serveStream(q.get("cid"), headers, out);
                    return;
                }
                case "/api/ui/theme": {
                    boolean dark = false;
                    try {
                        JSONObject in = body.length > 0 ? new JSONObject(new String(body, StandardCharsets.UTF_8)) : new JSONObject();
                        dark = in.optBoolean("dark");
                    } catch (Throwable ignored) { }
                    final boolean d = dark;
                    UiHost host = uiHost;
                    if (host != null) main.post(() -> host.applyTheme(d));
                    send(out, 200, "application/json; charset=utf-8", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/scan": {
                    if (library.scanning) {
                        JSONObject o = new JSONObject();
                        o.put("ok", true); o.put("started", false); o.put("busy", true);
                        o.put("state", library.stateJson());
                        send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                        return;
                    }
                    new Thread(() -> {
                        try {
                            library.scan(() -> broadcast("scan", library.stateJson().toString()));
                            lastScanError = "";
                        } catch (Throwable t) {
                            lastScanError = t.getMessage() == null ? t.toString() : t.getMessage();
                            broadcast("scan", library.stateJson().toString());
                        }
                        broadcast("library", "{}");
                    }, "scan").start();
                    JSONObject o = new JSONObject();
                    o.put("ok", true); o.put("started", true);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/scan/state": {
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("state", library.stateJson());
                    if (!lastScanError.isEmpty()) o.put("error", lastScanError);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/library": {
                    List<Library.Item> all = new ArrayList<>(library.items);
                    String needle = (q.get("q") == null ? "" : q.get("q")).trim().toLowerCase();
                    if (!needle.isEmpty()) {
                        List<Library.Item> filtered = new ArrayList<>();
                        for (Library.Item it : all) {
                            if ((it.title + " " + it.part + " " + it.up + " " + it.cid).toLowerCase().contains(needle)) filtered.add(it);
                        }
                        all = filtered;
                    }
                    String sort = q.get("sort") == null ? "new" : q.get("sort");
                    switch (sort) {
                        case "big": java.util.Collections.sort(all, (a, b) -> Long.compare(b.size, a.size)); break;
                        case "long": java.util.Collections.sort(all, (a, b) -> Long.compare(b.durationMs, a.durationMs)); break;
                        case "old": java.util.Collections.sort(all, (a, b) -> Long.compare(a.created, b.created)); break;
                        case "title": java.util.Collections.sort(all, (a, b) -> a.title.compareTo(b.title)); break;
                        default: /* 已按时间倒序 */ break;
                    }
                    JSONArray arr = new JSONArray();
                    String filter = q.get("filter") == null ? "all" : q.get("filter");
                    int total = 0;
                    for (Library.Item it : all) {
                        JSONObject o = itemJson(it);
                        int outFlag = o.optInt("out", 0);
                        boolean keep;
                        switch (filter) {
                            case "done": keep = outFlag != 0; break;
                            case "todo": keep = outFlag == 0; break;
                            case "mp4": keep = (outFlag & 1) != 0; break;
                            case "mp3": keep = (outFlag & 2) != 0; break;
                            case "partial": keep = !it.completed; break;
                            default: keep = true;
                        }
                        if (!keep) continue;
                        total++;
                        arr.put(o);
                    }
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("items", arr);
                    o.put("total", total);
                    o.put("count", library.items.size());
                    o.put("scannedAt", library.scannedAt);
                    o.put("scanning", library.scanning);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/cover": {
                    String cid = q.get("cid");
                    byte[] data = coverBytes(cid);
                    if (data == null) {
                        send(out, 404, "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"没有封面\"}".getBytes(StandardCharsets.UTF_8));
                    } else {
                        send(out, 200, "image/jpeg", data);
                    }
                    return;
                }
                case "/api/settings": {
                    if ("POST".equals(method)) {
                        JSONObject in = body.length > 0 ? new JSONObject(new String(body, StandardCharsets.UTF_8)) : new JSONObject();
                        if (in.has("mp4Dir")) {
                            String p = normalize(in.optString("mp4Dir"));
                            if (p != null) store.set("mp4Dir", p);
                        }
                        if (in.has("mp3Dir")) {
                            String p = normalize(in.optString("mp3Dir"));
                            if (p != null) store.set("mp3Dir", p);
                        }
                        if (in.has("nameTemplate")) {
                            String t = in.optString("nameTemplate");
                            if (!t.isEmpty()) store.set("nameTemplate", t);
                        }
                        if (in.has("autoScan")) store.set("autoScan", in.optBoolean("autoScan"));
                        if (in.has("disclaimerAccepted")) store.set("disclaimer", in.optBoolean("disclaimerAccepted"));
                        if (in.has("lyrics")) store.set("lyrics", in.optBoolean("lyrics"));
                        if (in.has("profileShown")) store.set("profileShown", in.optBoolean("profileShown"));
                        if (in.has("cacheRoot")) {
                            String p = normalize(in.optString("cacheRoot"));
                            if (p != null) store.set("cacheRoot", p);
                        }
                        if (in.has("audioFormat")) {
                            String f = in.optString("audioFormat");
                            store.set("audioFormat", "m4a".equals(f) ? "m4a" : "mp3");
                        }
                        if (in.has("subfolderByUp")) store.set("subfolderByUp", in.optBoolean("subfolderByUp"));
                        if (in.has("subfolderByDate")) store.set("subfolderByDate", in.optBoolean("subfolderByDate"));
                    }
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("settings", store.toJson());
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/fs": {
                    String p = normalize(q.get("path"));
                    if (p == null) p = "/storage/emulated/0";
                    JSONObject o = new JSONObject();
                    String listing = bridge.exec("ls -1p " + ShizukuBridge.quote(p) + " 2>/dev/null");
                    JSONArray dirs = new JSONArray();
                    for (String line : Library.body(listing).split("\n")) {
                        String name = line.trim();
                        if (name.isEmpty() || !name.endsWith("/")) continue;
                        name = name.substring(0, name.length() - 1);
                        if (name.startsWith(".") || name.isEmpty()) continue;
                        dirs.put(name);
                    }
                    o.put("ok", true);
                    o.put("path", p);
                    o.put("parent", p.equals("/storage/emulated/0") ? "" : p.substring(0, Math.max(0, p.lastIndexOf('/'))));
                    o.put("dirs", dirs);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/fs/mkdir": {
                    JSONObject in = body.length > 0 ? new JSONObject(new String(body, StandardCharsets.UTF_8)) : new JSONObject();
                    String p = normalize(in.optString("path"));
                    JSONObject o = new JSONObject();
                    if (p == null) {
                        o.put("ok", false);
                        o.put("error", "路径不合法");
                    } else {
                        bridge.exec("mkdir -p " + ShizukuBridge.quote(p));
                        o.put("ok", true);
                        o.put("path", p);
                    }
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/jobs": {
                    if ("POST".equals(method)) {
                        JSONObject in = body.length > 0 ? new JSONObject(new String(body, StandardCharsets.UTF_8)) : new JSONObject();
                        String type = in.optString("type", "mp4");
                        if (!"mp3".equals(type) && !"m4a".equals(type)) type = "mp4";
                        List<String> cids = new ArrayList<>();
                        JSONArray arr = in.optJSONArray("cids");
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) cids.add(arr.optString(i));
                        } else if (in.has("cid")) {
                            cids.add(in.optString("cid"));
                        }
                        int created = jobs.enqueue(cids, type);
                        if (created > 0) {
                            UiHost host = uiHost;
                            if (host != null) main.post(host::onJobStarted);
                        }
                        JSONObject o = new JSONObject();
                        o.put("ok", true);
                        o.put("created", created);
                        o.put("type", type);
                        o.put("dir", "mp4".equals(type) ? store.mp4Dir() : store.mp3Dir());
                        JSONArray list = new JSONArray();
                        for (Jobs.Job j : jobs.snapshot()) {
                            if (list.length() >= 12) break;
                            list.put(j.toJson());
                        }
                        o.put("jobs", list);
                        send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    } else {
                        JSONObject o = new JSONObject();
                        o.put("ok", true);
                        JSONArray list = new JSONArray();
                        for (Jobs.Job j : jobs.snapshot()) list.put(j.toJson());
                        o.put("jobs", list);
                        o.put("stats", jobs.stats());
                        o.put("settings", store.toJson());
                        send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    }
                    return;
                }
                case "/api/lyrics": {
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("model", vosk.status());
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/lyrics/download": {
                    vosk.startDownload();
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("model", vosk.status());
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/lyrics/delete": {
                    vosk.deleteModel();
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("model", vosk.status());
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/delete": {
                    JSONObject in = body.length > 0 ? new JSONObject(new String(body, StandardCharsets.UTF_8)) : new JSONObject();
                    String onlyType = in.optString("type", "");
                    JSONArray arr = in.optJSONArray("cids");
                    int deleted = 0, failed = 0;
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String cid = arr.optString(i);
                            JSONObject rec = store.outputs.optJSONObject(cid);
                            if (rec == null) continue;
                            for (String type : new String[]{"mp4", "mp3"}) {
                                if (!onlyType.isEmpty() && !onlyType.equals(type)) continue;
                                JSONObject one = rec.optJSONObject(type);
                                if (one == null) continue;
                                String file = one.optString("file");
                                if (file == null || file.isEmpty()) {
                                    rec.remove(type);
                                    continue;
                                }
                                try {
                                    String r = bridge.exec("rm -f " + ShizukuBridge.quote(file));
                                    if (Library.code(r) == 0) {
                                        rec.remove(type);
                                        deleted++;
                                    } else {
                                        failed++;
                                    }
                                } catch (Throwable t) {
                                    failed++;
                                }
                            }
                            if (rec.length() == 0) store.outputs.remove(cid);
                        }
                        store.writeOutputs();
                    }
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("deleted", deleted);
                    o.put("failed", failed);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/jobs/cancel": {
                    JSONObject in = body.length > 0 ? new JSONObject(new String(body, StandardCharsets.UTF_8)) : new JSONObject();
                    boolean done = jobs.cancel(in.optString("id"));
                    JSONObject o = new JSONObject();
                    o.put("ok", true); o.put("canceled", done);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/jobs/retry": {
                    JSONObject in = body.length > 0 ? new JSONObject(new String(body, StandardCharsets.UTF_8)) : new JSONObject();
                    boolean done = jobs.retry(in.optString("id"));
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("retried", done);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/cache/clean": {
                    JSONObject in = body.length > 0 ? new JSONObject(new String(body, StandardCharsets.UTF_8)) : new JSONObject();
                    JSONArray arr = in.optJSONArray("cids");
                    int removed = 0, failed = 0;
                    long freed = 0;
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String cid = arr.optString(i);
                            Library.Item it = library.get(cid);
                            if (it == null || it.deviceDir == null || it.deviceDir.isEmpty()) continue;
                            long size = it.size;
                            try {
                                String r = bridge.exec("rm -rf " + ShizukuBridge.quote(it.deviceDir));
                                if (Library.code(r) == 0) {
                                    library.removeItem(cid);
                                    removed++;
                                    freed += size;
                                } else {
                                    failed++;
                                }
                            } catch (Throwable t) {
                                failed++;
                            }
                        }
                    }
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("removed", removed);
                    o.put("failed", failed);
                    o.put("freed", freed);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/jobs/clear": {
                    jobs.clearFinished();
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    send(out, 200, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                    return;
                }
                case "/api/client-log": {
                    try {
                        JSONObject in = new JSONObject(new String(body, StandardCharsets.UTF_8));
                        android.util.Log.i("BiliStudio", "[client] " + in.optString("message"));
                    } catch (Throwable ignored) { }
                    send(out, 200, "application/json; charset=utf-8", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                default: {
                    JSONObject o = new JSONObject();
                    o.put("ok", false);
                    o.put("error", "未知接口");
                    send(out, 404, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Throwable t) {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", false);
                o.put("error", t.getMessage() == null ? t.toString() : t.getMessage());
            } catch (Exception ignored) { }
            send(out, 500, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private JSONObject itemJson(Library.Item it) throws Exception {
        JSONObject o = new JSONObject();
        o.put("cid", it.cid);
        o.put("avid", it.avid == null ? "" : it.avid);
        o.put("page", it.page);
        o.put("title", it.title);
        o.put("part", it.part);
        o.put("up", it.up);
        o.put("durationMs", it.durationMs);
        o.put("quality", it.quality);
        o.put("qualityLabel", it.qualityLabel);
        o.put("size", it.size);
        o.put("completed", it.completed);
        o.put("created", it.created);
        o.put("hasVideo", !it.videoFile.isEmpty());
        o.put("hasAudio", !it.audioFile.isEmpty());
        o.put("cover", !it.cover.isEmpty());
        o.put("coverUrl", Library.thumbUrl(it.cover));
        JSONObject rec = store.outputs.optJSONObject(it.cid);
        int flag = 0;
        JSONObject paths = new JSONObject();
        if (rec != null) {
            JSONObject mp4 = rec.optJSONObject("mp4");
            JSONObject mp3 = rec.optJSONObject("mp3");
            if (mp4 != null) { flag |= 1; paths.put("mp4", mp4.optString("file")); }
            if (mp3 != null) { flag |= 2; paths.put("mp3", mp3.optString("file")); }
        }
        o.put("out", flag);
        o.put("outPaths", flag == 0 ? JSONObject.NULL : paths);
        return o;
    }

    private void serveStream(String cid, Map<String, String> headers, OutputStream out) throws IOException {
        if (cid == null || cid.isEmpty()) {
            send(out, 400, "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"缺少 cid\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        File f = preview.fileFor(cid);
        if (!f.exists() || f.length() <= 0) {
            send(out, 404, "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"还没有准备好\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        long len = f.length();
        long start = 0, end = len - 1;
        boolean partial = false;
        String range = headers.get("range");
        if (range != null && range.startsWith("bytes=")) {
            try {
                String spec = range.substring(6).split(",")[0].trim();
                int dash = spec.indexOf('-');
                String a = spec.substring(0, dash);
                String b = spec.substring(dash + 1);
                if (!a.isEmpty()) start = Long.parseLong(a);
                if (!b.isEmpty()) end = Long.parseLong(b);
                if (end >= len) end = len - 1;
                if (start < 0) start = 0;
                if (start <= end) partial = true;
                else { start = 0; end = len - 1; }
            } catch (Throwable t) {
                start = 0;
                end = len - 1;
                partial = false;
            }
        }
        long count = end - start + 1;
        StringBuilder head = new StringBuilder();
        head.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        head.append("Content-Type: video/mp4\r\n");
        head.append("Accept-Ranges: bytes\r\n");
        head.append("Content-Length: ").append(count).append("\r\n");
        if (partial) {
            head.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n");
        }
        head.append("Cache-Control: no-store\r\nConnection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
        try {
            raf.seek(start);
            byte[] buf = new byte[64 * 1024];
            long remain = count;
            while (remain > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, remain));
                if (n <= 0) break;
                out.write(buf, 0, n);
                remain -= n;
            }
            out.flush();
        } finally {
            try { raf.close(); } catch (Throwable ignored) { }
        }
    }

    private byte[] coverBytes(String cid) {
        if (cid == null || cid.isEmpty()) return null;
        try {
            Library.Item it = library.get(cid);
            if (it == null || it.deviceDir.isEmpty()) return null;
            File base = context.getExternalFilesDir(null);
            if (base == null) base = context.getFilesDir();
            File dir = new File(base, "cover");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, cid + ".jpg");
            if (!out.exists() || out.length() < 512) {
                if (out.exists()) out.delete();
                String r = bridge.exec("cp " + ShizukuBridge.quote(it.deviceDir + "/cover.jpg") + " " + ShizukuBridge.quote(out.getAbsolutePath()));
                if (Library.code(r) != 0) return null;
            }
            if (!out.exists() || out.length() < 512) return null;
            byte[] data = new byte[(int) out.length()];
            java.io.FileInputStream fis = new java.io.FileInputStream(out);
            int off = 0, n;
            while (off < data.length && (n = fis.read(data, off, data.length - off)) > 0) off += n;
            fis.close();
            return data;
        } catch (Throwable t) {
            return null;
        }
    }

    private void serveAsset(String path, OutputStream out) throws IOException {
        String rel = path.equals("/") ? "web/index.html" : "web" + path;
        rel = rel.replace("..", "");
        java.io.InputStream in = null;
        try {
            in = context.getAssets().open(rel);
        } catch (Throwable t) {
            send(out, 404, "text/plain; charset=utf-8", "Not Found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        String type = "application/octet-stream";
        String lower = rel.toLowerCase();
        if (lower.endsWith(".html")) type = "text/html; charset=utf-8";
        else if (lower.endsWith(".js")) type = "application/javascript; charset=utf-8";
        else if (lower.endsWith(".css")) type = "text/css; charset=utf-8";
        else if (lower.endsWith(".json")) type = "application/json; charset=utf-8";
        else if (lower.endsWith(".webmanifest")) type = "application/manifest+json; charset=utf-8";
        else if (lower.endsWith(".png")) type = "image/png";
        else if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) type = "image/jpeg";
        else if (lower.endsWith(".svg")) type = "image/svg+xml";
        send(out, 200, type, bos.toByteArray());
    }

    private void serveEvents(Socket socket, OutputStream out) throws IOException {
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\n"
                + "Cache-Control: no-cache\r\nConnection: keep-alive\r\nAccess-Control-Allow-Origin: *\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write("retry: 3000\n\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
        synchronized (sseClients) { sseClients.add(out); }
        try {
            while (running && !socket.isClosed()) {
                Thread.sleep(20000);
                out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            synchronized (sseClients) { sseClients.remove(out); }
            try { socket.close(); } catch (Throwable ignored) { }
        }
    }

    public void broadcast(String event, String data) {
        byte[] payload = ("event: " + event + "\ndata: " + (data == null ? "{}" : data) + "\n\n").getBytes(StandardCharsets.UTF_8);
        List<OutputStream> dead = new ArrayList<>();
        synchronized (sseClients) {
            for (OutputStream os : sseClients) {
                try {
                    os.write(payload);
                    os.flush();
                } catch (Throwable t) {
                    dead.add(os);
                }
            }
            sseClients.removeAll(dead);
        }
    }

    // ------------------------------------------------------------ 工具

    private static void send(OutputStream out, int status, String contentType, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + status + " " + (status == 200 ? "OK" : status == 404 ? "Not Found" : "Error") + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
            if (bos.size() > 8192) break;
        }
        if (c < 0 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            try {
                if (i >= 0) map.put(URLDecoder.decode(kv.substring(0, i), "UTF-8"), URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
                else map.put(URLDecoder.decode(kv, "UTF-8"), "");
            } catch (Throwable ignored) { }
        }
        return map;
    }

    private static String normalize(String input) {
        if (input == null) return null;
        String p = input.trim();
        if (p.startsWith("/sdcard")) p = "/storage/emulated/0" + p.substring(7);
        // 允许外置 SD 卡（/storage/XXXX-XXXX/...）
        if (!p.startsWith("/storage/")) return null;
        if (p.contains("..")) return null;
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (p.length() > 400) return null;
        return p;
    }
}
