package com.example.mediahub;
import java.util.*;
public class MountParserTest {
    static int fail = 0;
    static void check(String n, boolean ok) { if (!ok) fail++; System.out.println((ok ? "PASS " : "FAIL ") + n); }
    public static void main(String[] a) {
        String mounts = String.join("\n",
            "rootfs / rootfs ro,relatime 0 0",
            "tmpfs /dev tmpfs rw,nosuid,relatime,mode=755 0 0",
            "/dev/block/mmcblk0p9 /system ext4 ro,relatime 0 0",
            "/dev/block/mmcblk0p10 /data ext4 rw,nosuid,nodev,noatime 0 0",
            "/dev/block/vold/179:1 /mnt/sdcard vfat rw,dirsync,nosuid,nodev 0 0",
            "/dev/block/vold/8:1 /mnt/usb/sda1 vfat rw,dirsync,nosuid,nodev,noexec 0 0",
            "/dev/block/vold/8:17 /mnt/usb/sdb1 ntfs rw,nosuid,nodev 0 0",
            "/dev/block/vold/8:33 /mnt/usb/My\\040Disk exfat rw 0 0",
            "/dev/block/vold/179:2 /mnt/asec/com.example.app-1 ext4 ro 0 0",
            "tmpfs /mnt/obb tmpfs rw,relatime,size=0k 0 0",
            "/dev/fuse /storage/emulated/legacy fuse rw,nosuid,nodev,relatime 0 0",
            "/dev/fuse /storage/sdcard1 fuse rw 0 0",
            "/dev/block/vold/8:1 /mnt/usb/sda1 vfat rw 0 0",
            "garbage",
            "");
        List<String> r = MountParser.parse(mounts);
        System.out.println("   found: " + r);
        check("internal/system/data partitions ignored", !r.contains("/system") && !r.contains("/data") && !r.contains("/dev"));
        check("internal card kept", r.contains("/mnt/sdcard"));
        check("both USB partitions kept", r.contains("/mnt/usb/sda1") && r.contains("/mnt/usb/sdb1"));
        check("octal-escaped space decoded (My Disk)", r.contains("/mnt/usb/My Disk"));
        check("asec and obb containers ignored", r.stream().noneMatch(s -> s.startsWith("/mnt/asec") || s.startsWith("/mnt/obb")));
        check("fuse emulated storage and sd card kept", r.contains("/storage/emulated/legacy") && r.contains("/storage/sdcard1"));
        check("duplicates removed", Collections.frequency(r, "/mnt/usb/sda1") == 1);
        check("exactly 6 drives", r.size() == 6);
        check("null / empty input is safe", MountParser.parse(null).isEmpty() && MountParser.parse("").isEmpty());
        check("unescape leaves normal text", MountParser.unescape("/mnt/usb/a\\b").equals("/mnt/usb/a\\b"));
        System.out.println(fail == 0 ? "MOUNT PARSER TESTS PASSED" : fail + " FAILED");
    }
}
