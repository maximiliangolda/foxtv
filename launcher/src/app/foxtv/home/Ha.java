package app.foxtv.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Home Assistant as the light source instead of a Hue Bridge: everything Home Assistant controls
 * (Zigbee, Matter, IKEA, Hue, WLED …) works with FoxTV's light menu and cinema automation.
 *
 * Address and a long-lived access token come from foxtv.sh (typing a token on a remote is no
 * fun), see {@link HaSetup}. Only Home Assistant's REST API is used: templates to read areas,
 * scenes and which lamps are on, and services to switch them. Before the cinema light, FoxTV
 * saves the area's lamps as a scene ("scene.foxtv_before") and recalls it afterwards.
 *
 * The area's lamps are kept in "hue.light" as a comma-separated list of entity ids, so the
 * rest of FoxTV handles Hue and Home Assistant alike.
 */
final class Ha {
    private static final String BEFORE = "foxtv_before";
    /** Seconds the cinema automation takes to glide (Hue.FADE_MS). */
    private static final double FADE = Hue.FADE_MS / 1000.0;

    private Ha() {}

    static boolean configured(Context c) {
        return !Hue.prefs(c).getString("ha.token", "").isEmpty();
    }

    private static String call(Context c, String method, String path, String body) throws Exception {
        SharedPreferences p = Hue.prefs(c);
        String[] pin = {p.getString("ha.pin", "")};
        String r = Net.bearer(method, p.getString("ha.url", "") + "/api/" + path, body, p.getString("ha.token", ""), pin);
        if (pin[0] != null && !pin[0].equals(p.getString("ha.pin", ""))) p.edit().putString("ha.pin", pin[0]).apply();
        return r;
    }

    /** Renders a Jinja template in Home Assistant (read-only). */
    private static String template(Context c, String jinja) throws Exception {
        return call(c, "POST", "template", new JSONObject().put("template", jinja).toString()).trim();
    }

    private static void service(Context c, String domain, String name, JSONObject data) throws Exception {
        call(c, "POST", "services/" + domain + "/" + name, data.toString());
    }

    /** Checks address and token; null when fine, else a short reason. Runs on the calling thread. */
    static String check(Context c) {
        try {
            String r = call(c, "GET", "", null);
            return r.contains("API running") ? null : "Unerwartete Antwort";
        } catch (java.io.IOException e) {
            String m = String.valueOf(e.getMessage());
            return m.contains("401") ? "Token ungültig" : "Nicht erreichbar";
        } catch (Exception e) {
            return "Fehler";
        }
    }

    /** All entity ids of an area, assigned directly or through their device. */
    private static String areaEntities(String areaVar) {
        return "(area_entities(" + areaVar + ") + (area_devices(" + areaVar + ") | map('device_entities') | sum(start=[]))) | unique | list";
    }

