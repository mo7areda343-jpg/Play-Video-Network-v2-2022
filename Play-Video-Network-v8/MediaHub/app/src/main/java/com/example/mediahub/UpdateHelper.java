package com.example.mediahub;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.widget.Toast;

import java.io.File;

/** Checks the GitHub releases of the app and installs a newer APK (the user confirms every step). */
final class UpdateHelper {
    private UpdateHelper() { }

    static String currentVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v == null ? "0" : v;
        } catch (Exception e) {
            return "0";
        }
    }

    /** Once a day at most, and only if the user left automatic checks on. */
    static void maybeAutoCheck(Activity a) {
        if (!Prefs.autoUpdate(a)) return;
        long now = System.currentTimeMillis();
        long last = Prefs.sp(a).getLong(SettingsModel.LAST_CHECK, 0L);
        if (now - last < 24L * 60L * 60L * 1000L) return;
        Prefs.sp(a).edit().putLong(SettingsModel.LAST_CHECK, now).apply();
        check(a, true);
    }

    /** silent = automatic check: say nothing unless a newer version exists. */
    static void check(final Activity a, final boolean silent) {
        final String repo = Prefs.updateRepo(a);
        if (!silent) Toast.makeText(a, R.string.update_checking, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Net.ensureTrust(a);
                    final UpdateChecker.Release r = UpdateChecker.fetchLatest(repo);
                    final String cur = currentVersion(a);
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (a.isFinishing()) return;
                            if (r.apkUrl == null) {
                                if (!silent) Toast.makeText(a, R.string.update_no_apk, Toast.LENGTH_LONG).show();
                            } else if (UpdateChecker.isNewer(r.tag, cur)) {
                                askInstall(a, r, cur);
                            } else if (!silent) {
                                Toast.makeText(a, a.getString(R.string.update_latest, cur), Toast.LENGTH_LONG).show();
                            }
                        }
                    });
                } catch (final Exception ex) {
                    if (silent) return;
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (a.isFinishing()) return;
                            String m = String.valueOf(ex.getMessage());
                            int res = m.startsWith("HTTP 404") ? R.string.update_no_release : R.string.update_failed;
                            Toast.makeText(a, a.getString(res, m), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    private static void askInstall(final Activity a, final UpdateChecker.Release r, String cur) {
        new AlertDialog.Builder(a)
                .setTitle(R.string.update_title)
                .setMessage(a.getString(R.string.update_message, r.tag, cur))
                .setPositiveButton(R.string.update_install, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { download(a, r); }
                })
                .setNegativeButton(R.string.update_later, null)
                .show();
    }

    private static void download(final Activity a, final UpdateChecker.Release r) {
        File dir = a.getExternalCacheDir();
        if (dir == null) dir = Environment.getExternalStorageDirectory();
        final File apk = new File(dir, "MediaHub-update.apk");

        final ProgressDialog pd = new ProgressDialog(a);
        pd.setMessage(a.getString(R.string.update_downloading));
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Net.ensureTrust(a);
                    UpdateChecker.download(r.apkUrl, apk, new UpdateChecker.Progress() {
                        private int last = -1;
                        @Override
                        public void onProgress(final long done, final long total) {
                            if (total <= 0) return;
                            final int pct = (int) (done * 100 / total);
                            if (pct == last) return;
                            last = pct;
                            a.runOnUiThread(new Runnable() { @Override public void run() { pd.setProgress(pct); } });
                        }
                    });
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pd.dismiss();
                            apk.setReadable(true, false);
                            install(a, apk);
                        }
                    });
                } catch (final Exception ex) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pd.dismiss();
                            Toast.makeText(a, a.getString(R.string.update_failed, String.valueOf(ex.getMessage())), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    private static void install(Activity a, File apk) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.fromFile(apk), "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            a.startActivity(i);
            Toast.makeText(a, R.string.update_unknown_sources, Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(a, R.string.update_no_installer, Toast.LENGTH_LONG).show();
        }
    }
}
