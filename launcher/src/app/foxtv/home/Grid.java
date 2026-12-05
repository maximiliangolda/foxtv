package app.foxtv.home;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Fixed-size cells that wrap to as many columns as fit; vgap leaves room for the focus label. */
final class Grid extends ViewGroup {
    private final int cw, ch, gap, vgap;
    private int cols = 1;
    /** Centre the cells in the available width (the keyboard); the app grid stays left-aligned. */
    boolean center;

    Grid(Context c, int cellW, int cellH, int gap, int vgap) {
        super(c);
        cw = cellW;
        ch = cellH;
        this.gap = gap;
        this.vgap = vgap;
        setClipChildren(false);
        setClipToPadding(false);
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int width = MeasureSpec.getSize(wSpec);
        int avail = width - getPaddingLeft() - getPaddingRight();
        cols = Math.max(1, (avail + gap) / (cw + gap));
        int n = getChildCount(), rows = (n + cols - 1) / cols;
        int exactW = MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY);
        int exactH = MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY);
        for (int i = 0; i < n; i++) getChildAt(i).measure(exactW, exactH);
        int height = getPaddingTop() + getPaddingBottom() + rows * ch + Math.max(0, rows - 1) * vgap;
        setMeasuredDimension(width, height);
    }

    /** Faded (depth()), the grid must not be cut to its bounds: the focused card's glow spills out. */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    @Override
    protected void dispatchDraw(android.graphics.Canvas c) {
        Tile.drawGlows(this, c);                         // the focused card's light, behind all cards
        super.dispatchDraw(c);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int offset = 0;
        if (center) {
            int avail = getWidth() - getPaddingLeft() - getPaddingRight();
            offset = Math.max(0, (avail - (cols * cw + (cols - 1) * gap)) / 2);
        }
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            int x = getPaddingLeft() + offset + (i % cols) * (cw + gap);
            int y = getPaddingTop() + (i / cols) * (ch + vgap);
            v.layout(x, y, x + cw, y + ch);
        }
    }
}
