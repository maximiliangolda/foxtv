package app.foxtv.home;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * A menu card that floats over the right side of the home screen, as on tvOS. A single white
 * highlight glides from row to row instead of each row switching on and off.
 */
final class Sheet extends FrameLayout {
    static final class Row {
        final String label;
        final Runnable ok;
        final Supplier<String> value;
        final IntConsumer step;
        boolean info, data, faint;
        int icon;
        String detail;

        /**
         * A fact to read (the forecast): symbol, label, a detail in its own column and the value on
         * the right, so details and values line up from row to row. OK does nothing.
         */
        static Row data(int icon, String label, String detail, String value) {
            Row r = new Row(label, null, () -> value, null);
            r.data = true;
            r.icon = icon;
            r.detail = detail;
            return r;
        }

        /** Shown pale: a placeholder until the real value comes. */
        Row faint() {
            faint = true;
            return this;
        }

        /** A line of text to read, e.g. a step of an instruction; OK does nothing. */
        static Row info(String text) {
            Row r = new Row(text, null, null, null);
            r.info = true;
            return r;
        }

        /** An action with a short value on the right, e.g. "Wetter   Hamburg". */
        static Row link(String label, String value, Runnable ok) {
            return new Row(label, ok, () -> value, null);
        }

        /** An action: OK runs it and closes the menu. */
        Row(String label, Runnable ok) {
            this(label, ok, null, null);
        }

        /** A setting: ◀ ▶ (or OK) step through its values, shown on the right. */
        Row(String label, Supplier<String> value, IntConsumer step) {
            this(label, null, value, step);
        }

        private Row(String label, Runnable ok, Supplier<String> value, IntConsumer step) {
            this.label = label;
            this.ok = ok;
            this.value = value;
            this.step = step;
        }
    }

    private static final int TEXT = 0xE6FFFFFF, TEXT_FOCUSED = 0xFF0A0A0C;
    private static final int VALUE = 0x8CFFFFFF, VALUE_FOCUSED = 0xA60A0A0C;

    private final Home home;
    private final View scrim, highlight;
    private final Glass glass;
    private final LinearLayout panel, list;
    private final TextView title, hint;
    private final int width, margin;
    private boolean open, placed;
    private View restore;

