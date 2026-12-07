package com.example.mediahub;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Reads the text of /proc/mounts and keeps only the mount points a user would call "a drive". No Android classes. */
final class MountParser {
    private MountParser() { }

    private static final Set<String> FS = new HashSet<String>();
    static {
        String[] t = {"vfat", "msdos", "exfat", "texfat", "ntfs", "ntfs-3g", "tntfs", "fuseblk", "fuse", "sdcardfs",
                "ext2", "ext3", "ext4", "f2fs", "hfsplus", "iso9660", "udf"};
        for (String s : t) FS.add(s);
    }

    private static final String[] SKIP_PREFIX = {"/mnt/asec", "/mnt/obb", "/mnt/secure", "/mnt/shell", "/mnt/runtime",
            "/mnt/user", "/mnt/androidwritable", "/mnt/pass_through", "/mnt/installer", "/mnt/media_rw",
            "/storage/emulated/obb", "/mnt/sdcard/Android"};

    /** "/mnt/usb/My\040Disk" -> "/mnt/usb/My Disk" (the kernel writes spaces as octal escapes). */
    static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 3 < s.length() + 0 && isOct(s.charAt(i + 1)) && isOct(s.charAt(i + 2)) && isOct(s.charAt(i + 3))) {
                b.append((char) Integer.parseInt(s.substring(i + 1, i + 4), 8));
                i += 3;
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    private static boolean isOct(char c) { return c >= '0' && c <= '7'; }

    /** Mount points (in file order, without duplicates) that look like user-visible storage. */
    static List<String> parse(String procMounts) {
        List<String> out = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();
        if (procMounts == null) return out;
        for (String line : procMounts.split("\n")) {
            String[] f = line.trim().split("\\s+");
            if (f.length < 3) continue;
            String mount = unescape(f[1]);
            String fs = f[2].toLowerCase(Locale.US);
            if (!FS.contains(fs)) continue;
            if (!(mount.startsWith("/mnt/") || mount.startsWith("/storage/"))) continue;
            if (mount.equals("/storage/emulated")) continue;           // container of the user folders
            boolean skip = false;
            for (String p : SKIP_PREFIX) if (mount.equals(p) || mount.startsWith(p + "/")) { skip = true; break; }
            if (skip) continue;
            if (seen.add(mount)) out.add(mount);
        }
        return out;
    }
}
