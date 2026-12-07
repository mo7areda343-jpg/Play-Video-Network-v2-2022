package com.example.mediahub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Saves the stack trace of a crash, then shows it the next time the app opens,
 * so the exact cause can be read on the TV screen (no adb or logcat needed).
 */
final class CrashLog {
    private static final String NAME = "last-crash.txt";

    private CrashLog() { }

    /** Pure text builder (unit-tested). */
    static String format(String appVersion, String device, String thread, Throwable e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        return "MediaHub " + appVersion + "\n" + device + "\nThread: " + thread + "\n\n" + sw.toString();
    }

    static String shortText(String full, int max) {
        return full.length() <= max ? full : full.substring(0, max) + "\n...";
    }

    static File file(Context c) {
        return new File(c.getFilesDir(), NAME);
    }

    static void install(Context c) {
        final Context app = c.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                save(app, t.getName(), e);
                if (previous != null) previous.uncaughtException(t, e);
            }
        });
    }

    /** Records an error that was caught (the app keeps running). */
    static void report(Context c, Throwable e) {
        save(c.getApplicationContext(), Thread.currentThread().getName(), e);
    }

    private static void save(Context app, String thread, Throwable e) {
        try {
            String text = format(UpdateHelper.currentVersion(app),
                    Build.MODEL + " / Android " + Build.VERSION.RELEASE, thread, e);
            write(file(app), text);
            // second copy at the root of the storage, so it can be read from a PC
            write(new File(Environment.getExternalStorageDirectory(), "MediaHub-crash.txt"), text);
        } catch (Throwable ignored) {
            // never crash while reporting a crash
        }
    }

    private static void write(File f, String text) {
        try {
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(text.getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String readPrevious(Context c) {
        File f = file(c);
        if (!f.exists()) return null;
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] b = new byte[(int) Math.min(f.length(), 20000L)];
                int n = in.read(b);
                return n <= 0 ? null : new String(b, 0, n, "UTF-8");
            } finally {
                in.close();
            }
        } catch (Throwable e) {
            return null;
        }
    }

    /** If the previous run crashed, show the cause (first lines are the useful ones). */
    static void showPrevious(final Activity a) {
        final String text = readPrevious(a);
        if (text == null) return;
        new AlertDialog.Builder(a)
                .setTitle(R.string.crash_title)
                .setMessage(shortText(text, 1800))
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        file(a).delete();
                        new File(Environment.getExternalStorageDirectory(), "MediaHub-crash.txt").delete();
                    }
                })
                .show();
    }
}
