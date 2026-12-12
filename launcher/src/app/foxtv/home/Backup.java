package app.foxtv.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;

/**
 * Saves and restores FoxTV's settings for "./foxtv.sh backup" and "./foxtv.sh restore": favourites,
 * folders, order, hidden apps, the look, the weather place and the light pairing. Protected by
 * the DUMP permission, which only adb's shell holds: no app on the TV can read or change them.
 * The settings travel as base64 JSON in the broadcast itself, never as a file on the device.
 */
public final class Backup extends BroadcastReceiver {
    static final String EXPORT = "app.foxtv.home.EXPORT", IMPORT = "app.foxtv.home.IMPORT";

    /** Fetched again anyway: the weather of the moment is not worth keeping. */
    private static boolean passing(String key) {
        return key.equals("w.fc") || key.equals("w.temp") || key.equals("w.time")
                || key.equals("w.code") || key.equals("w.day") || key.equals("sky.test");
    }

    @Override
    public void onReceive(Context c, Intent i) {
        SharedPreferences p = Hue.prefs(c);
        try {
            if (EXPORT.equals(i.getAction())) {
                JSONObject o = new JSONObject();
                for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
                    Object v = e.getValue();
                    if (passing(e.getKey()) || v == null) continue;
                    String type = v instanceof Boolean ? "b" : v instanceof Integer ? "i" : v instanceof Long ? "l"
                            : v instanceof Float ? "f" : v instanceof String ? "s" : null;
                    if (type != null) o.put(e.getKey(), new JSONArray().put(type).put(String.valueOf(v)));
                }
                o.put("foxtv", new JSONArray().put("v").put("1"));
                setResultData(Base64.encodeToString(o.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
            } else if (IMPORT.equals(i.getAction())) {
                String data = i.getStringExtra("data");
                if (data == null) {
                    setResultData("keine Daten");
                    return;
                }
                JSONObject o = new JSONObject(new String(Base64.decode(data, Base64.DEFAULT), StandardCharsets.UTF_8));
                if (!o.has("foxtv")) {
                    setResultData("keine FoxTV-Sicherung");
                    return;
                }
                SharedPreferences.Editor e = p.edit().clear();
                for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                    String k = it.next();
                    if (k.equals("foxtv") || passing(k)) continue;
                    JSONArray tv = o.getJSONArray(k);
                    String t = tv.getString(0), v = tv.getString(1);
                    switch (t) {
                        case "b": e.putBoolean(k, Boolean.parseBoolean(v)); break;
                        case "i": e.putInt(k, Integer.parseInt(v)); break;
                        case "l": e.putLong(k, Long.parseLong(v)); break;
                        case "f": e.putFloat(k, Float.parseFloat(v)); break;
                        default: e.putString(k, v);
                    }
                }
                setResultData(e.commit() ? "ok" : "nicht gespeichert");
            }
        } catch (Exception ex) {
            setResultData("Fehler: " + ex.getClass().getSimpleName());
        }
    }
}
