package app.foxtv.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The background, in the colours of the focused app. Pure black underneath, so an OLED panel
 * switches those pixels off. The looks (Home.BG_NAMES):
 *  - AMBIENT: the app's artwork, blurred to colour fields, with a soft light;
 *  - MESH: several soft colour fields that flow into each other;
 *  - SPOT: one soft cone of light from above, dark edges, like a cinema;
 *  - AURORA: slanting bands of light, like the northern lights;
 *  - NEBEL: a dark, not black, base with colour fog, for TVs without OLED;
 *  - BLACK: nothing at all.
 * A fine film grain lies over every look, so the gradients never look smooth and synthetic and
 * show no banding; it multiplies, so pure black stays pure black.
 *
 * Performance: each look is painted once, off the main thread, into a bitmap at a third of the
 * screen size (soft gradients lose nothing), and the screen then only shows that bitmap,
 * cross-fading between two while the focus changes. The grain is one small repeating tile.
 */
final class Ambient extends View {
    static final int AMBIENT = 0, MESH = 1, SPOT = 2, AURORA = 3, NEBEL = 4, BLACK = 5;
    private static final float SCALE = 1 / 3f;
    private static final ExecutorService PAINTER = Executors.newSingleThreadExecutor();

    private int mode = AMBIENT;
    private Bitmap art;
    private int color;
    private Bitmap frame, prevFrame;
    private float t = 1;
    /** Bumped for every request; a paint that is no longer the newest is skipped. */
    private final java.util.concurrent.atomic.AtomicInteger generation = new java.util.concurrent.atomic.AtomicInteger();
    private ValueAnimator anim;

    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final RectF dst = new RectF();

    Ambient(Context c) {
        super(c);
    }

    // ---------------------------------------------------------------- a living light

    /**
     * The finished background drifts very slowly, as if light moved in the room. Only the view's
     * position changes (a property the graphics chip applies, nothing is drawn again), 10 times a
     * second, and only while the home screen is in front and the background is not plain black.
     */
    private boolean live, motion = true;

