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
 * The background. Pure black, so an OLED panel switches those pixels off. Above it, depending on
 * the mode: the focused app's artwork, heavily blurred (AMBIENT), or only a soft light in its
 * colour (GLOW); or a tinted base for non-OLED screens.
 *
 * Performance: the layered gradients are not drawn on every frame. Each look is painted once, off
 * the main thread, into a bitmap at a third of the screen size (soft gradients lose nothing), and
 * the screen then only shows that bitmap, cross-fading between two while the focus changes.
 */
final class Ambient extends View {
    static final int AMBIENT = 0, GLOW = 1, BLACK = 2;
    /** The tinted bases follow BLACK in Home.BG_NAMES: Graphit, Schiefer, Mitternacht. */
    private static final int BASE0 = BLACK + 1;
    /** Tinted bases for non-OLED screens, top and bottom colour: Graphit, Schiefer, Mitternacht. */
    private static final int[][] BASES = {
        {0xFF2A2A2E, 0xFF141416},
        {0xFF28303A, 0xFF11151B},
        {0xFF142042, 0xFF070B18},
    };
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
    }

    // ---------------------------------------------------------------- painting (worker thread)

    private static Bitmap paint(int w, int h, int mode, Bitmap art, int color) {
        Bitmap out = Bitmap.createBitmap(Math.max(1, Math.round(w * SCALE)), Math.max(1, Math.round(h * SCALE)),
                Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.scale(SCALE, SCALE);
        Paint p = new Paint(Paint.DITHER_FLAG);
        int[] base = mode >= BASE0 ? BASES[Math.min(mode - BASE0, BASES.length - 1)] : null;
        int bottom = base != null ? base[1] : Color.BLACK;
        if (base != null) {
            p.setShader(new LinearGradient(0, 0, 0, h, base[0], base[1], Shader.TileMode.CLAMP));
        } else {
            p.setColor(Color.BLACK);
        }
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        if (mode == AMBIENT && art != null) {
            // Fills the screen width (and at least 80 % of the height), slightly oversized so the
            // blur's soft edges stay off screen; the fade below takes the lower part to black.
            float bw = art.getWidth(), bh = art.getHeight();
            float s = Math.max(w * 1.08f / bw, h * 0.8f / bh);
            float dw = bw * s, dh = bh * s;
            Paint ap = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            ap.setAlpha(Math.round(255 * 0.55f));            // only colour fields now: it may show more
            c.drawBitmap(art, null, new RectF((w - dw) / 2f, -h * 0.04f, (w + dw) / 2f, -h * 0.04f + dh), ap);
        }
        glow(c, p, color, w, h);

        int b = bottom & 0xFFFFFF;
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[] {0x22000000 | b, 0x8C000000 | b, 0xFF000000 | b}, new float[] {0f, 0.42f, 0.74f},
                Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new LinearGradient(0, 0, w * 0.5f, 0,
                new int[] {(base != null ? 0x4D000000 : 0x80000000) | b, b}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.8f, p);
        return out;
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
