package com.example.mediahub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * VLC-based player tuned for ARM Cortex-A9 + Mali-450 (Android 4.3, API 18).
 * Bottom panel (icons like the reference design): prev / rewind / play / forward / next, jump to time,
 * playlist, info, settings, subtitles (CC), A-B loop, next time step, decoder switch, aspect ratio.
 * Older note, single-row bar with:
 * - Video seek / jump to specific time
 * - Video speed control
 * - Jump to next time step / item
 * - Media & stream info dialog
 * - Playlist / display list picker (M3U channels or folder media list)
 */
public class PlayerActivity extends Activity {

    private LibVLC libVLC;
    private MediaPlayer player;
    private VLCVideoLayout layout;
    private View overlay;
    private TextView titleView, tNow, tTot, statusView;
    private SeekBar seek;
    private ImageButton btnPlay;
    private TextView btnSpeed, tIndex;
    private View btnJump, btnNextTime, btnInfo, btnChannels, btnAb, btnSub;
    private long abA = -1, abB = -1;
    private final List<Uri> extSubs = new ArrayList<Uri>();
    private boolean reapplySubs = false;
    private long spuDelayMs = 0;
    private boolean dragging;
    private final Handler h = new Handler();

    private final List<M3uPlaylistParser.ChannelItem> playlist = new ArrayList<M3uPlaylistParser.ChannelItem>();
    private int currentChannelIndex = 0;
    private volatile boolean destroyed = false;

    private Uri currentPlayingUri;
    private String currentPlayingTitle;
    private String rawTitle = "";
    private boolean triedSoftwareFallback = false;
    private boolean usingHw = true;
    private String stateText = "";
    private int voutCount = 0;
    private long pendingSeekMs = 0;

