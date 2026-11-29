package kr.lifegrowth.planner;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps the app's screen current from one public file on GitHub.
 *
 * The app is a thin Android shell around a single web page. A copy of that page ships inside the
 * APK; a newer copy can be downloaded into [files]/web and is then shown instead.
 *
 *   check()              downloads the page; when it is a complete planner page that differs from
 *                        the one in use it is kept as candidate.html and reported as "page"
 *                        ("apk" when the page needs a newer app file than the one installed).
 *                        A public repository is read from its raw address. A private one is read
 *                        through the GitHub API with a read-only token the user keeps on the phone.
 *   apply()              candidate becomes current, the page shown until then becomes previous,
 *                        and the change is marked pending
 *   ready()              the new page came up: no longer pending
 *   rollbackIfPending()  the new page never came up: it is remembered as bad and the previous
 *                        page (or the one inside the APK) is shown again
 *
 * The user's records (data.json, one folder up) are never read or written here.
 * No Android classes are used, so this class runs, and is tested, on a desktop JVM.
 */
final class Updater {
    static final String MARK = "<!--LG-PLANNER-PAGE-->";
    static final int MIN_BYTES = 10 * 1024, MAX_BYTES = 3 * 1024 * 1024;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Pattern META = Pattern.compile("<meta\\s+name=\"lg-([a-z-]+)\"\\s+content=\"([^\"]*)\"");

    /** What a page says about itself in its lg-* meta tags. */
    static final class Meta {
        int web, minShell = 1, apkCode;
        String version = "", notes = "", apkUrl = "", sha = "";
    }

    private final File dir, cur, prev, cand, stateFile;
    private final String pageUrl, apiUrl;
    private final int shell;
    private final Meta bundled;
    private final Properties state = new Properties();

    /**
     * @param dir         folder for downloaded pages
     * @param pageUrl     https address of the page file (public repository)
     * @param apiUrl      GitHub API address of the same file (used with a token, for a private repository)
     * @param shell       versionCode of the installed app file
     * @param bundledPage the page inside the APK
     */
    Updater(File dir, String pageUrl, String apiUrl, int shell, byte[] bundledPage) {
        this.dir = dir;
        this.cur = new File(dir, "current.html");
        this.prev = new File(dir, "previous.html");
        this.cand = new File(dir, "candidate.html");
        this.stateFile = new File(dir, "state.properties");
        this.pageUrl = pageUrl;
        this.apiUrl = apiUrl;
        this.shell = shell;
        dir.mkdirs();
        Meta b = parse(bundledPage);
        this.bundled = b != null ? b : new Meta();      // a build without a valid page: web stays 0 and any complete download wins
        if (bundledPage != null && b == null) this.bundled.sha = sha256(bundledPage);
        try {
            if (stateFile.isFile()) {
                FileInputStream in = new FileInputStream(stateFile);
                try {
                    state.load(in);
                } finally {
                    in.close();
                }
            }
        } catch (Exception e) {
            state.clear();                               // an unreadable state file is the same as none
        }
    }

    // ---------------------------------------------------------------- reading a page

    /** The page's description of itself, or null when the bytes are not a complete planner page. */
    static Meta parse(byte[] page) {
        if (page == null || page.length < MIN_BYTES || page.length > MAX_BYTES) return null;
        String head = new String(page, 0, Math.min(page.length, 6000), UTF8);
        String tail = new String(page, page.length - 400, 400, UTF8).trim();
        int at = head.indexOf(MARK);
        if (at < 0 || at > 600 || !tail.endsWith("</html>")) return null;   // an error page from the server, or a download that was cut short
        Meta m = new Meta();
        Matcher x = META.matcher(head);
        while (x.find()) {
            String k = x.group(1), v = unescape(x.group(2));
            if (k.equals("web")) m.web = num(v);
            else if (k.equals("min-shell")) m.minShell = Math.max(1, num(v));
            else if (k.equals("apk-code")) m.apkCode = num(v);
            else if (k.equals("version")) m.version = v;
            else if (k.equals("notes")) m.notes = v;
            else if (k.equals("apk-url")) m.apkUrl = v;
        }
        if (m.web <= 0) return null;
        m.sha = sha256(page);
        return m;
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String unescape(String s) {
        return s.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'").replace("&amp;", "&");
    }

    static String sha256(byte[] b) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < d.length; i++) s.append(Character.forDigit((d[i] >> 4) & 15, 16)).append(Character.forDigit(d[i] & 15, 16));
            return s.toString();
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------------------------------------------------------- which page is shown

