package kr.lifegrowth.planner;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Builds installed from a file only: asks the public repository which version is the newest, so the page can offer it.
 *
 * It reads one small file, dist/latest.json, and nothing else. It does not download or install anything itself:
 * "update" opens the address of the new APK in the browser, and the phone's own installer takes over from there
 * (Android accepts the file only if it is signed with the key this app was signed with).
 * Nothing about the user or the records is sent anywhere.
 *
 * A build for Google Play must leave this class and the INTERNET permission out: there the store updates the app.
 */
final class Updater {
    static final String BASE = "https://raw.githubusercontent.com/engguinness/life-growth-planner/main/dist/";
    private static final String PREFS = "lg.update";
    private static final long EVERY = 6L * 60 * 60 * 1000;      // an unasked check: at most one in six hours
    private static final int MAX_BYTES = 8192;
    private static boolean busy;

    private Updater() {
    }

    static long installedCode(Context ctx) {
        try {
            PackageInfo p = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    static String installedName(Context ctx) {
        try {
            String n = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
            return n == null ? "" : n;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Asks the repository, on a thread of its own, and runs "done" when it has an answer or has given up.
     * An unasked check (force = false) that comes too soon after the last good one answers at once from what is stored.
     * While one check is running a second one is dropped: the first one's "done" tells the page.
     */
    static void check(final Context ctx, boolean force, final Runnable done) {
        final SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, 0);
        synchronized (Updater.class) {
            if (busy) return;
            if (!force && System.currentTimeMillis() - sp.getLong("at", 0) < EVERY) {
                done.run();
                return;
            }
            busy = true;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    JSONObject o = new JSONObject(get(BASE + "latest.json"));
                    int code = o.getInt("versionCode");
                    String name = o.optString("versionName", "");
                    String apk = o.optString("apk", "");
                    String notes = o.optString("notes", "");
                    if (code > 0 && okName(name) && okFile(apk)) {
                        if (notes.length() > 200) notes = notes.substring(0, 200);
                        sp.edit().putInt("code", code).putString("name", name).putString("apk", apk).putString("notes", notes)
                                .putLong("at", System.currentTimeMillis()).putBoolean("err", false).apply();
                        ok = true;
                    }
                } catch (Exception e) {
                    // offline, or the file is missing or malformed
                }
                if (!ok) sp.edit().putBoolean("err", true).apply();       // "at" stays: the next launch asks again
                synchronized (Updater.class) {
                    busy = false;
                }
                done.run();
            }
        }, "update-check").start();
    }

    /** What is known now, for the page: {cur, code, latest, name, notes, at, err}. A newer version exists when latest > code. */
    static String state(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, 0);
            o.put("cur", installedName(ctx));
            o.put("code", installedCode(ctx));
            o.put("latest", sp.getInt("code", 0));
            o.put("name", sp.getString("name", ""));
            o.put("notes", sp.getString("notes", ""));
            o.put("at", sp.getLong("at", 0));
            o.put("err", sp.getBoolean("err", false) ? 1 : 0);
        } catch (Exception e) {
            // an empty object: the page then shows nothing about updates
        }
        return o.toString();
    }

    /** The browser, opened on the newest APK. Null when there is nothing newer than what is installed. */
    static Intent open(Context ctx) {
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, 0);
        String apk = sp.getString("apk", "");
        if (sp.getInt("code", 0) <= installedCode(ctx) || !okFile(apk)) return null;
        return new Intent(Intent.ACTION_VIEW, Uri.parse(BASE + apk));
    }

    static boolean okName(String s) {
        return s != null && s.matches("[0-9A-Za-z.\\-]{1,16}");
    }

    /** A plain file name ending in .apk: no slashes, so the address can only ever point into BASE. */
    static boolean okFile(String s) {
        return s != null && s.matches("[A-Za-z0-9._\\-]{1,80}\\.apk") && !s.contains("..");
    }

    private static String get(String address) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setUseCaches(false);
            c.setRequestProperty("Accept", "application/json");
            if (c.getResponseCode() != 200) throw new IOException("http " + c.getResponseCode());
            InputStream in = c.getInputStream();
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[2048];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > MAX_BYTES) throw new IOException("too long");
                }
                return bo.toString("UTF-8");
            } finally {
                in.close();
            }
        } finally {
            c.disconnect();
        }
    }
}
