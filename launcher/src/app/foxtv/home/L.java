package app.foxtv.home;

import android.content.Context;
import android.content.res.Resources;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Language: System (default), Deutsch or English. The texts are written in German in the code;
 * {@link #s} gives the English version when English is active. Parts joined with "  ·  " are
 * translated one by one, and anything without an entry (app names, room names) stays as it is.
 */
final class L {
    static final String[] NAMES = {"System", "Deutsch", "English"};
    static boolean en;
    private static Locale system;

    private L() {}

    /** Reads the setting and sets the locale for dates and clocks. Call before building views. */
    static void init(Context c) {
        if (system == null) system = Resources.getSystem().getConfiguration().getLocales().get(0);
        int mode = c.getSharedPreferences("foxtv", Context.MODE_PRIVATE).getInt("lang", 0);
        if (mode == 1) {
            en = false;
            Locale.setDefault(Locale.GERMANY);
        } else if (mode == 2) {
            en = true;
            Locale.setDefault(Locale.UK);
        } else {
            en = !"de".equals(system.getLanguage());
            Locale.setDefault(system);
        }
    }

    static String s(String de) {
        if (!en || de == null) return de;
        String e = EN.get(de);
        if (e != null) return e;
        if (de.contains("  ·  ")) {
            String[] parts = de.split("  ·  ");
            StringBuilder b = new StringBuilder();
            for (String p : parts) {
                if (b.length() > 0) b.append("  ·  ");
                b.append(s(p));
            }
            return b.toString();
        }
        return de;
    }

    /** "vor 5 Min." / "5 min ago" and so on; days after a week as a date. */
    static String ago(long then, long now) {
        long m = (now - then) / 60000;
        if (m < 60) return en ? m + " min ago" : "vor " + m + " Min.";
        long h = m / 60;
        if (h < 24) return en ? h + " hr ago" : "vor " + h + " Std.";
        long d = h / 24;
        if (d < 7) return en ? (d == 1 ? "yesterday" : d + " days ago") : (d == 1 ? "gestern" : "vor " + d + " Tagen");
        return new java.text.SimpleDateFormat(en ? "d MMM" : "d. MMM", Locale.getDefault()).format(new java.util.Date(then));
    }

    private static final Map<String, String> EN = new HashMap<>();

    private static void put(String... pairs) {
        for (int i = 0; i + 1 < pairs.length; i += 2) EN.put(pairs[i], pairs[i + 1]);
    }

    static {
        put(// home screen
            "Favoriten", "Favorites", "Zuletzt verwendet", "Recently used", "Alle Apps", "All apps",
            "Suchen", "Search", "Streamen", "Cast", "Licht", "Lights", "Optionen", "Options",
            "Einstellungen", "Settings", "Apps nach Namen finden", "Find apps by name",
            "Vom Handy auf den Fernseher", "From your phone to the TV",
            "Fire TV-Einstellungen", "Fire TV settings",
            "Favorit", "Favorite", "Gerade eben geöffnet", "Just opened", "Noch nicht geöffnet", "Not opened yet",
            "☰ auf einer App drücken, um sie hier anzuheften", "press ☰ on an app to pin it here",
            "Verschieben mit ◀ ▶, ablegen mit OK", "Move with ◀ ▶, drop with OK",
            "Nicht verfügbar", "Not available");
        put(// app menu
            "Öffnen", "Open", "Aus Favoriten", "Remove from favorites", "Zu Favoriten", "Add to favorites",
            "Verschieben", "Move", "Ordner", "Folder", "Ausblenden", "Hide", "App-Info", "App info");
        put(// options
            "Hintergrund", "Background", "Uhr", "Clock", "Sprache", "Language",
            "Wetter", "Weather", "Ausgeblendet", "Hidden", "Verlauf löschen", "Clear history",
            "Pro-Tasten 1 & 2", "Pro buttons 1 & 2", "Amazon-Startseite", "Amazon home screen",
            "Ambient", "Ambient", "Farbverlauf", "Gradient", "Schwarz", "Black", "Graphit", "Graphite",
            "Schiefer", "Slate", "Mitternacht", "Midnight",
            "24 Stunden", "24-hour", "12 Stunden", "12-hour",
            "OK zeigt sie wieder", "OK shows it again", "Keine ausgeblendeten Apps", "No hidden apps",
            "Startseite anpassen", "Customize the home screen", "Speicher", "Storage",
            "Vorhersage", "Forecast", "Keine Verbindung", "No connection");
        put(// search
            "App-Name", "App name", "Keine App gefunden", "No app found", "Filme & Serien: Mikrofon-Taste", "Movies & shows: microphone button");
        put(// folders
            "Neuer Ordner …", "New folder …", "Neuer Ordner", "New folder", "z. B. Kinder", "e.g. Kids",
            "Aus Ordner nehmen", "Remove from folder",
            "Noch keine Ordner. ☰ auf einer App › Ordner", "No folders yet. ☰ on an app › Folder",
            "Umbenennen", "Rename", "Nach oben", "Move up", "Nach unten", "Move down", "Löschen", "Delete");
        put(// casting
            "Einrichten", "Set up", "Am PC einmal ausführen:", "Run once on your PC:",
            "Empfänger für iPhone & iPad", "Receiver for iPhone & iPad",
            "HOME gedrückt halten › Spiegeln", "Hold HOME › Mirroring",
            "YouTube & Netflix: Cast-Symbol in der App", "YouTube & Netflix: cast icon in the app",
            "Im selben WLAN", "On the same Wi-Fi", "iPhone: Bildschirmsynchronisierung › FoxTV", "iPhone: Screen Mirroring › FoxTV", "Läuft", "Playing",
            "AirPlay läuft  ·  Vollbild", "AirPlay playing  ·  Full screen",
            "Übertragung vom iPhone", "Streaming from iPhone");
        put(// Hue
            "Szenen", "Scenes", "Licht an", "Lights on", "Licht aus", "Lights off", "Automatik", "Automation",
            "Beim Schauen", "While watching", "Startseite", "Home screen", "Raum", "Room", "Trennen", "Disconnect",
            "Bridge antwortet nicht", "Bridge not responding", "Erneut versuchen", "Try again",
            "Keine Szenen in diesem Raum", "No scenes in this room", "Wie vorher", "As before",
            "Kachelfarbe", "Tile color", "Unverändert", "Unchanged", "An", "On", "Aus", "Off",
            "Bei Favoriten", "For favorites", "Bei allen Apps", "For all apps",
            "Wenn eine App startet", "When an app starts", "Zurück auf der Startseite", "Back on the home screen",
            "Keine Räume gefunden", "No rooms found", "Raum oder Zone", "Room or zone",
            "Suche Bridge …", "Searching for bridge …", "IP-Adresse eingeben …", "Enter IP address …",
            "IP-Adresse", "IP address", "Keine Bridge gefunden", "No bridge found",
            "Knopf auf der Bridge drücken, dann:", "Press the button on the bridge, then:",
            "Verbinden", "Connect", "Koppeln", "Pair", "Mit Hue verbunden", "Connected to Hue",
            "Knopf noch nicht gedrückt", "Button not pressed yet", "Hue getrennt", "Hue disconnected",
            "Bridge nicht erreichbar", "Bridge unreachable", "Fehler", "Error",
            "Home Assistant: am PC ./foxtv.sh homeassistant", "Home Assistant: on the PC ./foxtv.sh homeassistant",
            "Hue oder Home Assistant", "Hue or Home Assistant", "Bereich", "Area", "Bereich mit Lampen", "Area with lights",
            "Fernseher aus", "TV off",
            "Bewegter Hintergrund", "Moving background",
            "Zeitraum", "When", "Immer", "Always", "Ab Sonnenuntergang", "From sunset", "Ab 18 Uhr", "From 6 pm",
            "Licht folgt Bild", "Light follows picture", "Entertainment-Bereich", "Entertainment area",
            "Einmal neu koppeln, dann geht es", "Pair once more to use it", "Neu koppeln", "Pair again",
            "In der Hue-App anlegen:", "Create one in the Hue app:",
            "Einstellungen › Entertainment-Bereiche", "Settings › Entertainment areas",
            "Nicht bei Netflix, Prime & Co. (Kopierschutz)", "Not with Netflix, Prime & co. (copy protection)");
        put(// weather
            "Ort suchen …", "Search place …", "Stadt", "City", "Suche …", "Searching …",
            "Nichts gefunden", "Nothing found", "Ort wählen", "Choose place", "Kein Ort", "No place");
        put(// Pro remote
            "Pro-Tasten", "Pro buttons", "Apps auf 1 & 2 legen", "Put apps on 1 & 2",
            "1.  App öffnen", "1.  Open the app", "2.  Taste 1 oder 2 gedrückt halten", "2.  Hold button 1 or 2",
            "Nur Apps aus dem Amazon Appstore", "Only apps from the Amazon Appstore",
            "Verlegt? „Alexa, finde meine Fernbedienung“", "Lost it? “Alexa, find my remote”");
    }
}
