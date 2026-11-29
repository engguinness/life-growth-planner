package kr.lifegrowth.planner;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int REQ_NOTIF = 7, REQ_EXPORT = 21, REQ_IMPORT = 22;
    // The screen is one web page. SITE is where its newest copy is published; LOCAL is the copy inside the app file.
    private static final String SITE = "https://engguinness.github.io/life-growth-planner/web/";
    private static final String LOCAL = "file:///android_asset/index.html";
    private static final int KEPT = 1, FRESH = 2, INSIDE = 3;
    private WebView web;
    private String pendingExport;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int showing;                 // KEPT, FRESH or INSIDE
    private int loadGen;                 // counts page loads, so a late timer cannot act on a newer page
    private volatile boolean ready;      // the page has drawn its first screen

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setTextZoom(100);
        web.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                if (u.startsWith(SITE) || u.startsWith("file:///android_asset/")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl()));     // anything else opens in the browser, never in here
                } catch (Exception e) {
                    // no app can open the link
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame() && r.getUrl().toString().startsWith(SITE)) fallBack(loadGen);
            }

            @Override
            public void onReceivedHttpError(WebView v, WebResourceRequest r, WebResourceResponse resp) {
                if (r.isForMainFrame() && r.getUrl().toString().startsWith(SITE)) fallBack(loadGen);   // e.g. the site is not published yet
            }

            @Override
            public void onReceivedSslError(WebView v, SslErrorHandler h, SslError e) {
                h.cancel();
                fallBack(loadGen);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                v.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);     // from here on the page's own "is there a newer copy?" request reaches the site
            }
        });
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Android");
        setContentView(web);
        Notifier.ensureChannel(this);
        Scheduler.scheduleAll(this);
        // After a kept copy failed to come up, the copy inside the app file opens first for a while, so the app never starts with a long blank wait.
        show(getSharedPreferences("lg", 0).getLong("skipSite", 0) > System.currentTimeMillis() ? INSIDE : KEPT);
    }

    /**
     * KEPT    the copy kept from the last visit: opens at once and needs no connection (the site itself when nothing is kept yet)
     * FRESH   asks the site for the newest copy
     * INSIDE  the copy inside the app file
     * A copy that fails, or has not drawn its first screen in time, gives way to the next safer one: FRESH, KEPT, INSIDE.
     */
    private void show(int which) {
        final int gen = ++loadGen;
        showing = which;
        ready = false;
        WebSettings s = web.getSettings();
        if (which == INSIDE) {
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            web.loadUrl(LOCAL);
            return;
        }
        if (which == KEPT) {
            s.setCacheMode(WebSettings.LOAD_CACHE_ELSE_NETWORK);
            web.loadUrl(SITE);
        } else {
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            Map<String, String> ask = new HashMap<String, String>();
            ask.put("Cache-Control", "no-cache");
            web.loadUrl(SITE, ask);
        }
        final boolean kept = which == KEPT;
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (ready || gen != loadGen) return;
                if (kept) getSharedPreferences("lg", 0).edit().putLong("skipSite", System.currentTimeMillis() + 60 * 60 * 1000L).apply();
                fallBack(gen);
            }
        }, kept ? 7000 : 9000);
    }

    private void fallBack(final int gen) {
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen != loadGen || ready || showing == INSIDE) return;
                show(showing == FRESH ? KEPT : INSIDE);
            }
        }, 150);
    }

    private int versionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        js("window.goToday && window.goToday()");
    }

    @Override
    protected void onPause() {
        super.onPause();
        js("window.flush && window.flush()");
    }

    @Override
    public void onBackPressed() {
        if (web == null) {
            super.onBackPressed();
            return;
        }
        web.evaluateJavascript("(window.onBack && window.onBack()) ? 1 : 0", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                if (!"1".equals(v)) moveTaskToBack(true);
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_NOTIF) js("window.onNotif && window.onNotif()");
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            if (code == REQ_EXPORT && pendingExport != null) {
                OutputStream out = getContentResolver().openOutputStream(uri);
                out.write(pendingExport.getBytes("UTF-8"));
                out.close();
                pendingExport = null;
                js("window.onExported && window.onExported(true)");
            } else if (code == REQ_IMPORT) {
                InputStream in = getContentResolver().openInputStream(uri);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                js("window.onImport && window.onImport(" + JSONObject.quote(bo.toString("UTF-8")) + ")");
            }
        } catch (Exception e) {
            js("window.onExported && window.onExported(false)");
        }
    }

    private void js(final String code) {
        if (web == null) return;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                web.evaluateJavascript(code, null);
            }
        });
    }

    private File dataFile() {
        return new File(getFilesDir(), "data.json");
    }

    final class Bridge {
        @JavascriptInterface
        public String load() {
            try {
                File f = dataFile();
                if (!f.exists()) return "";
                FileInputStream in = new FileInputStream(f);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                return bo.toString("UTF-8");
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public synchronized void save(String json) {
            try {
                File tmp = new File(getFilesDir(), "data.json.tmp");
                FileOutputStream out = new FileOutputStream(tmp);
                out.write(json.getBytes("UTF-8"));
                out.getFD().sync();
                out.close();
                if (!tmp.renameTo(dataFile())) {
                    FileOutputStream o2 = new FileOutputStream(dataFile());
                    o2.write(json.getBytes("UTF-8"));
                    o2.close();
                }
            } catch (Exception e) {
                // storage is full or unavailable; the page keeps its copy in memory
            }
        }

        @JavascriptInterface
        public void setAlarms(String json, String start, int total) {
            getSharedPreferences("lg", 0).edit().putString("alarms", json).putString("start", start == null ? "" : start).putInt("total", total).apply();
            Scheduler.scheduleAll(MainActivity.this);
        }

        @JavascriptInterface
        public String notifState() {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) return "denied";
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            return nm.areNotificationsEnabled() ? "granted" : "denied";
        }

        @JavascriptInterface
        public void askNotif() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
                            && shouldAskAgain()) {
                        requestPermissions(new String[] { "android.permission.POST_NOTIFICATIONS" }, REQ_NOTIF);
                    } else {
                        Intent i = new Intent("android.settings.APP_NOTIFICATION_SETTINGS");
                        i.putExtra("android.provider.extra.APP_PACKAGE", getPackageName());
                        try {
                            startActivity(i);
                        } catch (Exception e) {
                            // settings screen not available
                        }
                    }
                }
            });
        }

        @JavascriptInterface
        public boolean exactOk() {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
        }

        @JavascriptInterface
        public void testNotif() {
            Notifier.show(MainActivity.this, 9, "LIFE & GROWTH", "알림은 이렇게 옵니다. 누르면 오늘 장이 열립니다.");
        }

        @JavascriptInterface
        public void exportFile(String name, String text) {
            pendingExport = text;
            final Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            i.putExtra(Intent.EXTRA_TITLE, name);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        startActivityForResult(i, REQ_EXPORT);
                    } catch (Exception e) {
                        js("window.onExported && window.onExported(false)");
                    }
                }
            });
        }

        /** The page drew its first screen. */
        @JavascriptInterface
        public void pageReady() {
            ready = true;
            if (showing != INSIDE) getSharedPreferences("lg", 0).edit().remove("skipSite").apply();
        }

        /** Loads the newest copy of the page from the site; the page calls this after "지금 업데이트". */
        @JavascriptInterface
        public void refresh() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    show(FRESH);
                }
            });
        }

        /** {"shell":4,"source":"site"} or "local" when the copy inside the app file is showing. */
        @JavascriptInterface
        public String shellInfo() {
            return "{\"shell\":" + versionCode() + ",\"source\":\"" + (showing == INSIDE ? "local" : "site") + "\"}";
        }

        @JavascriptInterface
        public void importFile() {
            final Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        startActivityForResult(i, REQ_IMPORT);
                    } catch (Exception e) {
                        js("window.onExported && window.onExported(false)");
                    }
                }
            });
        }
    }

    private boolean askedOnce;

    private boolean shouldAskAgain() {
        if (!askedOnce) {
            askedOnce = true;
            return true;
        }
        return Build.VERSION.SDK_INT >= 23 && shouldShowRequestPermissionRationale("android.permission.POST_NOTIFICATIONS");
    }
}
