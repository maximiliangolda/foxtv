package app.foxtv.home;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;

/** One launchable app. The pictures are filled in later by {@link Art}. */
final class App {
    final String pkg;
    String label;
    ComponentName component;
    ActivityInfo info;
    boolean leanback;

    /** Banner (16:9) or icon (square), drawn at tile resolution. */
    Bitmap art;
    boolean banner;
    /** A tiny pre-blurred copy of the banner for the ambient backdrop, or null. */
    Bitmap blur;
    /** Dominant colour of the artwork, 0 when the artwork is grey. */
    int color;
    boolean loading;

    App(String pkg) {
        this.pkg = pkg;
    }

    Intent launchIntent() {
        return new Intent(Intent.ACTION_MAIN)
                .addCategory(leanback ? Intent.CATEGORY_LEANBACK_LAUNCHER : Intent.CATEGORY_LAUNCHER)
                .setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }
}
