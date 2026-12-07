package com.example.mediahub;

/** Setting keys, allowed values and defaults (no Android classes, so it can be unit-tested). */
final class SettingsModel {
    static final String HIDE = "hide_delay_ms";   // 0 = never hide
    static final String SEEK = "seek_step_ms";
    static final String HW = "hw_decoding";       // 1 / 0
    static final String CACHE = "net_cache_ms";
    static final String NEXT = "auto_next";       // 1 / 0
    static final String LENIENT = "lenient_tls";  // 1 / 0 (default 0)
    static final String UPDATE_AUTO = "update_auto";   // 1 / 0 (default 1)
    static final String UPDATE_REPO = "update_repo";   // "owner/name" on GitHub
    static final String VOUT = "vout_mode";       // 0 auto, 1 android_display, 2 gles2
    static final String AOUT = "aout_mode";       // 0 auto, 1 audiotrack, 2 opensles
    static final String LAST_CHECK = "update_last_check";
    static final String SAVED_PLAYLIST = "saved_playlist_m3u";
    static final String SUBTITLE_LANG = "subtitle_lang";
    static final String AUDIO_LANG = "audio_lang";
    static final String SUBTITLE_ENC = "subtitle_encoding";   // null = automatic
    static final String DEFAULT_REPO = "mo7areda343-jpg/Play-Video-Network";

    static final long[] HIDE_VALUES = {2000L, 3000L, 5000L, 8000L, 10000L, 15000L, 30000L, 0L};
    static final long[] SEEK_VALUES = {5000L, 10000L, 15000L, 30000L, 60000L};
    static final long[] CACHE_VALUES = {1000L, 2000L, 3500L, 5000L, 10000L, 20000L};
    static final long[] BOOL_VALUES = {1L, 0L};
    static final long VOUT_DEF = 1L;   // android_display: the GLES2 output shows only the picture edges on Mali-400/450
    static final long[] MODE3 = {0L, 1L, 2L};

    static final long HIDE_DEF = 5000L, SEEK_DEF = 5000L, CACHE_DEF = 3500L, HW_DEF = 0L, NEXT_DEF = 1L, LENIENT_DEF = 0L, UPDATE_AUTO_DEF = 1L;

    static int indexOf(long[] values, long v, long def) {
        if (values == null || values.length == 0) return 0;
        for (int i = 0; i < values.length; i++) if (values[i] == v) return i;
        for (int i = 0; i < values.length; i++) if (values[i] == def) return i;
        return 0;
    }

    static long sanitize(long[] values, long v, long def) {
        if (values == null || values.length == 0) return def;
        return values[indexOf(values, v, def)];
    }

    static boolean isValidRepo(String s) {
        return s != null && s.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+");
    }

    static String normalizeLang(String lang) {
        if (lang == null) return null;
        String trimmed = lang.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
