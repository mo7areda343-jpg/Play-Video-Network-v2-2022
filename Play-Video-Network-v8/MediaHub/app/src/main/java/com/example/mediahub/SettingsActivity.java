package com.example.mediahub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.Locale;

/** Settings screen: every row opens a short list of choices (works with the TV remote). */
public class SettingsActivity extends Activity {

    private static final int CHOICE = 0, TEXT = 1, ACTION = 2;

    private static final class Opt {
        final int type;
        final String key;
        final int titleRes, hintRes;
        final long[] values;
        final long def;
        final boolean bool;
        final String[] labels;      // named choices (index 0 is shown as "Auto")

        Opt(String key, int titleRes, int hintRes, long[] values, long def, String[] labels) {
            this.type = CHOICE;
            this.key = key;
            this.titleRes = titleRes;
            this.hintRes = hintRes;
            this.values = values;
            this.def = def;
            this.bool = false;
            this.labels = labels;
        }

        Opt(String key, int titleRes, int hintRes, long[] values, long def, boolean bool) {
            this.labels = null;
            this.type = CHOICE;
            this.key = key;
            this.titleRes = titleRes;
            this.hintRes = hintRes;
            this.values = values;
            this.def = def;
            this.bool = bool;
        }

        Opt(int type, String key, int titleRes, int hintRes) {
            this.type = type;
            this.key = key;
            this.titleRes = titleRes;
            this.hintRes = hintRes;
            this.values = null;
            this.def = 0L;
            this.bool = false;
            this.labels = null;
        }
    }

    private static final class Holder {
        final TextView title;
        final TextView value;
        final TextView hint;

        Holder(View v) {
            title = (TextView) v.findViewById(R.id.st_title);
            value = (TextView) v.findViewById(R.id.st_value);
            hint = (TextView) v.findViewById(R.id.st_hint);
        }
    }

    private final Opt[] opts = new Opt[]{
            new Opt(SettingsModel.HIDE, R.string.st_hide_title, R.string.st_hide_hint, SettingsModel.HIDE_VALUES, SettingsModel.HIDE_DEF, false),
            new Opt(SettingsModel.SEEK, R.string.st_seek_title, R.string.st_seek_hint, SettingsModel.SEEK_VALUES, SettingsModel.SEEK_DEF, false),
            new Opt(SettingsModel.NEXT, R.string.st_next_title, R.string.st_next_hint, SettingsModel.BOOL_VALUES, SettingsModel.NEXT_DEF, true),
            new Opt(SettingsModel.HW, R.string.st_hw_title, R.string.st_hw_hint, SettingsModel.BOOL_VALUES, SettingsModel.HW_DEF, true),
            new Opt(SettingsModel.LENIENT, R.string.st_tls_title, R.string.st_tls_hint, SettingsModel.BOOL_VALUES, SettingsModel.LENIENT_DEF, true),
            new Opt(SettingsModel.VOUT, R.string.st_vout_title, R.string.st_vout_hint, SettingsModel.MODE3, SettingsModel.VOUT_DEF, new String[]{"", "Android display", "OpenGL ES2"}),
            new Opt(SettingsModel.AOUT, R.string.st_aout_title, R.string.st_aout_hint, SettingsModel.MODE3, 0L, new String[]{"", "AudioTrack", "OpenSL ES"}),
            new Opt(SettingsModel.CACHE, R.string.st_cache_title, R.string.st_cache_hint, SettingsModel.CACHE_VALUES, SettingsModel.CACHE_DEF, false),
            new Opt(SettingsModel.UPDATE_AUTO, R.string.st_upd_auto_title, R.string.st_upd_auto_hint, SettingsModel.BOOL_VALUES, SettingsModel.UPDATE_AUTO_DEF, true),
            new Opt(TEXT, SettingsModel.UPDATE_REPO, R.string.st_repo_title, R.string.st_repo_hint),
            new Opt(ACTION, "check_now", R.string.st_check_title, R.string.st_check_hint),
    };

