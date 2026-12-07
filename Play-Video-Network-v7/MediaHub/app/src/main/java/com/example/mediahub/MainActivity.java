package com.example.mediahub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** File browser over every readable storage volume (internal, SD, USB) across Android versions. */
public class MainActivity extends Activity {

    static final Set<String> VIDEO = set("mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "ts",
            "m2ts", "mts", "mpg", "mpeg", "3gp", "3g2", "m4v", "vob", "rm", "rmvb", "ogv", "ogg",
            "divx", "xvid", "asf", "f4v", "dat", "ifo", "iso", "wtv", "dvr-ms");
    static final Set<String> AUDIO = set("mp3", "flac", "wav", "ogg", "m4a", "aac", "wma", "opus", "mka", "amr", "3ga", "ac3", "dts");
    static final Set<String> LISTS = set("m3u", "m3u8", "pls");
    static final Set<String> IMAGE = set("jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif", "tif", "tiff", "ico");

    static Set<String> set(String... a) {
        return new HashSet<String>(Arrays.asList(a));
    }

    static String ext(File f) {
        if (f == null || f.getName() == null) return "";
        String n = f.getName().toLowerCase(Locale.US);
        int i = n.lastIndexOf('.');
        return i < 0 ? "" : n.substring(i + 1);
    }

    static String size(long b) {
        if (b < 0) return "0 B";
        if (b < 1024) return b + " B";
        double v = b / 1024.0;
        if (v < 1024) return String.format(Locale.US, "%.0f KB", v);
        v /= 1024;
        if (v < 1024) return String.format(Locale.US, "%.1f MB", v);
        return String.format(Locale.US, "%.2f GB", v / 1024);
    }

    private static final class RowHolder {
        final ImageView icon;
        final TextView name;
        final TextView meta;

        RowHolder(View v) {
            icon = (ImageView) v.findViewById(R.id.icon);
            name = (TextView) v.findViewById(R.id.name);
            meta = (TextView) v.findViewById(R.id.meta);
        }
    }

    private final List<File> items = new ArrayList<File>();
    private final ArrayList<File> mHistory = new ArrayList<File>();
    private List<File> roots = new ArrayList<File>();
    private File current;               // null = list of storage roots
    private ArrayAdapter<File> adapter;
    private TextView pathView;
    private ListView listView;
    private int loadToken = 0;
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final ExecutorService mExec = Executors.newSingleThreadExecutor();
    private volatile boolean mDestroyed = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        CrashLog.showPrevious(this);
        pathView = (TextView) findViewById(R.id.path);
        final ListView list = (ListView) findViewById(R.id.list);
        listView = list;