    /**
     * The downloaded page to show, or null for "show the page inside the APK".
     * A download is dropped when it is damaged, when a newer app file brought a newer page,
     * or when it needs a newer app file than the one now installed.
     */
    synchronized byte[] activePage() {
        if (!cur.isFile()) return null;
        byte[] b = read(cur);
        Meta m = parse(b);
        if (m == null || m.web < bundled.web || m.minShell > shell) {
            cur.delete();
            prev.delete();
            cand.delete();
            state.remove("pending");
            state.remove("candidate");
            store();
            return null;
        }
        return b;
    }

    private Meta activeMeta() {
        byte[] b = activePage();
        Meta m = b == null ? null : parse(b);
        return m != null ? m : bundled;
    }

    synchronized boolean pending() {
        return "1".equals(state.getProperty("pending"));
    }

    /** The new page has drawn its first screen. */
    synchronized void ready() {
        if (pending()) {
            state.remove("pending");
            store();
        }
    }

    /**
     * Undoes an update whose page never reported ready. The failed page is remembered and not offered again.
     * @return true when something was undone (the caller then loads activePage() again)
     */
    synchronized boolean rollbackIfPending() {
        if (!pending()) return false;
        byte[] b = cur.isFile() ? read(cur) : null;
        if (b != null) {
            String bad = (state.getProperty("bad", "") + " " + sha256(b)).trim();
            String[] all = bad.split(" ");
            if (all.length > 8) {
                StringBuilder s = new StringBuilder();
                for (int i = all.length - 8; i < all.length; i++) s.append(all[i]).append(' ');
                bad = s.toString().trim();
            }
            state.setProperty("bad", bad);
        }
        cur.delete();
        if (prev.isFile() && !prev.renameTo(cur)) {
            byte[] p = read(prev);
            if (p != null) write(cur, p);
            prev.delete();
        }
        state.remove("pending");
        state.setProperty("just", "rolledback");
        store();
        return true;
    }

    /** {"shell":3,"web":4,"version":"1.3","source":"downloaded","just":"updated"}; "just" is reported once. */
    synchronized String stateJson() {
        byte[] b = activePage();
        Meta m = b == null ? null : parse(b);
        String just = state.getProperty("just", "");
        if (just.length() > 0) {
            state.remove("just");
            store();
        }
        Meta a = m != null ? m : bundled;
        return "{\"shell\":" + shell + ",\"web\":" + a.web + ",\"version\":" + q(a.version) + ",\"source\":" + q(m != null ? "downloaded" : "bundled") + ",\"just\":" + q(just) + "}";
    }

    // ---------------------------------------------------------------- looking for a new page

    /**
     * Looks at the page on GitHub and reports, as JSON for the page's window.onUpdate:
     *   latest    nothing newer
     *   page      a newer page is ready to apply (kept as candidate.html)
     *   apk       an app file must be installed: "required" when the new page cannot run on this one
     *   offline   no connection      notfound  the address answered with an error (no file, or a private repository without a token)
     *   auth      the token was refused      invalid   not a complete planner page
     * @param token read-only GitHub token for a private repository; null or empty for a public one
     */
    String check(boolean manual, String token) {
        boolean withToken = token != null && token.trim().length() > 0;
        byte[] remote;
        try {
            remote = withToken ? fetch(apiUrl, token.trim()) : fetch(pageUrl, null);   // the slow part runs without the lock, so the screen never waits for the network
        } catch (HttpStatus e) {
            return result(withToken && (e.code == 401 || e.code == 403) ? "auth" : "notfound", manual, null, false);
        } catch (IOException e) {
            return result("offline", manual, null, false);
        }
        Meta m = parse(remote);
        if (m == null) return result("invalid", manual, null, false);
        synchronized (this) {
            if (m.minShell > shell) return result(m.apkUrl.length() > 0 ? "apk" : "latest", manual, m, true);
            Meta act = activeMeta();
            boolean same = m.sha.equals(act.sha), older = m.web < act.web, bad = (" " + state.getProperty("bad", "") + " ").contains(" " + m.sha + " ");
            if (same || older || bad) {
                boolean newerApk = same && m.apkCode > shell && m.apkUrl.length() > 0;
                return result(newerApk ? "apk" : "latest", manual, newerApk ? m : null, false);
            }
            if (!m.sha.equals(state.getProperty("candidate")) || !cand.isFile()) {
                if (!write(cand, remote)) return result("offline", manual, null, false);   // no room to keep the download
                state.setProperty("candidate", m.sha);
                store();
            }
            return result("page", manual, m, false);
        }
    }