    private ArrayAdapter<Opt> adapter;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_settings);
        ListView list = (ListView) findViewById(R.id.list);
        adapter = new ArrayAdapter<Opt>(this, R.layout.item_setting, Arrays.asList(opts)) {
            @Override
            public View getView(int p, View v, ViewGroup g) {
                View row = v;
                Holder h;
                if (row == null) {
                    row = getLayoutInflater().inflate(R.layout.item_setting, g, false);
                    h = new Holder(row);
                    row.setTag(h);
                } else {
                    h = (Holder) row.getTag();
                    if (h == null) {
                        h = new Holder(row);
                        row.setTag(h);
                    }
                }
                Opt o = getItem(p);
                if (o != null) {
                    if (h.title != null) h.title.setText(o.titleRes);
                    if (h.value != null) h.value.setText(valueText(o));
                    if (h.hint != null) h.hint.setText(o.hintRes);
                }
                return row;
            }
        };
        if (list != null) {
            list.setAdapter(adapter);
            list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                @Override
                public void onItemClick(AdapterView<?> a, View v, int pos, long id) {
                    if (pos < 0 || pos >= opts.length) return;
                    Opt o = opts[pos];
                    if (o.type == CHOICE) choose(o);
                    else if (o.type == TEXT) editRepo();
                    else UpdateHelper.check(SettingsActivity.this, false);
                }
            });
        }
    }

    private String valueText(Opt o) {
        if (o.type == TEXT) return Prefs.updateRepo(this);
        if (o.type == ACTION) return getString(R.string.current_version, UpdateHelper.currentVersion(this));
        return label(o, current(o));
    }

    private long current(Opt o) {
        SharedPreferences prefs = Prefs.sp(this);
        long raw = prefs == null ? o.def : prefs.getLong(o.key, o.def);
        return o.values[SettingsModel.indexOf(o.values, raw, o.def)];
    }

    private String label(Opt o, long v) {
        if (o.labels != null) {
            int i = SettingsModel.indexOf(o.values, v, o.def);
            return i == 0 || i >= o.labels.length ? getString(R.string.auto) : o.labels[i];
        }
        if (o.bool) return getString(v == 1L ? R.string.on : R.string.off);
        if (v == 0L) return getString(R.string.never);
        double s = v / 1000.0;
        String n = (s == Math.floor(s)) ? String.valueOf((long) s) : String.format(Locale.US, "%.1f", s);
        return n + " " + getString(R.string.unit_s);
    }

    private void choose(final Opt o) {
        int checked = SettingsModel.indexOf(o.values, current(o), o.def);
        CharSequence[] labels = new CharSequence[o.values.length];
        for (int i = 0; i < labels.length; i++) labels[i] = label(o, o.values[i]);
        new AlertDialog.Builder(this)
                .setTitle(o.titleRes)
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which >= 0 && which < o.values.length) {
                            SharedPreferences prefs = Prefs.sp(SettingsActivity.this);
                            if (prefs != null) prefs.edit().putLong(o.key, o.values[which]).apply();
                        }
                        d.dismiss();
                        adapter.notifyDataSetChanged();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void editRepo() {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(Prefs.updateRepo(this));
        input.selectAll();
        new AlertDialog.Builder(this)
                .setTitle(R.string.st_repo_title)
                .setView(input)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String r = input.getText().toString().trim();
                        if (!SettingsModel.isValidRepo(r)) {
                            Toast.makeText(SettingsActivity.this, R.string.repo_invalid, Toast.LENGTH_LONG).show();
                            return;
                        }
                        SharedPreferences prefs = Prefs.sp(SettingsActivity.this);
                        if (prefs != null) prefs.edit().putString(SettingsModel.UPDATE_REPO, r).apply();
                        adapter.notifyDataSetChanged();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }
}
