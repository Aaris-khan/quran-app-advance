package com.aaris.quran;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Bitmap.Config;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import java.util.concurrent.RejectedExecutionException;

/** The two Today icons. The disc is shaded on the existing IO worker, never on every frame. */
final class LiveMoonView extends View {
    private final boolean moon;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF bounds = new RectF();
    private Shader halo, sunlight;
    private boolean night, dot;
    private double light;
    private int requested = -1;
    private Bitmap disc;

    // Owned by QuranApp.io (a serial executor). Cache only the last immutable disc and
    // the 36 KiB projected surface. Neither the source bitmap nor an Activity is retained.
    private static MoonDisc terrain;
    private static int lastStep = -1;
    private static Bitmap lastDisc;

    LiveMoonView(Context context, boolean moon) {
        super(context);
        this.moon = moon;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void update(double phase, boolean night, boolean whiteDays) {
        this.night = night;
        dot = moon && whiteDays;
        light = (1 - Math.cos(phase)) / 2;
        invalidate();
        if (!moon) return;
        // A tenth of a degree is smaller than a display pixel, even around quarter moon.
        int step = (int) Math.round(Math.toDegrees(phase) * 10) % 3600;
        if (step == requested) return;
        requested = step;
        QuranApp app = (QuranApp) getContext().getApplicationContext();
        try {
            app.io.execute(() -> {
                if (terrain == null) {
                    BitmapFactory.Options options = new BitmapFactory.Options();
                    options.inPreferredConfig = Config.ARGB_8888;
                    Bitmap map = BitmapFactory.decodeResource(app.getResources(), R.drawable.moon_albedo, options);
                    if (map == null) return;
                    int w = map.getWidth(), h = map.getHeight();
                    int[] rgb = new int[w * h];
                    map.getPixels(rgb, 0, w, 0, 0, w, h);
                    terrain = new MoonDisc(rgb, w, h);
                    map.recycle();
                }
                if (step != lastStep) {
                    int[] pixels = terrain.light(Math.toRadians(step / 10.0));
                    lastDisc = Bitmap.createBitmap(pixels, MoonDisc.SIZE, MoonDisc.SIZE, Bitmap.Config.ARGB_8888);
                    lastStep = step;
                }
                Bitmap result = lastDisc;
                app.main.post(() -> {
                    if (step == requested) {
                        disc = result;
                        invalidate();
                    }
                });
            });
        } catch (RejectedExecutionException stopped) {
            requested = -1;
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (w == 0 || h == 0) return;
        float cx = w * .5f, cy = h * .5f, size = Math.min(cx, cy);
        float r = size * (moon ? .76f : .61f);
        bounds.set(cx - r, cy - r, cx + r, cy + r);
        int glow = moon ? (Appearance.luminance(Glass.appearance.surface) > .5 ? 0x66849daf : 0x88d5eaff)
                : 0xddffbc35;
        halo = new RadialGradient(cx, cy, size, new int[]{glow, glow, glow & 0xffffff},
                new float[]{0, moon ? .67f : .44f, 1}, Shader.TileMode.CLAMP);
        if (!moon) sunlight = new RadialGradient(cx - r * .28f, cy - r * .38f, 1.4f * r,
                new int[]{0xfffff8ce, 0xffffdb62, 0xffee9222}, null, Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas canvas) {
        float x = bounds.centerX(), y = bounds.centerY(), radius = bounds.width() / 2;
        paint.setColor(0xffffffff);
        if (!Glass.appearance.reducedEffects) {
            paint.setShader(halo);
            paint.setAlpha(moon ? (int) ((night ? 245 : 155) * (.45 + .55 * light)) : night ? 60 : 220);
            canvas.drawCircle(x, y, Math.min(x, y), paint);
            paint.setShader(null);
        }
        if (moon) {
            paint.setAlpha(night ? 255 : 235);
            if (disc != null) canvas.drawBitmap(disc, null, bounds, paint);
            else {
                paint.setColor(0xff657380);
                canvas.drawCircle(x, y, radius, paint);
            }
            if (dot) {
                paint.setColor(0xffd6a23a);
                canvas.drawCircle(bounds.right - radius * .12f, bounds.top + radius * .12f, radius * .145f, paint);
            }
        } else {
            paint.setColor(night ? 0x77d7a04c : 0xffe8ac34);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(radius * .09f);
            canvas.save();
            for (int i = 0; i < 12; i++) {
                canvas.drawLine(x, y - radius * 1.18f, x, y - radius * 1.39f, paint);
                canvas.rotate(30, x, y);
            }
            canvas.restore();
            paint.setShader(sunlight);
            paint.setAlpha(night ? 116 : 255);
            canvas.drawCircle(x, y, radius, paint);
            paint.setShader(null);
        }
    }
}