    /** Areas that have lamps; extra is the comma-separated list of their light entities. */
    static void rooms(final Context c, Consumer<List<Hue.Item>> done) {
        Net.async(() -> {
            String json = template(c, "{% set ns = namespace(o=[]) %}{% for a in areas() %}"
                    + "{% set l = " + areaEntities("a") + " | select('match', 'light\\\\.') | list %}"
                    + "{% if l %}{% set ns.o = ns.o + [{'id': a, 'name': area_name(a), 'lights': l | join(',')}] %}{% endif %}"
                    + "{% endfor %}{{ ns.o | tojson }}");
            JSONArray a = new JSONArray(json);
            List<Hue.Item> out = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Hue.Item(o.getString("id"), o.getString("name"), o.getString("lights")));
            }
            return out;
        }, done);
    }

    /** The area's scenes; when it has none, all scenes. */
    static void scenes(final Context c, String area, Consumer<List<Hue.Item>> done) {
        final String id = area.replaceAll("[^A-Za-z0-9_]", "");
        Net.async(() -> {
            String json = template(c, "{% set a = '" + id + "' %}"
                    + "{% set s = " + areaEntities("a") + " | select('match', 'scene\\\\.') | list %}"
                    + "{% if not s %}{% set s = states.scene | map(attribute='entity_id') | list %}{% endif %}"
                    + "{% set ns = namespace(o=[]) %}{% for x in s if x != 'scene." + BEFORE + "' %}"
                    + "{% set ns.o = ns.o + [{'id': x, 'name': state_attr(x, 'friendly_name') or x}] %}{% endfor %}"
                    + "{{ ns.o | tojson }}");
            JSONArray a = new JSONArray(json);
            List<Hue.Item> out = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Hue.Item(o.getString("id"), o.getString("name"), null));
            }
            java.util.Collections.sort(out, (x, y) -> x.name.compareToIgnoreCase(y.name));
            return out;
        }, done);
    }

    private static JSONArray lamps(Context c) {
        JSONArray a = new JSONArray();
        for (String e : Hue.prefs(c).getString("hue.light", "").split(",")) if (!e.isEmpty()) a.put(e);
        return a;
    }

    static void recall(final Context c, final String scene) {
        Net.async(() -> {
            service(c, "scene", "turn_on", new JSONObject().put("entity_id", scene));
            return Boolean.TRUE;
        }, r -> {});
    }

    static void lights(final Context c, final boolean on) {
        Net.async(() -> {
            service(c, "light", on ? "turn_on" : "turn_off", new JSONObject().put("entity_id", lamps(c)));
            return Boolean.TRUE;
        }, r -> {});
    }

    // ------------------------------------------------------------ for the cinema automation (network thread)

    /** The area's lamps that are on right now. */
    static JSONArray onLamps(Context c) throws Exception {
        JSONArray all = lamps(c);
        if (all.length() == 0) return all;
        return new JSONArray(template(c, "{{ expand(" + all + ") | selectattr('state', 'eq', 'on')"
                + " | map(attribute='entity_id') | list | tojson }}"));
    }

    /** Remembers the area's lamps exactly as they are, as a scene in Home Assistant. */
    static void snapshot(Context c) throws Exception {
        service(c, "scene", "create", new JSONObject().put("scene_id", BEFORE).put("snapshot_entities", lamps(c)));
    }

    static void restore(Context c) throws Exception {
        service(c, "scene", "turn_on", new JSONObject().put("entity_id", "scene." + BEFORE).put("transition", FADE));
    }

    /** "off", "on" or a scene's entity id. */
    static void apply(Context c, String action) throws Exception {
        if (action.equals("off") || action.equals("on")) {
            service(c, "light", action.equals("on") ? "turn_on" : "turn_off",
                    new JSONObject().put("entity_id", lamps(c)).put("transition", FADE));
        } else if (!action.isEmpty()) {
            service(c, "scene", "turn_on", new JSONObject().put("entity_id", action).put("transition", FADE));
        }
    }

    /** "Kachelfarbe": tints only the lamps that are on; a lamp that is off stays off. */
    static void tint(Context c, int color) throws Exception {
        JSONArray on = onLamps(c);
        if (on.length() == 0) return;
        JSONObject d = new JSONObject().put("entity_id", on).put("transition", 0.9);
        if (color == 0) d.put("color_temp_kelvin", 2700);
        else d.put("rgb_color", new JSONArray().put(Color.red(color)).put(Color.green(color)).put(Color.blue(color)));
        service(c, "light", "turn_on", d);
    }

    /** "Licht folgt Bild": one colour and brightness for the area's lamps, softly blended. */
    static void picture(Context c, int r, int g, int b, int brightnessPct) throws Exception {
        JSONObject d = new JSONObject().put("entity_id", lamps(c))
                .put("brightness_pct", Math.max(1, Math.min(100, brightnessPct))).put("transition", 0.5);
        if (r >= 0) d.put("rgb_color", new JSONArray().put(r).put(g).put(b));   // r < 0: brightness only
        service(c, "light", "turn_on", d);
    }

    /** Normalises what the user typed: no trailing slash, http:// when no scheme is given. */
    static String url(String typed) {
        String u = typed.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (!u.toLowerCase(Locale.ROOT).startsWith("http")) u = "http://" + u;
        return u;
    }
}