    Sheet(Home h) {
        super(h);
        home = h;
        setVisibility(GONE);
        width = h.px(400);
        margin = h.px(32);

        scrim = new View(h);
        scrim.setBackgroundColor(0x73000000);
        addView(scrim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // The card: as tall as its rows, never taller than the screen minus the margins.
        panel = new LinearLayout(h) {
            @Override
            protected void onMeasure(int w, int hSpec) {
                int max = ((View) getParent()).getHeight() - 2 * margin;
                if (max > 0) hSpec = MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST);
                super.onMeasure(w, hSpec);
            }
        };
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(h.px(22), h.px(30), h.px(22), h.px(22));
        glass = new Glass(panel, h.dp(30), Math.max(1, h.px(1)));
        panel.setBackground(glass);
        panel.setElevation(h.dp(36));
        panel.setClipToOutline(true);

        title = Ui.style(new TextView(h), Ui.display, 26, 0xFFFFFFFF);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(h.px(14), 0, h.px(14), 0);
        hint = Ui.style(new TextView(h), Ui.text, 14, 0x8CFFFFFF);
        hint.setPadding(h.px(14), h.px(8), h.px(14), h.px(18));

        ScrollView sv = new ScrollView(h);
        sv.setVerticalScrollBarEnabled(false);
        // More below (or above) than fits: the edge fades out, so the next entry shows half,
        // softly, and the list reads as one that goes on.
        sv.setVerticalFadingEdgeEnabled(true);
        sv.setFadingEdgeLength(h.px(64));
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        sv.setClipToPadding(false);
        FrameLayout body = new FrameLayout(h);
        highlight = new View(h);
        GradientDrawable hl = new GradientDrawable();
        hl.setColor(0xFFF2F2F7);
        hl.setCornerRadius(h.dp(14));
        highlight.setBackground(hl);
        highlight.setElevation(h.dp(6));
        body.addView(highlight, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0));
        list = new LinearLayout(h);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);          // a focused key may grow past the edge of the keys
        list.setElevation(h.dp(7));
        body.addView(list);
        sv.addView(body);
        panel.addView(title);
        panel.addView(hint);
        panel.addView(sv, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        LayoutParams lp = new LayoutParams(width, LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        lp.setMargins(margin, margin, margin, margin);
        addView(panel, lp);
    }

    /** Captures the screen behind the menu anew (after the background changed). */
    void frost() {
        if (getParent() instanceof android.view.ViewGroup) glass.capture((android.view.ViewGroup) getParent(), this);
    }

    /** The heading of the menu now shown (to update it only while it is still the same menu). */
    String heading() {
        return title.getText().toString();
    }

    boolean isOpen() {
        return open;
    }

    /** Where the Back key leads from the menu now showing; null closes it. Reset by open(). */
    private Runnable back;

    void back(Runnable parent) {
        back = parent;
    }

    /** Back key: one level up in a submenu, otherwise close. */
    void goBack() {
        Runnable r = back;
        if (r != null) r.run();
        else close();
    }

    void open(String heading, String sub, List<Row> rows) {
        place(Gravity.END | Gravity.CENTER_VERTICAL);
        wide(false);
        back = null;
        title.setPadding(title.getPaddingLeft(), 0, title.getPaddingRight(), 0);
        title.setText(L.s(heading));
        hint.setText(L.s(sub));
        hint.setVisibility(sub == null ? GONE : VISIBLE);
        // Without a subtitle the title keeps the same distance to the first row.
        if (sub == null) title.setPadding(title.getPaddingLeft(), 0, title.getPaddingRight(), hint.getPaddingBottom());
        fill(rows);
        placed = false;
        if (!open) {
            open = true;
            frost();
            home.recede(true);
            restore = home.getCurrentFocus();
            home.lockContent(true);
            setVisibility(VISIBLE);
            panel.animate().cancel();
            scrim.animate().cancel();
            panel.setPivotX(width);
            panel.setAlpha(0);
            panel.setTranslationX(home.dp(56));
            panel.setScaleX(0.94f);
            panel.setScaleY(0.94f);
            panel.animate().alpha(1).translationX(0).scaleX(1).scaleY(1).setDuration(360)
                    .setInterpolator(new DecelerateInterpolator(2.6f)).withLayer().start();
            scrim.setAlpha(0);
            scrim.animate().alpha(1).setDuration(300).start();
        } else {
            // A second menu from the first (e.g. hidden apps): the rows fade in place.
            list.setAlpha(0);
            list.animate().alpha(1).setDuration(220).start();
        }
        highlight.setAlpha(0);
        for (int i = 0; i < list.getChildCount(); i++) {
            if (list.getChildAt(i).isFocusable()) {
                list.getChildAt(i).requestFocus();
                break;
            }
        }
    }

    private void fill(List<Row> rows) {
        list.removeAllViews();
        // One spacing rhythm: buttons sit 2 dp apart, a block of notes keeps 14 dp to buttons.
        for (int i = 0; i < rows.size(); i++) {
            View v = rowView(rows.get(i));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            boolean info = rows.get(i).info || rows.get(i).data, prevInfo = i > 0 && (rows.get(i - 1).info || rows.get(i - 1).data);
            lp.topMargin = i == 0 ? 0 : info != prevInfo ? home.px(14) : home.px(2);
            list.addView(v, lp);
        }
    }

    /**
     * New rows for the menu that is open (data arrived later), without fading and with the focus
     * on the same row as before, so nothing jumps under the user's thumb.
     */
    void refill(List<Row> rows) {
        if (!open) return;
        int at = -1;
        for (int i = 0; i < list.getChildCount(); i++) if (list.getChildAt(i).hasFocus()) at = i;
        fill(rows);
        placed = false;
        View target = at >= 0 && at < list.getChildCount() && list.getChildAt(at).isFocusable() ? list.getChildAt(at) : null;
        for (int i = 0; target == null && i < list.getChildCount(); i++) {
            if (list.getChildAt(i).isFocusable()) target = list.getChildAt(i);
        }
        if (target != null) target.requestFocus();
    }

    /** Text entry with FoxTV's own keyboard; done gets the text when confirmed. */
    void input(String heading, String sub, String initial, final Consumer<String> done) {
        keyboard(heading, sub, initial, done, null);
    }

    private static final String[] KEYS_DE = {"QWERTZUIOP", "ASDFGHJKLÖ", "YXCVBNMÄÜß", "1234567890"};
    private static final String[] KEYS_EN = {"QWERTYUIOP", "ASDFGHJKL'", "ZXCVBNM&,!", "1234567890"};

    /**
     * FoxTV's own on-screen keyboard, in the style of the menus. Fire TV's keyboard swallows the
     * Back key and reopens itself on a focused text field, so FoxTV keeps typing in its own hands:
     * Back always leaves, and live (optional) shows results while typing, below the keys.
     */
    void keyboard(String heading, String sub, String initial, final Consumer<String> done,
            final java.util.function.Function<String, List<Row>> live) {
        open(heading, null, new java.util.ArrayList<Row>());
        wide(true);
        title.setPadding(title.getPaddingLeft(), 0, title.getPaddingRight(), home.px(16));
        final StringBuilder text = new StringBuilder(initial == null ? "" : initial);
        final String hintText = L.s(sub == null ? "" : sub);

        final TextView field = Ui.style(new TextView(home), Ui.medium, 20, 0xFFFFFFFF);
        field.setSingleLine();
        field.setEllipsize(TextUtils.TruncateAt.START);
        field.setPadding(home.px(16), home.px(12), home.px(16), home.px(12));
        GradientDrawable fieldBg = new GradientDrawable();
        fieldBg.setColor(0x14FFFFFF);
        fieldBg.setCornerRadius(home.dp(14));
        field.setBackground(fieldBg);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        flp.bottomMargin = home.px(16);
        list.addView(field, flp);

        final LinearLayout results = new LinearLayout(home);
        results.setOrientation(LinearLayout.VERTICAL);
        final Runnable refresh = () -> {
            boolean empty = text.length() == 0;
            field.setText(empty ? hintText : text + "▏");
            field.setTextColor(empty ? 0x66FFFFFF : 0xFFFFFFFF);
            if (live == null) return;
            results.removeAllViews();
            for (Row r : live.apply(text.toString().trim())) results.addView(resultView(r));
        };

        Grid keys = new Grid(home, home.px(38), home.px(38), home.px(6), home.px(5));
        keys.center = true;
        for (String rowKeys : L.en ? KEYS_EN : KEYS_DE) {
            for (int i = 0; i < rowKeys.length(); i++) {
                final char ch = rowKeys.charAt(i);
                keys.addView(key(String.valueOf(ch), 0, () -> {
                    boolean wordStart = text.length() == 0 || text.charAt(text.length() - 1) == ' ';
                    text.append(wordStart ? ch : Character.toLowerCase(ch));
                    refresh.run();
                }));
            }
        }
        keys.addView(key(".", 0, () -> { text.append('.'); refresh.run(); }));
        keys.addView(key("-", 0, () -> { text.append('-'); refresh.run(); }));
        keys.addView(key(null, R.drawable.ic_key_space, () -> {
            if (text.length() > 0 && text.charAt(text.length() - 1) != ' ') text.append(' ');
            refresh.run();
        }));
        keys.addView(key(null, R.drawable.ic_key_delete, () -> {
            if (text.length() > 0) text.setLength(text.length() - 1);
            refresh.run();
        }));
        keys.addView(key(null, R.drawable.ic_key_done, () -> {
            String t = text.toString().trim();
            if (!t.isEmpty()) done.accept(t);
        }));
        list.addView(keys, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rlp.topMargin = home.px(12);
        list.addView(results, rlp);

        refresh.run();
        highlight.setAlpha(0);
        keys.getChildAt(0).requestFocus();
    }

    /** One key: a letter, or an icon (space, delete, done). White when focused, like the rows. */
    private View key(String label, int icon, final Runnable action) {
        final View v;
        final TextView t;
        final android.widget.ImageView iv;
        if (label != null) {
            t = Ui.style(new TextView(home), Ui.medium, 17, 0xE6FFFFFF);
            t.setText(label);
            t.setGravity(Gravity.CENTER);
            v = t;
            iv = null;
        } else {
            iv = new android.widget.ImageView(home);
            iv.setImageResource(icon);
            iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
            iv.setPadding(home.px(10), home.px(10), home.px(10), home.px(10));
            iv.setColorFilter(0xE6FFFFFF);
            v = iv;
            t = null;
        }
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(home.dp(10));
        bg.setColor(0x1AFFFFFF);
        v.setBackground(bg);
        v.setFocusable(true);
        v.setClickable(true);
        v.setOnFocusChangeListener((x, f) -> {
            bg.setColor(f ? 0xFFF5F5F7 : 0x1AFFFFFF);
            int fg = f ? 0xFF0A0A0C : 0xE6FFFFFF;
            if (t != null) t.setTextColor(fg);
            if (iv != null) iv.setColorFilter(fg);
            // Grows a little and lies above its neighbours, without a shadow.
            v.animate().scaleX(f ? 1.14f : 1f).scaleY(f ? 1.14f : 1f).translationZ(f ? home.dp(2) : 0)
                    .setDuration(140).start();
        });
        v.setOutlineProvider(null);
        v.setOnClickListener(x -> action.run());
        return v;
    }

    /** A live result under the keyboard: OK runs it. */
    private View resultView(final Row r) {
        final TextView v = Ui.style(new TextView(home), Ui.medium, 17, 0xE6FFFFFF);
        v.setText(L.s(r.label));
        v.setSingleLine();
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setPadding(home.px(16), home.px(13), home.px(16), home.px(13));
        if (r.info) {
            v.setTextColor(0x8CFFFFFF);
            return v;
        }
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(home.dp(12));
        bg.setColor(0);
        v.setBackground(bg);
        v.setFocusable(true);
        v.setClickable(true);
        v.setOnFocusChangeListener((x, f) -> {
            bg.setColor(f ? 0xFFF5F5F7 : 0);
            v.setTextColor(f ? 0xFF0A0A0C : 0xE6FFFFFF);
        });
        v.setOnClickListener(x -> {
            close();
            if (r.ok != null) r.ok.run();
        });
        return v;
    }

    /** The keyboard needs a wider card: ten keys in a row. */
    private void wide(boolean on) {
        LayoutParams lp = (LayoutParams) panel.getLayoutParams();
        int w = on ? home.px(520) : width;
        if (lp.width == w) return;
        lp.width = w;
        panel.setLayoutParams(lp);
        panel.setPivotX(w);
    }

    private void place(int gravity) {
        LayoutParams lp = (LayoutParams) panel.getLayoutParams();
        if (lp.gravity == gravity) return;
        lp.gravity = gravity;
        panel.setLayoutParams(lp);
    }

    void close() {
        if (!open) return;
        open = false;
        home.recede(false);
        home.lockContent(false);
        if (restore == null || !restore.isAttachedToWindow() || !restore.requestFocus()) home.focusFirst();
        panel.animate().cancel();
        panel.animate().alpha(0).translationX(home.dp(36)).scaleX(0.97f).scaleY(0.97f).setDuration(200)
                .setInterpolator(new AccelerateInterpolator(1.6f)).withLayer()
                .withEndAction(() -> {
                    if (!open) setVisibility(GONE);
                }).start();
        scrim.animate().cancel();
        scrim.animate().alpha(0).setDuration(220).start();
    }

    /** Glides the highlight to a row; the first placement after opening is instant. */
    private void moveHighlight(View row) {
        Runnable go = () -> {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) highlight.getLayoutParams();
            if (lp.height != row.getHeight()) {
                lp.height = row.getHeight();
                highlight.setLayoutParams(lp);
            }
            float y = list.getTop() + row.getTop();
            highlight.animate().cancel();
            if (!placed || highlight.getAlpha() < 0.5f) {
                placed = true;
                highlight.setTranslationY(y);
                highlight.setScaleX(0.96f);
                highlight.animate().alpha(1).scaleX(1).setDuration(180).start();
            } else {
                highlight.animate().translationY(y).setDuration(240)
                        .setInterpolator(new DecelerateInterpolator(2.2f)).start();
            }
        };
        if (row.getHeight() == 0) row.post(go);
        else go.run();
    }

    private View rowView(final Row row) {
        final LinearLayout v = new LinearLayout(home);
        v.setOrientation(LinearLayout.HORIZONTAL);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setPadding(home.px(16), home.px(15), home.px(16), home.px(15));
        v.setFocusable(true);
        v.setClickable(true);

        final TextView label = Ui.style(new TextView(home), Ui.medium, 17, TEXT);
        label.setText(L.s(row.label));
        if (row.info) {
            // Plain text, not a button: grey, smaller, and the highlight skips it.
            label.setTextSize(15);
            label.setTextColor(0x8CFFFFFF);
            label.setLineSpacing(0, 1.15f);
            v.setFocusable(false);
            v.setClickable(false);
            v.setPadding(home.px(16), home.px(4), home.px(16), home.px(4));
            v.addView(label, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            return v;
        } else if (row.data) {
            // A line of the forecast: symbol, label, value, all readable; nothing to press.
            v.setFocusable(false);
            v.setClickable(false);
            v.setPadding(home.px(16), home.px(9), home.px(16), home.px(9));
            if (row.icon != 0) {
                android.widget.ImageView iv = new android.widget.ImageView(home);
                iv.setImageResource(row.icon);
                iv.setColorFilter(0xE6FFFFFF);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(home.px(22), home.px(22));
                ilp.rightMargin = home.px(14);
                v.addView(iv, ilp);
            }
            label.setSingleLine();
            v.addView(label, new LinearLayout.LayoutParams(home.px(112), LayoutParams.WRAP_CONTENT));
            TextView detail = Ui.style(new TextView(home), Ui.text, 16, VALUE);
            detail.setSingleLine();
            detail.setEllipsize(TextUtils.TruncateAt.END);
            detail.setText(row.detail == null ? "" : L.s(row.detail));
            v.addView(detail, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            TextView val = Ui.style(new TextView(home), Ui.medium, 17, 0xE6FFFFFF);
            val.setSingleLine();
            val.setText(L.s(row.value.get()));
            v.addView(val);
            if (row.faint) v.setAlpha(0.35f);
            return v;
        } else {
            label.setSingleLine();
            label.setEllipsize(TextUtils.TruncateAt.END);
        }
        final TextView value = Ui.style(new TextView(home), Ui.text, 16, VALUE);
        value.setSingleLine();
        v.addView(label, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        v.addView(value);

        final Runnable text = () -> {
            if (row.value == null) return;
            boolean arrows = row.step != null && v.isFocused();
            String val = L.s(row.value.get());
            value.setText(arrows ? "‹  " + val + "  ›" : val);
        };
        text.run();
        final ValueAnimator[] fade = new ValueAnimator[1];
        v.setOnFocusChangeListener((x, f) -> {
            if (f) moveHighlight(v);
            text.run();
            if (fade[0] != null) fade[0].cancel();
            final ArgbEvaluator argb = new ArgbEvaluator();
            final float from = f ? 0 : 1, to = f ? 1 : 0;
            fade[0] = ValueAnimator.ofFloat(from, to);
            fade[0].setDuration(f ? 200 : 140);
            fade[0].addUpdateListener(a -> {
                float t = (Float) a.getAnimatedValue();
                label.setTextColor((Integer) argb.evaluate(t, TEXT, TEXT_FOCUSED));
                value.setTextColor((Integer) argb.evaluate(t, VALUE, VALUE_FOCUSED));
            });
            fade[0].start();
        });
        v.setOnClickListener(x -> {
            if (row.ok != null) {
                close();
                row.ok.run();
            } else if (row.step != null) {
                row.step.accept(1);
                text.run();
                pulse(value);
            }
        });
        v.setOnKeyListener((x, code, e) -> {
            if (row.step == null || e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                row.step.accept(code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                text.run();
                pulse(value);
                return true;
            }
            return false;
        });
        return v;
    }

    /** A small bounce on a value that just changed. */
    private static void pulse(View v) {
        v.animate().cancel();
        v.setScaleX(0.9f);
        v.setScaleY(0.9f);
        v.setAlpha(0.4f);
        v.animate().scaleX(1).scaleY(1).alpha(1).setDuration(220).setInterpolator(new DecelerateInterpolator(2)).start();
    }
}
