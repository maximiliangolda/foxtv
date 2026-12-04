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
 * The background. Pure black underneath, so an OLED panel switches those pixels off. The looks
 * (Home.BG_NAMES):
 *  - AMBIENT: like Google TV, light in the focused card's colour from the top right, with a
 *    second colour of its artwork from the top left, calm behind the title;
 *  - GLOW: one luminous light from the top right in the app's colour; towards the dark its hue
 *    turns (gold to amber and ruby, never brown), as painters keep shadows rich;
 *  - SKY: the sky at the weather place, by time of day (dawn, day, dusk, night with stars) and
 *    weather; clouds, rain, snow, fog and lightning move in a light layer above it (SkyFx);
 *  - GRAPHITE: for TVs without OLED, like Fire TV's classic background: a dark, slightly blue
 *    grey, a little lighter at the top, with a breath of the app's colour from above;
 *  - BLACK: nothing at all.
 * A fine film grain lies over every look, so gradients never look smooth and synthetic and show
 * no banding; it multiplies, so pure black stays pure black.
 *
 * Performance: each look is painted once, off the main thread, into a bitmap at a third of the
 * screen size (soft gradients lose nothing), and the screen then only shows that bitmap,
 * cross-fading between two when it changes. The grain is one small repeating tile.
 */
final class Ambient extends View {
    static final int AMBIENT = 0, GLOW = 1, SKY = 2, GRAPHITE = 3, BLACK = 4;
    private static final float SCALE = 1 / 3f;
    private static final ExecutorService PAINTER = Executors.newSingleThreadExecutor();

    private int mode = AMBIENT;
    /** The sky's state, see SkyFx.state: phase of the day, weather and its strength. */
    private int sky = -1;
    /** The moving weather above the sky (clouds, rain, snow, fog, lightning). */
    SkyFx fx;

