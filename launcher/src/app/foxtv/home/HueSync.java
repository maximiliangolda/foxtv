package app.foxtv.home;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * "Licht folgt Bild": the lamps of a Hue entertainment area take the colours at their place on the
 * screen, 25 times a second, over the Hue Entertainment API (DTLS, see {@link Dtls}).
 *
 * The screen is read with Android's screen capture at 64x36 pixels; only the averaged colours of
 * each lamp's region leave the device, and only to the bridge. Apps with copy protection (Netflix,
 * Prime Video, Disney+ …) show up black in any capture: their lamps then go dark, like a cinema.
 */
final class HueSync {
    private static final int W = 64, H = 36, FPS = 25;
    private static int grantCode;
    private static Intent grant;
    private static MediaProjection projection;
    private static Thread worker;
    /** The newest stream's own on-switch; an older worker only ever sees its own. */
    private static java.util.concurrent.atomic.AtomicBoolean current;

    private HueSync() {}

    /** The user's (or foxtv.sh's) permission to capture the screen, from Home. */
    static void granted(int code, Intent data) {
        grantCode = code;
        grant = data;
    }

    static boolean hasGrant() {
        return projection != null || grant != null;
    }

    static synchronized boolean active() {
        return current != null && current.get();
    }

    /** Starts streaming in the background; returns at once. */
    static synchronized void start(final Context c) {
        if (active()) return;
        if (!hasGrant()) {
            Log.w("foxtv", "Licht folgt Bild: no screen capture permission yet");
            return;
        }
        final java.util.concurrent.atomic.AtomicBoolean on = new java.util.concurrent.atomic.AtomicBoolean(true);
        current = on;
        final Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                stream(app, on);
            } catch (Exception e) {
                Log.w("foxtv", "Licht folgt Bild stopped: " + e);
            } finally {
                on.set(false);
            }
        }, "foxtv-sync");
        worker = t;
        t.start();
    }

    /** Stops streaming and waits (briefly) until the bridge was told; call off the main thread. */
    static void stopAndWait() {
        Thread t;
        synchronized (HueSync.class) {
            if (current != null) current.set(false);
            t = worker;
        }
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(3000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (HueSync.class) {
            if (worker == t) worker = null;
        }
    }

    /** True while no newer stream has started since on's (an old one must not stop the area then). */
    private static synchronized boolean newest(java.util.concurrent.atomic.AtomicBoolean on) {
        return current == on || current == null || !current.get();
    }

    // ---------------------------------------------------------------- the stream

    private static void stream(Context c, java.util.concurrent.atomic.AtomicBoolean on) throws Exception {
        SharedPreferences p = Hue.prefs(c);
        String ent = p.getString("hue.ent", "");
        String clientKey = p.getString("hue.clientkey", "");
        if (ent.isEmpty() || clientKey.isEmpty()) throw new IllegalStateException("not set up");

        // Where the lamps are: x left/right, z down/up, each -1..1.
        JSONObject conf = new JSONObject(Hue.get(c, "entertainment_configuration/" + ent))
                .getJSONArray("data").getJSONObject(0);
        JSONArray channels = conf.getJSONArray("channels");
        int n = Math.min(20, channels.length());
        int[] ids = new int[n];
        float[][] weights = new float[n][];
        for (int i = 0; i < n; i++) {
            JSONObject ch = channels.getJSONObject(i);
            JSONObject pos = ch.getJSONObject("position");
            ids[i] = ch.getInt("channel_id");
            weights[i] = weights(pos.optDouble("x"), pos.optDouble("z"));
        }

        if (!on.get()) return;
        Hue.put(c, "entertainment_configuration/" + ent, "{\"action\":\"start\"}");
        Dtls dtls = null;
        VirtualDisplay display = null;
        ImageReader reader = null;
        try {
            dtls = new Dtls(Hue.host(c), 2100, p.getString("hue.key", "").getBytes(StandardCharsets.US_ASCII),
                    hex(clientKey));
            if (!on.get()) return;                          // stopped during the handshake
            reader = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2);
            display = projection(c).createVirtualDisplay("FoxTV Licht", W, H, 80,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
            Log.i("foxtv", "Licht folgt Bild: streaming to " + n + " lamps");

            byte[] head = header(ent);
            float[][] smooth = new float[n][3];
            int[] px = new int[W * H];
            int seq = 0;
            long next = SystemClock.uptimeMillis();
            while (on.get()) {
                Image img = reader.acquireLatestImage();
                if (img != null) {
                    read(img, px);
                    img.close();
                }
                byte[] msg = new byte[head.length + 7 * n];
                System.arraycopy(head, 0, msg, 0, head.length);
                msg[11] = (byte) seq++;
                for (int i = 0; i < n; i++) {
                    float[] rgb = average(px, weights[i]);
                    vivid(rgb);
                    int o = head.length + 7 * i;
                    msg[o] = (byte) ids[i];
                    for (int k = 0; k < 3; k++) {
                        // A short glide (about 150 ms) instead of flicker on every cut.
                        smooth[i][k] += (rgb[k] - smooth[i][k]) * 0.3f;
                        int v = Math.round(Math.max(0, Math.min(1, smooth[i][k])) * 65535);
                        msg[o + 1 + 2 * k] = (byte) (v >> 8);
                        msg[o + 2 + 2 * k] = (byte) v;
                    }
                }
                dtls.send(msg);
                next += 1000 / FPS;
                long wait = next - SystemClock.uptimeMillis();
                if (wait > 0) Thread.sleep(wait);
                else next = SystemClock.uptimeMillis();
            }
        } finally {
            if (display != null) display.release();
            if (reader != null) reader.close();
            if (dtls != null) dtls.close();
            try {
                if (newest(on)) Hue.put(c, "entertainment_configuration/" + ent, "{\"action\":\"stop\"}");
            } catch (Exception ignored) {
                // the bridge also ends the stream by itself after 10 s without data
            }
        }
    }

    private static synchronized MediaProjection projection(Context c) {
        if (projection == null) {
            MediaProjectionManager m = (MediaProjectionManager) c.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = m.getMediaProjection(grantCode, grant);
            grant = null;                                   // a grant is good for one projection
            if (projection == null) throw new IllegalStateException("screen capture refused");
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    projection = null;
                    synchronized (HueSync.class) {
                        if (current != null) current.set(false);
                    }
                }
            }, new android.os.Handler(android.os.Looper.getMainLooper()));
        }
        return projection;
    }

    /** "HueStream", version 2.0, sequence, RGB, and the area's id (HueStream v2 format). */
    private static byte[] header(String ent) {
        byte[] h = new byte[16 + 36];
        byte[] magic = "HueStream".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, h, 0, 9);
        h[9] = 2;
        h[10] = 0;
        byte[] id = ent.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(id, 0, h, 16, Math.min(36, id.length));
        return h;
    }

    /** A soft spot around the lamp's place on the screen; lamps far left/right see the edges. */
    private static float[] weights(double x, double z) {
        float cx = (float) ((x + 1) / 2 * (W - 1)), cy = (float) ((1 - (z + 1) / 2) * (H - 1));
        float sigma = W * 0.22f;
        float[] w = new float[W * H];
        float sum = 0;
        for (int y = 0; y < H; y++) {
            for (int xx = 0; xx < W; xx++) {
                float dx = xx - cx, dy = (y - cy) * 1.4f;
                float v = (float) Math.exp(-(dx * dx + dy * dy) / (2 * sigma * sigma));
                w[y * W + xx] = v;
                sum += v;
            }
        }
        for (int i = 0; i < w.length; i++) w[i] /= sum;
        return w;
    }

    private static void read(Image img, int[] px) {
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer b = plane.getBuffer();
        int row = plane.getRowStride(), step = plane.getPixelStride();
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int o = y * row + x * step;
                px[y * W + x] = Color.rgb(b.get(o) & 255, b.get(o + 1) & 255, b.get(o + 2) & 255);
            }
        }
    }

    private static float[] average(int[] px, float[] w) {
        float r = 0, g = 0, bl = 0;
        for (int i = 0; i < px.length; i++) {
            float k = w[i];
            if (k < 1e-5f) continue;
            int c = px[i];
            r += k * ((c >> 16) & 255);
            g += k * ((c >> 8) & 255);
            bl += k * (c & 255);
        }
        return new float[] {r / 255f, g / 255f, bl / 255f};
    }

    /** Colours a little richer than the average, as screen light tends to look washed out. */
    private static void vivid(float[] rgb) {
        float[] hsv = new float[3];
        Color.colorToHSV(Color.rgb(Math.round(rgb[0] * 255), Math.round(rgb[1] * 255), Math.round(rgb[2] * 255)), hsv);
        hsv[1] = Math.min(1, hsv[1] * 1.3f);
        hsv[2] = Math.min(1, hsv[2] * 1.1f);
        int c = Color.HSVToColor(hsv);
        rgb[0] = Color.red(c) / 255f;
        rgb[1] = Color.green(c) / 255f;
        rgb[2] = Color.blue(c) / 255f;
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
