package app.foxtv.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;

/**
 * Frosted glass for the floating menus, as on tvOS: the screen behind the card, blurred, under a
 * dark tint. The screen is captured once when a menu opens, at an eighth of its size, and blurred
 * there; drawing the card then costs one bitmap.
 */
final class Glass extends Drawable {
    private static final int SCALE = 8;
    private final View card;
    private final float radius, stroke;
    private Bitmap frost;
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint tint = new Paint(Paint.DITHER_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final RectF r = new RectF(), dst = new RectF();

    Glass(View card, float radius, float stroke) {
        this.card = card;
        this.radius = radius;
        this.stroke = stroke;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(stroke);
        line.setColor(0x24FFFFFF);
    }

    /** Captures and blurs everything in root except skip (the menu layer itself). */
    void capture(ViewGroup root, View skip) {
        int w = root.getWidth() / SCALE, h = root.getHeight() / SCALE;
        if (w <= 0 || h <= 0) return;
        Bitmap b;
        try {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            frost = null;
            return;
        }
        Canvas c = new Canvas(b);
        c.drawColor(0xFF000000);
        c.scale(1f / SCALE, 1f / SCALE);
        for (int i = 0; i < root.getChildCount(); i++) {
            View v = root.getChildAt(i);
            if (v == skip || v.getVisibility() != View.VISIBLE || v.getAlpha() <= 0) continue;
            int save = c.save();
            c.translate(v.getLeft() + v.getTranslationX(), v.getTop() + v.getTranslationY());
            try {
                v.draw(c);
            } catch (RuntimeException ignored) {
                // a view that cannot draw in software is simply left out
            }
            c.restoreToCount(save);
        }
        blur(b, 3);
        frost = b;
        invalidateSelf();
    }

    /** Three box blurs approximate a gaussian; on a 240x135 bitmap this takes a few ms. */
    private static void blur(Bitmap b, int radius) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h], tmp = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 3; pass++) {
            box(px, tmp, w, h, radius, true);
            box(tmp, px, w, h, radius, false);
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static void box(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int lines = horizontal ? h : w, len = horizontal ? w : h;
        int step = horizontal ? 1 : w, n = 2 * r + 1;
        for (int l = 0; l < lines; l++) {
            int base = horizontal ? l * w : l;
            int sr = 0, sg = 0, sb = 0;
            for (int k = -r; k <= r; k++) {
                int p = in[base + Math.max(0, Math.min(len - 1, k)) * step];
                sr += (p >> 16) & 255;
                sg += (p >> 8) & 255;
                sb += p & 255;
            }
            for (int i = 0; i < len; i++) {
                out[base + i * step] = 0xFF000000 | ((sr / n) << 16) | ((sg / n) << 8) | (sb / n);
                int add = in[base + Math.min(len - 1, i + r + 1) * step];
                int del = in[base + Math.max(0, i - r) * step];
                sr += ((add >> 16) & 255) - ((del >> 16) & 255);
                sg += ((add >> 8) & 255) - ((del >> 8) & 255);
                sb += (add & 255) - (del & 255);
            }
        }
    }

    @Override
    protected void onBoundsChange(android.graphics.Rect bounds) {
        r.set(bounds);
        clip.reset();
        clip.addRoundRect(r, radius, radius, Path.Direction.CW);
        tint.setShader(new LinearGradient(0, 0, 0, bounds.height(), new int[] {0xB82A2A30, 0xD0141417},
                null, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas c) {
        int save = c.save();
        c.clipPath(clip);
        if (frost != null) {
            // Line the blurred screen up with what is really behind the card.
            float x = card.getLeft(), y = card.getTop();
            dst.set(-x, -y, -x + frost.getWidth() * SCALE, -y + frost.getHeight() * SCALE);
            c.drawBitmap(frost, null, dst, bmp);
        } else {
            c.drawColor(0xFF1C1C20);
        }
        c.drawRect(r, tint);
        c.restoreToCount(save);
        float inset = stroke / 2;
        c.drawRoundRect(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset, radius, radius, line);
    }

    @Override
    public void getOutline(Outline o) {
        o.setRoundRect(getBounds(), radius);
    }

    @Override
    public void setAlpha(int alpha) {}

    @Override
    public void setColorFilter(ColorFilter cf) {}

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
