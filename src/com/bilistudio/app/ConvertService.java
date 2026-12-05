package com.bilistudio.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/** 转码期间挂个前台服务，避免切后台被系统杀掉 */
public class ConvertService extends Service {

    private static final String CHANNEL = "convert";
    private static final int NOTIFY_ID = 1001;

    public static void start(Context ctx) {
        try {
            Intent i = new Intent(ctx, ConvertService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) { }
    }

    public static void stop(Context ctx) {
        try { ctx.stopService(new Intent(ctx, ConvertService.class)); } catch (Throwable ignored) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification n = build();
            startForeground(NOTIFY_ID, n);
        } catch (Throwable ignored) { }
        return START_NOT_STICKY;
    }

    private Notification build() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "转码任务", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle("BiliStudio 正在转码")
                .setContentText("完成后会自动通知，请不要强行关闭应用")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true);
        return b.build();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
