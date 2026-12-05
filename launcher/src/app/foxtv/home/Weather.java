package app.foxtv.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Temperature and a weather symbol next to the clock. Open-Meteo, no account: FoxTV sends only
 * the coordinates of the place chosen in the options, at most every 30 minutes while the home
 * screen is showing. Hidden until a place is set.
 */
final class Weather extends View {
    private static final long EVERY_MS = 30 * 60 * 1000L;

    private final Home home;
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private String temp = "";
    private int code = -1;
    private boolean day = true;
    /** Dark on the white pill while the pill has focus. */
    private int ink = 0xE6FFFFFF;

    void setInk(int color) {
        ink = color;
        text.setColor(color);
        invalidate();
    }

    Weather(Home h) {
        super(h);
        home = h;
        text.setTypeface(Ui.display);
        text.setTextSize(h.dp(20));
        text.setColor(0xFFFFFFFF);                           // the same white as the clock beside it
        load();
    }

    private SharedPreferences prefs() {
        return home.apps.prefs;
    }

    private void load() {
        SharedPreferences s = prefs();
        temp = s.getString("w.temp", "").replace('-', '\u2013');   // a minus of digit width (the font has no U+2212)
        code = s.getInt("w.code", -1);
        day = s.getBoolean("w.day", true);
        setVisibility(s.contains("w.lat") && !temp.isEmpty() ? VISIBLE : GONE);
        requestLayout();
        invalidate();
    }

