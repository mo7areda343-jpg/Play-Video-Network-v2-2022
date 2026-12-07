package com.example.mediahub;
import com.sun.net.httpserver.*; import java.io.*; import java.net.*; import java.util.*;
public class UpdateCheckerTest {
    static int fail = 0;
    static void check(String n, boolean ok) { if (!ok) fail++; System.out.println((ok ? "PASS " : "FAIL ") + n); }
    public static void main(String[] a) throws Exception {
        // ---- version comparison
        check("1.1 newer than 1.0", UpdateChecker.isNewer("v1.1", "1.0"));
        check("1.10 newer than 1.9 (numeric, not text)", UpdateChecker.isNewer("1.10", "1.9"));
        check("1.0 == 1.0.0 is not newer", !UpdateChecker.isNewer("1.0", "1.0.0"));
        check("same version not newer", !UpdateChecker.isNewer("v2.3.4", "2.3.4"));
        check("older is not newer", !UpdateChecker.isNewer("1.2", "1.3"));
        check("any release beats local 0.0.7 build", UpdateChecker.isNewer("v1.0", "0.0.7"));
        check("garbage tag is never newer", !UpdateChecker.isNewer("latest", "1.0") && !UpdateChecker.isNewer(null, "1.0"));
        check("tag with suffix 1.2-beta read as 1.2", UpdateChecker.isNewer("v1.2-beta", "1.1"));
        check("valid repo", SettingsModel.isValidRepo("mo7areda343-jpg/Play-Video-Network"));
        check("invalid repos rejected", !SettingsModel.isValidRepo("no-slash") && !SettingsModel.isValidRepo("a/b/c") && !SettingsModel.isValidRepo("a b/c") && !SettingsModel.isValidRepo("") && !SettingsModel.isValidRepo(null));

        // ---- JSON shaped like GitHub's real answer
        String json = "{\"url\":\"x\",\"tag_name\":\"v1.4\",\"name\":\"MediaHub v1.4\",\"assets\":[{\"name\":\"notes.txt\",\"browser_download_url\":\"https://github.com/o/r/releases/download/v1.4/notes.txt\"},{\"name\":\"MediaHub-1.4.apk\",\"browser_download_url\":\"https:\\/\\/github.com\\/o\\/r\\/releases\\/download\\/v1.4\\/MediaHub-1.4.apk\"}]}";
        UpdateChecker.Release r = UpdateChecker.parseRelease(json);
        check("tag parsed", "v1.4".equals(r.tag));
        check("apk (not the txt) chosen, escaped slashes handled", "https://github.com/o/r/releases/download/v1.4/MediaHub-1.4.apk".equals(r.apkUrl));
        check("apk name", "MediaHub-1.4.apk".equals(r.apkName));
        check("release without apk -> apkUrl null", UpdateChecker.parseRelease("{\"tag_name\":\"v2\",\"assets\":[]}").apkUrl == null);

        // ---- end to end against a local server that behaves like GitHub (API, 302 redirect to the file)
        byte[] apk = new byte[50000]; new Random(1).nextBytes(apk); apk[0] = 'P'; apk[1] = 'K';
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = s.getAddress().getPort(); String base = "http://127.0.0.1:" + port;
        s.createContext("/repos/o/r/releases/latest", ex -> {
            String body = "{\"tag_name\":\"v1.4\",\"assets\":[{\"browser_download_url\":\"" + base + "/dl/app.apk\"}]}";
            byte[] b = body.getBytes("UTF-8"); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close(); });
        s.createContext("/repos/o/none/releases/latest", ex -> { ex.sendResponseHeaders(404, -1); ex.close(); });
        s.createContext("/dl/app.apk", ex -> { ex.getResponseHeaders().add("Location", "/files/real.apk"); ex.sendResponseHeaders(302, -1); ex.close(); });
        s.createContext("/files/real.apk", ex -> { ex.sendResponseHeaders(200, apk.length); ex.getResponseBody().write(apk); ex.close(); });
        s.createContext("/dl/page.apk", ex -> { byte[] h = new byte[3000]; Arrays.fill(h, (byte) 'x'); ex.sendResponseHeaders(200, h.length); ex.getResponseBody().write(h); ex.close(); });
        s.createContext("/dl/short.apk", ex -> { ex.sendResponseHeaders(200, 60000); ex.getResponseBody().write(apk, 0, 20000); ex.close(); });
        s.start();
        UpdateChecker.apiBase = base;

        UpdateChecker.Release got = UpdateChecker.fetchLatest("o/r");
        check("fetchLatest reads tag and apk url from the server", "v1.4".equals(got.tag) && got.apkUrl.endsWith("/dl/app.apk"));
        try { UpdateChecker.fetchLatest("o/none"); check("404 -> exception 'HTTP 404'", false); }
        catch (IOException e) { check("404 -> exception 'HTTP 404' (" + e.getMessage() + ")", e.getMessage().startsWith("HTTP 404")); }
        try { UpdateChecker.fetchLatest("bad repo"); check("bad repo name refused before any request", false); }
        catch (IOException e) { check("bad repo name refused before any request", true); }

        File dest = File.createTempFile("upd", ".apk"); dest.delete();
        final long[] last = {0};
        UpdateChecker.download(got.apkUrl, dest, (done, total) -> last[0] = done);
        check("download follows the 302 and saves identical bytes", dest.length() == apk.length && Arrays.equals(java.nio.file.Files.readAllBytes(dest.toPath()), apk));
        check("progress reported up to the full size", last[0] == apk.length);
        check("no .part file left behind", !new File(dest.getPath() + ".part").exists());

        File d2 = File.createTempFile("upd2", ".apk"); d2.delete();
        try { UpdateChecker.download(base + "/dl/page.apk", d2, null); check("an HTML/non-APK answer is rejected", false); }
        catch (IOException e) { check("an HTML/non-APK answer is rejected (" + e.getMessage() + ")", !d2.exists() && !new File(d2.getPath() + ".part").exists()); }
        try { UpdateChecker.download(base + "/dl/short.apk", d2, null); check("a truncated download is rejected", false); }
        catch (IOException e) { check("a truncated download is rejected (" + e.getMessage() + ")", !d2.exists()); }

        // an existing older file is replaced, never half-written
        File d3 = File.createTempFile("upd3", ".apk"); java.nio.file.Files.write(d3.toPath(), "old".getBytes());
        UpdateChecker.download(got.apkUrl, d3, null);
        check("existing file replaced by the new APK", d3.length() == apk.length);
        s.stop(0);
        System.out.println(fail == 0 ? "UPDATE TESTS PASSED" : fail + " FAILED");
    }
}