    private final float[] speeds = new float[]{0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private int speedIndex = 2; // 1.0x default

    private final long[] nextTimeStepsMs = new long[]{30000L, 60000L, 300000L}; // +30s, +1m, +5m
    private int nextTimeStepIdx = 1; // +1m default

    private final MediaPlayer.ScaleType[] scaleTypes = new MediaPlayer.ScaleType[]{
            MediaPlayer.ScaleType.SURFACE_BEST_FIT,
            MediaPlayer.ScaleType.SURFACE_FILL,
            MediaPlayer.ScaleType.SURFACE_16_9,
            MediaPlayer.ScaleType.SURFACE_4_3
    };
    private int scaleIndex = 0;

    private final Runnable hide = new Runnable() {
        @Override
        public void run() {
            if (overlay != null) overlay.setVisibility(View.GONE);
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            if (player != null) {
                long len = player.getLength();
                long t = player.getTime();
                if (seek != null) {
                    if (len > 0) {
                        seek.setMax((int) Math.min(Integer.MAX_VALUE, len / 1000));
                        if (!dragging) seek.setProgress((int) Math.min(Integer.MAX_VALUE, t / 1000));
                    } else {
                        seek.setMax(100);
                        seek.setProgress(0);
                    }
                }
                if (tIndex != null) {
                    tIndex.setText(playlist.isEmpty() ? "1/1" : (currentChannelIndex + 1) + "/" + playlist.size());
                }
                if (tNow != null) tNow.setText(fmt(t));
                if (tTot != null) tTot.setText(len > 0 ? fmt(len) : "LIVE");
                if (btnPlay != null) {
                    btnPlay.setImageResource(player.isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play);
                }
            }
            h.postDelayed(this, 500);
        }
    };

    static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    private void openWithOtherApp(Uri uri) {
        Toast.makeText(this, R.string.player_unavailable, Toast.LENGTH_LONG).show();
        if (uri != null) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(uri, "video/*");
                startActivity(Intent.createChooser(i, null));
            } catch (Throwable ignored) { }
        }
        finish();
    }

    private void updateStatus() {
        if (destroyed) return;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (destroyed || statusView == null) return;
                statusView.setText(stateText + "  |  " + (usingHw ? "HW" : "SW") + "  |  vout=" + voutCount);
            }
        });
    }

    /** Sound but no picture after 4 s with hardware decoding: switch to software once, and remember it. */
    private final Runnable voutCheck = new Runnable() {
        @Override
        public void run() {
            if (destroyed || player == null || currentPlayingUri == null) return;
            if (usingHw && !triedSoftwareFallback && voutCount == 0 && player.isPlaying() && looksLikeVideo(currentPlayingUri)) {
                triedSoftwareFallback = true;
                pendingSeekMs = player.getTime();
                Prefs.setHwDecoding(PlayerActivity.this, false);
                Toast.makeText(PlayerActivity.this, R.string.hw_switched, Toast.LENGTH_LONG).show();
                playSingleUriInternal(currentPlayingUri, currentPlayingTitle, false);
            }
        }
    };

    private static boolean looksLikeVideo(Uri u) {
        if (u == null) return true;
        String p = u.getLastPathSegment();
        if (p == null) return true;
        int dot = p.lastIndexOf('.');
        if (dot < 0) return true;                                  // stream without extension: assume video
        String e = p.substring(dot + 1).toLowerCase(Locale.US);
        return MainActivity.VIDEO.contains(e) || !MainActivity.AUDIO.contains(e);
    }

    static String speedLabel(float r) {
        return String.format(Locale.US, "%.2fx", r);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);
        layout = (VLCVideoLayout) findViewById(R.id.video_layout);
        overlay = findViewById(R.id.overlay);
        titleView = (TextView) findViewById(R.id.title);
        statusView = (TextView) findViewById(R.id.status);
        tNow = (TextView) findViewById(R.id.t_now);
        tTot = (TextView) findViewById(R.id.t_tot);
        seek = (SeekBar) findViewById(R.id.seek);
        btnPlay = (ImageButton) findViewById(R.id.btn_play);
        btnJump = findViewById(R.id.btn_jump);
        btnSpeed = (TextView) findViewById(R.id.btn_speed);
        tIndex = (TextView) findViewById(R.id.t_index);
        btnNextTime = findViewById(R.id.btn_next_time);
        btnInfo = findViewById(R.id.btn_info);
        btnChannels = findViewById(R.id.btn_channels);
        btnAb = findViewById(R.id.btn_ab);
        btnSub = findViewById(R.id.btn_sub);
        updateSpeedLabel();

        Uri uri = getIntent() != null ? getIntent().getData() : null;
        if (uri == null && getIntent() != null && getIntent().getStringExtra("uri") != null) {
            uri = Uri.parse(getIntent().getStringExtra("uri"));
        }
        boolean openSaved = getIntent() != null && getIntent().getBooleanExtra("open_saved_list", false);
        if (uri == null && openSaved) {
            List<M3uPlaylistParser.ChannelItem> saved = Prefs.loadSavedChannels(this);
            if (!saved.isEmpty()) {
                playlist.clear();
                playlist.addAll(saved);
            }
        }
        if (uri == null && (!openSaved || playlist.isEmpty())) {
            finish();
            return;
        }

        if (!createEngine(uri)) return;

        View rootView = findViewById(R.id.root);
        if (rootView != null) {
            rootView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (overlay != null && overlay.getVisibility() == View.VISIBLE) {
                        overlay.setVisibility(View.GONE);
                    } else {
                        showOverlay();
                    }
                }
            });
        }
        if (btnPlay != null) {
            btnPlay.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { togglePlay(); }
            });
        }
        if (btnJump != null) {
            btnJump.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { jumpToNextTimeStep(); }
            });
        }
        if (btnSpeed != null) {
            btnSpeed.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { cycleSpeed(); }
            });
        }
        if (btnNextTime != null) {
            btnNextTime.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { showJumpToTimeDialog(); }
            });
        }
        if (btnInfo != null) {
            btnInfo.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { showMediaInfoDialog(); }
            });
        }
        View btnSettings = findViewById(R.id.btn_settings);
        if (btnSettings != null) {
            btnSettings.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startActivity(new Intent(PlayerActivity.this, SettingsActivity.class));
                }
            });
        }
        if (btnChannels != null) {
            btnChannels.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { showDisplayListDialog(); }
            });
        }
        bind(R.id.btn_prev, new Runnable() { @Override public void run() { goPrevious(); } });
        bind(R.id.btn_next, new Runnable() { @Override public void run() { goNext(); } });
        bind(R.id.btn_rew, new Runnable() { @Override public void run() { rewindVideoBackward(); } });
        bind(R.id.btn_ff, new Runnable() { @Override public void run() { moveRightFiveSeconds(); } });
        bind(R.id.btn_ab, new Runnable() { @Override public void run() { toggleAbLoop(); } });
        bind(R.id.btn_sub, new Runnable() { @Override public void run() { showSubtitleDialog(); } });
        bind(R.id.btn_decoder, new Runnable() { @Override public void run() { toggleDecoder(); } });
        bind(R.id.btn_aspect, new Runnable() { @Override public void run() { cycleAspect(); } });
        View aspectBtn = findViewById(R.id.btn_aspect);
        if (aspectBtn != null) {
            aspectBtn.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) { cycleVoutMode(); return true; }
            });
        }
        if (btnJump != null) {
            btnJump.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    nextTimeStepIdx = (nextTimeStepIdx + 1) % nextTimeStepsMs.length;
                    String[] n = new String[]{"+30s", "+1m", "+5m"};
                    Toast.makeText(PlayerActivity.this, getString(R.string.step_changed, n[nextTimeStepIdx]), Toast.LENGTH_SHORT).show();
                    return true;
                }
            });
        }

        if (seek != null) {
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    if (fromUser && player != null && player.getLength() > 0) {
                        player.setTime(p * 1000L);
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar s) { dragging = true; }

                @Override
                public void onStopTrackingTouch(SeekBar s) {
                    dragging = false;
                    showOverlay();
                }
            });
        }

        if (uri != null) {
            populateFolderFallbackListIfLocal(uri);
            startSource(uri);
        } else if (!playlist.isEmpty()) {
            playChannel(0);
        }
        showOverlay();
        h.post(tick);
    }

    /** Creates LibVLC and the player with the saved settings; false if the engine cannot start on this device. */
    private boolean createEngine(Uri uri) {
        ArrayList<String> opts = new ArrayList<String>();
        opts.add("--network-caching=" + Prefs.networkCachingMs(this));
        opts.add("--file-caching=1500");
        opts.add("--live-caching=" + Prefs.networkCachingMs(this));
        opts.add("--http-reconnect");
        opts.add("--avcodec-fast");
        opts.add("--avcodec-skiploopfilter=2");
        opts.add("--drop-late-frames");
        opts.add("--skip-frames");
        opts.add("--sub-autodetect-file");
        int vo = Prefs.voutMode(this);
        if (vo == 1) opts.add("--vout=android_display,none");
        else if (vo == 2) opts.add("--vout=gles2,none");
        int ao = Prefs.aoutMode(this);
        if (ao == 1) opts.add("--aout=android_audiotrack");
        else if (ao == 2) opts.add("--aout=opensles");

        try {
            libVLC = new LibVLC(this, opts);
            player = new MediaPlayer(libVLC);
        } catch (Throwable t) {
            // e.g. UnsatisfiedLinkError on a CPU the bundled libVLC does not support: do not crash, hand the file to another app
            CrashLog.report(this, t);
            libVLC = null;
            player = null;
            openWithOtherApp(uri);
            return false;
        }
        player.setEventListener(new MediaPlayer.EventListener() {
            @Override
            public void onEvent(MediaPlayer.Event e) {
                if (e == null || destroyed) return;
                switch (e.type) {
                    case MediaPlayer.Event.Opening:
                        stateText = "Opening";
                        break;
                    case MediaPlayer.Event.Buffering:
                        stateText = "Buffering " + (int) e.getBuffering() + "%";
                        break;
                    case MediaPlayer.Event.Playing:
                        stateText = "Playing";
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed || player == null) return;
                                if (pendingSeekMs > 0) {
                                    player.setTime(pendingSeekMs);
                                    pendingSeekMs = 0;
                                }
                                if (reapplySubs) {
                                    reapplySubs = false;
                                    for (Uri su : extSubs) addSubtitleSlave(su);
                                }
                                h.removeCallbacks(voutCheck);
                                h.postDelayed(voutCheck, 4000);
                            }
                        });
                        break;
                    case MediaPlayer.Event.Paused:
                        stateText = "Paused";
                        break;
                    case MediaPlayer.Event.Stopped:
                        stateText = "Stopped";
                        break;
                    case MediaPlayer.Event.Vout:
                        voutCount = e.getVoutCount();
                        break;
                    case MediaPlayer.Event.EncounteredError:
                        stateText = "Error";
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed) return;
                                if (!triedSoftwareFallback && currentPlayingUri != null) {
                                    triedSoftwareFallback = true;
                                    playSingleUriInternal(currentPlayingUri, currentPlayingTitle, false);
                                } else {
                                    Toast.makeText(PlayerActivity.this, "Cannot play this media", Toast.LENGTH_SHORT).show();
                                }
                            }
                        });
                        break;
                    case MediaPlayer.Event.EndReached:
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed) return;
                                if (Prefs.autoNext(PlayerActivity.this) && currentChannelIndex < playlist.size() - 1) {
                                    playChannel(currentChannelIndex + 1);
                                } else {
                                    finish();
                                }
                            }
                        });
                        break;
                    default:
                        return;
                }
                updateStatus();
            }
        });
        if (layout != null) {
            player.attachViews(layout, null, false, false);
        }
        return true;
    }

    private void releaseEngine() {
        if (player != null) {
            try { player.stop(); player.detachViews(); player.release(); } catch (Throwable ignored) { }
            player = null;
        }
        if (libVLC != null) {
            try { libVLC.release(); } catch (Throwable ignored) { }
            libVLC = null;
        }
    }

    /** Long press on the aspect button: next video output (auto / android_display / gles2); restarts the engine. */
    private void cycleVoutMode() {
        if (player == null) return;
        int next = (Prefs.voutMode(this) + 1) % 3;
        Prefs.setVoutMode(this, next);
        long t = player.getTime();
        Uri u = currentPlayingUri;
        String[] names = new String[]{"Auto", "Android display", "OpenGL ES2"};
        releaseEngine();
        voutCount = 0;
        if (!createEngine(u)) return;
        Toast.makeText(this, getString(R.string.vout_changed, names[next]), Toast.LENGTH_LONG).show();
        if (u != null) {
            pendingSeekMs = t;
            playSingleUriInternal(u, currentPlayingTitle, usingHw);
        }
        showOverlay();
    }

    private void populateFolderFallbackListIfLocal(Uri uri) {
        if (uri == null || !"file".equalsIgnoreCase(uri.getScheme()) || uri.getPath() == null) return;
        File currentFile = new File(uri.getPath());
        if (M3uPlaylistParser.isM3uPathOrUrl(currentFile.getAbsolutePath())) return;
        File parent = currentFile.getParentFile();
        if (parent == null || !parent.isDirectory()) return;
        File[] files = parent.listFiles();
        if (files == null) return;

        List<File> mediaFiles = new ArrayList<File>();
        for (File f : files) {
            if (f != null && f.isFile() && f.getName() != null && !f.getName().startsWith(".")) {
                String e = MainActivity.ext(f);
                if (MainActivity.VIDEO.contains(e) || MainActivity.AUDIO.contains(e)) {
                    mediaFiles.add(f);
                }
            }
        }
        Collections.sort(mediaFiles, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                String na = a != null && a.getName() != null ? a.getName() : "";
                String nb = b != null && b.getName() != null ? b.getName() : "";
                return na.compareToIgnoreCase(nb);
            }
        });
        playlist.clear();
        currentChannelIndex = 0;
        for (int i = 0; i < mediaFiles.size(); i++) {
            File mf = mediaFiles.get(i);
            playlist.add(new M3uPlaylistParser.ChannelItem(mf.getName(), Uri.fromFile(mf).toString()));
            if (mf.getAbsolutePath().equals(currentFile.getAbsolutePath())) {
                currentChannelIndex = i;
            }
        }
    }

    private void startSource(final Uri uri) {
        if (uri == null) return;
        final String raw = "file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null
                ? uri.getPath()
                : uri.toString();

        if (M3uPlaylistParser.isM3uPathOrUrl(raw)) {
            M3uPlaylistParser.setLenientTls(Prefs.lenientTls(this));
            if (titleView != null) titleView.setText(R.string.loading_playlist);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Net.ensureTrust(PlayerActivity.this);
                        final List<M3uPlaylistParser.ChannelItem> parsed = M3uPlaylistParser.load(raw);
                        if (destroyed) return;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed) return;
                                if (parsed == null || parsed.isEmpty()) {
                                    playSingleUri(uri, null);
                                } else {
                                    playlist.clear();
                                    playlist.addAll(parsed);
                                    playChannel(0);
                                }
                            }
                        });
                    } catch (final Exception ex) {
                        if (destroyed) return;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed) return;
                                if (ex instanceof javax.net.ssl.SSLException) {
                                    Toast.makeText(PlayerActivity.this, R.string.ssl_failed, Toast.LENGTH_LONG).show();
                                }
                                playSingleUri(uri, null);
                            }
                        });
                    }
                }
            }).start();
        } else {
            playSingleUri(uri, null);
        }
    }

    private void playChannel(int index) {
        if (index < 0 || index >= playlist.size() || player == null) return;
        currentChannelIndex = index;
        M3uPlaylistParser.ChannelItem item = playlist.get(index);
        if (item == null || item.url == null || item.url.trim().isEmpty()) return;
        String label = item.title != null ? item.title : "";
        Uri targetUri = item.url.startsWith("/") ? Uri.fromFile(new File(item.url)) : Uri.parse(item.url);
        playSingleUri(targetUri, label);
        showOverlay();
    }

    private void playSingleUri(Uri uri, String customTitle) {
        triedSoftwareFallback = false;
        currentPlayingUri = uri;
        currentPlayingTitle = customTitle;
        extSubs.clear();
        collectAutoSubtitles(uri);
        spuDelayMs = 0;
        abA = -1;
        abB = -1;
        if (btnAb != null) btnAb.setSelected(false);
        playSingleUriInternal(uri, customTitle, Prefs.hwDecoding(this));
    }

    private void playSingleUriInternal(Uri uri, String customTitle, boolean useHwDecoder) {
        if (player == null || libVLC == null || uri == null) return;
        String t = customTitle;
        if (t == null || t.isEmpty()) {
            t = uri.getLastPathSegment();
            if (t == null) t = uri.getHost();
            t = (t == null ? uri.toString() : Uri.decode(t));
        }
        rawTitle = t;
        if (titleView != null) titleView.setText(getString(R.string.now_playing, t));

        usingHw = useHwDecoder;
        voutCount = 0;
        stateText = "Opening";
        updateStatus();
        player.stop();
        Media m = new Media(libVLC, uri);
        m.setHWDecoderEnabled(useHwDecoder, false);
        String enc = Prefs.subtitleEncoding(this);
        if (enc != null) m.addOption(":subsdec-encoding=" + enc);
        reapplySubs = !extSubs.isEmpty();
        player.setMedia(m);
        m.release();
        player.setRate(speeds[speedIndex]);
        player.play();
    }

    private void jumpToNextTimeStep() {
        if (player == null) return;
        long len = player.getLength();
        long step = nextTimeStepsMs[nextTimeStepIdx];
        if (len > 0) {
            long target = Math.min(len - 1000, player.getTime() + step);
            player.setTime(Math.max(0, target));
            String stepLabel = (step == 30000L) ? "+30s" : (step == 60000L ? "+1m" : "+5m");
            Toast.makeText(this, getString(R.string.next_time) + " (" + stepLabel + ")", Toast.LENGTH_SHORT).show();
        } else if (playlist.size() > 1) {
            int nextIdx = (currentChannelIndex + 1) % playlist.size();
            playChannel(nextIdx);
        }
        showOverlay();
    }

    /** Clock button: three two-digit boxes (hours, minutes, seconds); the target must not exceed the video length. */
    private void showJumpToTimeDialog() {
        if (player == null) return;
        final long len = player.getLength();
        if (len <= 0) {
            Toast.makeText(this, "Seek not available for live stream", Toast.LENGTH_SHORT).show();
            return;
        }
        h.removeCallbacks(hide);
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (14 * d);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, pad / 2);

        TextView info = new TextView(this);
        info.setText(getString(R.string.time_total, fmt(len)));
        info.setPadding(0, 0, 0, pad / 2);
        container.addView(info);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER);
        final EditText[] box = new EditText[3];
        int[] hints = new int[]{R.string.time_hours, R.string.time_minutes, R.string.time_seconds};
        for (int i = 0; i < 3; i++) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            TextView cap = new TextView(this);
            cap.setText(hints[i]);
            cap.setGravity(android.view.Gravity.CENTER);
            final EditText e = new EditText(this);
            e.setInputType(InputType.TYPE_CLASS_NUMBER);
            e.setSingleLine(true);
            e.setText("00");
            e.setGravity(android.view.Gravity.CENTER);
            e.setTextSize(24);
            e.setSelectAllOnFocus(true);
            e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(2)});
            e.setMinimumWidth((int) (70 * d));
            box[i] = e;
            col.addView(cap);
            col.addView(e);
            row.addView(col);
            if (i < 2) {
                TextView colon = new TextView(this);
                colon.setText(" : ");
                colon.setTextSize(24);
                row.addView(colon);
            }
        }
        // after two digits, move on to the next box
        for (int i = 0; i < 2; i++) {
            final EditText next = box[i + 1];
            box[i].addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence c, int a, int b, int n) { }
                @Override public void onTextChanged(CharSequence c, int a, int b, int n) { }
                @Override public void afterTextChanged(android.text.Editable ed) {
                    if (ed.length() == 2) next.requestFocus();
                }
            });
        }
        container.addView(row);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.jump_to_time)
                .setView(container)
                .setPositiveButton(R.string.ok, null)
                .setNegativeButton(R.string.cancel, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int which) { showOverlay(); }
                })
                .create();
        dlg.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface di) { showOverlay(); }
        });
        dlg.show();
        // own click handler so the dialog stays open when the time is not valid
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long hh = num(box[0]), mm = num(box[1]), ss = num(box[2]);
                if (mm >= 60 || ss >= 60) {
                    Toast.makeText(PlayerActivity.this, R.string.time_invalid, Toast.LENGTH_SHORT).show();
                    return;
                }
                long ms = ((hh * 60 + mm) * 60 + ss) * 1000L;
                if (ms >= len) {
                    Toast.makeText(PlayerActivity.this, getString(R.string.time_too_long, fmt(len)), Toast.LENGTH_LONG).show();
                    return;
                }
                if (player != null) player.setTime(ms);
                dlg.dismiss();
                showOverlay();
            }
        });
        box[0].requestFocus();
    }

    private static long num(EditText e) {
        try {
            String t = e.getText().toString().trim();
            return t.isEmpty() ? 0 : Long.parseLong(t);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    static long parseTimeToMs(String text) {
        if (text == null || text.isEmpty()) return -1;
        try {
            String[] parts = text.split(":");
            long totalSec = 0;
            if (parts.length == 3) {
                long h = Long.parseLong(parts[0].trim());
                long m = Long.parseLong(parts[1].trim());
                long s = Long.parseLong(parts[2].trim());
                if (h < 0 || m < 0 || m >= 60 || s < 0 || s >= 60) return -1;
                totalSec = h * 3600 + m * 60 + s;
            } else if (parts.length == 2) {
                long m = Long.parseLong(parts[0].trim());
                long s = Long.parseLong(parts[1].trim());
                if (m < 0 || s < 0 || s >= 60) return -1;
                totalSec = m * 60 + s;
            } else if (parts.length == 1) {
                totalSec = Long.parseLong(parts[0].trim());
                if (totalSec < 0) return -1;
            } else {
                return -1;
            }
            return totalSec * 1000L;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void cycleSpeed() {
        if (player == null) return;
        speedIndex = (speedIndex + 1) % speeds.length;
        float r = speeds[speedIndex];
        player.setRate(r);
        updateSpeedLabel();
        showOverlay();
    }

    private void showMediaInfoDialog() {
        if (player == null) return;
        h.removeCallbacks(hide);

        long len = player.getLength();
        long t = player.getTime();
        StringBuilder sb = new StringBuilder();
        sb.append("Title: ").append(rawTitle).append("\n");
        sb.append("Time: ").append(fmt(t)).append(" / ").append(len > 0 ? fmt(len) : "LIVE").append("\n");
        sb.append("Speed: ").append(speedLabel(speeds[speedIndex])).append("\n");
        sb.append("Decoder: ").append(usingHw ? "Hardware (HW)" : "Software (SW)").append("\n");
        sb.append("List items: ").append(playlist.size()).append("\n");
        if (currentPlayingUri != null) {
            sb.append("URI: ").append(currentPlayingUri.toString());
        }

        new AlertDialog.Builder(this)
                .setTitle(R.string.info_label)
                .setMessage(sb.toString())
                .setNeutralButton(R.string.aspect, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        scaleIndex = (scaleIndex + 1) % scaleTypes.length;
                        if (player != null) player.setVideoScale(scaleTypes[scaleIndex]);
                        showOverlay();
                    }
                })
                .setPositiveButton(R.string.tracks, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        showTracksDialog();
                    }
                })
                .setNegativeButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        showOverlay();
                    }
                })
                .show();
    }

    private void showTracksDialog() {
        if (player == null) return;
        final MediaPlayer.TrackDescription[] audioTracks = player.getAudioTracks();
        final MediaPlayer.TrackDescription[] spuTracks = player.getSpuTracks();

        final List<String> labels = new ArrayList<String>();
        final List<Integer> ids = new ArrayList<Integer>();
        final List<Boolean> isAudio = new ArrayList<Boolean>();

        if (audioTracks != null) {
            for (MediaPlayer.TrackDescription td : audioTracks) {
                if (td == null) continue;
                labels.add("Audio: " + td.name);
                ids.add(td.id);
                isAudio.add(true);
            }
        }
        if (spuTracks != null) {
            for (MediaPlayer.TrackDescription td : spuTracks) {
                if (td == null) continue;
                labels.add("Subtitle: " + td.name);
                ids.add(td.id);
                isAudio.add(false);
            }
        }

        if (labels.isEmpty()) {
            Toast.makeText(this, R.string.no_tracks, Toast.LENGTH_SHORT).show();
            return;
        }

        String[] items = labels.toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle(R.string.tracks)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (player != null && which >= 0 && which < ids.size()) {
                            if (isAudio.get(which)) {
                                player.setAudioTrack(ids.get(which));
                            } else {
                                player.setSpuTrack(ids.get(which));
                            }
                        }
                        showOverlay();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showDisplayListDialog() {
        h.removeCallbacks(hide);
        final List<String> rows = new ArrayList<String>();
        for (int i = 0; i < playlist.size(); i++) {
            String prefix = (i == currentChannelIndex) ? "▶ " : "";
            rows.add(prefix + (i + 1) + ". " + playlist.get(i).title);
        }
        rows.add("+ إضافة قناة أو رابط جديد");
        if (!playlist.isEmpty()) {
            rows.add("✎ تعديل / حذف عنصر من القائمة");
        }

        new AlertDialog.Builder(this)
                .setTitle(R.string.channels)
                .setItems(rows.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which < playlist.size()) {
                            playChannel(which);
                        } else if (which == playlist.size()) {
                            showAddOrEditChannelDialog(-1);
                        } else {
                            showManageChannelsDialog();
                        }
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface dialog) { showOverlay(); }
                })
                .show();
    }

    private void showManageChannelsDialog() {
        if (playlist.isEmpty()) return;
        String[] names = new String[playlist.size()];
        for (int i = 0; i < playlist.size(); i++) {
            names[i] = (i + 1) + ". " + playlist.get(i).title;
        }
        new AlertDialog.Builder(this)
                .setTitle("اختر قناة لتعديلها أو حذفها")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, final int idx) {
                        new AlertDialog.Builder(PlayerActivity.this)
                                .setTitle(playlist.get(idx).title)
                                .setItems(new CharSequence[]{"تعديل الاسم والرابط", "حذف من القائمة"}, new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d, int action) {
                                        if (action == 0) {
                                            showAddOrEditChannelDialog(idx);
                                        } else {
                                            playlist.remove(idx);
                                            Prefs.saveChannels(PlayerActivity.this, playlist);
                                            if (currentChannelIndex >= playlist.size()) {
                                                currentChannelIndex = Math.max(0, playlist.size() - 1);
                                            }
                                            Toast.makeText(PlayerActivity.this, "تم الحذف", Toast.LENGTH_SHORT).show();
                                            showOverlay();
                                        }
                                    }
                                })
                                .show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showAddOrEditChannelDialog(final int editIndex) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, pad / 2);

        final EditText titleInput = new EditText(this);
        titleInput.setHint("اسم القناة أو الفيديو");
        titleInput.setSingleLine(true);

        final EditText urlInput = new EditText(this);
        urlInput.setHint("الرابط (http://... أو مسار الملف)");
        urlInput.setSingleLine(true);

        if (editIndex >= 0 && editIndex < playlist.size()) {
            titleInput.setText(playlist.get(editIndex).title);
            urlInput.setText(playlist.get(editIndex).url);
        } else if (currentPlayingUri != null) {
            titleInput.setText(rawTitle);
            urlInput.setText(currentPlayingUri.toString());
        }

        box.addView(titleInput);
        box.addView(urlInput);

        new AlertDialog.Builder(this)
                .setTitle(editIndex >= 0 ? "تعديل القناة" : "إضافة قناة جديدة")
                .setView(box)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String t = titleInput.getText().toString().trim();
                        String u = urlInput.getText().toString().trim();
                        if (u.isEmpty()) {
                            Toast.makeText(PlayerActivity.this, "الرابط مطلوب", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (!u.contains("://") && !u.startsWith("/")) u = "http://" + u;
                        if (t.isEmpty()) t = u;

                        M3uPlaylistParser.ChannelItem item = new M3uPlaylistParser.ChannelItem(t, u);
                        if (editIndex >= 0 && editIndex < playlist.size()) {
                            playlist.set(editIndex, item);
                        } else {
                            playlist.add(item);
                        }
                        Prefs.saveChannels(PlayerActivity.this, playlist);
                        Toast.makeText(PlayerActivity.this, "تم الحفظ في القائمة", Toast.LENGTH_SHORT).show();
                        if (editIndex < 0) playChannel(playlist.size() - 1);
                        else showOverlay();
                    }
                })
                .setNegativeButton(R.string.cancel, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { showOverlay(); }
                })
                .show();
    }


    // ------------------------------------------------------------------ new bottom panel actions

    private void bind(int id, final Runnable r) {
        View v = findViewById(id);
        if (v != null) {
            v.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View x) { r.run(); }
            });
        }
    }

    private void updateSpeedLabel() {
        if (btnSpeed != null) btnSpeed.setText(getString(R.string.speed_fmt, String.format(Locale.US, "%.2f", speeds[speedIndex])));
    }

    private void goPrevious() {
        if (player == null) return;
        if (currentChannelIndex > 0 && playlist.size() > 1) {
            playChannel(currentChannelIndex - 1);
        } else if (player.getTime() > 3000) {
            player.setTime(0);
            showOverlay();
        } else {
            Toast.makeText(this, R.string.first_item, Toast.LENGTH_SHORT).show();
            showOverlay();
        }
    }

    private void goNext() {
        if (player == null) return;
        if (currentChannelIndex < playlist.size() - 1) {
            playChannel(currentChannelIndex + 1);
        } else {
            Toast.makeText(this, R.string.last_item, Toast.LENGTH_SHORT).show();
            showOverlay();
        }
    }


    /**
     * Subtitle files that sit next to a local video (same name, e.g. film.srt, film.ar.srt) or in a Subs folder
     * are loaded automatically. The Arabic one (or the language chosen in the settings) is added last so it is selected.
     */
    private void collectAutoSubtitles(Uri uri) {
        if (uri == null || !"file".equalsIgnoreCase(uri.getScheme()) || uri.getPath() == null) return;
        try {
            File video = new File(uri.getPath());
            File dir = video.getParentFile();
            if (dir == null || !dir.isDirectory()) return;
            String base = video.getName();
            int d = base.lastIndexOf('.');
            if (d > 0) base = base.substring(0, d);
            base = base.toLowerCase(Locale.US);
            List<File> found = new ArrayList<File>();
            List<File> folders = new ArrayList<File>();
            folders.add(dir);
            String[] subDirs = new String[]{"Subs", "subs", "Subtitles", "subtitles", "Sub", "sub", "ترجمة", "الترجمة"};
            for (String sd : subDirs) {
                File f = new File(dir, sd);
                if (f.isDirectory()) folders.add(f);
            }
            for (File folder : folders) {
                File[] kids = folder.listFiles();
                if (kids == null) continue;
                for (File k : kids) {
                    if (!isSubtitleFile(k)) continue;
                    String n = k.getName().toLowerCase(Locale.US);
                    if (!n.startsWith(base)) continue;
                    if (n.endsWith(".sub")) {                      // a .sub that has an .idx twin is loaded through the .idx
                        File idx = new File(k.getParentFile(), k.getName().substring(0, k.getName().length() - 4) + ".idx");
                        if (idx.exists()) continue;
                    }
                    found.add(k);
                }
            }
            if (found.isEmpty()) return;
            String lang = Prefs.subtitleLang(this);
            final String want = lang == null ? "ar" : lang.toLowerCase(Locale.US);
            Collections.sort(found, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Boolean.valueOf(prefersLang(a, want)).compareTo(prefersLang(b, want));
                }
            });
            for (File f : found) extSubs.add(Uri.fromFile(f));
            Toast.makeText(this, getString(R.string.sub_auto, found.get(found.size() - 1).getName()), Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // never let the subtitle search stop playback
        }
    }

    private static boolean prefersLang(File f, String lang) {
        String n = f.getName().toLowerCase(Locale.US);
        if (n.contains("." + lang + ".") || n.contains("_" + lang + ".") || n.contains("-" + lang + ".")) return true;
        if (lang.equals("ar")) return n.contains("arab") || n.contains("عرب");
        if (lang.equals("en")) return n.contains("english") || n.contains("eng");
        return n.contains(lang);
    }

    private void cycleAspect() {
        if (player == null) return;
        scaleIndex = (scaleIndex + 1) % scaleTypes.length;
        player.setVideoScale(scaleTypes[scaleIndex]);
        int[] names = new int[]{R.string.aspect_fit, R.string.aspect_fill, R.string.aspect_16_9, R.string.aspect_4_3};
        Toast.makeText(this, names[scaleIndex], Toast.LENGTH_SHORT).show();
        showOverlay();
    }

    /** Switch hardware / software decoding for the current item and keep the position. */
    private void toggleDecoder() {
        if (player == null || currentPlayingUri == null) return;
        boolean hw = !usingHw;
        Prefs.setHwDecoding(this, hw);
        triedSoftwareFallback = false;
        pendingSeekMs = player.getTime();
        Toast.makeText(this, hw ? R.string.decoder_hw : R.string.decoder_sw, Toast.LENGTH_SHORT).show();
        playSingleUriInternal(currentPlayingUri, currentPlayingTitle, hw);
        showOverlay();
    }

    // A-B loop: press 1 = A, press 2 = B (loop starts), press 3 = clear
    private final Runnable abTick = new Runnable() {
        @Override
        public void run() {
            if (destroyed || player == null || abA < 0 || abB <= abA) return;
            if (player.getTime() >= abB) player.setTime(abA);
            h.postDelayed(this, 200);
        }
    };

    private void toggleAbLoop() {
        if (player == null) return;
        if (player.getLength() <= 0) {
            Toast.makeText(this, R.string.ab_need_seek, Toast.LENGTH_SHORT).show();
            return;
        }
        if (abA < 0) {
            abA = player.getTime();
            abB = -1;
            Toast.makeText(this, R.string.ab_a_set, Toast.LENGTH_SHORT).show();
        } else if (abB < 0) {
            long t = player.getTime();
            if (t <= abA + 500) {
                abA = t;     // B too close to A: move A instead
            } else {
                abB = t;
                if (btnAb != null) btnAb.setSelected(true);
                h.removeCallbacks(abTick);
                h.post(abTick);
                Toast.makeText(this, R.string.ab_b_set, Toast.LENGTH_SHORT).show();
            }
        } else {
            abA = -1;
            abB = -1;
            h.removeCallbacks(abTick);
            if (btnAb != null) btnAb.setSelected(false);
            Toast.makeText(this, R.string.ab_cleared, Toast.LENGTH_SHORT).show();
        }
        showOverlay();
    }

    // ------------------------------------------------------------------ subtitles

    private static final String[] SUB_EXT = {"srt", "ass", "ssa", "sub", "idx", "vtt", "smi", "sami", "sup",
            "ttml", "dfxp", "jss", "rt", "aqt", "lrc", "stl", "usf", "mpl", "pjs"};
    private static final String[] ENC_VALUES = {null, "UTF-8", "Windows-1256", "ISO-8859-6", "Windows-1252",
            "ISO-8859-1", "Windows-1251", "Windows-1253", "Windows-1254", "Windows-1255", "UTF-16LE", "UTF-16BE",
            "GB18030", "Big5", "Shift_JIS", "EUC-KR"};
    private static final String[] ENC_LABELS = {"تلقائي", "UTF-8", "عربي Windows-1256", "عربي ISO-8859-6",
            "غرب أوروبا Windows-1252", "ISO-8859-1", "سيريلي Windows-1251", "يوناني Windows-1253",
            "تركي Windows-1254", "عبري Windows-1255", "UTF-16 LE", "UTF-16 BE", "صيني GB18030", "صيني Big5",
            "ياباني Shift_JIS", "كوري EUC-KR"};

    private static boolean isSubtitleFile(File f) {
        if (f == null || !f.isFile()) return false;
        String n = f.getName().toLowerCase(Locale.US);
        int dot = n.lastIndexOf('.');
        if (dot < 0) return false;
        String e = n.substring(dot + 1);
        for (String x : SUB_EXT) if (x.equals(e)) return true;
        return false;
    }

    private String encodingLabel() {
        String cur = Prefs.subtitleEncoding(this);
        for (int i = 0; i < ENC_VALUES.length; i++) {
            if (cur == null ? ENC_VALUES[i] == null : cur.equalsIgnoreCase(ENC_VALUES[i])) return ENC_LABELS[i];
        }
        return cur == null ? ENC_LABELS[0] : cur;
    }

    private void reopenOverlayOnCancel(AlertDialog.Builder b) {
        b.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override
            public void onCancel(DialogInterface dialog) { showOverlay(); }
        });
    }

    private void showSubtitleDialog() {
        if (player == null) return;
        h.removeCallbacks(hide);
        String[] items = new String[]{
                getString(R.string.sub_tracks),
                getString(R.string.sub_load_file),
                getString(R.string.sub_load_url),
                getString(R.string.sub_delay) + " (" + spuDelayMs + " ms)",
                getString(R.string.sub_encoding) + ": " + encodingLabel(),
                getString(R.string.sub_off)
        };
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(R.string.sub_title)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        switch (which) {
                            case 0: showSubtitleTracksDialog(); break;
                            case 1: showSubtitleBrowser(defaultSubtitleDir()); break;
                            case 2: showSubtitleUrlDialog(); break;
                            case 3: showSubtitleDelayDialog(); break;
                            case 4: showSubtitleEncodingDialog(); break;
                            default:
                                if (player != null) player.setSpuTrack(-1);
                                Toast.makeText(PlayerActivity.this, R.string.sub_disabled, Toast.LENGTH_SHORT).show();
                                showOverlay();
                        }
                    }
                });
        reopenOverlayOnCancel(b);
        b.show();
    }

    private void showSubtitleTracksDialog() {
        if (player == null) return;
        final MediaPlayer.TrackDescription[] spu = player.getSpuTracks();
        if (spu == null || spu.length == 0 || (spu.length == 1 && spu[0].id == -1)) {
            Toast.makeText(this, R.string.sub_none_tracks, Toast.LENGTH_LONG).show();
            showSubtitleDialog();
            return;
        }
        final int cur = player.getSpuTrack();
        String[] labels = new String[spu.length];
        for (int i = 0; i < spu.length; i++) {
            labels[i] = (spu[i].id == cur ? "✓ " : "") + spu[i].name;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(R.string.sub_tracks)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (player != null && which >= 0 && which < spu.length) {
                            player.setSpuTrack(spu[which].id);
                        }
                        showOverlay();
                    }
                });
        reopenOverlayOnCancel(b);
        b.show();
    }

    /** addSlave type 0 = subtitle (IMedia.Slave.Type.Subtitle). */
    private boolean addSubtitleSlave(Uri uri) {
        if (player == null || uri == null) return false;
        try {
            return player.addSlave(0, uri, true);
        } catch (Throwable t) {
            CrashLog.report(this, t);
            return false;
        }
    }

    private void loadSubtitle(Uri uri, String label) {
        if (addSubtitleSlave(uri)) {
            if (!extSubs.contains(uri)) extSubs.add(uri);
            Toast.makeText(this, getString(R.string.sub_loaded, label), Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, R.string.sub_failed, Toast.LENGTH_LONG).show();
        }
        showOverlay();
    }

    private File defaultSubtitleDir() {
        if (currentPlayingUri != null && "file".equalsIgnoreCase(currentPlayingUri.getScheme())
                && currentPlayingUri.getPath() != null) {
            File p = new File(currentPlayingUri.getPath()).getParentFile();
            if (p != null && p.isDirectory()) return p;
        }
        return Environment.getExternalStorageDirectory();
    }

    private List<File> findDrives() {
        LinkedHashSet<String> paths = new LinkedHashSet<String>();
        paths.add(Environment.getExternalStorageDirectory().getAbsolutePath());
        paths.addAll(VolumeScanner.fromStorageManager(this));
        paths.addAll(VolumeScanner.fromProcMounts());
        String[] roots = new String[]{"/storage", "/mnt"};
        for (String r : roots) {
            File[] kids = new File(r).listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                String n = k.getName().toLowerCase(Locale.US);
                if (k.isDirectory() && !n.contains("asec") && !n.contains("obb") && !n.contains("secure")
                        && !n.equals("self") && !n.equals("emulated")) {
                    paths.add(k.getAbsolutePath());
                }
            }
        }
        List<File> out = new ArrayList<File>();
        for (String p : paths) {
            File f = new File(p);
            if (f.isDirectory() && f.canRead()) out.add(f);
        }
        return out;
    }

    private void showDrivesDialog() {
        final List<File> drives = findDrives();
        String[] labels = new String[drives.size()];
        for (int i = 0; i < drives.size(); i++) labels[i] = drives.get(i).getAbsolutePath();
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(R.string.drives)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        showSubtitleBrowser(drives.get(which));
                    }
                });
        reopenOverlayOnCancel(b);
        b.show();
    }

    private void showSubtitleBrowser(File dir) {
        if (dir == null || !dir.isDirectory()) dir = Environment.getExternalStorageDirectory();
        final File cur = dir;
        File[] kids = cur.listFiles();
        final List<Object> acts = new ArrayList<Object>();   // "UP", "DRIVES", or File
        final List<String> labels = new ArrayList<String>();
        if (cur.getParentFile() != null && cur.getParentFile().canRead()) {
            acts.add("UP");
            labels.add(getString(R.string.up_folder));
        }
        acts.add("DRIVES");
        labels.add(getString(R.string.drives));

        String videoBase = "";
        if (currentPlayingUri != null && currentPlayingUri.getLastPathSegment() != null) {
            videoBase = currentPlayingUri.getLastPathSegment();
            int d = videoBase.lastIndexOf('.');
            if (d > 0) videoBase = videoBase.substring(0, d);
            videoBase = videoBase.toLowerCase(Locale.US);
        }
        final String vb = videoBase;
        List<File> dirs = new ArrayList<File>();
        List<File> subs = new ArrayList<File>();
        if (kids != null) {
            for (File k : kids) {
                if (k.getName().startsWith(".")) continue;
                if (k.isDirectory()) dirs.add(k);
                else if (isSubtitleFile(k)) subs.add(k);
            }
        }
        Comparator<File> byName = new Comparator<File>() {
            @Override
            public int compare(File a, File b) { return a.getName().compareToIgnoreCase(b.getName()); }
        };
        Collections.sort(dirs, byName);
        Collections.sort(subs, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                boolean ma = !vb.isEmpty() && a.getName().toLowerCase(Locale.US).startsWith(vb);
                boolean mb = !vb.isEmpty() && b.getName().toLowerCase(Locale.US).startsWith(vb);
                if (ma != mb) return ma ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File d : dirs) { acts.add(d); labels.add("📁 " + d.getName()); }
        for (File f : subs) {
            boolean match = !vb.isEmpty() && f.getName().toLowerCase(Locale.US).startsWith(vb);
            acts.add(f);
            labels.add((match ? "★ " : "") + f.getName());
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(cur.getAbsolutePath())
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Object a = acts.get(which);
                        if ("UP".equals(a)) {
                            showSubtitleBrowser(cur.getParentFile());
                        } else if ("DRIVES".equals(a)) {
                            showDrivesDialog();
                        } else {
                            File f = (File) a;
                            if (f.isDirectory()) showSubtitleBrowser(f);
                            else loadSubtitle(Uri.fromFile(f), f.getName());
                        }
                    }
                });
        reopenOverlayOnCancel(b);
        b.show();
        if (dirs.isEmpty() && subs.isEmpty()) {
            Toast.makeText(this, R.string.sub_no_files, Toast.LENGTH_SHORT).show();
        }
    }

    private void showSubtitleUrlDialog() {
        final EditText input = new EditText(this);
        input.setHint(R.string.sub_url_hint);
        input.setSingleLine(true);
        input.setText("http://");
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(R.string.sub_load_url)
                .setView(input)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String u = input.getText().toString().trim();
                        if (u.isEmpty() || u.equals("http://")) { showOverlay(); return; }
                        if (!u.contains("://") && !u.startsWith("/")) u = "http://" + u;
                        Uri uri = u.startsWith("/") ? Uri.fromFile(new File(u)) : Uri.parse(u);
                        loadSubtitle(uri, uri.getLastPathSegment() != null ? uri.getLastPathSegment() : u);
                    }
                })
                .setNegativeButton(R.string.cancel, null);
        reopenOverlayOnCancel(b);
        b.show();
    }

    /** setSpuDelay exists in LibVLC 3.x; called by reflection so a missing method cannot break the build. */
    private boolean applySpuDelay(long ms) {
        if (player == null) return false;
        try {
            Method m = player.getClass().getMethod("setSpuDelay", long.class);
            m.invoke(player, ms * 1000L);   // microseconds
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void showSubtitleDelayDialog() {
        final long[] steps = new long[]{-1000, -500, -100, 100, 500, 1000};
        String[] labels = new String[steps.length + 1];
        for (int i = 0; i < steps.length; i++) labels[i] = (steps[i] > 0 ? "+" : "") + steps[i] + " ms";
        labels[steps.length] = "0 ms (reset)";
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.sub_delay_now, (int) spuDelayMs))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        long next = which < steps.length ? spuDelayMs + steps[which] : 0;
                        if (applySpuDelay(next)) {
                            spuDelayMs = next;
                            showSubtitleDelayDialog();     // stay here to adjust again
                        } else {
                            Toast.makeText(PlayerActivity.this, R.string.sub_delay_unsupported, Toast.LENGTH_LONG).show();
                            showOverlay();
                        }
                    }
                });
        reopenOverlayOnCancel(b);
        b.show();
    }

    private void showSubtitleEncodingDialog() {
        String cur = Prefs.subtitleEncoding(this);
        String[] labels = new String[ENC_VALUES.length];
        for (int i = 0; i < ENC_VALUES.length; i++) {
            boolean sel = cur == null ? ENC_VALUES[i] == null : cur.equalsIgnoreCase(ENC_VALUES[i]);
            labels[i] = (sel ? "✓ " : "") + ENC_LABELS[i];
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(R.string.sub_encoding)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Prefs.setSubtitleEncoding(PlayerActivity.this, ENC_VALUES[which]);
                        Toast.makeText(PlayerActivity.this,
                                getString(R.string.sub_enc_applied, ENC_LABELS[which]), Toast.LENGTH_SHORT).show();
                        if (player != null && currentPlayingUri != null) {
                            pendingSeekMs = player.getTime();
                            playSingleUriInternal(currentPlayingUri, currentPlayingTitle, usingHw);
                        }
                        showOverlay();
                    }
                });
        reopenOverlayOnCancel(b);
        b.show();
    }

    private void showOverlay() {
        if (overlay == null) return;
        overlay.setVisibility(View.VISIBLE);
        h.removeCallbacks(hide);
        long delay = Prefs.hideDelayMs(this);
        if (delay > 0) h.postDelayed(hide, delay);   // 0 = controls stay visible
    }

    private void togglePlay() {
        if (player == null) return;
        if (player.isPlaying()) player.pause();
        else player.play();
        showOverlay();
    }

    private boolean resumeOnStart = false;
    private boolean rightDown = false, leftDown = false;
    private boolean rightLongPressTriggered = false;
    private long lastRightAccelMs = 0L;

    private boolean leftLongPressTriggered = false;
    private long lastLeftAccelMs = 0L;

    private final Runnable rightLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            rightLongPressTriggered = true;
            accelerateVideo();
        }
    };

    private final Runnable leftLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            leftLongPressTriggered = true;
            accelerateVideo();
        }
    };

    private void accelerateVideo() {
        if (player == null) return;
        if (speedIndex < speeds.length - 1) {
            speedIndex++;
        } else {
            speedIndex = 2; // wrap back to 1.0x after max speed
        }
        float r = speeds[speedIndex];
        player.setRate(r);
        updateSpeedLabel();
        Toast.makeText(this, "Speed: " + speedLabel(r), Toast.LENGTH_SHORT).show();
        showOverlay();
    }

    private void moveRightFiveSeconds() {
        if (player == null) return;
        long len = player.getLength();
        if (len > 0) {
            long target = Math.min(Math.max(0L, len - 1000L), player.getTime() + Prefs.seekStepMs(this));
            player.setTime(target);
            Toast.makeText(this, "+" + (Prefs.seekStepMs(this) / 1000) + "s (" + fmt(target) + ")", Toast.LENGTH_SHORT).show();
        }
        showOverlay();
    }

    private void rewindVideoBackward() {
        if (player == null) return;
        long len = player.getLength();
        if (len > 0) {
            long target = Math.max(0L, player.getTime() - Prefs.seekStepMs(this));
            player.setTime(target);
            Toast.makeText(this, "-" + (Prefs.seekStepMs(this) / 1000) + "s (" + fmt(target) + ")", Toast.LENGTH_SHORT).show();
        }
        showOverlay();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent ev) {
        if (player == null) return super.onKeyDown(code, ev);
        boolean visible = overlay != null && overlay.getVisibility() == View.VISIBLE;
        boolean dpad = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
        if (dpad && visible) {
            showOverlay();                       // controls visible: let the D-pad move focus between buttons
            return super.onKeyDown(code, ev);
        }
        if (dpad && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN)) {
            showOverlay();                       // controls hidden: UP/DOWN brings them back
            return true;
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (!visible) {
                    togglePlay();
                    return true;
                }
                return super.onKeyDown(code, ev);
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (ev != null && ev.getRepeatCount() == 0) {
                    rightDown = true;
                    rightLongPressTriggered = false;
                    h.removeCallbacks(rightLongPressRunnable);
                    h.postDelayed(rightLongPressRunnable, 550L);
                } else if (ev != null && ev.getRepeatCount() >= 2) {
                    long now = System.currentTimeMillis();
                    if (now - lastRightAccelMs > 650L) {
                        rightLongPressTriggered = true;
                        lastRightAccelMs = now;
                        accelerateVideo();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (ev != null && ev.getRepeatCount() == 0) {
                    leftDown = true;
                    leftLongPressTriggered = false;
                    h.removeCallbacks(leftLongPressRunnable);
                    h.postDelayed(leftLongPressRunnable, 550L);
                } else if (ev != null && ev.getRepeatCount() >= 2) {
                    long now = System.currentTimeMillis();
                    if (now - lastLeftAccelMs > 650L) {
                        leftLongPressTriggered = true;
                        lastLeftAccelMs = now;
                        accelerateVideo();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_CAPTIONS:
                showSubtitleDialog();
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_INFO:
                showMediaInfoDialog();
                return true;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                finish();
                return true;
            default:
                return super.onKeyDown(code, ev);
        }
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent ev) {
        if ((code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) && rightDown) {
            rightDown = false;
            h.removeCallbacks(rightLongPressRunnable);
            if (!rightLongPressTriggered) {
                moveRightFiveSeconds();
            }
            rightLongPressTriggered = false;
            return true;
        }
        if ((code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_MEDIA_REWIND) && leftDown) {
            leftDown = false;
            h.removeCallbacks(leftLongPressRunnable);
            if (!leftLongPressTriggered) {
                rewindVideoBackward();
            }
            leftLongPressTriggered = false;
            return true;
        }
        return super.onKeyUp(code, ev);
    }

    @Override
    protected void onStop() {
        super.onStop();
        resumeOnStart = player != null && player.isPlaying();
        if (player != null) player.pause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (resumeOnStart && player != null) player.play();   // e.g. back from the settings screen
        resumeOnStart = false;
        showOverlay();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
        h.removeCallbacksAndMessages(null);
        if (player != null) {
            player.stop();
            player.detachViews();
            player.release();
            player = null;
        }
        if (libVLC != null) {
            libVLC.release();
            libVLC = null;
        }
    }
}
