package kr.lifegrowth.planner;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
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

public class MainActivity extends Activity {
    private static final int REQ_NOTIF = 7, REQ_EXPORT = 21, REQ_IMPORT = 22;
    // Where the newest screen lives. A public repository is read from the first address; a private one
    // through the second, with a read-only token the user typed into the settings screen.
    private static final String PAGE_URL = "https://raw.githubusercontent.com/engguinness/life-growth-planner/main/web/index.html";
    private static final String PAGE_API = "https://api.github.com/repos/engguinness/life-growth-planner/contents/web/index.html?ref=main";
    private static final long RECHECK_MS = 30 * 60 * 1000L;
    private WebView web;
    private String pendingExport;
    private Updater updater;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int loadGen;                 // counts page loads, so a late timer cannot act on a newer page
    private volatile boolean checking;
    private volatile long lastCheck;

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
                Uri u = r.getUrl();
                if ("file".equals(u.getScheme())) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception e) {
                    // no app can open the link
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                watchNewPage();
            }
        });
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Android");
        setContentView(web);
        Notifier.ensureChannel(this);
        Scheduler.scheduleAll(this);
        updater = new Updater(new File(getFilesDir(), "web"), PAGE_URL, PAGE_API, versionCode(), readAsset("index.html"));
        updater.rollbackIfPending();     // the last update never came up before the app was closed: go back first
        loadPage();
    }

    /** Shows the downloaded page when there is a good one, otherwise the page inside the app file. */
    private void loadPage() {
        loadGen++;
        byte[] page = updater.activePage();
        if (page == null) {
            web.loadUrl("file:///android_asset/index.html");
            return;
        }
        try {
            web.loadDataWithBaseURL("file:///android_asset/", new String(page, "UTF-8"), "text/html", "UTF-8", null);
        } catch (Exception e) {
            web.loadUrl("file:///android_asset/index.html");
        }
    }

    /**
     * A freshly applied page has a few seconds to report that it drew its first screen (Android.pageReady).
     * If it does not, the update is undone and the page shown before comes back.
     */
    private void watchNewPage() {
        if (!updater.pending()) return;
        final int gen = loadGen;
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen == loadGen && updater.rollbackIfPending()) loadPage();
            }
        }, 6000);
    }

    private void startCheck(final boolean manual) {
        if (checking) return;
        checking = true;
        lastCheck = System.currentTimeMillis();
        final String token = getSharedPreferences("lg", 0).getString("updToken", "");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String json;
                try {
                    json = updater.check(manual, token);
                } catch (Throwable t) {
                    json = "{\"status\":\"offline\",\"manual\":" + manual + "}";
                }
                checking = false;
                js("window.onUpdate && window.onUpdate(" + json + ")");
            }
        }).start();
    }

    private int versionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private byte[] readAsset(String name) {
        try {
            InputStream in = getAssets().open(name);
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                return bo.toByteArray();
            } finally {
                in.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // The app often stays open for days. The page asks for a check when it starts; coming back to the front asks again.
        if (lastCheck != 0 && System.currentTimeMillis() - lastCheck > RECHECK_MS) startCheck(false);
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

        /** versionCode of this app file. */
        @JavascriptInterface
        public int shell() {
            return versionCode();
        }

        /** The page drew its first screen. */
        @JavascriptInterface
        public void pageReady() {
            updater.ready();
        }

        /** Which page is showing, as JSON; see Updater.stateJson(). */
        @JavascriptInterface
        public String updateState() {
            return updater.stateJson();
        }

        /** Looks for a new version in the background; the answer arrives at window.onUpdate. */
        @JavascriptInterface
        public void updateCheck(boolean manual) {
            startCheck(manual);
        }

        /** Puts the downloaded page in place and reloads. The page has written its records out before calling this. */
        @JavascriptInterface
        public void updateApply() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final boolean ok = updater.apply();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (ok) loadPage();
                            else web.evaluateJavascript("window.onUpdate && window.onUpdate({\"status\":\"failed\"})", null);
                        }
                    });
                }
            }).start();
        }

        /** Opens a download link (the new app file) in the browser. */
        @JavascriptInterface
        public void openUrl(final String url) {
            if (url == null || !url.startsWith("https://")) return;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    } catch (Exception e) {
                        // no browser
                    }
                }
            });
        }

        /** Read-only GitHub token for a private repository. Kept in this app's private settings; an empty value removes it. */
        @JavascriptInterface
        public void setUpdateToken(String token) {
            getSharedPreferences("lg", 0).edit().putString("updToken", token == null ? "" : token.trim()).apply();
        }

        @JavascriptInterface
        public boolean hasUpdateToken() {
            return getSharedPreferences("lg", 0).getString("updToken", "").length() > 0;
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