        adapter = new ArrayAdapter<File>(this, R.layout.item_file, items) {
            @Override
            public View getView(int pos, View convert, ViewGroup parent) {
                try {
                    return rowView(pos, convert, parent);
                } catch (Throwable t) {          // one bad row must never take the whole app down
                    CrashLog.report(MainActivity.this, t);
                    return convert != null ? convert : getLayoutInflater().inflate(R.layout.item_file, parent, false);
                }
            }

            private View rowView(int pos, View convert, ViewGroup parent) {
                View v = convert;
                RowHolder h;
                if (v == null) {
                    v = getLayoutInflater().inflate(R.layout.item_file, parent, false);
                    h = new RowHolder(v);
                    v.setTag(h);
                } else {
                    h = (RowHolder) v.getTag();
                    if (h == null) {
                        h = new RowHolder(v);
                        v.setTag(h);
                    }
                }
                File f = getItem(pos);
                if (f == null) return v;

                if (current == null) {
                    if (h.icon != null) h.icon.setImageResource(android.R.drawable.ic_menu_save);
                    if (h.name != null) h.name.setText(rootLabel(f));
                    if (h.meta != null) h.meta.setText(f.getAbsolutePath());
                    return v;
                }
                if ("..".equals(f.getName())) {
                    if (h.icon != null) h.icon.setImageResource(android.R.drawable.ic_menu_revert);
                    if (h.name != null) h.name.setText("..");
                    if (h.meta != null) h.meta.setText("Parent directory");
                    return v;
                }
                if (f.isDirectory()) {
                    if (h.icon != null) h.icon.setImageResource(android.R.drawable.ic_menu_compass);
                    if (h.name != null) h.name.setText(f.getName());
                    if (h.meta != null) h.meta.setText("Folder");
                    return v;
                }
                String e = ext(f);
                int ic = VIDEO.contains(e) || LISTS.contains(e) ? android.R.drawable.ic_media_play
                        : AUDIO.contains(e) ? android.R.drawable.ic_lock_silent_mode_off
                        : IMAGE.contains(e) ? android.R.drawable.ic_menu_gallery
                        : android.R.drawable.ic_menu_agenda;
                if (h.icon != null) h.icon.setImageResource(ic);
                if (h.name != null) h.name.setText(f.getName());
                if (h.meta != null) {
                    h.meta.setText((e.isEmpty() ? "FILE" : e.toUpperCase(Locale.US)) + "  •  " + size(f.length()));
                }
                return v;
            }
        };
        if (list != null) {
            list.setAdapter(adapter);
            list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                @Override
                public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                    try {
                        if (pos < 0 || pos >= items.size()) return;
                        File f = items.get(pos);
                        if (f == null) return;
                        if (current == null) {
                            open(f);
                            return;
                        }
                        if ("..".equals(f.getName())) {
                            up();
                            return;
                        }
                        if (f.isDirectory()) open(f);
                        else launch(f);
                    } catch (Throwable t) {
                        CrashLog.report(MainActivity.this, t);
                        Toast.makeText(MainActivity.this, String.valueOf(t), Toast.LENGTH_LONG).show();
                    }
                }
            });
        }

        View btnSavedList = findViewById(R.id.btn_saved_list);
        if (btnSavedList != null) {
            btnSavedList.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openSavedChannels(); }
            });
        }
        View btnUrl = findViewById(R.id.btn_url);
        if (btnUrl != null) {
            btnUrl.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { askUrl(); }
            });
        }
        View btnSettings = findViewById(R.id.btn_settings);
        if (btnSettings != null) {
            btnSettings.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    startActivity(new Intent(MainActivity.this, SettingsActivity.class));
                }
            });
        }
        View btnRefresh = findViewById(R.id.btn_refresh);
        if (btnRefresh != null) {
            btnRefresh.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { refresh(); }
            });
        }

        ensureStoragePermissionsThenLoad();
        UpdateHelper.maybeAutoCheck(this);
    }

    private void ensureStoragePermissionsThenLoad() {
        if (Build.VERSION.SDK_INT >= 23) {
            List<String> needed = new ArrayList<String>();
            if (Build.VERSION.SDK_INT >= 33) {
                if (checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
                    needed.add(android.Manifest.permission.READ_MEDIA_VIDEO);
                }
                if (checkSelfPermission(android.Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    needed.add(android.Manifest.permission.READ_MEDIA_AUDIO);
                }
                if (checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                    needed.add(android.Manifest.permission.READ_MEDIA_IMAGES);
                }
            } else {
                if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    needed.add(android.Manifest.permission.READ_EXTERNAL_STORAGE);
                }
            }
            if (!needed.isEmpty()) {
                requestPermissions(needed.toArray(new String[0]), 101);
                return;
            }
        }
        refresh();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 101) {
            refresh();
        }
    }

    private void refresh() {
        roots = findRoots();
        if (current == null) showRoots();
        else open(current);
    }

    private List<File> findRoots() {
        Map<String, File> found = new LinkedHashMap<String, File>();
        addIfReadable(found, Environment.getExternalStorageDirectory());
        String sec = System.getenv("SECONDARY_STORAGE");
        if (sec != null) {
            for (String p : sec.split(":")) {
                if (p != null && !p.trim().isEmpty()) addIfReadable(found, new File(p.trim()));
            }
        }
        String emu = System.getenv("EMULATED_STORAGE_TARGET");
        if (emu != null && !emu.trim().isEmpty()) addIfReadable(found, new File(emu.trim()));
        if (Build.VERSION.SDK_INT >= 19) {
            File[] extDirs = getExternalFilesDirs(null);
            if (extDirs != null) {
                for (File d : extDirs) {
                    File r = ascendToVolumeRoot(d);
                    if (r != null) addIfReadable(found, r);
                }
            }
        }
        for (String base : new String[]{"/storage", "/mnt", "/mnt/media_rw", "/usb_storage", "/udisk"}) {
            File dir = new File(base);
            File[] list = dir.listFiles();
            if (list == null) continue;
            for (File f : list) {
                if (f != null && f.isDirectory() && !isSystemMount(f.getName())) {
                    addIfReadable(found, f);
                }
            }
        }
        File emu0 = new File("/storage/emulated/0");
        addIfReadable(found, emu0);
        for (String p : VolumeScanner.fromStorageManager(this)) {
            if (p != null && !p.trim().isEmpty()) addIfReadable(found, new File(p.trim()));
        }
        for (String p : VolumeScanner.fromProcMounts()) {
            if (p != null && !p.trim().isEmpty()) addIfReadable(found, new File(p.trim()));
        }
        return withNestedUsbVolumes(found);
    }

    /** Amlogic/Rockchip boxes mount sticks at /mnt/usb/sda1: show sda1 itself instead of its parent "usb". */
    private static List<File> withNestedUsbVolumes(Map<String, File> found) {
        final List<File> out = new ArrayList<File>() {
            private final Set<String> seen = new HashSet<String>();
            @Override public boolean add(File f) {
                return f != null && seen.add(f.getPath()) && super.add(f);
            }
        };
        for (File r : found.values()) {
            if (r == null || r.getName() == null) continue;
            String n = r.getName().toLowerCase(Locale.US);
            boolean usbParent = n.equals("usb") || n.equals("usb_storage") || n.equals("udisk") || n.equals("usbotg");
            File[] kids = usbParent ? r.listFiles() : null;
            int added = 0;
            if (kids != null) {
                for (File k : kids) {
                    if (k != null && k.isDirectory() && k.canRead() && !k.getName().startsWith(".")) {
                        out.add(canon(k));
                        added++;
                    }
                }
            }
            if (added == 0) out.add(r);
        }
        return out;
    }

    private static boolean isSystemMount(String n) {
        if (n == null) return true;
        return n.equals("emulated") || n.equals("self") || n.equals("asec") || n.equals("obb")
                || n.equals("secure") || n.equals("shell") || n.equals("runtime") || n.equals("knox-emulated");
    }

    private static void addIfReadable(Map<String, File> map, File f) {
        if (f == null || !f.isDirectory() || !f.canRead()) return;
        File c = canon(f);
        if (!map.containsKey(c.getPath())) map.put(c.getPath(), c);
    }

    private static File canon(File f) {
        try {
            return f.getCanonicalFile();
        } catch (IOException e) {
            return f;
        }
    }

    private static File ascendToVolumeRoot(File d) {
        if (d == null) return null;
        File cur = d;
        while (cur.getParentFile() != null) {
            File p = cur.getParentFile();
            if ("storage".equals(p.getName()) || "mnt".equals(p.getName()) || "media_rw".equals(p.getName())) {
                return cur;
            }
            if ("/".equals(p.getPath())) break;
            cur = p;
        }
        return null;
    }

    private String rootLabel(File f) {
        File primary = canon(Environment.getExternalStorageDirectory());
        if (f.equals(primary)) return "Internal Storage";
        String label = f.getName();
        return "USB / SD — " + (label == null || label.isEmpty() ? f.getPath() : label);
    }

    private void showRoots() {
        loadToken++;
        mHistory.clear();
        current = null;
        if (pathView != null) pathView.setText("Storage (" + roots.size() + " volumes)");
        items.clear();
        items.addAll(roots);
        adapter.notifyDataSetChanged();
        if (listView != null && !items.isEmpty()) listView.setSelection(0);
    }

    private static final class Listing {
        final List<File> dirs = new ArrayList<File>();
        final List<File> files = new ArrayList<File>();
    }

    /** Lists the folder on a background thread: a USB stick can take seconds, which froze the screen. */
    private void open(final File dir) {
        if (dir == null || mDestroyed) return;
        final int token = ++loadToken;
        if (pathView != null) pathView.setText(dir.getAbsolutePath() + "  ...");
        new AsyncTask<Void, Void, Listing>() {
            private String error;

            @Override
            protected Listing doInBackground(Void... v) {
                try {
                    File[] list = dir.listFiles();
                    if (list == null) {
                        error = "no access";
                        return null;
                    }
                    Listing r = new Listing();
                    for (File f : list) {
                        if (f == null || f.getName() == null || f.getName().startsWith(".")) continue;
                        if (f.isDirectory()) r.dirs.add(f);
                        else r.files.add(f);
                    }
                    Comparator<File> byName = new Comparator<File>() {
                        @Override public int compare(File x, File y) {
                            String nx = x.getName() == null ? "" : x.getName();
                            String ny = y.getName() == null ? "" : y.getName();
                            return nx.compareToIgnoreCase(ny);
                        }
                    };
                    Collections.sort(r.dirs, byName);
                    Collections.sort(r.files, byName);
                    return r;
                } catch (Throwable t) {
                    error = String.valueOf(t);
                    CrashLog.report(MainActivity.this, t);
                    return null;
                }
            }

            @Override
            protected void onPostExecute(Listing r) {
                if (mDestroyed || token != loadToken || isFinishing()) return;
                if (r == null) {
                    Toast.makeText(MainActivity.this, getString(R.string.folder_error, String.valueOf(error)), Toast.LENGTH_LONG).show();
                    if (pathView != null) pathView.setText(current == null ? "Storage" : current.getAbsolutePath());
                    return;
                }
                if (current != null && !current.equals(dir)
                        && (mHistory.isEmpty() || !mHistory.get(mHistory.size() - 1).equals(current))) {
                    mHistory.add(current);
                }
                current = dir;
                if (pathView != null) pathView.setText(dir.getAbsolutePath());
                items.clear();
                items.add(new File(dir, ".."));
                items.addAll(r.dirs);
                items.addAll(r.files);
                adapter.notifyDataSetChanged();
                if (listView != null) listView.setSelection(0);
            }
        }.execute();
    }

    private void up() {
        if (current == null) return;
        for (File r : roots) {
            if (r.equals(current)) {
                showRoots();
                return;
            }
        }
        if (!mHistory.isEmpty()) {
            File prev = mHistory.remove(mHistory.size() - 1);
            if (prev != null && prev.isDirectory() && prev.canRead()) {
                open(prev);
                return;
            }
        }
        File p = current.getParentFile();
        if (p != null && p.canRead()) open(p);
        else showRoots();
    }

    private void launch(File f) {
        if (f == null) return;
        String e = ext(f);
        if (IMAGE.contains(e)) {
            startActivity(new Intent(this, ImageActivity.class).putExtra("path", f.getAbsolutePath()));
        } else if (VIDEO.contains(e) || AUDIO.contains(e) || LISTS.contains(e)) {
            startActivity(new Intent(this, PlayerActivity.class).putExtra("uri", Uri.fromFile(f).toString()));
        } else {
            askUnknown(f);
        }
    }

    /** Unknown extension: libVLC can still probe the content, so offer to play it, or hand it to another app. */
    private void askUnknown(final File f) {
        if (f == null) return;
        final Uri uri = Uri.fromFile(f);
        new AlertDialog.Builder(this)
                .setTitle(R.string.unknown_title)
                .setItems(new CharSequence[]{getString(R.string.unknown_play), getString(R.string.unknown_other)},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                if (which == 0) {
                                    startActivity(new Intent(MainActivity.this, PlayerActivity.class).putExtra("uri", uri.toString()));
                                    return;
                                }
                                Intent view = new Intent(Intent.ACTION_VIEW);
                                view.setDataAndType(uri, "*/*");
                                try {
                                    startActivity(Intent.createChooser(view, f.getName()));
                                } catch (ActivityNotFoundException ex) {
                                    Toast.makeText(MainActivity.this, "No app can open this file", Toast.LENGTH_SHORT).show();
                                }
                            }
                        })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void openSavedChannels() {
        List<M3uPlaylistParser.ChannelItem> saved = Prefs.loadSavedChannels(this);
        if (!saved.isEmpty()) {
            startActivity(new Intent(this, PlayerActivity.class).putExtra("open_saved_list", true));
            return;
        }
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (14 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, pad / 2);

        final EditText titleInput = new EditText(this);
        titleInput.setHint("اسم القناة أو الفيديو");
        titleInput.setSingleLine(true);

        final EditText urlInput = new EditText(this);
        urlInput.setHint("الرابط (http://... أو مسار الملف)");
        urlInput.setSingleLine(true);

        box.addView(titleInput);
        box.addView(urlInput);

        new AlertDialog.Builder(this)
                .setTitle("إضافة قناة جديدة")
                .setView(box)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String t = titleInput.getText().toString().trim();
                        String u = urlInput.getText().toString().trim();
                        if (u.isEmpty()) {
                            Toast.makeText(MainActivity.this, "الرابط مطلوب", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (!u.contains("://") && !u.startsWith("/")) u = "http://" + u;
                        if (t.isEmpty()) t = u;
                        List<M3uPlaylistParser.ChannelItem> list = new ArrayList<M3uPlaylistParser.ChannelItem>();
                        list.add(new M3uPlaylistParser.ChannelItem(t, u));
                        Prefs.saveChannels(MainActivity.this, list);
                        startActivity(new Intent(MainActivity.this, PlayerActivity.class).putExtra("open_saved_list", true));
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void askUrl() {
        final EditText input = new EditText(this);
        input.setHint(R.string.url_hint);
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.network_stream)
                .setView(input)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String u = input.getText().toString().trim();
                        if (!u.isEmpty()) {
                            if (!u.contains("://")) u = "http://" + u;
                            startActivity(new Intent(MainActivity.this, PlayerActivity.class).putExtra("uri", u));
                        }
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    @Override
    public void onBackPressed() {
        if (current != null) up();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        mDestroyed = true;
        mUi.removeCallbacksAndMessages(null);
        mExec.shutdownNow();
        super.onDestroy();
    }
}
