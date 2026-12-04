package app.foxtv.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Receives Home Assistant's address and token from foxtv.sh ("./foxtv.sh homeassistant").
 * Protected by the DUMP permission, which only adb's shell holds: no app on the TV can call it.
 * The connection is checked at once, and the result goes back to the script.
 */
public final class HaSetup extends BroadcastReceiver {
    @Override
    public void onReceive(final Context c, Intent i) {
        final String url = i.getStringExtra("url"), token = i.getStringExtra("token");
        if (url == null || token == null || url.trim().isEmpty() || token.trim().isEmpty()) {
            setResultData("Adresse oder Token fehlt");
            return;
        }
        final SharedPreferences p = Hue.prefs(c);
        final PendingResult result = goAsync();
        new Thread(() -> {
            SharedPreferences.Editor e = p.edit();
            for (String k : p.getAll().keySet()) if (k.startsWith("ha.")) e.remove(k);
            e.putString("ha.url", Ha.url(url)).putString("ha.token", token.trim()).commit();
            String problem = Ha.check(c);
            if (problem != null) {
                p.edit().remove("ha.token").commit();
                result.setResultData(problem);
            } else {
                // From now on the lights come from Home Assistant: forget the Hue room and its scenes.
                SharedPreferences.Editor h = p.edit();
                for (String k : new String[] {"hue.room", "hue.roomName", "hue.light", "hue.snap", "hue.ent", "hue.entName"}) h.remove(k);
                for (String k : new String[] {"hue.watch", "hue.home"}) {
                    String v = p.getString(k, "");
                    // a Hue scene id means nothing to Home Assistant; the plain choices carry over
                    if (!v.isEmpty() && !v.equals("off") && !v.equals("on") && !v.equals(Hue.RESTORE)
                            && !v.equals(Hue.KEEP) && !v.equals(Hue.SYNC) && !v.equals(Hue.SCREEN)) h.remove(k).remove(k + "Name");
                }
                h.putString("light.source", "ha").commit();
                result.setResultData("ok");
            }
            result.finish();
        }, "foxtv-ha-setup").start();
    }
}