    /** Fetches new values when the last ones are older than 30 minutes (or force). */
    void refresh(boolean force) {
        final SharedPreferences s = prefs();
        if (!s.contains("w.lat")) {
            setVisibility(GONE);
            return;
        }
        if (!force && System.currentTimeMillis() - s.getLong("w.time", 0) < EVERY_MS) return;
        final String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f"
                        + "&current=temperature_2m,weather_code,is_day&timezone=auto",
                s.getFloat("w.lat", 0), s.getFloat("w.lon", 0));
        Net.async(() -> new JSONObject(Net.get(url)).getJSONObject("current"), cur -> {
            if (cur == null) return;
            s.edit().putString("w.temp", Math.round(cur.optDouble("temperature_2m")) + "°")
                    .putInt("w.code", cur.optInt("weather_code"))
                    .putBoolean("w.day", cur.optInt("is_day", 1) == 1)
                    .putLong("w.time", System.currentTimeMillis()).apply();
            load();
            setAlpha(0);
            animate().alpha(1).setDuration(400).start();
        });
    }

    /**
     * The forecast: now, the next hours in three-hour steps, and four days (all fit, nothing to scroll).
     * Open-Meteo, like the current weather: no key, no account, only the place's coordinates.
     */
    static void forecast(Context c, Consumer<List<Sheet.Row>> done) {
        final SharedPreferences s = c.getSharedPreferences("foxtv", Context.MODE_PRIVATE);
        final String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f"
                        + "&current=temperature_2m,weather_code,is_day"
                        + "&hourly=temperature_2m,weather_code,is_day"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min&forecast_days=6&timezone=auto",
                s.getFloat("w.lat", 0), s.getFloat("w.lon", 0));
        Net.async(() -> {
            JSONObject o = new JSONObject(Net.get(url));
            List<Sheet.Row> rows = new java.util.ArrayList<>();
            JSONObject cur = o.getJSONObject("current");
            int code = cur.optInt("weather_code");
            rows.add(Sheet.Row.data(icon(code, cur.optInt("is_day", 1) == 1), L.en ? "Now" : "Jetzt",
                    Math.round(cur.optDouble("temperature_2m")) + "°  ·  " + name(code)));
            // The next hours: find the current hour, then every third one.
            JSONObject h = o.getJSONObject("hourly");
            org.json.JSONArray times = h.getJSONArray("time");
            String nowHour = cur.optString("time").length() >= 13 ? cur.optString("time").substring(0, 13) : "";
            int at = 0;
            for (int i = 0; i < times.length(); i++) if (times.getString(i).startsWith(nowHour)) at = i;
            for (int k = 1; k <= 3; k++) {
                int i = at + 3 * k;
                if (i >= times.length()) break;
                int hc = h.getJSONArray("weather_code").optInt(i);
                String hour = times.getString(i).substring(11, 13);
                rows.add(Sheet.Row.data(icon(hc, h.getJSONArray("is_day").optInt(i, 1) == 1),
                        L.en ? hour + ":00" : Integer.parseInt(hour) + " Uhr",
                        Math.round(h.getJSONArray("temperature_2m").optDouble(i)) + "°  ·  " + name(hc)));
            }
            // Four days.
            JSONObject d = o.getJSONObject("daily");
            org.json.JSONArray days = d.getJSONArray("time");
            java.text.SimpleDateFormat in = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US);
            java.text.SimpleDateFormat out = new java.text.SimpleDateFormat("EEEE", Locale.getDefault());
            for (int i = 0; i < Math.min(4, days.length()); i++) {
                int dc = d.getJSONArray("weather_code").optInt(i);
                String day = i == 0 ? (L.en ? "Today" : "Heute") : i == 1 ? (L.en ? "Tomorrow" : "Morgen")
                        : out.format(in.parse(days.getString(i)));
                rows.add(Sheet.Row.data(icon(dc, true), day,
                        Math.round(d.getJSONArray("temperature_2m_max").optDouble(i)) + "° / "
                                + Math.round(d.getJSONArray("temperature_2m_min").optDouble(i)) + "°"));
            }
            return rows;
        }, done);
    }

    /** A short word for a WMO weather code. */
    private static String name(int wmo) {
        boolean en = L.en;
        switch (kind(wmo)) {
            case 0: return en ? "Clear" : "Klar";
            case 1: return wmo == 1 ? (en ? "Mostly clear" : "Heiter") : wmo == 2 ? (en ? "Partly cloudy" : "Wolkig")
                    : (en ? "Overcast" : "Bedeckt");
            case 2: return en ? "Fog" : "Nebel";
            case 4: return en ? "Snow" : "Schnee";
            case 5: return en ? "Thunderstorm" : "Gewitter";
            default:
                if (wmo >= 51 && wmo <= 57) return en ? "Drizzle" : "Niesel";
                if (wmo >= 80 && wmo <= 82) return en ? "Showers" : "Schauer";
                return en ? "Rain" : "Regen";
        }
    }

    /** Places matching a name, as "name|lat|lon|label" items for the options. */
    static void search(final String name, Consumer<List<Hue.Item>> done) {
        Net.async(() -> {
            String url = "https://geocoding-api.open-meteo.com/v1/search?count=6&language=" + (L.en ? "en" : "de") + "&name="
                    + URLEncoder.encode(name, "UTF-8");
            JSONArray res = new JSONObject(Net.get(url)).optJSONArray("results");
            List<Hue.Item> out = new ArrayList<>();
            for (int i = 0; res != null && i < res.length(); i++) {
                JSONObject o = res.getJSONObject(i);
                StringBuilder label = new StringBuilder(o.optString("name"));
                if (!o.optString("admin1").isEmpty()) label.append(", ").append(o.optString("admin1"));
                if (!o.optString("country").isEmpty()) label.append(", ").append(o.optString("country"));
                out.add(new Hue.Item(o.optDouble("latitude") + "," + o.optDouble("longitude"),
                        label.toString(), o.optString("name")));
            }
            return out;
        }, done);
    }

    static void setPlace(Context c, Hue.Item place) {
        String[] ll = place.id.split(",");
        c.getSharedPreferences("foxtv", Context.MODE_PRIVATE).edit()
                .putFloat("w.lat", Float.parseFloat(ll[0])).putFloat("w.lon", Float.parseFloat(ll[1]))
                .putString("w.name", place.extra).remove("w.time").remove("w.temp").apply();
    }

    static void clear(Context c) {
        SharedPreferences.Editor e = c.getSharedPreferences("foxtv", Context.MODE_PRIVATE).edit();
        for (String k : new String[] {"w.lat", "w.lon", "w.name", "w.time", "w.temp", "w.code", "w.day"}) e.remove(k);
        e.apply();
    }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(Math.round(home.dp(30) + text.measureText(temp)), home.px(38));
    }

    @Override
    protected void onDraw(Canvas c) {
        float h = getHeight();
        int size = home.px(22), y = Math.round((h - size) / 2f);
        Drawable d = home.getDrawable(icon(code, day));
        if (d != null) {
            d = d.mutate();
            d.setTint(ink);
            d.setBounds(0, y, size, y + size);
            d.draw(c);
        }
        c.drawText(temp, home.dp(30), h / 2 + home.dp(7), text);
    }

    /** The Lucide symbol for a WMO weather code, by day or night. */
    private static int icon(int wmo, boolean day) {
        switch (kind(wmo)) {
            case 0: return day ? R.drawable.w_sun : R.drawable.w_moon;
            case 1: return wmo == 3 ? R.drawable.w_cloud : day ? R.drawable.w_cloud_sun : R.drawable.w_cloud_moon;
            case 2: return R.drawable.w_fog;
            case 4: return R.drawable.w_snow;
            case 5: return R.drawable.w_thunder;
            default: return R.drawable.w_rain;
        }
    }

    /** WMO weather codes in six groups: clear, cloudy, fog, rain, snow, thunder. */
    static int kind(int wmo) {
        if (wmo <= 0) return 0;
        if (wmo <= 3) return 1;
        if (wmo == 45 || wmo == 48) return 2;
        if (wmo >= 95) return 5;
        if ((wmo >= 71 && wmo <= 77) || wmo == 85 || wmo == 86) return 4;
        return 3;
    }
}
