package com.bilistudio.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

/**
 * 与 Shizuku 打交道的入口：申请权限、绑定 UserService、执行命令。
 */
public class ShizukuBridge {

    public interface Listener {
        void onStateChanged();
    }

    private final Context context;
    private final ComponentName component;
    private volatile IBinder remote;
    private volatile long lastBind = 0;
    private volatile String lastError = "";
    private volatile boolean newProcessBroken = false;
    private Listener listener;
    private final AtomicBoolean registered = new AtomicBoolean(false);

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            remote = binder;
            lastError = "";
            notifyListener();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            remote = null;
            notifyListener();
        }
    };

    public ShizukuBridge(Context context) {
        this.context = context.getApplicationContext();
        this.component = new ComponentName(context.getPackageName(), BiliUserService.class.getName());
    }

    private void notifyListener() {
        Listener l = listener;
        if (l != null) {
            try { l.onStateChanged(); } catch (Throwable ignored) { }
        }
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** 注册 Shizuku 的回调（必须只做一次） */
    public void init(Runnable onBinder, Runnable onPermission) {
        if (!registered.compareAndSet(false, true)) return;
        try {
            Shizuku.addBinderReceivedListenerSticky(() -> { if (onBinder != null) onBinder.run(); });
            Shizuku.addBinderDeadListener(() -> { remote = null; notifyListener(); });
            Shizuku.addRequestPermissionResultListener((requestCode, grantResult) -> {
                if (onPermission != null) onPermission.run();
                notifyListener();
            });
        } catch (Throwable t) {
            lastError = "注册 Shizuku 回调失败：" + t;
        }
    }

    public boolean available() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    public boolean granted() {
        try {
            return available() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean connected() {
        IBinder b = remote;
        return b != null && b.pingBinder();
    }

    public int version() {
        try { return available() ? Shizuku.getVersion() : 0; } catch (Throwable t) { return 0; }
    }

    public String lastError() { return lastError; }

    /** 必须在主线程调用：会弹 Shizuku 授权对话框 */
    public void requestPermission() {
        try {
            if (!available()) {
                lastError = "Shizuku 服务未运行，请先打开 Shizuku 应用";
                // 顺手把 Shizuku 应用拉到前台，省得用户找
                try {
                    android.content.Intent intent = context.getPackageManager()
                            .getLaunchIntentForPackage("moe.shizuku.privileged.api");
                    if (intent != null) {
                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(intent);
                    } else {
                        // 没装 Shizuku：打开官网，方便别人第一次用
                        android.content.Intent web = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://shizuku.rikka.app/"));
                        web.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(web);
                    }
                } catch (Throwable ignored) { }
                return;
            }
            if (granted()) { ensureConnected(); return; }
            Shizuku.requestPermission(0);
        } catch (Throwable t) {
            lastError = "申请授权失败：" + t;
        }
    }

    /** 绑定（或复用）shell 身份的 UserService，最多等 8 秒 */
    public synchronized void ensureConnected() {
        if (connected()) return;
        if (!available()) throw new IllegalStateException("Shizuku 服务未运行，请先打开 Shizuku");
        if (!granted()) throw new IllegalStateException("BiliStudio 还没有获得 Shizuku 授权");
        long now = System.currentTimeMillis();
        if (now - lastBind > 2500) {
            lastBind = now;
            try {
                Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(component)
                        .daemon(false)
                        .processNameSuffix("shell")
                        .version(5)
                        .debuggable(false);
                Shizuku.bindUserService(args, connection);
            } catch (Throwable t) {
                lastError = "绑定 Shizuku 服务失败：" + t;
            }
        }
        long deadline = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < deadline) {
            if (connected()) return;
            try { Thread.sleep(60); } catch (InterruptedException ignored) { }
            if (!connected() && System.currentTimeMillis() - lastBind > 2500) {
                lastBind = System.currentTimeMillis();
                try {
                    Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(component)
                            .daemon(false)
                            .processNameSuffix("shell")
                            .version(5)
                            .debuggable(false);
                    Shizuku.bindUserService(args, connection);
                } catch (Throwable ignored) { }
            }
        }
        throw new IllegalStateException(lastError.isEmpty()
                ? "连接 Shizuku shell 服务超时，请确认 Shizuku 正在运行" : lastError);
    }

    /**
     * 以 shell 身份执行命令，返回 "OK:<code>\n<输出>"。
     * 优先用 Shizuku 的 newProcess（每次起一个 shell，最直接）；
     * 不行再走 UserService 常驻进程。
     */
    public String exec(String cmd) throws Exception {
        if (!available()) throw new IllegalStateException("Shizuku 服务未运行，请先在桌面打开 Shizuku");
        if (!granted()) throw new IllegalStateException("BiliStudio 还没有获得 Shizuku 授权");
        if (connected()) return execViaService(cmd);
        String firstError = null;
        if (!newProcessBroken) {
            try {
                return execViaNewProcess(cmd);
            } catch (Throwable t) {
                newProcessBroken = true;
                firstError = t.getMessage() == null ? t.toString() : t.getMessage();
            }
        }
        try {
            ensureConnected();
            return execViaService(cmd);
        } catch (Throwable t) {
            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            throw new IllegalStateException(firstError != null ? msg + "（" + firstError + "）" : msg);
        }
    }

    /** Shizuku 的 newProcess：拿一个 shell 进程的 stdout */
    private String execViaNewProcess(String cmd) throws Exception {
        IBinder raw = Shizuku.getBinder();
        if (raw == null) throw new IllegalStateException("Shizuku 服务未连接");
        IBinder wrapped = new ShizukuBinderWrapper(raw);
        IShizukuService service = IShizukuService.Stub.asInterface(wrapped);
        IRemoteProcess process = service.newProcess(
                new String[]{"/system/bin/sh", "-c", cmd + " 2>&1"}, null, null);
        if (process == null) throw new IllegalStateException("Shizuku 没有返回进程");
        String text;
        ParcelFileDescriptor pfd = process.getInputStream();
        FileInputStream fis = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = fis.read(buf)) > 0) {
                if (bos.size() < 700 * 1024) bos.write(buf, 0, Math.min(n, 700 * 1024 - bos.size()));
                else break;
            }
            text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { fis.close(); } catch (Throwable ignored) { }
        }
        int code = process.waitFor();
        return "OK:" + code + "\n" + text;
    }

    private String execViaService(String cmd) throws Exception {
        IBinder b = remote;
        if (b == null) throw new IllegalStateException("Shizuku 服务未连接");
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(BiliUserService.DESCRIPTOR);
            data.writeString(cmd);
            if (!b.transact(BiliUserService.TX_EXEC, data, reply, 0)) throw new IllegalStateException("命令未被服务接收");
            reply.readException();
            return reply.readString();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public int shellUid() {
        try {
            ensureConnected();
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(BiliUserService.DESCRIPTOR);
                remote.transact(BiliUserService.TX_UID, data, reply, 0);
                reply.readException();
                return reply.readInt();
            } finally {
                data.recycle();
                reply.recycle();
            }
        } catch (Throwable t) {
            return -1;
        }
    }

    public static String quote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
