package com.example.mediahub;

import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import javax.net.ssl.HttpsURLConnection;

/** Shared HTTP helpers: old-Android-safe TLS, bundled root certificates, manual redirects. */
final class Net {
    private Net() { }

    /** Loads the bundled root certificates once (adds modern CAs to the device's own list). */
    static synchronized void ensureTrust(Context c) {
        if (M3uPlaylistParser.hasExtraTrust()) return;
        try {
            InputStream in = c.getAssets().open("cacerts.pem");
            try {
                M3uPlaylistParser.setExtraTrust(TrustBundle.composite(TrustBundle.parse(in)));
            } finally {
                in.close();
            }
        } catch (Exception ignored) {
            // no bundle: the device's own certificates are used
        }
    }

    /** Opens a URL, following up to 5 redirects (http<->https, relative Location) with TLS 1.2 enabled. */
    static HttpURLConnection open(String urlStr, String accept) throws IOException {
        String cur = urlStr;
        for (int i = 0; i < 6; i++) {
            URL u = new URL(cur);
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "MediaHub-Updater");
            if (accept != null) c.setRequestProperty("Accept", accept);
            if (c instanceof HttpsURLConnection) M3uPlaylistParser.enableTls12((HttpsURLConnection) c);
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("Redirect without Location");
                cur = new URL(u, loc).toString();
                continue;
            }
            if (code >= 400) {
                c.disconnect();
                throw new IOException("HTTP " + code);
            }
            return c;
        }
        throw new IOException("Too many redirects");
    }
}
