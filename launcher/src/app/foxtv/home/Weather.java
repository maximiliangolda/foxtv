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

    void load() {
        SharedPreferences s = prefs();
        temp = s.getString("w.temp", "");
        code = s.getInt("w.code", -1);
        day = s.getBoolean("w.day", true);
        setVisibility(s.contains("w.lat") && !temp.isEmpty() ? VISIBLE : GONE);
        requestLayout();
        invalidate();
        home.skyChanged();                                   // "Himmel" follows new weather at once
    }

    /** Fetches new values when the last ones are older than 30 minutes (or force). */
    void refresh(boolean force) {
        final SharedPreferences s = prefs();
        if (!s.contains("w.lat")) {
            setVisibility(GONE);
            home.skyChanged();
            return;
        }
        if (!force && System.currentTimeMillis() - s.getLong("w.time", 0) < EVERY_MS) return;
        final String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f"
                        + "&current=temperature_2m,weather_code,is_day&timezone=auto",
                s.getFloat("w.lat", 0), s.getFloat("w.lon", 0));
        Net.async(() -> new JSONObject(Net.get(url)).getJSONObject("current"), cur -> {
            if (cur == null) return;
            keep(s.edit(), cur).apply();
            load();
            setAlpha(0);
            animate().alpha(1).setDuration(400).start();
        });
    }

    /** The present weather for the pill. */
    private static SharedPreferences.Editor keep(SharedPreferences.Editor e, JSONObject cur) {
        return e.putString("w.temp", Math.round(cur.optDouble("temperature_2m")) + "°")
                .putInt("w.code", cur.optInt("weather_code"))
                .putBoolean("w.day", cur.optInt("is_day", 1) == 1)
                .putLong("w.time", System.currentTimeMillis());
    }

    /**
     * The forecast: now, the next hours in three-hour steps, and four days (all fit, nothing to scroll).
     * Open-Meteo, like the current weather: no key, no account, only the place's coordinates.
     * The last answer is kept, so the menu opens complete at once and only its values change;
     * its present weather also updates the pill, so both always agree.
     */
    static void forecast(Context c, Consumer<List<Sheet.Row>> done) {
        final SharedPreferences s = c.getSharedPreferences("foxtv", Context.MODE_PRIVATE);
        final String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f"
                        + "&current=temperature_2m,weather_code,is_day"
                        + "&hourly=temperature_2m,weather_code,is_day"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min&forecast_days=6&timezone=auto",
                s.getFloat("w.lat", 0), s.getFloat("w.lon", 0));
        final float lat = s.getFloat("w.lat", 0), lon = s.getFloat("w.lon", 0);
        Net.async(() -> {
            String json = Net.get(url);
            JSONObject o = new JSONObject(json);
            List<Sheet.Row> rows = rows(o, true);
            // Kept only while the place is still the one asked for (it may change while this loads).
            if (s.getFloat("w.lat", 0) == lat && s.getFloat("w.lon", 0) == lon && s.contains("w.lat")) {
                keep(s.edit().putString("w.fc", json), o.getJSONObject("current")).apply();
            }
            return rows;
        }, done);
    }

    /** The forecast as last fetched, or rows to fill in while it loads: the menu has its size at once. */
    static List<Sheet.Row> cached(Context c) {
        String json = c.getSharedPreferences("foxtv", Context.MODE_PRIVATE).getString("w.fc", null);
        try {
            if (json != null) return rows(new JSONObject(json), false);
        } catch (Exception e) {
            // too old or unreadable: placeholders below
        }
        List<Sheet.Row> rows = new ArrayList<>();
        java.util.Calendar cal = java.util.Calendar.getInstance();
        rows.add(Sheet.Row.data(R.drawable.w_cloud, L.en ? "Now" : "Jetzt", "", "–").faint());
        for (int k = 1; k <= 3; k++) {
            int hour = (cal.get(java.util.Calendar.HOUR_OF_DAY) + 3 * k) % 24;
            rows.add(Sheet.Row.data(R.drawable.w_cloud, hourLabel(hour), "", "–").faint());
        }
        java.text.SimpleDateFormat out = new java.text.SimpleDateFormat("EEEE", Locale.getDefault());
        for (int i = 0; i < 4; i++) {
            rows.add(Sheet.Row.data(R.drawable.w_cloud, dayLabel(i, out.format(cal.getTime())), "", "–").faint());
            cal.add(java.util.Calendar.DAY_OF_MONTH, 1);
        }
        return rows;
    }

    private static String hourLabel(int hour) {
        return L.en ? String.format(Locale.US, "%02d:00", hour) : hour + " Uhr";
    }

    private static String dayLabel(int i, String weekday) {
        return i == 0 ? (L.en ? "Today" : "Heute") : i == 1 ? (L.en ? "Tomorrow" : "Morgen") : weekday;
    }

    /**
     * Forecast rows from an Open-Meteo answer. A fresh one is read from the server's present hour;
     * a kept one (fresh false) from the device clock in the place's time, so it stays right for days,
     * and "now" then shows that hour's forecast.
     */
    private static List<Sheet.Row> rows(JSONObject o, boolean fresh) throws Exception {
        List<Sheet.Row> rows = new ArrayList<>();
        JSONObject h = o.getJSONObject("hourly");
        JSONArray times = h.getJSONArray("time");
        JSONObject cur = o.getJSONObject("current");
        String nowHour;
        if (fresh) {
            nowHour = cur.optString("time");
        } else {
            java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH", Locale.US);
            iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            nowHour = iso.format(new java.util.Date(System.currentTimeMillis() + o.optLong("utc_offset_seconds") * 1000));
        }
        nowHour = nowHour.length() >= 13 ? nowHour.substring(0, 13) : "";
        int at = -1;
        for (int i = 0; i < times.length(); i++) if (times.getString(i).startsWith(nowHour)) at = i;
        if (at < 0) {
            if (!fresh) throw new IllegalStateException("outdated");
            at = 0;
        }
        if (fresh) {
            int code = cur.optInt("weather_code");
            rows.add(Sheet.Row.data(icon(code, cur.optInt("is_day", 1) == 1), L.en ? "Now" : "Jetzt",
                    name(code), Math.round(cur.optDouble("temperature_2m")) + "°"));
        }
        // "Now" from a kept answer, then every third hour.
        for (int k = fresh ? 1 : 0; k <= 3; k++) {
            int i = at + 3 * k;
            if (i >= times.length()) break;
            int hc = h.getJSONArray("weather_code").optInt(i);
            rows.add(Sheet.Row.data(icon(hc, h.getJSONArray("is_day").optInt(i, 1) == 1),
                    k == 0 ? (L.en ? "Now" : "Jetzt") : hourLabel(Integer.parseInt(times.getString(i).substring(11, 13))),
                    name(hc), Math.round(h.getJSONArray("temperature_2m").optDouble(i)) + "°"));
        }
        // Four days, from the place's today.
        JSONObject d = o.getJSONObject("daily");
        JSONArray days = d.getJSONArray("time");
        int today = -1;
        for (int i = 0; nowHour.length() >= 10 && i < days.length(); i++) {
            if (days.getString(i).equals(nowHour.substring(0, 10))) today = i;
        }
        if (today < 0) {
            if (!fresh) throw new IllegalStateException("outdated");
            today = 0;
        }
        java.text.SimpleDateFormat in = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US);
        java.text.SimpleDateFormat out = new java.text.SimpleDateFormat("EEEE", Locale.getDefault());
        for (int i = 0; i < 4 && today + i < days.length(); i++) {
            int j = today + i;
            int dc = d.getJSONArray("weather_code").optInt(j);
            rows.add(Sheet.Row.data(icon(dc, true), dayLabel(i, out.format(in.parse(days.getString(j)))), name(dc),
                    Math.round(d.getJSONArray("temperature_2m_max").optDouble(j)) + "° / "
                            + Math.round(d.getJSONArray("temperature_2m_min").optDouble(j)) + "°"));
        }
        return rows;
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
                .putString("w.name", place.extra).remove("w.time").remove("w.temp").remove("w.fc").apply();
    }

    static void clear(Context c) {
        SharedPreferences.Editor e = c.getSharedPreferences("foxtv", Context.MODE_PRIVATE).edit();
        for (String k : new String[] {"w.lat", "w.lon", "w.name", "w.time", "w.temp", "w.code", "w.day", "w.fc"}) e.remove(k);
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
