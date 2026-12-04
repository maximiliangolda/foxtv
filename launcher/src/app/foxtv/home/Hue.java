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
    /** When the automation works: always, or from sunset (at the weather place) to sunrise. */
    static String whenName(SharedPreferences p) {
        if (p.getInt("hue.when", 0) == 0) return "Immer";
        return p.contains("w.lat") ? "Ab Sonnenuntergang" : "Ab 18 Uhr";
    }
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** 0 unknown, 1 home screen in front, 2 an app in front. */
    private static volatile int state;

    private Hue() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("foxtv", Context.MODE_PRIVATE);
    }

    /** A light source is set up: a Hue Bridge, or Home Assistant (see {@link Ha}). */
    static boolean paired(Context c) {
        return ha(c) || !prefs(c).getString("hue.key", "").isEmpty();
    }

    /** True when Home Assistant, not a Hue Bridge, provides the lights. */
    static boolean ha(Context c) {
        return "ha".equals(prefs(c).getString("light.source", "")) && Ha.configured(c);
    }

    /** The app being watched (for the colour "Licht folgt Bild" falls back to with copy-protected video). */
    static volatile String watching = "";

    private static String base(Context c) {
        return "https://" + prefs(c).getString("hue.ip", "") + "/clip/v2/resource/";
    }

    private static String call(Context c, String method, String path, String body) throws Exception {
        SharedPreferences p = prefs(c);
        String[] pin = {p.getString("hue.pin", "")};
        return Net.request(method, base(c) + path, body, p.getString("hue.key", ""), pin);
    }

    static String get(Context c, String path) throws Exception {
        return call(c, "GET", path, null);
    }

    static String put(Context c, String path, String body) throws Exception {
        return call(c, "PUT", path, body);
    }

    /** The bridge's address without a port (the entertainment stream has its own, 2100). */
    static String host(Context c) {
        String ip = prefs(c).getString("hue.ip", "");
        int colon = ip.lastIndexOf(':');
        return colon > 0 && ip.indexOf(':') == colon ? ip.substring(0, colon) : ip;
    }

    /** True once paired with the key the entertainment stream needs (older pairings lack it). */
    static boolean canStream(Context c) {
        return ha(c) || !prefs(c).getString("hue.clientkey", "").isEmpty();
    }

    /** Entertainment areas, set up in the Hue app; extra is the number of lamps. */
    static void entertainment(final Context c, Consumer<List<Item>> done) {
        Net.async(() -> {
            List<Item> out = new ArrayList<>();
            JSONArray data = new JSONObject(call(c, "GET", "entertainment_configuration", null)).getJSONArray("data");
            for (int i = 0; i < data.length(); i++) {
                JSONObject o = data.getJSONObject(i);
                JSONArray ch = o.optJSONArray("channels");
                out.add(new Item(o.getString("id"), o.getJSONObject("metadata").optString("name", "Entertainment"),
                        String.valueOf(ch == null ? 0 : ch.length())));
            }
            return out;
        }, done);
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
                JSONObject ok = first.getJSONObject("success");
                // The client key is the secret for the entertainment stream ("Licht folgt Bild").
                prefs(c).edit().putString("light.source", "hue").putString("hue.ip", ip).putString("hue.key", ok.getString("username"))
                        .putString("hue.clientkey", ok.optString("clientkey", ""))
                        .putString("hue.pin", pin[0]).apply();
                return "";
            }
            int type = first.getJSONObject("error").optInt("type");
            return type == 101 ? "link" : first.getJSONObject("error").optString("description", "Fehler");
        }, r -> done.accept(r == null ? "Bridge nicht erreichbar" : r.isEmpty() ? null : r));
    }

    static void unpair(Context c) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String k : prefs(c).getAll().keySet()) if (k.startsWith("hue.") || k.startsWith("ha.")) e.remove(k);
        e.remove("light.source").apply();
    }

    // ------------------------------------------------------------ rooms, scenes, lights

    /** Rooms and zones; extra is the id of their grouped_light, which switches them. */
    static void rooms(final Context c, Consumer<List<Item>> done) {
        if (ha(c)) {
            Ha.rooms(c, done);
            return;
        }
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
        if (ha(c)) {
            Ha.scenes(c, group, done);
            return;
        }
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
        if (ha(c)) {
            Ha.recall(c, scene);
            return;
        }
        Net.async(() -> call(c, "PUT", "scene/" + scene, "{\"recall\":{\"action\":\"active\"}}"), r -> {});
    }

    static void lights(final Context c, final boolean on) {
        if (ha(c)) {
            Ha.lights(c, on);
            return;
        }
        final String light = prefs(c).getString("hue.light", "");
        if (light.isEmpty()) return;
        Net.async(() -> call(c, "PUT", "grouped_light/" + light, "{\"on\":{\"on\":" + on + "}}"), r -> {});
    }

    // ------------------------------------------------------------ Kino-Automatik

    /**
     * Called by Guard for every window that comes to the front. Switches the light once when the
     * TV goes from the home screen to an app ("watch" scene) and back ("home" scene).
     */
    static void onForeground(final Context c, String pkg) {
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
        // "Abends": in daylight nothing changes. What was dimmed in the evening is still put back.
        boolean now = p.getInt("hue.when", 0) == 0 || dark(p);
        if (!now && (watch || p.getString("hue.snap", "").isEmpty())) return;
        if (watch) {
            // A tile colour still waiting to be sent must not land on top of the cinema light.
            if (pendingFollow[0] != null) MAIN.removeCallbacks(pendingFollow[0]);
            // Remember every lamp of the room exactly as it is, then dim for watching. A dark
            // room stays dark: a scene would otherwise switch the light on for the film.
            final String action = p.getString("hue.watch", "off");
            watching = pkg;
            if (ha(c)) {
                Net.async(() -> {
                    boolean anyOn = true;
                    try {
                        anyOn = Ha.onLamps(c).length() > 0;
                        Ha.snapshot(c);
                        p.edit().putString("hue.snap", "ha").apply();
                    } catch (Exception e) {
                        p.edit().remove("hue.snap").apply();
                    }
                    if (anyOn && action.equals(SCREEN)) HueSync.start(c);
                    else if (anyOn) Ha.apply(c, action);
                    return Boolean.TRUE;
                }, r -> {});
                return;
            }
            Net.async(() -> {
                boolean anyOn = true;
                try {
                    JSONArray snap = snapshot(c);
                    p.edit().putString("hue.snap", snap.toString()).apply();
                    anyOn = false;
                    for (int i = 0; i < snap.length(); i++) anyOn |= snap.getJSONObject(i).optBoolean("on");
                } catch (Exception e) {
                    p.edit().remove("hue.snap").apply();
                }
                if (anyOn && action.equals(SCREEN)) HueSync.start(c);
                else if (anyOn) apply(c, action);
                return Boolean.TRUE;
            }, r -> {});
            return;
        }
        final String action = p.getString("hue.home", RESTORE);
        final String snap = p.getString("hue.snap", "");
        p.edit().remove("hue.snap").apply();
        // End "Licht folgt Bild" before the light is set back, so no late frame overwrites it.
        if (HueSync.active()) Net.async(() -> {
            HueSync.stopAndWait();
            return Boolean.TRUE;
        }, r -> {});
        if (action.isEmpty() || action.equals(RESTORE) || action.equals(SYNC)) {
            // Back as before; also after FoxTV was restarted while an app played. With
            // "Kachelfarbe" this brings back brightness and on/off first; Home then tints it.
            if (!snap.isEmpty()) Net.async(() -> {
                if (snap.equals("ha")) Ha.restore(c);
                else restore(c, new JSONArray(snap));
                return Boolean.TRUE;
            }, r -> {});
        } else if (!first && !action.equals(KEEP)) {
            Net.async(() -> {
                if (ha(c)) Ha.apply(c, action);
                else apply(c, action);
                return Boolean.TRUE;
            }, r -> {});
        }
    }

    static final String RESTORE = "restore", KEEP = "keep", SYNC = "sync", SCREEN = "screen";
    /** The cinema automation glides instead of switching: like a cinema dimming its lights. */
    static final int FADE_MS = 3000;
    /** "Fernseher aus": what the light does when the TV is switched off. */
    static final String[] OFF_VALUES = {RESTORE, "off", KEEP};
    static final String[] OFF_NAMES = {"Wie vorher", "Licht aus", "Unverändert"};

    /**
     * The TV went off (the stick goes to sleep with it). Then the light does not stay dimmed for the
     * night: back as before (default), off, or left alone. A short wake lock lets the commands leave
     * before the stick sleeps.
     */
    static void onScreenOff(final Context c) {
        final SharedPreferences p = prefs(c);
        if (p.getInt("hue.auto", 0) == 0 || !paired(c)) return;
        final String when = p.getString("hue.off", RESTORE);
        final boolean watched = state == 2;
        final String snap = p.getString("hue.snap", "");
        final boolean now = p.getInt("hue.when", 0) == 0 || dark(p);
        state = 0;                                           // on waking up, the next window decides anew
        p.edit().remove("hue.snap").apply();
        if (when.equals(KEEP) && !HueSync.active()) return;
        final android.os.PowerManager.WakeLock wake = ((android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE))
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "foxtv:light");
        wake.acquire(10_000);
        Net.async(() -> {
            try {
                if (HueSync.active()) HueSync.stopAndWait();
                boolean ha = ha(c);
                if (when.equals("off") && now) {
                    if (ha) Ha.apply(c, "off");
                    else apply(c, "off");
                } else if (when.equals(RESTORE) && watched && !snap.isEmpty()) {
                    if (snap.equals("ha")) Ha.restore(c);
                    else restore(c, new JSONArray(snap));
                }
            } finally {
                if (wake.isHeld()) wake.release();
            }
            return Boolean.TRUE;
        }, r -> {});
    }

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
            if (state == 2) return Boolean.FALSE;                         // an app started meanwhile
            if (ha(c)) {
                Ha.tint(c, color);                                        // only lamps that are on
                return Boolean.TRUE;
            }
            // Only tint a light that is on: switched off (by hand or Alexa) it stays off.
            JSONArray d = new JSONObject(call(c, "GET", "grouped_light/" + light, null)).optJSONArray("data");
            if (d == null || d.length() == 0
                    || !d.getJSONObject(0).optJSONObject("on").optBoolean("on")) return Boolean.FALSE;
            String col;
            if (color == 0) {
                col = "\"color_temperature\":{\"mirek\":370}";          // warm white for grey artwork
            } else {
                double[] xy = xy(color);
                col = String.format(java.util.Locale.US, "\"color\":{\"xy\":{\"x\":%.4f,\"y\":%.4f}}", xy[0], xy[1]);
            }
            call(c, "PUT", "grouped_light/" + light, "{" + col + ",\"dynamics\":{\"duration\":900}}");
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
            if (!light.isEmpty()) call(c, "PUT", "grouped_light/" + light, "{\"on\":{\"on\":" + action.equals("on")
                    + "},\"dynamics\":{\"duration\":" + FADE_MS + "}}");
        } else if (!action.isEmpty()) {
            call(c, "PUT", "scene/" + action, "{\"recall\":{\"action\":\"active\",\"duration\":" + FADE_MS + "}}");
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
            JSONObject body = new JSONObject().put("on", new JSONObject().put("on", st.optBoolean("on")))
                    .put("dynamics", new JSONObject().put("duration", FADE_MS));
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

    /** Between sunset and sunrise at the weather place; without one, 18 to 6 o'clock. */
    static boolean dark(SharedPreferences p) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        if (!p.contains("w.lat")) {
            int h = cal.get(java.util.Calendar.HOUR_OF_DAY);
            return h >= 18 || h < 6;
        }
        double lat = p.getFloat("w.lat", 0), lon = p.getFloat("w.lon", 0);
        java.util.Calendar utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        int day = utc.get(java.util.Calendar.DAY_OF_YEAR);
        double now = utc.get(java.util.Calendar.HOUR_OF_DAY) + utc.get(java.util.Calendar.MINUTE) / 60.0;
        double rise = sun(day, lat, lon, true), set = sun(day, lat, lon, false);
        if (Double.isNaN(rise) || Double.isNaN(set) || Double.isInfinite(rise) || Double.isInfinite(set)) {
            // polar day or night: dark when the sun stays below the horizon at noon
            return Double.isInfinite(rise);
        }
        return rise < set ? now < rise || now >= set : now >= set && now < rise;
    }

    /**
     * Where the day is at the weather place: 0 night, 1 morning (around sunrise), 2 day, 3 evening
     * (around sunset). Without a place, sunrise at 7 and sunset at 19 o'clock.
     */
    static int sunPhase(SharedPreferences p) {
        double now, rise, set;
        if (p.contains("w.lat")) {
            java.util.Calendar utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
            int day = utc.get(java.util.Calendar.DAY_OF_YEAR);
            double lat = p.getFloat("w.lat", 0), lon = p.getFloat("w.lon", 0);
            now = utc.get(java.util.Calendar.HOUR_OF_DAY) + utc.get(java.util.Calendar.MINUTE) / 60.0;
            rise = sun(day, lat, lon, true);
            set = sun(day, lat, lon, false);
            if (Double.isInfinite(rise)) return 0;                    // polar night
            if (Double.isNaN(rise) || Double.isNaN(set)) return 2;   // midnight sun
        } else {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            now = cal.get(java.util.Calendar.HOUR_OF_DAY) + cal.get(java.util.Calendar.MINUTE) / 60.0;
            rise = 7;
            set = 19;
        }
        double toRise = norm(now - rise + 12, 24) - 12, toSet = norm(now - set + 12, 24) - 12;
        if (toRise >= -1 && toRise < 1.5) return 1;
        if (toSet >= -1.5 && toSet < 1) return 3;
        boolean light = rise < set ? now >= rise && now < set : now >= rise || now < set;
        return light ? 2 : 0;
    }

    /**
     * Sunrise or sunset in UTC hours (the usual almanac formula, zenith 90.833°). NaN when the
     * sun neither rises nor sets that day; +Infinity marks a day it stays below the horizon.
     */
    private static double sun(int day, double lat, double lon, boolean rise) {
        double lngHour = lon / 15;
        double t = day + ((rise ? 6 : 18) - lngHour) / 24;
        double m = 0.9856 * t - 3.289;
        double l = norm(m + 1.916 * Math.sin(Math.toRadians(m)) + 0.020 * Math.sin(Math.toRadians(2 * m)) + 282.634, 360);
        double ra = norm(Math.toDegrees(Math.atan(0.91764 * Math.tan(Math.toRadians(l)))), 360);
        ra = (ra + Math.floor(l / 90) * 90 - Math.floor(ra / 90) * 90) / 15;
        double sinDec = 0.39782 * Math.sin(Math.toRadians(l)), cosDec = Math.cos(Math.asin(sinDec));
        double cosH = (Math.cos(Math.toRadians(90.833)) - sinDec * Math.sin(Math.toRadians(lat)))
                / (cosDec * Math.cos(Math.toRadians(lat)));
        if (cosH > 1) return Double.POSITIVE_INFINITY;       // never rises
        if (cosH < -1) return Double.NaN;                    // never sets
        double h = (rise ? 360 - Math.toDegrees(Math.acos(cosH)) : Math.toDegrees(Math.acos(cosH))) / 15;
        return norm(h + ra - 0.06571 * t - 6.622 - lngHour, 24);
    }

    private static double norm(double v, double range) {
        v %= range;
        return v < 0 ? v + range : v;
    }

    private static boolean counts(SharedPreferences p, String pkg, int mode) {
        if (pkg.equals(Home.AIRPLAY)) return true;                     // streaming is watching too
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
