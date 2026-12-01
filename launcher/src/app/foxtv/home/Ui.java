package app.foxtv.home;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.widget.TextView;

/** Typography: Inter (SIL OFL, assets/fonts), subset to Latin, with the system font as fallback. */
final class Ui {
    static Typeface text, medium, display, light;

    private Ui() {}

    static void init(Context c) {
        if (text != null) return;
        AssetManager am = c.getAssets();
        text = load(am, "text", Typeface.create("sans-serif", Typeface.NORMAL));
        medium = load(am, "medium", Typeface.create("sans-serif-medium", Typeface.NORMAL));
        display = load(am, "display", Typeface.create("sans-serif-medium", Typeface.NORMAL));
        light = load(am, "light", Typeface.create("sans-serif-light", Typeface.NORMAL));
    }

    private static Typeface load(AssetManager am, String name, Typeface fallback) {
        try {
            return Typeface.createFromAsset(am, "fonts/" + name + ".ttf");
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    static <T extends TextView> T style(T t, Typeface face, float sp, int color) {
        t.setTypeface(face);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }
}
