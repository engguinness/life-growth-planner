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
import android.os.SystemClock;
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
    private static final int REQ_NOTIF = 7, REQ_CAL = 8, REQ_EXPORT = 21, REQ_IMPORT = 22;
    private WebView web;
    private String pendingExport;
    private long calAskedAt;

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
        });
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Android");
        setContentView(web);
        Notifier.ensureChannel(this);
        Scheduler.scheduleAll(this);
        web.loadUrl("file:///android_asset/index.html");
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
        js("window.flush && window.flush(); window.onPause && window.onPause()");   // save, then send to the other devices if they are linked
    }

    @Override
    protected void onResume() {
        super.onResume();
        js("window.onResume && window.onResume()");          // back from the calendar app or from settings: events may have changed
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
        if (code == REQ_CAL) {
            boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            // An answer that comes back at once means Android showed no dialog (the user chose "don't ask again" earlier):
            // the only place left to switch the permission on is the app's page in the phone's settings.
            if (!ok && SystemClock.elapsedRealtime() - calAskedAt < 500 && !shouldShowRequestPermissionRationale(Cal.PERM)) openAppSettings();
            js("window.onCal && window.onCal()");
        }
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent("android.settings.APPLICATION_DETAILS_SETTINGS", Uri.fromParts("package", getPackageName(), null)));
        } catch (Exception e) {
            // settings screen not available
        }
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

        // ---- calendar (see Cal) ----

        @JavascriptInterface
        public String calState() {
            return Cal.granted(MainActivity.this) ? "granted" : "denied";
        }

        @JavascriptInterface
        public void askCal() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Cal.granted(MainActivity.this)) {
                        js("window.onCal && window.onCal()");
                        return;
                    }
                    calAskedAt = SystemClock.elapsedRealtime();
                    requestPermissions(new String[] { Cal.PERM }, REQ_CAL);
                }
            });
        }

        /** Events between two moments given in epoch milliseconds (as text, so that no digit is lost on the way over). */
        @JavascriptInterface
        public String calEvents(String fromMs, String toMs) {
            try {
                return Cal.events(MainActivity.this, Long.parseLong(fromMs), Long.parseLong(toMs));
            } catch (Exception e) {
                return "[]";
            }
        }

        @JavascriptInterface
        public String calList() {
            return Cal.calendars(MainActivity.this);
        }

        @JavascriptInterface
        public void calAdd(String title, String beginMs, String endMs, String where) {
            try {
                startCal(Cal.insert(title, Long.parseLong(beginMs), Long.parseLong(endMs), where));
            } catch (Exception e) {
                js("window.onCalFail && window.onCalFail()");
            }
        }

        @JavascriptInterface
        public void calOpen(String eventId, String beginMs, String endMs) {
            try {
                startCal(Cal.view(Long.parseLong(eventId), Long.parseLong(beginMs), Long.parseLong(endMs)));
            } catch (Exception e) {
                js("window.onCalFail && window.onCalFail()");
            }
        }

        @JavascriptInterface
        public void calShow(String ms) {
            try {
                startCal(Cal.day(Long.parseLong(ms)));
            } catch (Exception e) {
                js("window.onCalFail && window.onCalFail()");
            }
        }

        // ---- new versions (see Updater) ----

        @JavascriptInterface
        public String updState() {
            return Updater.state(MainActivity.this);
        }

        @JavascriptInterface
        public void updCheck(boolean force) {
            Updater.check(MainActivity.this, force, new Runnable() {
                @Override
                public void run() {
                    js("window.onUpdate && window.onUpdate()");
                }
            });
        }

        @JavascriptInterface
        public void updOpen() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i = Updater.open(MainActivity.this);
                        if (i != null) {
                            startActivity(i);
                            return;
                        }
                    } catch (Exception e) {
                        // no browser
                    }
                    js("window.onUpdFail && window.onUpdFail()");
                }
            });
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

    private void startCal(final Intent i) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!Cal.start(MainActivity.this, i)) js("window.onCalFail && window.onCalFail()");
            }
        });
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
