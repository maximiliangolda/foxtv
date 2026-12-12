package app.foxtv.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/**
 * The weather of the "Himmel" background, like the Weather app on an iPhone but quieter: clouds
 * that drift, fog that wanders, drizzle, rain and snow that fall, lightning that flickers
 * now and then, and stars that twinkle on a clear night. It lies above the painted sky (Ambient)
 * and below everything else, and fades out towards the cards, so it never gets in the way.
 *
 * Light on purpose: clouds and fog are painted once into small bitmaps that are then only moved;
 * rain and snow are at most 120 short lines or dots. It runs 10 times a second (25 with rain,
 * 20 with snow), and only while "Himmel" is chosen, the home screen is in front and "Bewegter
 * Hintergrund" is on; otherwise it shows one still picture.
 */
final class SkyFx extends View {
    static final int CLEAR = 0, PARTLY = 1, CLOUDY = 2, FOG = 3, DRIZZLE = 4, RAIN = 5, SNOW = 7, THUNDER = 8;

    /** One number for the sky: phase of the day (Hue.sunPhase) * 100 + condition * 10 + strength (0–2). */
    static int state(int phase, int wmo) {
        int cond, strength = 1;
        if (wmo <= 0) cond = CLEAR;
        else if (wmo <= 2) cond = PARTLY;
        else if (wmo == 3) cond = CLOUDY;
        else if (wmo == 45 || wmo == 48) cond = FOG;
        // Freezing drizzle and freezing rain (56, 57, 66, 67) fall as liquid and freeze on the ground.
        else if (wmo >= 51 && wmo <= 57) cond = DRIZZLE;
        else if ((wmo >= 71 && wmo <= 77) || wmo == 85 || wmo == 86) cond = SNOW;
        else if (wmo >= 95) cond = THUNDER;
        else cond = RAIN;                                            // 61–67, 80–82
        switch (wmo) {
            case 51: case 56: case 61: case 66: case 71: case 77: case 80: case 85: strength = 0; break;
            case 55: case 57: case 65: case 67: case 75: case 82: case 86: case 96: case 99: strength = 2; break;
            default: break;
        }
        return phase * 100 + cond * 10 + strength;
    }

    static int phase(int state) {
        return state / 100;
    }

    static int cond(int state) {
        return state / 10 % 10;
    }

    static int strength(int state) {
        return state % 10;
    }

    private int state = -1;
    private boolean live;
    private long last, born = SystemClock.uptimeMillis();
    private final Random rnd = new Random(5);

    private Bitmap clouds, fog;
    private float cloudX, fogX, cloudSpeed, fogSpeed;
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.RectF stripRect = new android.graphics.RectF();

    /** Falling things: position, speed, size; kind 0 rain, 1 snow. */
    private float[] x, y, v, size;
    private int[] kind;
    private final Paint drop = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Stars that twinkle on a clear night. */
    private float[] sx, sy, sr, sp;

    /** Lightning: when the next one comes, and when the current one began. */
    private long nextFlash, flashAt = -1;
    private final Paint flash = new Paint();

    SkyFx(Context c) {
        super(c);
        setFocusable(false);
        drop.setStrokeCap(Paint.Cap.ROUND);
    }

    /** state < 0 hides it; live lets it move. */
    void show(int st, boolean live) {
        if (st != state) {
            state = st;
            built = false;
        }
        this.live = live && st >= 0;
        setVisibility(st < 0 ? GONE : VISIBLE);
        removeCallbacks(tick);
        last = SystemClock.uptimeMillis();
        if (this.live && moves()) post(tick);
        invalidate();
    }

