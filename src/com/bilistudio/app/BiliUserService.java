package com.bilistudio.app;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Shizuku UserService：由 Shizuku 以 shell 身份启动，因此可以直接读
 * /storage/emulated/0/Android/data/tv.danmaku.bili/ 这些普通应用碰不到的目录。
 * 只对外暴露一个能力：执行一条 shell 命令并取回输出。
 */
public class BiliUserService extends Service {

    public static final String DESCRIPTOR = "com.bilistudio.app.IShell";
    public static final int TX_EXEC = 1;
    public static final int TX_UID = 2;
    private static final int MAX_OUTPUT = 700 * 1024;

    private final IBinder binder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == TX_UID) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeInt(android.os.Process.myUid());
                return true;
            }
            if (code == TX_EXEC) {
                data.enforceInterface(DESCRIPTOR);
                String cmd = data.readString();
                String out = run(cmd);
                reply.writeNoException();
                reply.writeString(out);
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    private String run(String cmd) {
        if (cmd == null || cmd.isEmpty()) return "ERR:empty";
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
            pb.redirectErrorStream(true);
            pb.directory(new java.io.File("/"));
            process = pb.start();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            InputStream in = process.getInputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            boolean truncated = false;
            while ((n = in.read(buf)) > 0) {
                if (buffer.size() < MAX_OUTPUT) {
                    int take = Math.min(n, MAX_OUTPUT - buffer.size());
                    buffer.write(buf, 0, take);
                    if (take < n) truncated = true;
                } else {
                    truncated = true;
                }
            }
            int code = process.waitFor();
            String text = buffer.toString("UTF-8");
            return "OK:" + code + (truncated ? "\n[truncated]" : "") + "\n" + text;
        } catch (Throwable t) {
            return "ERR:" + t.getClass().getSimpleName() + ":" + t.getMessage();
        } finally {
            if (process != null) {
                try { process.destroy(); } catch (Throwable ignored) { }
            }
        }
    }

    public static String quote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
