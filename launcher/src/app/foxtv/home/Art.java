package app.foxtv.home;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Loads banners and icons off the main thread, with their colour and a blurred backdrop. */
final class Art {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int BANNER_W = 400, BANNER_H = 225, ICON = 192;
    /** Small enough that no letter or logo survives the blur: only the artwork's colours remain. */
    private static final int BLUR_W = 24, BLUR_H = 14;

    private Art() {}

    static void load(Context c, final App a, final Consumer<App> done) {
        if (a.art != null || a.loading || a.info == null) return;
        a.loading = true;
        final Context app = c.getApplicationContext();
        final ActivityInfo info = a.info;
        WORKER.execute(() -> {
            PackageManager pm = app.getPackageManager();
            Bitmap art = null, blur = null;
            boolean banner = false;
            int color = 0;
            try {
                Drawable d = info.loadBanner(pm);
                if (d == null) d = info.applicationInfo.loadBanner(pm);
                banner = d != null;
                if (d == null) d = sharpIcon(pm, info);
                if (d == null) d = info.loadIcon(pm);
                int w = banner ? BANNER_W : ICON, h = banner ? BANNER_H : ICON;
                art = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(art);
                d.setBounds(0, 0, w, h);
                d.draw(cv);
                color = dominant(art);
                if (banner) blur = blur(Bitmap.createScaledBitmap(art, BLUR_W, BLUR_H, true));
            } catch (RuntimeException | OutOfMemoryError e) {
                art = null;
            }
            final Bitmap fArt = art, fBlur = blur;
            final boolean fBanner = banner;
            final int fColor = color;
            MAIN.post(() -> {
                a.loading = false;
                a.art = fArt;
                a.blur = fBlur;
                a.banner = fBanner;
                a.color = fColor;
                done.accept(a);
            });
        });
    }

    /** The app's icon at the highest density it ships, so it stays sharp on a large tile. */
    private static Drawable sharpIcon(PackageManager pm, ActivityInfo info) {
        int res = info.getIconResource();
        if (res == 0) return null;
        try {
            Resources r = pm.getResourcesForApplication(info.applicationInfo);
            return r.getDrawableForDensity(res, DisplayMetrics.DENSITY_XXXHIGH, null);
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException e) {
            return null;
        }
    }

    /** A saturated, mid-bright colour that represents the picture, or 0 for grey artwork. */
    static int dominant(Bitmap b) {
        Bitmap s = Bitmap.createScaledBitmap(b, 16, 9, true);
        int[] px = new int[16 * 9];
        s.getPixels(px, 0, 16, 0, 0, 16, 9);
        float[] hsv = new float[3];
        double r = 0, g = 0, bl = 0, wsum = 0, sat = 0, n = 0;
        for (int p : px) {
            if (Color.alpha(p) < 128) continue;
            Color.colorToHSV(p, hsv);
            double w = hsv[1] * hsv[2] + 0.04;
            r += Color.red(p) * w;
            g += Color.green(p) * w;
            bl += Color.blue(p) * w;
            wsum += w;
            sat += hsv[1] * hsv[2];
            n++;
        }
        if (n == 0 || sat / n < 0.035) return 0;
        Color.colorToHSV(Color.rgb((int) (r / wsum), (int) (g / wsum), (int) (bl / wsum)), hsv);
        hsv[1] = Math.min(0.9f, hsv[1] * 1.3f);
        hsv[2] = Math.max(0.5f, Math.min(0.85f, hsv[2]));
        return Color.HSVToColor(hsv);
    }

    /** Three box-blur passes over a tiny bitmap: close to a gaussian, and nearly free. */
    static Bitmap blur(Bitmap src) {
        Bitmap b = src.isMutable() ? src : src.copy(Bitmap.Config.ARGB_8888, true);
        int w = b.getWidth(), h = b.getHeight();
        int[] a = new int[w * h], t = new int[w * h];
        b.getPixels(a, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 3; pass++) {
            box(a, t, w, h, 2, true);
            box(t, a, w, h, 2, false);
        }
        // Keep the backdrop deep on an OLED: bright artwork (white banners) is pulled down to a
        // dim, slightly more saturated wash, dark artwork stays as it is.
        float[] hsv = new float[3];
        for (int i = 0; i < a.length; i++) {
            Color.colorToHSV(a[i], hsv);
            hsv[1] = Math.min(1f, hsv[1] * 1.35f);
            hsv[2] = Math.min(hsv[2], 0.12f + hsv[2] * 0.38f);
            a[i] = Color.HSVToColor(hsv);
        }
        b.setPixels(a, 0, w, 0, 0, w, h);
        // Upscale here, with a smoothing pass, so the backdrop shows no blocks even where the
        // renderer stretches it without filtering.
        Bitmap big = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(b, w * 2, h * 2, true), w * 4, h * 4, true);
        int bw = w * 4, bh = h * 4;
        int[] p = new int[bw * bh], q = new int[bw * bh];
        big.getPixels(p, 0, bw, 0, 0, bw, bh);
        for (int pass = 0; pass < 2; pass++) {
            box(p, q, bw, bh, 3, true);
            box(q, p, bw, bh, 3, false);
        }
        Bitmap out = big.isMutable() ? big : big.copy(Bitmap.Config.ARGB_8888, true);
        out.setPixels(p, 0, bw, 0, 0, bw, bh);
        return out;
    }

    private static void box(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int len = horizontal ? w : h, lines = horizontal ? h : w;
        for (int l = 0; l < lines; l++) {
            for (int i = 0; i < len; i++) {
                int sr = 0, sg = 0, sb = 0, cnt = 0;
                for (int k = -r; k <= r; k++) {
                    int j = Math.max(0, Math.min(len - 1, i + k));
                    int p = horizontal ? in[l * w + j] : in[j * w + l];
                    sr += (p >> 16) & 0xff;
                    sg += (p >> 8) & 0xff;
                    sb += p & 0xff;
                    cnt++;
                }
                int idx = horizontal ? l * w + i : i * w + l;
                out[idx] = 0xff000000 | ((sr / cnt) << 16) | ((sg / cnt) << 8) | (sb / cnt);
            }
        }
    }
}
