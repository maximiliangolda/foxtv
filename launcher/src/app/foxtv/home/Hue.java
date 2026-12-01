package app.foxtv.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Philips Hue "Kino-Licht": pick a room or zone, recall its scenes, and optionally let the light
 * follow the TV: a scene (or lights off) while an app plays, another one back on the home screen.
 *
 * Talks only to the Hue Bridge in the home network, over its local CLIP v2 API (HTTPS). The
 * bridge is found with mDNS (_hue._tcp), paired with its link button, and its certificate is
 * remembered at pairing time.
 */
final class Hue {
    static final class Item {
        final String id, name, extra;

        Item(String id, String name, String extra) {
            this.id = id;
            this.name = name;
            this.extra = extra;
        }
    }

    static final String[] AUTO_NAMES = {"Aus", "Bei Favoriten", "Bei allen Apps"};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** 0 unknown, 1 home screen in front, 2 an app in front. */
    private static volatile int state;

    private Hue() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("foxtv", Context.MODE_PRIVATE);
    }

    static boolean paired(Context c) {
        return !prefs(c).getString("hue.key", "").isEmpty();
    }

    private static String base(Context c) {
        return "https://" + prefs(c).getString("hue.ip", "") + "/clip/v2/resource/";
    }

    private static String call(Context c, String method, String path, String body) throws Exception {
        SharedPreferences p = prefs(c);
        String[] pin = {p.getString("hue.pin", "")};
        return Net.request(method, base(c) + path, body, p.getString("hue.key", ""), pin);
    }

    // ------------------------------------------------------------ discovery and pairing

    /** Bridges announced on the network within a few seconds (their IP addresses). */
    static void discover(Context c, final Consumer<List<String>> done) {
        final NsdManager nsd = (NsdManager) c.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        final List<String> found = Collections.synchronizedList(new ArrayList<>());
        final NsdManager.DiscoveryListener[] holder = new NsdManager.DiscoveryListener[1];
        holder[0] = new NsdManager.DiscoveryListener() {
            @Override
            public void onServiceFound(NsdServiceInfo info) {
                nsd.resolveService(info, new NsdManager.ResolveListener() {
                    @Override
                    public void onServiceResolved(NsdServiceInfo s) {
                        String ip = s.getHost() == null ? null : s.getHost().getHostAddress();
                        if (ip != null && !found.contains(ip) && !ip.contains(":")) found.add(ip);
                    }

                    @Override
                    public void onResolveFailed(NsdServiceInfo s, int error) {}
                });
            }

            @Override
            public void onServiceLost(NsdServiceInfo info) {}

            @Override
            public void onDiscoveryStarted(String type) {}

            @Override
            public void onDiscoveryStopped(String type) {}

            @Override
            public void onStartDiscoveryFailed(String type, int error) {}

            @Override
            public void onStopDiscoveryFailed(String type, int error) {}
        };
        try {
            nsd.discoverServices("_hue._tcp", NsdManager.PROTOCOL_DNS_SD, holder[0]);
        } catch (RuntimeException e) {
            done.accept(new ArrayList<>());
            return;
        }
        MAIN.postDelayed(() -> {
            try {
                nsd.stopServiceDiscovery(holder[0]);
            } catch (RuntimeException ignored) {
            }
            done.accept(new ArrayList<>(found));
        }, 5000);
    }

    /**
     * Pairs with the bridge at ip. Result: null when paired, "link" while the link button has
     * not been pressed, or an error text.
     */
    static void pair(final Context c, final String ip, Consumer<String> done) {
        Net.async(() -> {
            String[] pin = {""};
            String r = Net.request("POST", "https://" + ip + "/api",
                    "{\"devicetype\":\"foxtv#firetv\",\"generateclientkey\":true}", null, pin);
            JSONObject first = new JSONArray(r).getJSONObject(0);
            if (first.has("success")) {
                String key = first.getJSONObject("success").getString("username");
                prefs(c).edit().putString("hue.ip", ip).putString("hue.key", key)
                        .putString("hue.pin", pin[0]).apply();
                return "";
            }
            int type = first.getJSONObject("error").optInt("type");
            return type == 101 ? "link" : first.getJSONObject("error").optString("description", "Fehler");
        }, r -> done.accept(r == null ? "Bridge nicht erreichbar" : r.isEmpty() ? null : r));
    }

    static void unpair(Context c) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String k : prefs(c).getAll().keySet()) if (k.startsWith("hue.")) e.remove(k);
        e.apply();
    }

    // ------------------------------------------------------------ rooms, scenes, lights

    /** Rooms and zones; extra is the id of their grouped_light, which switches them. */
    static void rooms(final Context c, Consumer<List<Item>> done) {
        Net.async(() -> {
            List<Item> out = new ArrayList<>();
            for (String type : new String[] {"room", "zone"}) {
                JSONArray data = new JSONObject(call(c, "GET", type, null)).getJSONArray("data");
                for (int i = 0; i < data.length(); i++) {
                    JSONObject o = data.getJSONObject(i);
                    String light = null;
                    JSONArray services = o.optJSONArray("services");
                    for (int k = 0; services != null && k < services.length(); k++) {
                        JSONObject s = services.getJSONObject(k);
                        if ("grouped_light".equals(s.optString("rtype"))) light = s.optString("rid");
                    }
                    if (light != null) out.add(new Item(o.getString("id"),
                            o.getJSONObject("metadata").optString("name", type), light));
                }
            }
            return out;
        }, done);
    }

    /** Scenes of a room or zone (by its id). */
    static void scenes(final Context c, final String group, Consumer<List<Item>> done) {
        Net.async(() -> {
            List<Item> out = new ArrayList<>();
            JSONArray data = new JSONObject(call(c, "GET", "scene", null)).getJSONArray("data");
            for (int i = 0; i < data.length(); i++) {
                JSONObject o = data.getJSONObject(i);
                JSONObject g = o.optJSONObject("group");
                if (g != null && group.equals(g.optString("rid"))) {
                    out.add(new Item(o.getString("id"), o.getJSONObject("metadata").optString("name", "Szene"), null));
                }
            }
            Collections.sort(out, (a, b) -> a.name.compareToIgnoreCase(b.name));
            return out;
        }, done);
    }

    static void recall(final Context c, final String scene) {
        Net.async(() -> call(c, "PUT", "scene/" + scene, "{\"recall\":{\"action\":\"active\"}}"), r -> {});
    }

    static void lights(final Context c, final boolean on) {
        final String light = prefs(c).getString("hue.light", "");
        if (light.isEmpty()) return;
        Net.async(() -> call(c, "PUT", "grouped_light/" + light, "{\"on\":{\"on\":" + on + "}}"), r -> {});
    }

    // ------------------------------------------------------------ Kino-Automatik

    /**
     * Called by Guard for every window that comes to the front. Switches the light once when the
     * TV goes from the home screen to an app ("watch" scene) and back ("home" scene).
     */
    private static volatile long quietUntil;

    /** Ignore window changes for a moment (FoxTV briefly starting the AirPlay receiver). */
    static void quietFor(long ms) {
        quietUntil = android.os.SystemClock.uptimeMillis() + ms;
    }

    static void onForeground(final Context c, String pkg) {
        if (android.os.SystemClock.uptimeMillis() < quietUntil) return;
        final SharedPreferences p = prefs(c);
        int mode = p.getInt("hue.auto", 0);
        if (mode == 0 || !paired(c)) return;
        boolean home = pkg.equals(c.getPackageName()) || pkg.equals(Guard.AMAZON);
        boolean watch = !home && counts(p, pkg, mode);
        if (!home && !watch) return;
        int next = home ? 1 : 2;
        if (next == state) return;
        boolean first = state == 0;
        state = next;
        if (watch) {
            // Remember every lamp of the room exactly as it is, then dim for watching.
            final String action = p.getString("hue.watch", "off");
            Net.async(() -> {
                try {
                    p.edit().putString("hue.snap", snapshot(c).toString()).apply();
                } catch (Exception e) {
                    p.edit().remove("hue.snap").apply();
                }
                apply(c, action);
                return Boolean.TRUE;
            }, r -> {});
            return;
        }
        final String action = p.getString("hue.home", RESTORE);
        final String snap = p.getString("hue.snap", "");
        p.edit().remove("hue.snap").apply();
        if (action.equals(SYNC)) {
            return;   // Home sends the focused card's colour itself
        } else if (action.isEmpty() || action.equals(RESTORE)) {
            // Back as before; also after FoxTV was restarted while an app played.
            if (!snap.isEmpty()) Net.async(() -> {
                restore(c, new JSONArray(snap));
                return Boolean.TRUE;
            }, r -> {});
        } else if (!first && !action.equals(KEEP)) {
            Net.async(() -> {
                apply(c, action);
                return Boolean.TRUE;
            }, r -> {});
        }
    }

    static final String RESTORE = "restore", KEEP = "keep", SYNC = "sync";

    private static final Runnable[] pendingFollow = new Runnable[1];

    /**
     * "Kachelfarbe": on the home screen the room's light glides to the colour of the focused card.
     * Sent only after the focus has rested 0.7 s, so scrolling does not flood the bridge.
     */
    static void follow(final Context c, final int color) {
        SharedPreferences p = prefs(c);
        if (!paired(c) || !SYNC.equals(p.getString("hue.home", RESTORE))) return;
        final String light = p.getString("hue.light", "");
        if (light.isEmpty()) return;
        if (pendingFollow[0] != null) MAIN.removeCallbacks(pendingFollow[0]);
        pendingFollow[0] = () -> Net.async(() -> {
            String col;
            if (color == 0) {
                col = "\"color_temperature\":{\"mirek\":370}";          // warm white for grey artwork
            } else {
                double[] xy = xy(color);
                col = String.format(java.util.Locale.US, "\"color\":{\"xy\":{\"x\":%.4f,\"y\":%.4f}}", xy[0], xy[1]);
            }
            call(c, "PUT", "grouped_light/" + light,
                    "{\"on\":{\"on\":true}," + col + ",\"dynamics\":{\"duration\":900}}");
            return Boolean.TRUE;
        }, r -> {});
        MAIN.postDelayed(pendingFollow[0], 700);
    }

    /** sRGB to CIE xy, the colour space Hue lamps take. */
    static double[] xy(int color) {
        double r = lin(android.graphics.Color.red(color) / 255.0);
        double g = lin(android.graphics.Color.green(color) / 255.0);
        double b = lin(android.graphics.Color.blue(color) / 255.0);
        double x = r * 0.4124 + g * 0.3576 + b * 0.1805;
        double y = r * 0.2126 + g * 0.7152 + b * 0.0722;
        double z = r * 0.0193 + g * 0.1192 + b * 0.9505;
        double sum = x + y + z;
        return sum == 0 ? new double[] {0.3227, 0.329} : new double[] {x / sum, y / sum};
    }

    private static double lin(double v) {
        return v > 0.04045 ? Math.pow((v + 0.055) / 1.055, 2.4) : v / 12.92;
    }

    /** "off", "on" or a scene id; runs on the network thread. */
    private static void apply(Context c, String action) throws Exception {
        String light = prefs(c).getString("hue.light", "");
        if (action.equals("off") || action.equals("on")) {
            if (!light.isEmpty()) call(c, "PUT", "grouped_light/" + light, "{\"on\":{\"on\":" + action.equals("on") + "}}");
        } else if (!action.isEmpty()) {
            call(c, "PUT", "scene/" + action, "{\"recall\":{\"action\":\"active\"}}");
        }
    }

    /** On/off, brightness and colour of every light in the chosen room or zone. */
    private static JSONArray snapshot(Context c) throws Exception {
        String id = prefs(c).getString("hue.room", "");
        JSONObject group = null;
        for (String type : new String[] {"room", "zone"}) {
            try {
                JSONArray d = new JSONObject(call(c, "GET", type + "/" + id, null)).optJSONArray("data");
                if (d != null && d.length() > 0) {
                    group = d.getJSONObject(0);
                    break;
                }
            } catch (Exception ignored) {
                // not a room: try zone
            }
        }
        if (group == null) throw new IllegalStateException("room not found");
        java.util.Set<String> owners = new java.util.HashSet<>();
        JSONArray kids = group.optJSONArray("children");
        for (int i = 0; kids != null && i < kids.length(); i++) owners.add(kids.getJSONObject(i).optString("rid"));
        JSONArray lights = new JSONObject(call(c, "GET", "light", null)).getJSONArray("data");
        JSONArray out = new JSONArray();
        for (int i = 0; i < lights.length(); i++) {
            JSONObject l = lights.getJSONObject(i);
            JSONObject owner = l.optJSONObject("owner");
            boolean mine = owners.contains(l.optString("id")) || (owner != null && owners.contains(owner.optString("rid")));
            if (!mine) continue;
            JSONObject st = new JSONObject().put("id", l.getString("id"))
                    .put("on", l.getJSONObject("on").optBoolean("on"));
            JSONObject dim = l.optJSONObject("dimming");
            if (dim != null) st.put("bri", dim.optDouble("brightness"));
            JSONObject ct = l.optJSONObject("color_temperature");
            JSONObject col = l.optJSONObject("color");
            if (ct != null && ct.optBoolean("mirek_valid") && !ct.isNull("mirek")) {
                st.put("mirek", ct.optInt("mirek"));
            } else if (col != null && col.optJSONObject("xy") != null) {
                st.put("x", col.getJSONObject("xy").optDouble("x")).put("y", col.getJSONObject("xy").optDouble("y"));
            }
            out.put(st);
        }
        return out;
    }

    private static void restore(Context c, JSONArray snap) throws Exception {
        for (int i = 0; i < snap.length(); i++) {
            JSONObject st = snap.getJSONObject(i);
            JSONObject body = new JSONObject().put("on", new JSONObject().put("on", st.optBoolean("on")));
            if (st.optBoolean("on")) {
                if (st.has("bri")) body.put("dimming", new JSONObject().put("brightness", st.getDouble("bri")));
                if (st.has("mirek")) {
                    body.put("color_temperature", new JSONObject().put("mirek", st.getInt("mirek")));
                } else if (st.has("x")) {
                    body.put("color", new JSONObject().put("xy",
                            new JSONObject().put("x", st.getDouble("x")).put("y", st.getDouble("y"))));
                }
            }
            try {
                call(c, "PUT", "light/" + st.getString("id"), body.toString());
            } catch (Exception ignored) {
                // one unreachable lamp must not stop the others
            }
        }
    }

    private static boolean counts(SharedPreferences p, String pkg, int mode) {
        if (mode == 1) {
            for (String f : p.getString("fav", "").split(",")) if (f.equals(pkg)) return true;
            return false;
        }
        // Everything a person watches, not system screens, keyboards, Alexa cards or settings.
        return !(pkg.startsWith("com.android.") || pkg.equals("android") || pkg.startsWith("com.amazon.tv.")
                || pkg.startsWith("com.amazon.alexa") || pkg.startsWith("com.amazon.vizzini")
                || pkg.startsWith("com.amazon.ftv.") || pkg.equals("com.amazon.venezia")
                || pkg.contains("inputmethod") || pkg.contains(".ime") || pkg.contains("keyboard"));
    }
}