    /** Puts the candidate in place. The caller reloads the page afterwards. */
    synchronized boolean apply() {
        byte[] b = cand.isFile() ? read(cand) : null;
        Meta m = parse(b);
        if (m == null || !m.sha.equals(state.getProperty("candidate")) || m.minShell > shell) {
            cand.delete();
            state.remove("candidate");
            store();
            return false;
        }
        prev.delete();
        if (cur.isFile() && !cur.renameTo(prev)) {
            byte[] c = read(cur);
            if (c != null) write(prev, c);
            cur.delete();
        }
        if (!cand.renameTo(cur)) {
            if (!write(cur, b)) return false;
            cand.delete();
        }
        state.remove("candidate");
        state.setProperty("pending", "1");
        state.setProperty("just", "updated");
        store();
        return true;
    }

    private String result(String status, boolean manual, Meta m, boolean required) {
        StringBuilder s = new StringBuilder("{\"status\":").append(q(status)).append(",\"manual\":").append(manual).append(",\"shell\":").append(shell);
        if (m != null) {
            s.append(",\"web\":").append(m.web).append(",\"version\":").append(q(m.version)).append(",\"notes\":").append(q(m.notes));
            s.append(",\"apk\":{\"code\":").append(m.apkCode).append(",\"url\":").append(q(m.apkUrl)).append(",\"required\":").append(required).append("}");
        }
        return s.append("}").toString();
    }

    // ---------------------------------------------------------------- small helpers

    /** The address answered, but not with the file. */
    static final class HttpStatus extends IOException {
        final int code;

        HttpStatus(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    /** @param token when given, the request goes to the GitHub API: the token is sent, the raw file is asked for, and no redirect is followed */
    static byte[] fetch(String url, String token) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(7000);
            c.setReadTimeout(12000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(token == null);          // a token never travels on to another address
            c.setRequestProperty("Cache-Control", "no-cache");
            c.setRequestProperty("User-Agent", "LifeGrowthPlanner");
            if (token != null) {
                c.setRequestProperty("Authorization", "Bearer " + token);
                c.setRequestProperty("Accept", "application/vnd.github.raw+json");
                c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            }
            int code = c.getResponseCode();
            if (code != 200) throw new HttpStatus(code);
            InputStream in = c.getInputStream();
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > MAX_BYTES) return new byte[0];      // far too big to be the page: parse() turns this into "invalid"
                }
                return bo.toByteArray();
            } finally {
                in.close();
            }
        } finally {
            c.disconnect();
        }
    }

    private static byte[] read(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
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

    /** Writes through a temporary file, so a crash never leaves half a page behind. */
    private static boolean write(File f, byte[] b) {
        File tmp = new File(f.getPath() + ".tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(b);
                out.getFD().sync();
            } finally {
                out.close();
            }
            f.delete();
            if (tmp.renameTo(f)) return true;
        } catch (Exception e) {
            // falls through
        }
        tmp.delete();
        return false;
    }

    private void store() {
        try {
            File tmp = new File(stateFile.getPath() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                state.store(out, null);
            } finally {
                out.close();
            }
            stateFile.delete();
            tmp.renameTo(stateFile);
        } catch (Exception e) {
            // the state stays in memory for this run
        }
    }

    /** A JSON string literal. */
    static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c));
            else if (c == '<') b.append("\\u003c");          // the result is handed to the page as script text
            else b.append(c);
        }
        return b.append('"').toString();
    }
}
