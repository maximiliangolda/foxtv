package app.foxtv.home;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * One app card, drawn in a single onDraw, styled after Apple TV: every card has the same shape,
 * no frame and no label. Focus lifts the card towards the viewer: it grows, glows softly in the
 * app's colour inside a fine bright ring, swings in from the side it was reached from, a sheen
 * sweeps across it once, and its name appears underneath.
 */
final class Tile extends View {
    final App app;
    /** A folder card (the shared "Ordner" row): its apps, shown as a 2×2 preview; null for an app card. */
    final java.util.List<App> folder;
    /** Which section the card sits in, so focus can come back to the same one. */
    final int section;
    /** The direction the focus came from (View.FOCUS_*), for the title's slide in Home. */
    int arrivedFrom;
    private final Home home;
    private final float radius, scaleUp;
    private float focus, sheen = -1;
    private boolean moving;
    private ValueAnimator focusAnim, sheenAnim, swingAnim;
    /** Swing-in after the focus arrives, in degrees. */
    private float swingX, swingY;

    private final Paint art = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF(), tmp = new RectF();
    private final Matrix matrix = new Matrix();
    private LinearGradient sheenShader;
    private Shader cardShader;
    private Bitmap shaded;

    Tile(Home h, App app, int section, boolean big) {
        this(h, app, section, big, null);
    }

