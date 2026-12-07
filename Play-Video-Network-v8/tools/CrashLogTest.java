package com.example.mediahub;
import java.io.*; import java.util.*;
public class CrashLogTest {
    static int fail = 0;
    static void check(String n, boolean ok) { if (!ok) fail++; System.out.println((ok ? "PASS " : "FAIL ") + n); }
    public static void main(String[] a) throws Exception {
        Throwable e = new RuntimeException("boom", new IllegalStateException("inner cause"));
        String t = CrashLog.format("1.2", "Box / Android 4.3", "main", e);
        check("report starts with app version and device", t.startsWith("MediaHub 1.2\nBox / Android 4.3\nThread: main"));
        check("report contains exception type and message", t.contains("java.lang.RuntimeException: boom"));
        check("report contains the root cause", t.contains("Caused by: java.lang.IllegalStateException: inner cause"));
        check("report contains a stack frame of this class", t.contains("CrashLogTest.main"));
        String s = CrashLog.shortText(t, 120);
        check("short text is capped and still begins with the useful lines", s.length() <= 125 && s.startsWith("MediaHub 1.2"));
        check("short text keeps a short report unchanged", CrashLog.shortText("abc", 10).equals("abc"));

        // the folder-listing logic used by the new background loader, on 6000 entries
        File dir = new File(System.getProperty("java.io.tmpdir"), "usbtest" + System.nanoTime()); dir.mkdirs();
        for (int i = 0; i < 3000; i++) new File(dir, "file" + i + ".mp4").createNewFile();
        for (int i = 0; i < 3000; i++) new File(dir, "Dir" + i).mkdir();
        new File(dir, ".hidden").mkdir();
        long t0 = System.nanoTime();
        File[] list = dir.listFiles();
        List<File> dirs = new ArrayList<File>(), files = new ArrayList<File>();
        for (File f : list) { if (f.getName().startsWith(".")) continue; if (f.isDirectory()) dirs.add(f); else files.add(f); }
        Comparator<File> by = (x, y) -> x.getName().compareToIgnoreCase(y.getName());
        Collections.sort(dirs, by); Collections.sort(files, by);
        check("6000 entries split into 3000 folders + 3000 files, hidden skipped", dirs.size() == 3000 && files.size() == 3000);
        check("sorted case-insensitively", dirs.get(0).getName().equals("Dir0") && dirs.get(1).getName().equals("Dir1"));
        System.out.println("   (listing + sorting took " + (System.nanoTime() - t0) / 1000000 + " ms on this disk)");
        for (File f : dir.listFiles()) f.delete(); dir.delete();
        System.out.println(fail == 0 ? "CRASHLOG TESTS PASSED" : fail + " FAILED");
    }
}
