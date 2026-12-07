package com.example.mediahub;
import com.sun.net.httpserver.*; import java.io.*; import java.net.*; import java.nio.file.*; import java.util.*; import java.util.concurrent.atomic.*;

/** What happens between "the user opens a link / list" and "libVLC gets an address": every kind of source, end to end. */
public class PlaybackFlowTest {
    static int fail = 0;
    static void check(String n, boolean ok) { if (!ok) fail++; System.out.println((ok ? "PASS " : "FAIL ") + n); }
    static void send(HttpExchange ex, int code, String type, byte[] body) throws IOException {
        if (type != null) ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
        if (body.length > 0) ex.getResponseBody().write(body);
        ex.close();
    }
    static boolean threw(Callable c) { try { c.run(); return false; } catch (IOException e) { return true; } }
    interface Callable { void run() throws IOException; }

    public static void main(String[] a) throws Exception {
        AtomicInteger mp4Hits = new AtomicInteger();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + s.getAddress().getPort();
        String iptv = "#EXTM3U\n#EXTINF:-1 tvg-id=\"a\" group-title=\"News, World\",Channel One, HD\nhttp://stream.example/live/1.ts\n#EXTINF:-1,Relative\nchan/2.m3u8\n#EXTINF:-1,Root relative\n/live/3\n";
        s.createContext("/list.m3u", ex -> send(ex, 200, "audio/x-mpegurl", iptv.getBytes("UTF-8")));
        s.createContext("/get.php", ex -> send(ex, 200, "text/plain", iptv.getBytes("UTF-8")));          // IPTV provider style, no extension
        s.createContext("/moved.m3u", ex -> { ex.getResponseHeaders().add("Location", base + "/sub/list.m3u"); send(ex, 302, null, new byte[0]); });
        s.createContext("/sub/list.m3u", ex -> send(ex, 200, "audio/x-mpegurl", "#EXTM3U\n#EXTINF:-1,Rel after redirect\nitem.ts\n".getBytes("UTF-8")));
        s.createContext("/live.m3u8", ex -> send(ex, 200, "application/vnd.apple.mpegurl", "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:100\n#EXTINF:6.0,\nseg100.ts\n#EXTINF:6.0,\nseg101.ts\n".getBytes("UTF-8")));
        s.createContext("/master.m3u8", ex -> send(ex, 200, "application/vnd.apple.mpegurl", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080\nhi/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\nmid/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nlow/index.m3u8\n".getBytes("UTF-8")));
        s.createContext("/error.m3u", ex -> send(ex, 200, "text/html", "<html><body>Forbidden</body></html>".getBytes("UTF-8")));
        s.createContext("/gone.m3u", ex -> send(ex, 404, null, new byte[0]));
        // a direct video whose address merely CONTAINS ".m3u8": must not be swallowed as a playlist
        s.createContext("/video.mp4", ex -> { mp4Hits.incrementAndGet(); byte[] b = new byte[2_000_000]; new Random(3).nextBytes(b); b[0] = 0; b[1] = 1; send(ex, 200, "video/mp4", b); });
        s.start();

        // ---- 1) which sources are treated as lists, which go straight to the player
        check("direct mp4 link goes straight to the player", !M3uPlaylistParser.isM3uPathOrUrl(base + "/video.mp4"));
        check("live .ts link goes straight to the player", !M3uPlaylistParser.isM3uPathOrUrl("http://h:8080/live/u/p/123.ts"));
        check("rtsp / rtmp / udp links go straight to the player", !M3uPlaylistParser.isM3uPathOrUrl("rtsp://cam/stream") && !M3uPlaylistParser.isM3uPathOrUrl("udp://@239.1.1.1:5000"));
        check(".m3u / .m3u8 / .pls links are lists", M3uPlaylistParser.isM3uPathOrUrl(base + "/list.m3u") && M3uPlaylistParser.isM3uPathOrUrl(base + "/live.m3u8") && M3uPlaylistParser.isM3uPathOrUrl("http://h/r.pls"));

        // ---- 2) web lists
        List<M3uPlaylistParser.ChannelItem> l = M3uPlaylistParser.load(base + "/list.m3u");
        check("IPTV list: 3 channels", l.size() == 3);
        check("title with commas kept", l.get(0).title.equals("Channel One, HD"));
        check("absolute entry untouched", l.get(0).url.equals("http://stream.example/live/1.ts"));
        check("relative entry resolved against the list address", l.get(1).url.equals(base + "/chan/2.m3u8"));
        check("root-relative entry resolved against the host", l.get(2).url.equals(base + "/live/3"));
        l = M3uPlaylistParser.load(base + "/get.php?username=u&password=p&type=m3u_plus");
        check("IPTV provider address without extension (get.php?...type=m3u_plus) works", l.size() == 3);
        l = M3uPlaylistParser.load(base + "/moved.m3u");
        check("a redirect to another folder: relative entry uses the FINAL address", l.size() == 1 && l.get(0).url.equals(base + "/sub/item.ts"));

        // ---- 3) HLS
        l = M3uPlaylistParser.load(base + "/live.m3u8");
        check("live HLS (.m3u8 of one stream) = ONE item: the address itself", l.size() == 1 && l.get(0).url.equals(base + "/live.m3u8"));
        l = M3uPlaylistParser.load(base + "/master.m3u8");
        check("HLS master: ONE item, the 720p variant (light for a Cortex-A9)", l.size() == 1 && l.get(0).url.equals(base + "/mid/index.m3u8"));

        // ---- 4) things that must fail cleanly (the player then tries the address directly)
        check("HTML error page is rejected, not shown as channels", threw(() -> M3uPlaylistParser.load(base + "/error.m3u")));
        check("HTTP 404 is rejected", threw(() -> M3uPlaylistParser.load(base + "/gone.m3u")));
        check("a video that only mentions .m3u8 in its address is rejected quickly as binary", threw(() -> M3uPlaylistParser.load(base + "/video.mp4?from=list.m3u8")));
        check("...and it was not downloaded as a whole (server saw the request but we stopped)", mp4Hits.get() == 1);
        check("empty / unreachable source is rejected", threw(() -> M3uPlaylistParser.load("")) && threw(() -> M3uPlaylistParser.load("http://127.0.0.1:1/x.m3u")));

        // ---- 5) local files on a USB stick (spaces, backslashes, Arabic names, relative paths)
        Path dir = Files.createTempDirectory("usb stick ");
        Files.createDirectories(dir.resolve("Movies/Season 1"));
        Files.write(dir.resolve("list one.m3u"), ("\uFEFF#EXTM3U\r\n#EXTINF:-1,Episode 1\r\nMovies\\Season 1\\ep 1.mp4\r\n#EXTINF:-1,\u062d\u0644\u0642\u0629\r\nMovies/\u062d\u0644\u0642\u0629 2.mkv\r\nhttp://x.example/a.ts\r\n").getBytes("UTF-8"));
        l = M3uPlaylistParser.load(dir.resolve("list one.m3u").toString());
        check("local list with spaces/CRLF/BOM: 3 entries", l.size() == 3);
        check("Windows backslashes become a real path", l.get(0).url.equals(dir.resolve("Movies/Season 1/ep 1.mp4").toString()));
        check("Arabic file name preserved", l.get(1).title.equals("\u062d\u0644\u0642\u0629") && l.get(1).url.endsWith("\u062d\u0644\u0642\u0629 2.mkv"));
        check("web entry inside a local list kept as is", l.get(2).url.equals("http://x.example/a.ts"));
        l = M3uPlaylistParser.load(dir.resolve("list one.m3u").toUri().toString());
        check("file:// address with %20 is decoded", l.size() == 3);
        Files.write(dir.resolve("stream.m3u8"), "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg.ts\n".getBytes());
        l = M3uPlaylistParser.load(dir.resolve("stream.m3u8").toString());
        check("local HLS file = ONE item (the file itself)", l.size() == 1 && l.get(0).url.equals(dir.resolve("stream.m3u8").toString()));
        Files.write(dir.resolve("radio.pls"), "[playlist]\nNumberOfEntries=1\nFile1=http://r.example/live\nTitle1=Radio\nVersion=2\n".getBytes());
        l = M3uPlaylistParser.load(dir.resolve("radio.pls").toString());
        check("local .pls works", l.size() == 1 && l.get(0).title.equals("Radio"));
        check("missing local list is rejected", threw(() -> M3uPlaylistParser.load(dir.resolve("nope.m3u").toString())));
        byte[] big = new byte[9 * 1024 * 1024]; Arrays.fill(big, (byte) 'a'); Files.write(dir.resolve("huge.m3u"), big);
        check("a 9 MB 'list' is refused instead of read forever", threw(() -> M3uPlaylistParser.load(dir.resolve("huge.m3u").toString())));
        s.stop(0);
        System.out.println(fail == 0 ? "PLAYBACK FLOW TESTS PASSED" : fail + " FAILED");
    }
}