    /** The option "Bewegter Hintergrund": off keeps the background still (and saves the work). */
    void setMotion(boolean on) {
        motion = on;
        if (!on) {
            setTranslationX(0);
            setTranslationY(0);
        }
        live(Home.inFront);
    }
    private final long born = android.os.SystemClock.uptimeMillis();
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!live) return;
            // Two slow, unrelated waves (about 40 and 57 s): the light never repeats visibly.
            double s = (android.os.SystemClock.uptimeMillis() - born) / 1000.0;
            setTranslationX((float) Math.sin(s * 2 * Math.PI / 40) * getWidth() * 0.02f);
            setTranslationY((float) Math.cos(s * 2 * Math.PI / 57) * getHeight() * 0.015f);
            postDelayed(this, 100);
        }
    };

    void live(boolean on) {
        live = on && motion && mode != BLACK;
        setScaleX(1.05f);                                    // a little larger, so no edge shows
        setScaleY(1.05f);
        removeCallbacks(tick);
        if (live) post(tick);
    }

    void setMode(int m) {
        if (m == mode) return;
        mode = m;
        live(Home.inFront);                                 // moves only while the home screen is in front
        render(false);
    }

    void show(Bitmap blur, int c) {
        if (blur == art && c == color) return;
        art = blur;
        color = c;
        render(true);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        render(false);
    }

    /** Paints the current look off the main thread; only the newest request is shown. */
    private void render(final boolean fade) {
        final int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        final int gen = generation.incrementAndGet(), m = mode, col = color;
        final Bitmap a = art;
        if (m == BLACK) {
            swap(null, false);
            return;
        }
        PAINTER.execute(() -> {
            if (gen != generation.get()) return;          // a newer request is already queued
            final Bitmap f;
            try {
                f = paint(w, h, m, a, col);
            } catch (RuntimeException | OutOfMemoryError e) {
                return;                                    // keep the current background
            }
            post(() -> {
                if (gen == generation.get()) swap(f, fade);
            });
        });
    }

    private void swap(Bitmap f, boolean fade) {
        if (anim != null) anim.cancel();
        // Interrupted mid-fade: start from exactly what is on screen, so nothing jumps.
        Bitmap shown = frame;
        if (prevFrame != null && frame != null && t < 1) {
            try {
                shown = Bitmap.createBitmap(frame.getWidth(), frame.getHeight(), Bitmap.Config.ARGB_8888);
                Canvas mix = new Canvas(shown);
                mix.drawBitmap(prevFrame, 0, 0, null);
                Paint p = new Paint();
                p.setAlpha(Math.round(255 * t));
                mix.drawBitmap(frame, 0, 0, p);
            } catch (OutOfMemoryError e) {
                shown = t < 0.5f ? prevFrame : frame;
            }
        }
        prevFrame = fade && shown != null ? shown : null;
        frame = f;
        if (prevFrame == null || frame == null) {
            t = 1;
            invalidate();
            return;
        }
        t = 0;
        anim = ValueAnimator.ofFloat(0, 1);
        anim.setDuration(600);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(v -> {
            t = (Float) v.getAnimatedValue();
            if (t >= 1) prevFrame = null;
            invalidate();
        });
        anim.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (anim != null) anim.cancel();
        generation.incrementAndGet();                      // drops paints still queued for this view
        super.onDetachedFromWindow();
    }

    /** Every frame is opaque: no offscreen layer needed when the whole screen fades in. */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    @Override
    protected void onDraw(Canvas c) {
        if (mode == BLACK || frame == null) {
            c.drawColor(Color.BLACK);
            return;
        }
        dst.set(0, 0, getWidth(), getHeight());
        if (prevFrame != null && t < 1) {
            bmp.setAlpha(255);
            c.drawBitmap(prevFrame, null, dst, bmp);
        }
        if (frame != null) {
            bmp.setAlpha(prevFrame != null ? Math.round(255 * t) : 255);
            c.drawBitmap(frame, null, dst, bmp);
        }
        c.drawRect(dst, grain());
    }

    private static Paint grain;

    /** A 128-pixel tile of fine noise, multiplied over the picture: texture on light, black stays black. */
    private static Paint grain() {
        if (grain == null) {
            int n = 128;
            int[] px = new int[n * n];
            java.util.Random r = new java.util.Random(7);
            for (int i = 0; i < px.length; i++) {
                int v = 236 + r.nextInt(20);
                px[i] = 0xFF000000 | v << 16 | v << 8 | v;
            }
            Bitmap tile = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
            Paint p = new Paint();
            p.setShader(new android.graphics.BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY));
            grain = p;
        }
        return grain;
    }

    // ---------------------------------------------------------------- painting (worker thread)

    private static Bitmap paint(int w, int h, int mode, Bitmap art, int color) {
        Bitmap out = Bitmap.createBitmap(Math.max(1, Math.round(w * SCALE)), Math.max(1, Math.round(h * SCALE)),
                Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.scale(SCALE, SCALE);
        Paint p = new Paint(Paint.DITHER_FLAG);
        if (mode == NEBEL) {
            p.setShader(new LinearGradient(0, 0, 0, h, 0xFF16171B, 0xFF0E0F11, Shader.TileMode.CLAMP));
        } else {
            p.setColor(Color.BLACK);
        }
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        float hue = hsv[0];
        boolean has = color != 0;

        if (mode == AMBIENT) {
            if (art != null) {
                // Fills the screen width (and at least 80 % of the height), slightly oversized so
                // the blur's soft edges stay off screen; the fade below takes the lower part to black.
                float bw = art.getWidth(), bh = art.getHeight();
                float s = Math.max(w * 1.08f / bw, h * 0.8f / bh);
                float dw = bw * s, dh = bh * s;
                Paint ap = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
                ap.setAlpha(Math.round(255 * 0.55f));        // only colour fields: it may show more
                c.drawBitmap(art, null, new RectF((w - dw) / 2f, -h * 0.04f, (w + dw) / 2f, -h * 0.04f + dh), ap);
            }
            glow(c, p, color, w, h);
            fadeDown(c, p, w, h, 0.42f, 0.74f);
            p.setShader(new LinearGradient(0, 0, w * 0.5f, 0, 0x80000000, 0, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h * 0.8f, p);
        } else if (mode == MESH && has) {
            blob(c, p, w, h, 0.78f, 0.05f, 0.42f, 0.42f, hsv(hue, 0.75f, 0.55f));
            blob(c, p, w, h, 0.18f, 0.00f, 0.35f, 0.30f, hsv(hue + 25, 0.70f, 0.36f));
            blob(c, p, w, h, 0.50f, 0.38f, 0.40f, 0.22f, hsv(hue - 22, 0.80f, 0.18f));
            blob(c, p, w, h, 0.95f, 0.55f, 0.22f, 0.30f, hsv(hue + 180, 0.45f, 0.10f));
            fadeDown(c, p, w, h, 0.2f, 0.92f);
        } else if (mode == SPOT && has) {
            // An elliptical cone of light from above the top edge, a brighter core in it.
            blob(c, p, w, h, 0.64f, -0.15f, 0.55f * 0.75f, 0.95f * 0.75f, hsv(hue, 0.70f, 0.62f));
            blob(c, p, w, h, 0.64f, -0.15f, 0.55f * 0.4f, 0.95f * 0.4f, hsv(hue + 10, 0.35f, 0.25f));
            p.setShader(new RadialGradient(w * 0.5f, h * 0.35f, w * 0.75f, new int[] {0, 0, 0x99000000},
                    new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            fadeDown(c, p, w, h, 0.15f, 0.95f);
        } else if (mode == AURORA && has) {
            aurora(c, p, w, h, hue);
            fadeDown(c, p, w, h, 0.08f, 0.88f);
        } else if (mode == NEBEL && has) {
            blob(c, p, w, h, 0.75f, 0.10f, 0.50f, 0.45f, hsv(hue, 0.55f, 0.30f));
            blob(c, p, w, h, 0.20f, 0.25f, 0.40f, 0.40f, hsv(hue + 198, 0.35f, 0.10f));
        }
        p.setShader(null);
        return out;
    }

    private static int hsv(float h, float s, float v) {
        return Color.HSVToColor(new float[] {((h % 360) + 360) % 360, s, v});
    }

    private static final float[] SOFT = {0f, 0.25f, 0.5f, 0.75f, 1f};

    /**
     * A soft field of light, added to what is there (cx, cy, rx, ry as parts of the screen). Its
     * falloff follows a bell curve, so it has no visible rim.
     */
    private static void blob(Canvas c, Paint p, int w, int h, float cx, float cy, float rx, float ry, int color) {
        float r = 2f * rx * w;
        int save = c.save();
        c.scale(1, ry * h / (rx * w), cx * w, cy * h);
        p.setShader(new RadialGradient(cx * w, cy * h, r,
                new int[] {a(color, 1f), a(color, 0.78f), a(color, 0.37f), a(color, 0.1f), 0}, SOFT, Shader.TileMode.CLAMP));
        p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD));
        c.drawRect(cx * w - r, cy * h - r, cx * w + r, cy * h + r, p);
        p.setXfermode(null);
        c.restoreToCount(save);
    }

    /** Takes the lower part to black, from 'from' to 'to' (parts of the height). */
    private static void fadeDown(Canvas c, Paint p, int w, int h, float from, float to) {
        p.setShader(new LinearGradient(0, h * from, 0, h * to, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
    }

    /**
     * Three slanting bands of light in the app's colour and two neighbours, softly overlapping, with
     * a slow ripple along them. The bands are summed per step, so overlaps blend instead of clipping.
     */
    private static void aurora(Canvas c, Paint p, int w, int h, float hue) {
        float gx = 0.9f / w, gy = -0.55f / h, g2 = gx * gx + gy * gy;
        float[][] bands = {{0.30f, 0.07f, hue + 36, 0.70f, 0.35f}, {0.55f, 0.10f, hue, 0.75f, 0.55f},
                {0.80f, 0.06f, hue - 29, 0.80f, 0.30f}};
        int n = 48;
        int[] colors = new int[n + 1];
        float[] stops = new float[n + 1];
        for (int i = 0; i <= n; i++) {
            float t = i / (float) n, r = 0, gr = 0, b = 0;
            for (float[] band : bands) {
                float k = (float) Math.exp(-Math.pow((t - band[0]) / band[1], 2));
                int col = hsv(band[2], band[3], band[4]);
                r += k * Color.red(col);
                gr += k * Color.green(col);
                b += k * Color.blue(col);
            }
            colors[i] = Color.rgb(Math.min(255, Math.round(r)), Math.min(255, Math.round(gr)), Math.min(255, Math.round(b)));
            stops[i] = t;
        }
        // From where the bands' measure is 0 to where it is 1, across the screen at a slant.
        p.setShader(new LinearGradient(0, 0, gx / g2, gy / g2, colors, stops, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        // The ripple: darker every so often along a second slant, so the bands look like curtains.
        float rx = 9f / w, ry = 4f / h, r2 = rx * rx + ry * ry, period = (float) Math.PI;
        int m = 16;
        int[] shade = new int[m + 1];
        float[] at = new float[m + 1];
        for (int i = 0; i <= m; i++) {
            double v = Math.sin(i / (double) m * Math.PI);
            shade[i] = Tile.withAlpha(Color.BLACK, (int) Math.round(255 * 0.45 * (1 - v * v)));
            at[i] = i / (float) m;
        }
        p.setShader(new LinearGradient(0, 0, rx / r2 * period, ry / r2 * period, shade, at, Shader.TileMode.REPEAT));
        c.drawRect(0, 0, w, h, p);
    }

    /**
     * Google-TV-like light: a broad wash from the top right in a calmed version of the app's
     * colour, and a smaller one from the top left in a neighbouring hue, for depth. Five stops
     * ease each off, so there is no visible rim; the bottom stays black.
     */
    private static void glow(Canvas c, Paint p, int color, int w, int h) {
        if (color == 0) return;
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = Math.min(hsv[1], 0.78f);
        hsv[2] = 0.88f;
        int main = Color.HSVToColor(hsv);
        hsv[0] = (hsv[0] + 28) % 360;
        hsv[1] *= 0.9f;
        hsv[2] = 0.72f;
        int side = Color.HSVToColor(hsv);
        float[] stops = {0f, 0.22f, 0.48f, 0.75f, 1f};
        p.setShader(new RadialGradient(w * 0.74f, -h * 0.1f, w * 0.92f,
                new int[] {a(main, 0.50f), a(main, 0.32f), a(main, 0.15f), a(main, 0.05f), 0},
                stops, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w * 0.16f, -h * 0.02f, w * 0.58f,
                new int[] {a(side, 0.30f), a(side, 0.18f), a(side, 0.08f), a(side, 0.025f), 0},
                stops, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    private static int a(int color, float alpha) {
        return Tile.withAlpha(color, Math.round(255 * alpha));     // withAlpha clamps
    }
}
