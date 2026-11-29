package kr.lifegrowth.planner;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.file.Files;

/**
 * Desktop test of Updater against a small local web server.
 * run:  javac -d build/test app/src/kr/lifegrowth/planner/Updater.java test/kr/lifegrowth/planner/UpdaterTest.java
 *       java -cp build/test kr.lifegrowth.planner.UpdaterTest web/index.html
 */
public final class UpdaterTest {
    static final Charset UTF8 = Charset.forName("UTF-8");
    static volatile byte[] served;      // what the server answers with; null = 404
    static volatile boolean privateRepo; // true: only /api/ with the right token answers
    static volatile String lastAccept;
    static int passed;

    static void ok(boolean cond, String what) {
        if (!cond) {
            System.out.println("UpdaterTest FAILED at check " + (passed + 1) + ": " + what);
            System.exit(1);
        }
        passed++;
    }

    static String status(String json) {
        int a = json.indexOf("\"status\":\"") + 10;
        return json.substring(a, json.indexOf('"', a));
    }

    /** The real page with other version tags (and, optionally, a visible change in the body). */
    static byte[] page(byte[] base, int web, String version, int minShell, int apkCode, String note, String bodyChange) {
        String s = new String(base, UTF8);
        s = s.replaceFirst("<meta name=\"lg-web\" content=\"[^\"]*\"", "<meta name=\"lg-web\" content=\"" + web + "\"");
        s = s.replaceFirst("<meta name=\"lg-version\" content=\"[^\"]*\"", "<meta name=\"lg-version\" content=\"" + version + "\"");
        s = s.replaceFirst("<meta name=\"lg-min-shell\" content=\"[^\"]*\"", "<meta name=\"lg-min-shell\" content=\"" + minShell + "\"");
        s = s.replaceFirst("<meta name=\"lg-apk-code\" content=\"[^\"]*\"", "<meta name=\"lg-apk-code\" content=\"" + apkCode + "\"");
        s = s.replaceFirst("<meta name=\"lg-notes\" content=\"[^\"]*\"", "<meta name=\"lg-notes\" content=\"" + note + "\"");
        if (bodyChange != null) s = s.replace("</body>", "<!-- " + bodyChange + " --></body>");
        return s.getBytes(UTF8);
    }

    static boolean same(byte[] a, byte[] b) {
        return a != null && b != null && java.util.Arrays.equals(a, b);
    }

