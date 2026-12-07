package com.example.mediahub;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds the newest GitHub release of the app and downloads its APK. No Android classes, so it is unit-testable. */
final class UpdateChecker {
    private UpdateChecker() { }

    /** Overridable for tests. */
    static String apiBase = "https://api.github.com";

    static final class Release {
        final String tag, apkName, apkUrl;
        Release(String tag, String apkName, String apkUrl) { this.tag = tag; this.apkName = apkName; this.apkUrl = apkUrl; }
    }

    interface Progress { void onProgress(long done, long total); }

    // ---------- version comparison ----------
    static int[] parseVersion(String v) {
        if (v == null) return new int[0];
        v = v.trim();
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1);
        int end = 0;
        while (end < v.length() && (Character.isDigit(v.charAt(end)) || v.charAt(end) == '.')) end++;
        v = v.substring(0, end);
        if (v.length() == 0) return new int[0];
        String[] p = v.split("\\.");
        int[] r = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            try { r[i] = p[i].length() == 0 ? 0 : Integer.parseInt(p[i]); } catch (NumberFormatException e) { r[i] = 0; }
        }
        return r;
    }

    /** True if remote is strictly newer than local (1.10 > 1.9; 1.0 == 1.0.0; unreadable remote = not newer). */
    static boolean isNewer(String remote, String local) {
        int[] a = parseVersion(remote), b = parseVersion(local);
        if (a.length == 0) return false;
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0, y = i < b.length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    // ---------- GitHub JSON (only the two fields we need) ----------
    private static String unescape(String s) {
        return s.replace("\\/", "/").replace("\\\"", "\"").replace("\\\\", "\\");
    }

    static Release parseRelease(String json) {
        Matcher t = Pattern.compile("\"tag_name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        String tag = t.find() ? unescape(t.group(1)) : null;
        Matcher a = Pattern.compile("\"browser_download_url\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        String url = null;
        while (a.find()) {
            String u = unescape(a.group(1));
            if (u.toLowerCase(java.util.Locale.US).endsWith(".apk")) { url = u; break; }
        }
        String name = url == null ? null : url.substring(url.lastIndexOf('/') + 1);
        return new Release(tag, name, url);
    }

    static Release fetchLatest(String repo) throws IOException {
        if (!SettingsModel.isValidRepo(repo)) throw new IOException("Bad repository name");
        HttpURLConnection c = Net.open(apiBase + "/repos/" + repo + "/releases/latest", "application/vnd.github+json");
        try {
            String json = readAll(c.getInputStream());
            Release r = parseRelease(json);
            if (r.tag == null) throw new IOException("Unexpected response");
            return r;
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total > 2L * 1024 * 1024) break;      // a release description is tiny
            }
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    // ---------- download ----------
    /** Downloads to dest (via dest.part). Verifies size and the ZIP/APK signature before replacing dest. */
    static void download(String url, File dest, Progress p) throws IOException {
        HttpURLConnection c = Net.open(url, "application/octet-stream");
        File part = new File(dest.getPath() + ".part");
        long total = c.getContentLength();
        InputStream in = c.getInputStream();
        FileOutputStream out = new FileOutputStream(part);
        try {
            byte[] buf = new byte[16384];
            int n;
            long done = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                if (p != null) p.onProgress(done, total);
            }
        } finally {
            try { out.close(); } catch (IOException ignored) { }
            in.close();
            c.disconnect();
        }
        if (total > 0 && part.length() != total) { part.delete(); throw new IOException("Incomplete download"); }
        if (!looksLikeApk(part)) { part.delete(); throw new IOException("Not an APK file"); }
        if (dest.exists() && !dest.delete()) throw new IOException("Cannot replace old file");
        if (!part.renameTo(dest)) throw new IOException("Cannot save file");
    }

    static boolean looksLikeApk(File f) throws IOException {
        if (f.length() < 1024) return false;
        InputStream in = new java.io.FileInputStream(f);
        try {
            return in.read() == 'P' && in.read() == 'K';
        } finally {
            in.close();
        }
    }
}