    /** Reads the time of day and the weather at the weather place; repaints the sky when it changed. */
    void refreshSky() {
        android.content.SharedPreferences p = getContext().getSharedPreferences("foxtv", Context.MODE_PRIVATE);
        int next = SkyFx.state(Hue.sunPhase(p), p.getInt("w.code", 0));
        // Debug builds only: "sky.test" shows a given state, to look at every weather.
        if ((getContext().getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && p.contains("sky.test")) next = p.getInt("sky.test", next);
        if (next == sky) return;
        sky = next;
        if (mode == SKY) render(true);
        updateFx();
    }

    private void updateFx() {
        if (fx != null) fx.show(mode == SKY ? sky : -1, live);
    }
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
     * position changes (properties the graphics chip applies, nothing is drawn
     * again), 20 times a second, and only while the home screen is in front and the background is not plain black.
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
            // Two slow, unrelated waves (about 34 and 47 s): the light drifts and never repeats
            // visibly. Only the position changes, never the brightness: a changing alpha would
            // let the old and new picture add up while they cross-fade.
            double s = (android.os.SystemClock.uptimeMillis() - born) / 1000.0;
            setTranslationX((float) Math.sin(s * 2 * Math.PI / 34) * getWidth() * 0.028f);
            setTranslationY((float) Math.cos(s * 2 * Math.PI / 47) * getHeight() * 0.02f);
            postDelayed(this, 50);
        }
    };

    void live(boolean on) {
        live = on && motion && mode != BLACK;
        setScaleX(1.07f);                                    // larger, so no edge shows while it drifts
        setScaleY(1.07f);
        removeCallbacks(tick);
        if (live) post(tick);
        updateFx();
    }

    void setMode(int m) {
        if (m == mode) return;
        mode = m;
        if (mode == SKY && sky < 0) refreshSky();
        live(Home.inFront);                                 // moves only while the home screen is in front
        render(false);
    }

    void show(Bitmap blur, int c) {
        if (blur == art && c == color) return;
        art = blur;
        color = c;
        if (mode == SKY && frame != null) return;          // the sky does not follow the app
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
        if (mode == SKY && sky < 0) refreshSky();
        final int gen = generation.incrementAndGet(), m = mode, col = color, sk = sky;
        final Bitmap a = art;
        if (m == BLACK) {
            swap(null, false);
            return;
        }
        PAINTER.execute(() -> {
            if (gen != generation.get()) return;          // a newer request is already queued
            final Bitmap f;
            try {
                f = paint(w, h, m, a, col, sk);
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

    /**
     * One opaque frame needs no offscreen layer when the view fades in. While two frames
     * cross-fade, it does: drawn one by one at a lowered alpha they would add up and flash.
     */
    @Override
    public boolean hasOverlappingRendering() {
        return prevFrame != null;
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

    private static Bitmap paint(int w, int h, int mode, Bitmap art, int color, int sky) {
        Bitmap out = Bitmap.createBitmap(Math.max(1, Math.round(w * SCALE)), Math.max(1, Math.round(h * SCALE)),
                Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.scale(SCALE, SCALE);
        Paint p = new Paint(Paint.DITHER_FLAG);
        c.drawColor(Color.BLACK);
        if (mode == AMBIENT) ambient(c, p, w, h, art, color);
        else if (mode == GLOW) glow(c, p, w, h, color);
        else if (mode == SKY) sky(c, p, w, h, sky);
        else if (mode == GRAPHITE) {
            p.setShader(new LinearGradient(0, 0, 0, h, new int[] {0xFF2B3038, 0xFF1F2329, 0xFF181B20},
                    new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            if (color != 0) blob(c, p, w, h, 0.7f, -0.15f, 0.8f * G, 0.5f * G, scale(mute(color, 0.6f, 0.8f), 0.16f));
        }
        p.setShader(null);
        return out;
    }

    /** Converts a bell curve exp(-2.2 d^2) of the drafts to blob()'s soft field. */
    private static final float G = 0.674f;

    // ---------------------------------------------------------------- Ambient, like Google TV

    private static void ambient(Canvas c, Paint p, int w, int h, Bitmap art, int color) {
        int[] pal = palette(art, color);
        if (pal == null) return;
        // A colourless card (white, grey) gets only a soft, quiet light, no grey fog.
        float[] hsv = new float[3];
        Color.colorToHSV(pal[0], hsv);
        float k = hsv[1] < 0.2f ? 0.4f : 1f;
        // The card's own colour leads (the same light as its glow), the artwork adds a second.
        blob(c, p, w, h, 0.92f, -0.12f, 0.9f * G, 0.8f * G, scale(mute(pal[0], 0.85f, 0.9f), 0.95f * k));
        blob(c, p, w, h, 0.06f, -0.08f, 0.6f * G, 0.6f * G, scale(mute(pal[1], 0.8f, 0.85f), 0.62f * k));
        blob(c, p, w, h, 0.5f, 0.22f, 0.5f * G, 0.28f * G, scale(mute(pal[2], 0.8f, 0.85f), 0.28f * k));
        // A little calmer behind the title on the left, black below.
        p.setShader(new LinearGradient(0, 0, w * 0.55f, 0, 0x4D000000, 0, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        fadeDown(c, p, w, h, 0.2f, 0.95f);
    }

    /**
     * Three colours: the card's own colour first, then the artwork's strongest hue that differs
     * from it (grey and near-black left out), else a neighbouring hue, and a third close by.
     */
    private static int[] palette(Bitmap art, int color) {
        if (color != 0) {
            float[] own = new float[3];
            Color.colorToHSV(color, own);
            // Warm colours pair with a rosé (gold and rose, like a sunset), never a darkened orange,
            // which turns brown.
            int second = own[0] >= 15 && own[0] <= 80 ? turn(color, -60) : turn(color, -35);
            if (art != null) {
                int other = otherHue(art, color);
                if (other != 0) second = other;
            }
            return new int[] {color, second, turn(color, 22)};
        }
        if (art != null) {
            int aw = art.getWidth(), ah = art.getHeight();
            int[] px = new int[aw * ah];
            art.getPixels(px, 0, aw, 0, 0, aw, ah);
            float[] weight = new float[12], r = new float[12], g = new float[12], b = new float[12], hsv = new float[3];
            for (int v : px) {
                Color.colorToHSV(v, hsv);
                if (hsv[1] < 0.18f || hsv[2] < 0.1f) continue;
                int bin = (int) (hsv[0] / 30) % 12;
                float k = hsv[1] * hsv[2];
                weight[bin] += k;
                r[bin] += k * Color.red(v);
                g[bin] += k * Color.green(v);
                b[bin] += k * Color.blue(v);
            }
            int first = -1, second = -1;
            for (int i = 0; i < 12; i++) {
                if (first < 0 || weight[i] > weight[first]) {
                    second = first;
                    first = i;
                } else if (second < 0 || weight[i] > weight[second]) {
                    second = i;
                }
            }
            if (first >= 0 && weight[first] > 0) {
                int one = Color.rgb(Math.round(r[first] / weight[first]), Math.round(g[first] / weight[first]), Math.round(b[first] / weight[first]));
                int two = second >= 0 && weight[second] > weight[first] * 0.15f
                        ? Color.rgb(Math.round(r[second] / weight[second]), Math.round(g[second] / weight[second]), Math.round(b[second] / weight[second]))
                        : turn(one, -35);
                return new int[] {one, two, turn(one, 20)};
            }
        }
        if (color == 0) return null;
        return new int[] {color, turn(color, -35), turn(color, 20)};
    }

    /** The artwork's strongest hue at least 40° away from 'color'; 0 when there is none. */
    private static int otherHue(Bitmap art, int color) {
        float[] own = new float[3], hsv = new float[3];
        Color.colorToHSV(color, own);
        int aw = art.getWidth(), ah = art.getHeight();
        int[] px = new int[aw * ah];
        art.getPixels(px, 0, aw, 0, 0, aw, ah);
        float[] weight = new float[12], r = new float[12], g = new float[12], b = new float[12];
        float total = 0;
        for (int v : px) {
            Color.colorToHSV(v, hsv);
            if (hsv[1] < 0.25f || hsv[2] < 0.15f) continue;
            float d = Math.abs(hsv[0] - own[0]);
            if (Math.min(d, 360 - d) < 40) continue;
            int bin = (int) (hsv[0] / 30) % 12;
            float k = hsv[1] * hsv[2];
            weight[bin] += k;
            total += k;
            r[bin] += k * Color.red(v);
            g[bin] += k * Color.green(v);
            b[bin] += k * Color.blue(v);
        }
        int best = 0;
        for (int i = 1; i < 12; i++) if (weight[i] > weight[best]) best = i;
        if (weight[best] < aw * ah * 0.04f) return 0;                // only a speck of it
        return Color.rgb(Math.round(r[best] / weight[best]), Math.round(g[best] / weight[best]), Math.round(b[best] / weight[best]));
    }

    private static int turn(int color, float degrees) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[0] = ((hsv[0] + degrees) % 360 + 360) % 360;
        return Color.HSVToColor(hsv);
    }

    /** Calm, never neon: saturation and brightness capped. */
    private static int mute(int color, float s, float v) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = Math.min(hsv[1], s);
        hsv[2] = Math.min(hsv[2], v);
        return Color.HSVToColor(hsv);
    }

    private static int scale(int color, float k) {
        return Color.rgb(Math.round(Color.red(color) * k), Math.round(Color.green(color) * k), Math.round(Color.blue(color) * k));
    }

    // ---------------------------------------------------------------- Glow

    private static void glow(Canvas c, Paint p, int w, int h, int color) {
        if (color == 0) return;
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        float hue = hsv[0];
        if (hue >= 45 && hue <= 75) hue -= 8;                        // yellow: warmer, never olive
        int light = hsv(hue, 0.80f, 1f), mid = hsv(toward(hue, 18), 0.88f, 0.78f);
        int deep = hsv(toward(hue, 42), 0.92f, 0.5f);
        int acc = hsv(hue >= 20 && hue <= 80 ? hue - 30 : hue + 28, 0.78f, 0.95f);
        // The main light: an ellipse from above the top right corner.
        ellipse(c, p, w * 0.84f, -h * 0.08f, w * 0.78f, h * 0.78f * 0.95f,
                new int[] {scale(light, 0.9f), scale(mid, 0.675f), scale(deep, 0.315f), Color.BLACK},
                new float[] {0f, 0.30f, 0.62f, 1f}, false);
        // A faint second light top left in a neighbouring hue, for depth.
        ellipse(c, p, w * 0.08f, -h * 0.05f, w * 0.45f, h * 0.45f * 0.9f,
                new int[] {scale(acc, 0.22f), scale(acc, 0.08f), Color.BLACK}, new float[] {0f, 0.5f, 1f}, true);
        fadeDown(c, p, w, h, 0.35f, 0.9f);
    }

    /** Hue turned by up to 'deg' towards violet (285°): richer shadows than plain darkening. */
    private static float toward(float h, float deg) {
        float d = ((285 - h + 540) % 360) - 180;
        return h + Math.signum(d) * Math.min(Math.abs(d), deg);
    }

    /** An elliptical gradient; add = light added to what is there, else painted over it. */
    private static void ellipse(Canvas c, Paint p, float cx, float cy, float rx, float ry, int[] colors, float[] at, boolean add) {
        int save = c.save();
        c.scale(1, ry / rx, cx, cy);
        p.setShader(new RadialGradient(cx, cy, rx, colors, at, Shader.TileMode.CLAMP));
        if (add) p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD));
        c.drawRect(cx - rx, cy - rx, cx + rx, cy + rx, p);
        p.setXfermode(null);
        p.setShader(null);
        c.restoreToCount(save);
    }

    // ---------------------------------------------------------------- Himmel

    /** The sky for a SkyFx.state: the colours of the hour, greyed by clouds; the weather moves in SkyFx. */
    private static void sky(Canvas c, Paint p, int w, int h, int state) {
        int phase = SkyFx.phase(Math.max(0, state)), cond = SkyFx.cond(Math.max(0, state));
        int strong = SkyFx.strength(Math.max(0, state));
        boolean open = cond == SkyFx.CLEAR || cond == SkyFx.PARTLY;
        int[] colors;
        float[] at = {0f, 0.3f, 0.5f, 0.7f, 0.9f};
        float strength;
        if (open) {
            if (phase == 0) {                                               // night
                colors = new int[] {0xFF040816, 0xFF0B1630, 0xFF132443, 0xFF060A14, 0xFF000000};
                strength = 1f;
            } else if (phase == 1) {                                        // dawn
                colors = new int[] {0xFF14203D, 0xFF3C3F6A, 0xFFC9785A, 0xFF2A1A1E, 0xFF000000};
                at = new float[] {0f, 0.22f, 0.40f, 0.62f, 0.85f};
                strength = 0.75f;
            } else if (phase == 3) {                                        // dusk
                colors = new int[] {0xFF1E1838, 0xFF4A2A5A, 0xFFB3456A, 0xFFF09A40, 0xFF2A1310, 0xFF000000};
                at = new float[] {0f, 0.2f, 0.36f, 0.46f, 0.6f, 0.85f};
                strength = 0.72f;
            } else {                                                        // day
                colors = new int[] {0xFF1D4F8F, 0xFF4F86BF, 0xFF8FB5D6, 0xFF1B2A38, 0xFF000000};
                at = new float[] {0f, 0.30f, 0.48f, 0.66f, 0.88f};
                strength = 0.55f;
            }
            if (cond == SkyFx.PARTLY) strength *= 0.85f;
        } else {
            // Overcast: grey with the hour's tint, darker the worse the weather.
            if (phase == 0) colors = new int[] {0xFF0A0D14, 0xFF151B26, 0xFF1C2330, 0xFF080A0E, 0xFF000000};
            else if (phase == 2) colors = new int[] {0xFF2A3440, 0xFF46525F, 0xFF56626E, 0xFF1A2026, 0xFF000000};
            else colors = new int[] {0xFF2A2630, 0xFF4A4250, 0xFF5E525A, 0xFF1E1A1E, 0xFF000000};
            if (cond == SkyFx.SNOW && phase != 0) colors = new int[] {0xFF2E3744, 0xFF4E5A6A, 0xFF6A7684, 0xFF1C2026, 0xFF000000};
            strength = phase == 2 ? 0.62f : phase == 0 ? 1f : 0.7f;
            if (cond == SkyFx.FOG) strength *= 0.95f;
            if (cond >= SkyFx.DRIZZLE) strength *= 0.9f - 0.07f * strong;
            if (cond == SkyFx.THUNDER) strength *= 0.8f;
        }
        p.setShader(new LinearGradient(0, 0, 0, h, colors, at, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        if (strength < 1) {
            p.setColor(Tile.withAlpha(Color.BLACK, Math.round(255 * (1 - strength))));
            c.drawRect(0, 0, w, h, p);
        }
        float sun = cond == SkyFx.CLEAR ? 1f : cond == SkyFx.PARTLY ? 0.6f : 0f;
        if (phase == 0) {
            if (open) stars(c, p, w, h);
            blob(c, p, w, h, 0.8f, 0.12f, 0.18f * G, 0.18f * G, scale(0xFF9FB6FF, open ? 0.10f : 0.04f));
        } else if (sun > 0 && phase == 1) {
            blob(c, p, w, h, 0.25f, 0.42f, 0.35f * G, 0.18f * G, scale(0xFFFFB07A, 0.35f * sun));
        } else if (sun > 0 && phase == 3) {
            blob(c, p, w, h, 0.72f, 0.46f, 0.30f * G, 0.14f * G, scale(0xFFFFC070, 0.40f * sun));
        } else if (sun > 0) {
            blob(c, p, w, h, 0.78f, 0.05f, 0.35f * G, 0.30f * G, scale(0xFFFFF4D6, 0.18f * sun));
        }
    }

    private static void stars(Canvas c, Paint p, int w, int h) {
        java.util.Random r = new java.util.Random(11);
        p.setShader(null);
        for (int i = 0; i < 90; i++) {
            float x = r.nextFloat() * w, y = r.nextFloat() * h * 0.5f;
            p.setColor(Tile.withAlpha(Color.WHITE, 50 + r.nextInt(110)));
            c.drawCircle(x, y, 2.2f + r.nextFloat() * 1.6f, p);
        }
    }

    // ---------------------------------------------------------------- shared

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

    private static int a(int color, float alpha) {
        return Tile.withAlpha(color, Math.round(255 * alpha));     // withAlpha clamps
    }
}