    public static void main(String[] args) throws Exception {
        byte[] real = Files.readAllBytes(new File(args[0]).toPath());
        Updater.Meta rm = Updater.parse(real);
        ok(rm != null && rm.web >= 3 && rm.version.length() > 0 && rm.minShell >= 1 && rm.apkCode >= 3 && rm.apkUrl.startsWith("https://github.com/"), "the real page carries its tags");
        byte[] bundled = page(real, 3, "1.2", 1, 3, "기준 화면", null);     // the same page with fixed numbers, so the steps below do not depend on the current release
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", new HttpHandler() {
            public void handle(HttpExchange x) throws java.io.IOException {
                byte[] b = served;
                boolean api = x.getRequestURI().getPath().startsWith("/api/");
                String auth = x.getRequestHeaders().getFirst("Authorization");
                lastAccept = x.getRequestHeaders().getFirst("Accept");
                if (api && !"Bearer good-token".equals(auth)) {              // like GitHub: a missing token looks like "not found", a wrong one is refused
                    byte[] no = "{}".getBytes(UTF8);
                    x.sendResponseHeaders(auth == null ? 404 : 401, no.length);
                    OutputStream o = x.getResponseBody(); o.write(no); o.close();
                    return;
                }
                if (!api && privateRepo) b = null;                           // a private repository has no public address
                if (b == null) {
                    byte[] nf = "404: Not Found".getBytes(UTF8);
                    x.sendResponseHeaders(404, nf.length);
                    OutputStream o = x.getResponseBody(); o.write(nf); o.close();
                    return;
                }
                x.sendResponseHeaders(200, b.length);
                OutputStream o = x.getResponseBody(); o.write(b); o.close();
            }
        });
        srv.start();
        String url = "http://127.0.0.1:" + srv.getAddress().getPort() + "/web/index.html";
        String api = "http://127.0.0.1:" + srv.getAddress().getPort() + "/api/contents/web/index.html?ref=main";
        File dir = Files.createTempDirectory("lgweb").toFile();

        Updater.Meta bm = Updater.parse(bundled);
        ok(bm != null && bm.web == 3 && bm.version.equals("1.2") && bm.minShell == 1 && bm.apkCode == 3, "tags are read back");
        ok(bm.notes.length() > 0 && bm.sha.length() == 64, "notes and hash");

        // 1. nothing on the server yet (repository not created, or private)
        Updater u = new Updater(dir, url, api, 3, bundled);
        served = null;
        ok(status(u.check(false, null)).equals("notfound"), "404 is reported as notfound");
        ok(u.activePage() == null && !u.pending(), "the page inside the app file is shown");

        // 2. the server has the very same page
        served = bundled;
        ok(status(u.check(true, null)).equals("latest"), "same page = latest");
        ok(u.check(true, null).contains("\"manual\":true"), "manual flag is passed through");

        // 3. a newer page: offered, applied, shown
        byte[] v4 = page(bundled, 4, "1.3", 1, 3, "월간 일정 화면 &amp; &quot;따옴표&quot; 시험", "v4");
        served = v4;
        String r = u.check(false, null);
        ok(status(r).equals("page") && r.contains("\"version\":\"1.3\"") && r.contains("\"web\":4"), "newer page is offered: " + r);
        ok(r.contains("월간 일정 화면 & \\\"따옴표\\\" 시험"), "notes are unescaped from HTML and escaped for JSON: " + r);
        ok(u.activePage() == null, "not shown before it is applied");
        ok(u.apply() && u.pending(), "apply marks the change pending");
        ok(same(u.activePage(), v4), "the new page is shown");
        String st = u.stateJson();
        ok(st.contains("\"just\":\"updated\"") && st.contains("\"source\":\"downloaded\"") && st.contains("\"web\":4"), "state after update: " + st);
        ok(u.stateJson().contains("\"just\":\"\""), "the 'just updated' note is given once");
        u.ready();
        ok(!u.pending() && !u.rollbackIfPending(), "ready clears pending; nothing to undo");
        ok(status(u.check(false, null)).equals("latest"), "after the update the same page is latest");
        ok(!u.apply(), "nothing to apply twice");

        // 4. broken downloads never get in
        served = java.util.Arrays.copyOf(v4, v4.length - 2000);
        ok(status(u.check(false, null)).equals("invalid"), "a download cut short is refused");
        served = "<html><body>Service unavailable</body></html>".getBytes(UTF8);
        ok(status(u.check(false, null)).equals("invalid"), "some other page is refused");
        byte[] huge = new byte[Updater.MAX_BYTES + 5000];
        served = huge;
        ok(status(u.check(false, null)).equals("invalid"), "an oversized answer is refused");
        ok(same(u.activePage(), v4), "the page in use is untouched by all of that");

        // 5. no connection
        Updater off = new Updater(dir, "http://127.0.0.1:1/web/index.html", api, 3, bundled);
        ok(status(off.check(false, null)).equals("offline"), "no connection = offline");

        // 6. a page that needs a newer app file: never applied, the app file is offered instead
        byte[] v5 = page(bundled, 5, "1.4", 4, 4, "새 알림", "v5");
        served = v5;
        r = u.check(false, null);
        ok(status(r).equals("apk") && r.contains("\"required\":true") && r.contains("\"code\":4") && r.contains("LIFE-GROWTH-Planner"), "needs a newer app file: " + r);
        ok(!u.apply() && same(u.activePage(), v4), "and is not applied");

        // 7. same number, different content (the number was not raised): still offered
        byte[] v4b = page(bundled, 4, "1.3", 1, 3, "고침", "v4 hotfix");
        served = v4b;
        ok(status(u.check(false, null)).equals("page"), "changed content with the same number is offered");

        // 8. an older page on the server is ignored
        served = page(bundled, 2, "1.1", 1, 2, "old", "old");
        ok(status(u.check(false, null)).equals("latest"), "older page is ignored");

        // 9. an update whose page never comes up is undone and not offered again
        served = v4b;
        ok(status(u.check(false, null)).equals("page") && u.apply() && same(u.activePage(), v4b), "hotfix applied");
        ok(u.pending() && u.rollbackIfPending(), "it never reported ready: undone");
        ok(same(u.activePage(), v4) && !u.pending(), "back on the page shown before");
        ok(u.stateJson().contains("\"just\":\"rolledback\""), "the page is told once");
        ok(status(u.check(false, null)).equals("latest"), "the failed page is not offered again");
        byte[] v4c = page(bundled, 4, "1.3", 1, 3, "다시 고침", "v4 fixed again");
        served = v4c;
        ok(status(u.check(false, null)).equals("page"), "a corrected page is offered");

        // 10. the app is closed before the new page reports ready: the next start undoes it
        ok(u.apply() && u.pending(), "applied, pending");
        Updater restarted = new Updater(dir, url, api, 3, bundled);
        ok(restarted.pending() && restarted.rollbackIfPending() && same(restarted.activePage(), v4), "next start goes back");

        // 11. undo with nothing before it returns to the page inside the app file
        File dir2 = Files.createTempDirectory("lgweb").toFile();
        Updater f = new Updater(dir2, url, api, 3, bundled);
        served = v4;
        ok(status(f.check(false, null)).equals("page") && f.apply() && f.rollbackIfPending() && f.activePage() == null, "undo to the built-in page");

        // 12. a newer app file with a newer page inside replaces an older download
        Updater nu = new Updater(dir, url, api, 4, page(bundled, 9, "2.0", 1, 4, "x", "in apk"));
        ok(nu.activePage() == null && !new File(dir, "current.html").exists() && !new File(dir, "previous.html").exists(), "older download is dropped");

        // 13. same page, but a newer app file exists: offered as optional
        File dir3 = Files.createTempDirectory("lgweb").toFile();
        byte[] withApk = page(bundled, 3, "1.2", 1, 4, "앱 파일만 새로 나옴", null);
        Updater a = new Updater(dir3, url, api, 3, withApk);
        served = withApk;
        r = a.check(false, null);
        ok(status(r).equals("apk") && r.contains("\"required\":false"), "optional app file: " + r);

        // 14. a damaged download on disk, or a damaged state file, falls back to the page inside the app file
        File dir4 = Files.createTempDirectory("lgweb").toFile();
        Updater d = new Updater(dir4, url, api, 3, bundled);
        served = v4;
        ok(status(d.check(false, null)).equals("page") && d.apply(), "applied");
        d.ready();
        FileOutputStream o = new FileOutputStream(new File(dir4, "current.html")); o.write("garbage".getBytes(UTF8)); o.close();
        ok(new Updater(dir4, url, api, 3, bundled).activePage() == null, "damaged page file is dropped");
        o = new FileOutputStream(new File(dir4, "state.properties")); o.write(new byte[] { (byte) 0xff, 0, (byte) 0xfe, '\\', 'u', 'z' }); o.close();
        Updater d2 = new Updater(dir4, url, api, 3, bundled);
        ok(d2.activePage() == null && !d2.pending(), "damaged state file is ignored");

        // 15. a candidate changed on disk after the check is not applied
        File dir5 = Files.createTempDirectory("lgweb").toFile();
        Updater t = new Updater(dir5, url, api, 3, bundled);
        served = v4;
        ok(status(t.check(false, null)).equals("page"), "candidate stored");
        o = new FileOutputStream(new File(dir5, "candidate.html")); o.write(v4b); o.close();
        ok(!t.apply() && t.activePage() == null, "a swapped candidate is refused");

        // 16. a private repository: nothing without a token, refused with a wrong one, updates with the right one
        File dir6 = Files.createTempDirectory("lgweb").toFile();
        Updater p = new Updater(dir6, url, api, 3, bundled);
        privateRepo = true;
        served = v4;
        ok(status(p.check(true, null)).equals("notfound") && status(p.check(true, "  ")).equals("notfound"), "private repository without a token: not found");
        ok(status(p.check(true, "wrong-token")).equals("auth"), "wrong token: refused");
        r = p.check(false, " good-token ");
        ok(status(r).equals("page") && "application/vnd.github.raw+json".equals(lastAccept), "right token: the raw file is asked for and offered: " + r);
        ok(p.apply() && same(p.activePage(), v4), "and applied");
        privateRepo = false;

        // 17. JSON strings
        ok(Updater.q("a\"b\\c\n<script>").equals("\"a\\\"b\\\\c\\n\\u003cscript>\""), "json escaping");

        srv.stop(0);
        System.out.println("UpdaterTest OK: " + passed + " checks");
        System.exit(0);
    }
}
