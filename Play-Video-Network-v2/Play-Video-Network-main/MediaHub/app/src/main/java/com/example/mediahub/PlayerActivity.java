package com.example.mediahub;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.util.ArrayList;
import java.util.Locale;

/** VLC-style player: video + orange overlay controls, plays local files and web links via libVLC. */
public class PlayerActivity extends Activity {

    private LibVLC libVLC;
    private MediaPlayer player;
    private VLCVideoLayout layout;
    private View overlay;
    private TextView titleView, tNow, tTot;
    private SeekBar seek;
    private ImageButton btnPlay;
    private boolean dragging;
    private final Handler h = new Handler();

    private final Runnable hide = new Runnable() {
        @Override public void run() { overlay.setVisibility(View.GONE); }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player != null) {
                long len = player.getLength();
                long t = player.getTime();
                if (len > 0) {
                    seek.setMax((int) (len / 1000));
                    if (!dragging) seek.setProgress((int) (t / 1000));
                }
                tNow.setText(fmt(t));
                tTot.setText(fmt(len));
                btnPlay.setImageResource(player.isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play);
            }
            h.postDelayed(this, 500);
        }
    };

    static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);
        layout = (VLCVideoLayout) findViewById(R.id.video_layout);
        overlay = findViewById(R.id.overlay);
        titleView = (TextView) findViewById(R.id.title);
        tNow = (TextView) findViewById(R.id.t_now);
        tTot = (TextView) findViewById(R.id.t_tot);
        seek = (SeekBar) findViewById(R.id.seek);
        btnPlay = (ImageButton) findViewById(R.id.btn_play);

        Uri uri = getIntent().getData();
        if (uri == null && getIntent().getStringExtra("uri") != null) {
            uri = Uri.parse(getIntent().getStringExtra("uri"));
        }
        if (uri == null) { finish(); return; }

        String t = uri.getLastPathSegment();
        if (t == null) t = uri.getHost();
        titleView.setText(t == null ? uri.toString() : Uri.decode(t));

        ArrayList<String> opts = new ArrayList<String>();
        opts.add("--network-caching=3000");
        opts.add("--http-reconnect");
        opts.add("--no-drop-late-frames");
        libVLC = new LibVLC(this, opts);
        player = new MediaPlayer(libVLC);
        player.setEventListener(new MediaPlayer.EventListener() {
            @Override
            public void onEvent(MediaPlayer.Event e) {
                if (e.type == MediaPlayer.Event.EncounteredError) {
                    Toast.makeText(PlayerActivity.this, "Cannot play this media", Toast.LENGTH_LONG).show();
                } else if (e.type == MediaPlayer.Event.EndReached) {
                    finish();
                }
            }
        });
        player.attachViews(layout, null, false, false);

        Media m = new Media(libVLC, uri);
        m.setHWDecoderEnabled(true, false);
        player.setMedia(m);
        m.release();
        player.play();

        findViewById(R.id.root).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (overlay.getVisibility() == View.VISIBLE) overlay.setVisibility(View.GONE); else showOverlay();
            }
        });
        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        findViewById(R.id.btn_rew).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { seekBy(-10000); }
        });
        findViewById(R.id.btn_fwd).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { seekBy(10000); }
        });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser && player != null) player.setTime(p * 1000L);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { dragging = false; showOverlay(); }
        });

        showOverlay();
        h.post(tick);
    }

    private void showOverlay() {
        overlay.setVisibility(View.VISIBLE);
        h.removeCallbacks(hide);
        h.postDelayed(hide, 4000);
    }

    private void togglePlay() {
        if (player.isPlaying()) player.pause(); else player.play();
        showOverlay();
    }

    private void seekBy(long ms) {
        player.setTime(Math.max(0, player.getTime() + ms));
        showOverlay();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent ev) {
        if (player == null) return super.onKeyDown(code, ev);
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                togglePlay();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                seekBy(10000);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                seekBy(-10000);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                showOverlay();
                return true;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                finish();
                return true;
            default:
                return super.onKeyDown(code, ev);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (player != null) player.pause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        h.removeCallbacksAndMessages(null);
        if (player != null) {
            player.stop();
            player.detachViews();
            player.release();
        }
        if (libVLC != null) libVLC.release();
    }
}
