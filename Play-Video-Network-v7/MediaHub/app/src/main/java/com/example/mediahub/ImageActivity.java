package com.example.mediahub;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.KeyEvent;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Image viewer; LEFT/RIGHT (remote D-pad) moves between images in the same folder. */
public class ImageActivity extends Activity {

    private final List<File> images = new ArrayList<File>();
    private int index;
    private ImageView view;
    private TextView caption;
    private Bitmap bitmap;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_image);
        view = (ImageView) findViewById(R.id.image);
        caption = (TextView) findViewById(R.id.caption);

        String path = getIntent() != null ? getIntent().getStringExtra("path") : null;
        if (path == null && getIntent() != null && getIntent().getData() != null) {
            path = getIntent().getData().getPath();
        }
        if (path == null || path.trim().isEmpty()) {
            finish();
            return;
        }
        File start = new File(path);
        File parent = start.getParentFile();
        File[] fs = parent == null ? null : parent.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f != null && f.isFile() && f.getName() != null && !f.getName().startsWith(".")
                        && MainActivity.IMAGE.contains(MainActivity.ext(f))) {
                    images.add(f);
                }
            }
        }
        if (images.isEmpty()) {
            images.add(start);
        }
        Collections.sort(images, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                String na = a != null && a.getName() != null ? a.getName() : "";
                String nb = b != null && b.getName() != null ? b.getName() : "";
                return na.compareToIgnoreCase(nb);
            }
        });
        index = Math.max(0, images.indexOf(start));
        if (index >= images.size()) index = 0;
        show();
    }

    private void show() {
        if (images.isEmpty() || index < 0 || index >= images.size()) return;
        final File f = images.get(index);
        if (f == null) return;
        final String baseCaption = (index + 1) + "/" + images.size() + "  " + f.getName();
        if (caption != null) caption.setText(baseCaption);
        new AsyncTask<Void, Void, Bitmap>() {
            @Override
            protected Bitmap doInBackground(Void... v) {
                return decode(f, 1920);
            }

            @Override
            protected void onPostExecute(Bitmap bm) {
                if (isFinishing()) {
                    if (bm != null && !bm.isRecycled()) bm.recycle();
                    return;
                }
                if (bm == null) {
                    if (caption != null) caption.setText(baseCaption + "  (cannot decode)");
                    return;
                }
                Bitmap old = bitmap;
                bitmap = bm;
                if (view != null) {
                    view.setImageBitmap(bm);
                }
                if (old != null && old != bm && !old.isRecycled()) {
                    old.recycle();
                }
            }
        }.execute();
    }

    /** Down-samples so large photos do not exhaust memory on the box. */
    static Bitmap decode(File f, int maxSide) {
        if (f == null || !f.exists() || maxSide <= 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int s = 1;
            while (o.outWidth / s > maxSide || o.outHeight / s > maxSide) s *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = Math.max(1, s);
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent ev) {
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT && index < images.size() - 1) {
            index++;
            show();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT && index > 0) {
            index--;
            show();
            return true;
        }
        return super.onKeyDown(code, ev);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (view != null) {
            view.setImageDrawable(null);
        }
        if (bitmap != null && !bitmap.isRecycled()) {
            bitmap.recycle();
            bitmap = null;
        }
    }
}
