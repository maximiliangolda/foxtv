package app.foxtv.home;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * A button in the top bar, as on Google TV: an outline icon (Lucide, res/drawable/ic_*.xml) that
 * opens into a white pill with its name when focused.
 */
final class Chip extends View {
    final String name;
    private final Home home;
    private final Drawable icon;
    private float f;
    private ValueAnimator anim;
    private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float textW;

    Chip(Home h, int iconRes, String name, Runnable action) {
        super(h);
        home = h;
        this.name = L.s(name);
        icon = h.getDrawable(iconRes).mutate();
        setFocusable(true);
        setClickable(true);
        setContentDescription(this.name);
        setOnClickListener(v -> action.run());
        text.setTypeface(Ui.medium);
        text.setTextSize(h.dp(15));
        textW = text.measureText(this.name);
    }

    // Focused pill: 14 | icon 22 | 8 | text | 16 dp. Closed: a 40 dp circle around the icon.
    private static final float PAD_L = 14, GAP = 8, PAD_R = 16, ICON = 22, SIZE = 40;

    @Override
    protected void onMeasure(int w, int hSpec) {
        float open = home.dp(PAD_L + ICON + GAP + PAD_R) + textW, closed = home.dp(SIZE);
        setMeasuredDimension(Math.round(closed + f * (open - closed)), home.px(SIZE));
    }

    @Override
    protected void onFocusChanged(boolean gained, int dir, Rect prev) {
        super.onFocusChanged(gained, dir, prev);
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(f, gained ? 1 : 0);
        anim.setDuration(240);
        anim.setInterpolator(new DecelerateInterpolator(2f));
        anim.addUpdateListener(a -> {
            f = (Float) a.getAnimatedValue();
            requestLayout();
            invalidate();
        });
        anim.start();
        if (gained) home.chipFocused(this);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (f > 0.01f) {
            pill.setColor(Tile.withAlpha(0xFFF5F5F7, (int) (255 * f)));
            r.set(0, 0, w, h);
            c.drawRoundRect(r, h / 2, h / 2, pill);
        }
        int size = home.px(ICON), y = Math.round((h - size) / 2f);
        // the icon slides from the centre of the circle to its place at the left of the pill
        int x = Math.round(y + f * (home.dp(PAD_L) - y));
        icon.setBounds(x, y, x + size, y + size);
        icon.setTint(Tile.mix(0xFFE5E5EA, 0xFF0A0A0C, f));
        icon.draw(c);
        if (f > 0.5f) {
            // The label only shows while the pill is wide enough, clipped to it, and fades out
            // in the first half of closing, so it never stands on the dark background.
            c.save();
            c.clipRect(0, 0, w, h);
            text.setColor(Tile.withAlpha(0xFF0A0A0C, (int) (255 * (f - 0.5f) * 2)));
            c.drawText(name, x + size + home.dp(GAP), h / 2 + home.dp(5.5f), text);
            c.restore();
        }
    }
}