    Tile(Home h, App app, int section, boolean big, java.util.List<App> folder) {
        super(h);
        home = h;
        this.app = app;
        this.folder = folder;
        this.section = section;
        radius = h.dp(big ? 14 : 11);
        scaleUp = big ? 0.12f : 0.14f;
        setFocusable(true);
        setClickable(true);
        setLongClickable(true);
        setOnClickListener(v -> home.launch(this));
        setOnLongClickListener(v -> {
            home.menu(this);
            return true;
        });
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
                o.setAlpha(0f);          // lifted above its neighbours, but no dark shadow: light instead
            }
        });
        setCameraDistance(h.dp(900));
        line.setStyle(Paint.Style.STROKE);
        label.setTypeface(Ui.medium);
        label.setColor(Color.WHITE);
        label.setTextSize(h.dp(big ? 14 : 13));
        label.setTextAlign(Paint.Align.CENTER);
        setContentDescription(app.label);
    }

    void setMoving(boolean m) {
        moving = m;
        invalidate();
    }

    @Override
    protected void onFocusChanged(boolean gained, int direction, Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        if (focusAnim != null) focusAnim.cancel();
        focusAnim = ValueAnimator.ofFloat(focus, gained ? 1f : 0f);
        // A slight spring when lifting, a calm ease when setting down.
        focusAnim.setDuration(gained ? 300 : 200);
        focusAnim.setInterpolator(gained ? new OvershootInterpolator(1.1f) : new DecelerateInterpolator(2f));
        focusAnim.addUpdateListener(an -> setFocusAmount((Float) an.getAnimatedValue()));
        if (!gained) {
            // Whatever was interrupted on the way: a card without focus always ends up straight
            // and at its normal size, never left tilted or stretched.
            focusAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    if (isFocused()) return;
                    swingX = swingY = 0;
                    setRotationX(0);
                    setRotationY(0);
                    setScaleX(1);
                    setScaleY(1);
                    setTranslationZ(0);
                    invalidateRow();
                }
            });
        }
        focusAnim.start();
        if (swingAnim != null) swingAnim.cancel();
        if (!gained && (swingX != 0 || swingY != 0)) {
            // An interrupted swing-in eases back to straight instead of staying tilted.
            final float fx = swingX, fy = swingY;
            swingAnim = ValueAnimator.ofFloat(1, 0);
            swingAnim.setDuration(180);
            swingAnim.addUpdateListener(an -> {
                float k = (Float) an.getAnimatedValue();
                swingX = fx * k;
                swingY = fy * k;
                applyRotation();
            });
            swingAnim.start();
        }
        if (gained) {
            // Swing in from the side the focus came from, like a card on a hinge.
            final float sy = direction == FOCUS_RIGHT ? -9 : direction == FOCUS_LEFT ? 9 : 0;
            final float sx = direction == FOCUS_DOWN ? 7 : direction == FOCUS_UP ? -7 : 0;
            swingAnim = ValueAnimator.ofFloat(1, 0);
            swingAnim.setDuration(420);
            swingAnim.setInterpolator(new DecelerateInterpolator(1.6f));
            swingAnim.addUpdateListener(an -> {
                float k = (Float) an.getAnimatedValue();
                swingX = sx * k;
                swingY = sy * k;
                applyRotation();
            });
            swingAnim.start();

            if (sheenAnim != null) sheenAnim.cancel();
            sheenAnim = ValueAnimator.ofFloat(-0.6f, 1.6f);
            sheenAnim.setDuration(950);
            sheenAnim.setStartDelay(140);
            sheenAnim.setInterpolator(new DecelerateInterpolator(1.4f));
            sheenAnim.addUpdateListener(an -> {
                sheen = (Float) an.getAnimatedValue();
                invalidate();
            });
            sheenAnim.start();
            arrivedFrom = direction;
            home.focused(this);
        }
    }

    private void applyRotation() {
        setRotationY(swingY);
        setRotationX(swingX);
        invalidateRow();
    }

    /** The row paints this card's light (drawGlows): it must follow every move of the card. */
    private void invalidateRow() {
        if (getParent() instanceof View) ((View) getParent()).invalidate();
    }

    private void setFocusAmount(float f) {
        focus = f;
        setScaleX(1 + scaleUp * f);
        setScaleY(1 + scaleUp * f);
        setTranslationZ(home.dp(8) * f);                   // a gentle lift; the light does the rest
        invalidate();
        invalidateRow();
    }

    /** A short bump when there is nowhere further to go. */
    void nudge(int dx, int dy) {
        float d = home.dp(8);
        animate().cancel();
        animate().setUpdateListener(a -> invalidateRow());
        animate().translationX(dx * d).translationY(dy * d).setDuration(80)
                .withEndAction(() -> animate().translationX(0).translationY(0).setDuration(200)
                        .setInterpolator(new DecelerateInterpolator()).start())
                .start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        rect.set(0, 0, w, h);
        sheenShader = new LinearGradient(0, 0, w * 0.45f, h,
                new int[] {0x00FFFFFF, 0x33FFFFFF, 0x00FFFFFF}, new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP);
        cardShader = null;
        shaded = null;
        edgeShader = new LinearGradient(0, 0, 0, home.dp(9), 0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
        shadeShader = new LinearGradient(0, h, 0, h - home.dp(9), 0xFF000000, 0x00000000, Shader.TileMode.CLAMP);
    }

    private LinearGradient edgeShader, shadeShader;
    /** Light banners (white cards): light on white is invisible, so they get a shade below instead. */
    private Bitmap brightFor;
    private boolean bright;

    private boolean bright() {
        if (app.art != brightFor) {
            brightFor = app.art;
            bright = false;
            if (app.art != null && app.banner) {
                int c = Bitmap.createScaledBitmap(app.art, 1, 1, true).getPixel(0, 0);
                bright = (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255 > 0.7;
            }
        }
        return bright;
    }
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private int shadowFor;

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0) return;
        int glow = app.color != 0 ? app.color : home.accent();

        if (folder != null) drawFolderCard(c, w, h);
        else if (app.art != null && app.banner) drawBanner(c, w, h);
        else drawIconCard(c, w, h);

        // A fine light along the top edge, like glass in grazing light; brighter when focused.
        if (edgeShader != null) {
            boolean light = bright();
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(home.dp(0.75f));
            edge.setShader(light ? shadeShader : edgeShader);
            edge.setAlpha(Math.round(255 * (light ? 0.10f + 0.10f * Math.min(1, focus)
                    : 0.08f + 0.12f * Math.min(1, focus))));
            tmp.set(rect);
            tmp.inset(home.dp(0.5f), home.dp(0.5f));
            c.save();
            if (light) c.clipRect(0, h - home.dp(9), w, h);
            else c.clipRect(0, 0, w, home.dp(9));
            c.drawRoundRect(tmp, radius, radius, edge);
            c.restore();
        }

        // Glass: a light sweep after focusing, and a faint top highlight while focused.
        if (focus > 0.01f) {
            if (sheen > -0.6f && sheen < 1.6f) {
                matrix.setTranslate(sheen * w * 1.4f - w * 0.45f, 0);
                sheenShader.setLocalMatrix(matrix);
                fill.setShader(sheenShader);
                fill.setAlpha((int) (255 * Math.min(1, focus)));
                c.drawRoundRect(rect, radius, radius, fill);
                fill.setShader(null);
                fill.setAlpha(255);
            }
            // A fine bright ring, a little outside the card.
            float gap = home.dp(3.5f);
            line.setStrokeWidth(home.dp(1.5f));
            line.setColor(withAlpha(Color.WHITE, (int) (210 * Math.min(1, focus))));
            tmp.set(rect);
            tmp.inset(-gap, -gap);
            c.drawRoundRect(tmp, radius + gap, radius + gap, line);

            // The name under the card, as on Apple TV.
            label.setAlpha((int) (255 * Math.max(0, Math.min(1, focus * 1.4f))));
            CharSequence name = TextUtils.ellipsize(app.label, label, w * 1.3f, TextUtils.TruncateAt.END);
            c.drawText(name, 0, name.length(), w / 2f, h + home.dp(22) - (1 - focus) * home.dp(5), label);
        }

        if (moving) {
            line.setStrokeWidth(home.dp(2.5f));
            line.setColor(Color.WHITE);
            tmp.set(rect);
            tmp.inset(-home.dp(5), -home.dp(5));
            c.drawRoundRect(tmp, radius + home.dp(5), radius + home.dp(5), line);
        }
    }

    /**
     * Paints the light of the row's focused card. The row calls this before it draws its cards,
     * so the light spreads wide behind the neighbouring cards instead of over them.
     */
    static void drawGlows(ViewGroup row, Canvas c) {
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            if (!(v instanceof Tile) || v.getVisibility() != VISIBLE || ((Tile) v).focus <= 0.01f) continue;
            int save = c.save();
            c.translate(v.getLeft(), v.getTop());
            c.concat(v.getMatrix());
            ((Tile) v).drawGlow(c, v.getAlpha());
            c.restoreToCount(save);
        }
    }

    private void drawGlow(Canvas c, float alpha) {
        int w = getWidth(), h = getHeight();
        if (w == 0) return;
        int glow = app.color != 0 ? app.color : home.accent();
        float focus = this.focus * alpha;
        // Soft light under the card in the app's colour: a real gaussian blur, painted once and
        // reused, so it fades out without steps. Parents do not clip, so it spills out.
        {
            Bitmap halo = halo(w, h, glow);
            float r = home.dp(HALO);
            // Depth: the card is lit from above, so it casts a soft, dark shadow of its own colour
            // below it; the halo is that shadow's shape, recoloured.
            if (shadowFor != glow) {
                shadowPaint.setColorFilter(new android.graphics.PorterDuffColorFilter(
                        mix(glow, 0xFF000000, 0.78f), android.graphics.PorterDuff.Mode.SRC_IN));
                shadowFor = glow;
            }
            float inset = w * 0.08f, drop = home.dp(18) * Math.min(1, focus);
            tmp.set(-r + inset, -r + drop, w + r - inset, h + r + drop);
            shadowPaint.setAlpha(Math.round(235 * Math.min(1, focus)));
            c.drawBitmap(halo, null, tmp, shadowPaint);
            // Lit from above: the glow reaches little upwards (not over the row's title), wide to
            // the sides and below.
            tmp.set(-r, -r * 0.3f + home.dp(4), w + r, h + r * 1.25f);
            haloPaint.setAlpha(Math.round(255 * Math.min(1, focus)));
            c.drawBitmap(halo, null, tmp, haloPaint);
        }

    }

    private static final float HALO = 64;                 // how far the light reaches, dp
    private final Paint haloPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private Bitmap haloBmp;
    private int haloColor, haloW, haloH;

    /** The blurred light, at a quarter of the size: a blur that wide loses nothing by it. */
    private Bitmap halo(int w, int h, int color) {
        if (haloBmp != null && haloColor == color && haloW == w && haloH == h) return haloBmp;
        float r = home.dp(HALO), q = 0.25f;
        Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round((w + 2 * r) * q)),
                Math.max(1, Math.round((h + 2 * r) * q)), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(q, q);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(withAlpha(color, 105));
        p.setMaskFilter(new BlurMaskFilter(r * 0.9f, BlurMaskFilter.Blur.NORMAL));
        c.drawRoundRect(new RectF(r, r, r + w, r + h), radius, radius, p);
        haloBmp = b;
        haloColor = color;
        haloW = w;
        haloH = h;
        return b;
    }

    private void drawBanner(Canvas c, int w, int h) {
        Bitmap b = app.art;
        art.setAlpha(255);
        if (shaded != b) {
            BitmapShader s = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float scale = Math.max(w / (float) b.getWidth(), h / (float) b.getHeight());
            Matrix m = new Matrix();
            m.setScale(scale, scale);
            m.postTranslate((w - b.getWidth() * scale) / 2f, (h - b.getHeight() * scale) / 2f);
            s.setLocalMatrix(m);
            art.setShader(s);
            shaded = b;
        }
        c.drawRoundRect(rect, radius, radius, art);
    }

    /** Apps without a TV banner: their icon, large, on a soft light in the icon's own colour. */
    private void drawIconCard(Canvas c, int w, int h) {
        if (cardShader == null) {
            int base = app.color != 0 ? app.color : 0xFF5A5A62;
            cardShader = new RadialGradient(w / 2f, h * 0.35f, w * 0.75f,
                    new int[] {mix(base, 0xFF1C1C1F, 0.45f), mix(base, 0xFF101012, 0.82f)},
                    null, Shader.TileMode.CLAMP);
        }
        fill.setColor(Color.BLACK);        // resets the alpha the glow left behind
        fill.setShader(cardShader);
        c.drawRoundRect(rect, radius, radius, fill);
        fill.setShader(null);
        line.setStrokeWidth(home.dp(1));
        line.setColor(0x14FFFFFF);
        tmp.set(rect);
        tmp.inset(home.dp(0.5f), home.dp(0.5f));
        c.drawRoundRect(tmp, radius, radius, line);
        if (app.art != null) {
            float size = h * 0.58f;
            tmp.set(w / 2f - size / 2, h / 2f - size / 2, w / 2f + size / 2, h / 2f + size / 2);
            c.drawBitmap(app.art, null, tmp, art);
        }
    }

    /**
     * A folder: a dark card in the colour of its first app, with its first four apps as small
     * rounded previews in a 2×2 grid, like folders on a phone.
     */
    private void drawFolderCard(Canvas c, int w, int h) {
        drawIconCard(c, w, h);                                       // the card, without art (app.art is null)
        float pad = h * 0.13f, gap = h * 0.07f;
        float cw = (w - 2 * pad - gap) / 2f, ch = (h - 2 * pad - gap) / 2f, r = home.dp(4);
        for (int i = 0; i < Math.min(4, folder.size()); i++) {
            App a = folder.get(i);
            float x = pad + (i % 2) * (cw + gap), y = pad + (i / 2) * (ch + gap);
            tmp.set(x, y, x + cw, y + ch);
            int save = c.save();
            clip.reset();
            clip.addRoundRect(tmp, r, r, android.graphics.Path.Direction.CW);
            c.clipPath(clip);
            fill.setShader(null);
            fill.setColor(a.color != 0 ? mix(a.color, 0xFF000000, 0.35f) : 0xFF3A3A40);
            c.drawRect(tmp, fill);
            if (a.art != null) {
                float bw = a.art.getWidth(), bh = a.art.getHeight();
                float scale = a.banner ? Math.max(cw / bw, ch / bh) : ch * 0.8f / bh;
                float dw = bw * scale, dh = bh * scale;
                tmp.set(x + (cw - dw) / 2, y + (ch - dh) / 2, x + (cw + dw) / 2, y + (ch + dh) / 2);
                c.drawBitmap(a.art, null, tmp, art);
            }
            c.restoreToCount(save);
        }
    }

    private final android.graphics.Path clip = new android.graphics.Path();

    /** A folder card takes the colour (and ambient picture) of its first app that has one. */
    void folderArtChanged() {
        if (folder == null) return;
        for (App a : folder) {
            if (a.color == 0) continue;
            if (app.color != a.color) {
                app.color = a.color;
                app.blur = a.blur;
                cardShader = null;
            }
            break;
        }
        invalidate();
    }

    static int withAlpha(int color, int alpha) {
        return (Math.max(0, Math.min(255, alpha)) << 24) | (color & 0xFFFFFF);
    }

    static int mix(int a, int b, float t) {
        int r = (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return Color.rgb(r, g, bl);
    }
}