    private boolean built;

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        built = false;
    }

    private boolean moves() {
        int c = cond(state);
        return c != CLEAR || phase(state) == 0;                    // a clear day has nothing that moves
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!live) return;
            invalidate();
            // Falling rain wants 25 pictures a second, snow 20; slow clouds, fog and stars need 10.
            postDelayed(this, x == null ? 100 : cond(state) == SNOW ? 50 : 40);
        }
    };

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    // ---------------------------------------------------------------- building (once per state)

    private void build(int w, int h) {
        built = true;
        clouds = fog = null;
        x = null;
        sx = null;
        int ph = phase(state), c = cond(state), s = strength(state);
        boolean night = ph == 0;
        rnd.setSeed(state * 31L + 7);

        // Clouds: light and few when partly cloudy, a grey cover with rain and snow.
        int many = c == PARTLY ? 5 : c == CLEAR || c == FOG ? 0 : c == CLOUDY ? 11 : 13;
        if (many > 0) {
            int tint = night ? 0xFF5A6478 : ph == 2 ? 0xFFDCE3EC : 0xFFC9B6BE;     // night, day, dawn/dusk
            if (c >= DRIZZLE) tint = night ? 0xFF3C4352 : 0xFF8D96A3;               // rain clouds are darker
            float alpha = c == PARTLY ? 0.20f : c == CLOUDY ? 0.17f : 0.20f;
            clouds = strip(w, Math.round(h * 0.5f), many, tint, alpha, 0.05f, 0.42f, 0.16f, 0.42f);
            cloudSpeed = w * (c == THUNDER ? 0.012f : 0.007f);         // a screen width in 1.5–2.5 min
        }
        // Fog: wide, flat veils, lower down.
        if (c == FOG || (c == DRIZZLE && s > 0)) {
            int tint = night ? 0xFF6C7584 : 0xFFC4CAD2;
            fog = strip(w, Math.round(h * 0.62f), 7, tint, c == FOG ? 0.16f : 0.08f, 0.25f, 0.85f, 0.35f, 0.22f);
            fogSpeed = -w * 0.011f;
        }
        // Rain and snow.
        int n = 0;
        if (c == DRIZZLE) n = 40 + 15 * s;
        else if (c == RAIN || c == THUNDER) n = 45 + 30 * s;
        else if (c == SNOW) n = 40 + 25 * s;
        if (n > 0) {
            x = new float[n];
            y = new float[n];
            v = new float[n];
            size = new float[n];
            kind = new int[n];
            for (int i = 0; i < n; i++) {
                kind[i] = c == SNOW ? 1 : 0;
                spawn(i, w, h, true);
            }
        }
        // Stars on a clear or partly clear night.
        if (night && (c == CLEAR || c == PARTLY)) {
            int k = 36;
            sx = new float[k];
            sy = new float[k];
            sr = new float[k];
            sp = new float[k];
            for (int i = 0; i < k; i++) {
                sx[i] = rnd.nextFloat() * w;
                sy[i] = rnd.nextFloat() * h * 0.42f;
                sr[i] = 1.6f + rnd.nextFloat() * 1.6f;
                sp[i] = 2.5f + rnd.nextFloat() * 4f;                    // seconds per twinkle
            }
        }
        nextFlash = c == THUNDER ? SystemClock.uptimeMillis() + 3000 + rnd.nextInt(6000) : Long.MAX_VALUE;
        flashAt = -1;
        flash.setShader(new LinearGradient(0, 0, 0, h * 0.6f, 0xFFDDE6FF, 0x00DDE6FF, Shader.TileMode.CLAMP));
    }

    /**
     * A strip as wide as the screen of soft, overlapping puffs (clouds or fog), painted at a
     * quarter of the size. Puffs near an edge are painted again on the other side, so the strip
     * repeats without a seam while it drifts. rx: puff size as part of the width; flat: height
     * of a puff to its width.
     */
    private Bitmap strip(int w, int h, int clusters, int tint, float alpha, float yFrom, float yTo, float rx, float flat) {
        float q = 0.25f;
        Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(w * q)), Math.max(1, Math.round(h * q)), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(q, q);
        // No dithering: its grain, stretched four times and drifting, looked like noise.
        Paint p = new Paint();
        int col = Tile.withAlpha(tint, Math.round(255 * alpha));
        for (int i = 0; i < clusters; i++) {
            float cx = rnd.nextFloat() * w, cy = h * (yFrom + rnd.nextFloat() * (yTo - yFrom));
            int puffs = 3 + rnd.nextInt(3);
            for (int j = 0; j < puffs; j++) {
                float px = cx + (rnd.nextFloat() - 0.5f) * w * rx * 1.6f, py = cy + (rnd.nextFloat() - 0.5f) * h * 0.08f;
                float r = w * rx * (0.35f + rnd.nextFloat() * 0.35f);
                for (float off : new float[] {-w, 0, w}) {
                    if (px + off + r < 0 || px + off - r > w) continue;
                    int save = c.save();
                    c.scale(1, flat, px + off, py);
                    p.setShader(new RadialGradient(px + off, py, r, new int[] {col, Tile.withAlpha(col, Color.alpha(col) / 2), 0},
                            new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                    c.drawCircle(px + off, py, r, p);
                    c.restoreToCount(save);
                }
            }
        }
        return b;
    }

    private void spawn(int i, int w, int h, boolean anywhere) {
        float bottom = h * 0.7f;
        x[i] = rnd.nextFloat() * w * 1.1f - w * 0.05f;
        y[i] = anywhere ? rnd.nextFloat() * bottom : -rnd.nextFloat() * h * 0.1f;
        int s = strength(state), c = cond(state);
        if (kind[i] == 1) {                                          // snow: slow, a few pixels
            v[i] = h * (0.05f + rnd.nextFloat() * 0.05f);
            size[i] = 1.8f + rnd.nextFloat() * (2.2f + s);
        } else if (c == DRIZZLE) {                                   // drizzle: short and light
            v[i] = h * (0.45f + rnd.nextFloat() * 0.2f);
            size[i] = h * (0.008f + rnd.nextFloat() * 0.008f);
        } else {                                                     // rain
            v[i] = h * (1.1f + rnd.nextFloat() * 0.4f + 0.15f * s);
            size[i] = h * (0.014f + rnd.nextFloat() * 0.014f + 0.004f * s);
        }
    }

    // ---------------------------------------------------------------- drawing

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (state < 0 || w == 0) return;
        if (!built) build(w, h);
        long now = SystemClock.uptimeMillis();
        float dt = live ? Math.min(0.1f, (now - last) / 1000f) : 0;
        last = now;
        float secs = (now - born) / 1000f;

        if (clouds != null) {
            cloudX = (cloudX + cloudSpeed * dt) % w;
            drawStrip(canvas, clouds, cloudX, 0, w, h * 0.5f);
        }
        if (fog != null) {
            fogX = ((fogX + fogSpeed * dt) % w + w) % w;
            drawStrip(canvas, fog, fogX, h * 0.12f, w, h * 0.62f);
        }

        if (sx != null) {
            drop.setStyle(Paint.Style.FILL);
            for (int i = 0; i < sx.length; i++) {
                float tw = live ? 0.5f + 0.5f * (float) Math.sin(secs * 2 * Math.PI / sp[i] + i) : 0.6f;
                drop.setColor(Tile.withAlpha(Color.WHITE, Math.round(40 + 120 * tw)));
                canvas.drawCircle(sx[i], sy[i], sr[i], drop);
            }
        }

        if (x != null) {
            float bottom = h * 0.7f, slant = 0.16f, still = live ? 1f : 0.6f;
            int s = strength(state), c = cond(state);
            for (int i = 0; i < x.length; i++) {
                if (live) {
                    y[i] += v[i] * dt;
                    if (kind[i] == 1) x[i] += (float) Math.sin(secs * 1.3f + i) * h * 0.012f * dt;
                    else x[i] += v[i] * dt * slant;
                    if (y[i] > bottom) spawn(i, w, h, false);
                }
                float fade = Math.max(0, 1 - y[i] / bottom) * still;
                if (fade <= 0) continue;
                if (kind[i] == 1) {
                    drop.setStyle(Paint.Style.FILL);
                    drop.setColor(Tile.withAlpha(0xFFF2F6FF, Math.round(170 * fade)));
                    canvas.drawCircle(x[i], y[i], size[i], drop);
                } else {
                    // A fine drop: bright at its head, its tail fading upwards, so the rain reads as
                    // falling drops and not as stripes.
                    drop.setStyle(Paint.Style.STROKE);
                    drop.setStrokeWidth(c == DRIZZLE ? 1.3f : 1.5f);
                    int a = c == DRIZZLE ? 50 : 62 + 10 * s;
                    float hx = x[i] - size[i] * slant * 0.4f, hy = y[i] - size[i] * 0.4f;
                    drop.setColor(Tile.withAlpha(0xFFBFD0E6, Math.round(a * fade)));
                    canvas.drawLine(x[i], y[i], hx, hy, drop);
                    drop.setColor(Tile.withAlpha(0xFFBFD0E6, Math.round(a * 0.35f * fade)));
                    canvas.drawLine(hx, hy, x[i] - size[i] * slant, y[i] - size[i], drop);
                }
            }
        }

        // Lightning: a double flicker high in the sky, every 8–25 seconds.
        if (live && nextFlash != Long.MAX_VALUE) {
            if (flashAt < 0 && now >= nextFlash) flashAt = now;
            if (flashAt >= 0) {
                long t = now - flashAt;
                float env = t < 80 ? t / 80f : t < 170 ? 1 - 0.7f * (t - 80) / 90f
                        : t < 250 ? 0.3f + 0.5f * (t - 170) / 80f : Math.max(0, 0.8f * (1 - (t - 250) / 500f));
                if (env <= 0 && t > 250) {
                    flashAt = -1;
                    nextFlash = now + 8000 + rnd.nextInt(17000);
                } else {
                    flash.setAlpha(Math.round(255 * 0.16f * env));
                    canvas.drawRect(0, 0, w, h * 0.6f, flash);
                }
            }
        }
    }

    /** Draws a repeating strip shifted by 'off', twice, so it wraps around. */
    private void drawStrip(Canvas c, Bitmap b, float off, float top, int w, float bottom) {
        c.save();
        c.translate(-off, 0);
        android.graphics.RectF r = stripRect;
        r.set(0, top, w, bottom);
        c.drawBitmap(b, null, r, bmp);
        r.offset(w, 0);
        c.drawBitmap(b, null, r, bmp);
        c.restore();
    }
}
