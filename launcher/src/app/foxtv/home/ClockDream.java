package app.foxtv.home;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.service.dreams.DreamService;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextClock;

import java.util.Locale;
import java.util.Random;

/**
 * Screensaver for OLED panels: a dim clock on pure black that moves to a new place every minute,
 * so no pixel is lit in the same spot for long (burn-in). Replaces Amazon's screensaver, which
 * shows promotions.
 */
public final class ClockDream extends DreamService {
    private static final long MOVE_MS = 60_000;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private FrameLayout root;
    private LinearLayout box;
    private final Runnable move = this::move;

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);
        setFullscreen(true);
        setScreenBright(false);
        Ui.init(this);
        L.init(this);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);

        int mode = getSharedPreferences("foxtv", Context.MODE_PRIVATE).getInt("clock", 0);
        TextClock time = new TextClock(this);
        time.setFormat24Hour(mode == 2 ? "h:mm" : "HH:mm");
        time.setFormat12Hour(mode == 1 ? "HH:mm" : "h:mm");
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 84);
        time.setTypeface(Ui.light);
        time.setTextColor(0xB3FFFFFF);
        time.setIncludeFontPadding(false);
        TextClock date = new TextClock(this);
        String p = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM");
        date.setFormat12Hour(p);
        date.setFormat24Hour(p);
        date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        date.setTextColor(0x66FFFFFF);
        date.setTypeface(Ui.medium);
        box.addView(time);
        box.addView(date);
        root.addView(box, new FrameLayout.LayoutParams(-2, -2));
        setContentView(root);
        root.post(this::place);
        handler.postDelayed(move, MOVE_MS);
    }

    @Override
    public void onDetachedFromWindow() {
        handler.removeCallbacks(move);
        super.onDetachedFromWindow();
    }

    private void place() {
        int w = root.getWidth() - box.getWidth(), h = root.getHeight() - box.getHeight();
        box.setTranslationX(w > 0 ? random.nextInt(w) : 0);
        box.setTranslationY(h > 0 ? random.nextInt(h) : 0);
    }

    private void move() {
        box.animate().alpha(0).setDuration(1200).withEndAction(() -> {
            place();
            box.animate().alpha(1).setDuration(1200).start();
        }).start();
        handler.postDelayed(move, MOVE_MS);
    }
}
