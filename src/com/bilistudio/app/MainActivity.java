package com.bilistudio.app;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {

    private WebView webView;
    private WebServer server;
    private ShizukuBridge bridge;
    private Library library;
    private Store store;
    private Jobs jobs;
    private PreviewManager preview;
    private VoskEngine vosk;
    private boolean darkTheme;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean dark = (getResources().getConfiguration().uiMode & 0x30) == 0x20;
        darkTheme = dark;
        int bg = dark ? Color.parseColor("#000000") : Color.parseColor("#F2F2F7");
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(bg);
            getWindow().setNavigationBarColor(bg);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(bg);
        setContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        store = new Store(this);
        bridge = new ShizukuBridge(this);
        library = new Library(bridge, store);
        vosk = new VoskEngine(this);
        jobs = new Jobs(this, library, store, bridge, vosk);
        preview = new PreviewManager(this, library, bridge);

        try {
            server = new WebServer(this, bridge, library, store, jobs, preview, vosk);
            server.setUiHost(new WebServer.UiHost() {
                @Override public void applyTheme(boolean dark) { MainActivity.this.applyTheme(dark); }
                @Override public void onJobStarted() {
                    if (Build.VERSION.SDK_INT >= 33) {
                        try {
                            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 10);
                            }
                        } catch (Throwable ignored) { }
                    }
                }
            });
            server.start();
        } catch (Throwable t) {
            TextView tv = new TextView(this);
            tv.setText("本地服务启动失败：" + t.getMessage());
            tv.setTextColor(dark ? Color.WHITE : Color.BLACK);
            tv.setPadding(48, 120, 48, 48);
            root.addView(tv);
            return;
        }

        webView = new WebView(this);
        webView.setBackgroundColor(bg);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setLoadWithOverviewMode(false);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(false);
        if (Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        }
        s.setUserAgentString(s.getUserAgentString() + " BiliStudio/1.2");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return openExternal(url);
            }
        });

        root.addView(webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView.loadUrl("http://127.0.0.1:" + server.getPort() + "/");

        bridge.init(() -> {
            // Shizuku 服务已就绪，尝试连接 shell 并把上次没跑完的任务捡回来
            new Thread(() -> {
                try { bridge.ensureConnected(); jobs.restoreQueue(); } catch (Throwable ignored) { }
            }, "shizuku-connect").start();
        }, () -> new Thread(() -> {
            try { bridge.ensureConnected(); jobs.restoreQueue(); } catch (Throwable ignored) { }
        }, "shizuku-connect2").start());

        if (Build.VERSION.SDK_INT >= 33) {
            try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 10); } catch (Throwable ignored) { }
        }

        if (bridge.available() && bridge.granted()) {
            new Thread(() -> {
                try { bridge.ensureConnected(); jobs.restoreQueue(); } catch (Throwable ignored) { }
            }, "shizuku-init").start();
        }
    }

    /** 非本机地址的链接一律交给系统默认浏览器处理 */
    private boolean openExternal(String url) {
        if (url == null) return true;
        if (url.startsWith("http://127.0.0.1:") || url.startsWith("about:")) return false;
        try {
            android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url));
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable ignored) { }
        return true;
    }

    /** 网页里切换深浅色时，同步状态栏和窗口底色 */
    public void applyTheme(boolean dark) {
        darkTheme = dark;
        int bg = dark ? Color.parseColor("#000000") : Color.parseColor("#F2F2F7");
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        View root = findViewById(android.R.id.content);
        if (root != null) root.setBackgroundColor(bg);
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        try { if (server != null) server.stop(); } catch (Throwable ignored) { }
        try { if (webView != null) { webView.stopLoading(); webView.destroy(); } } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
