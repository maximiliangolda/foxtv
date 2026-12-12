# FoxTV

[English](README.md) · **Deutsch**

Ein schlanker, werbefreier Startbildschirm für den Fire TV Stick und ein Skript, das Amazons
Werbung, Tracking und Telemetrie abschaltet. Kein Root, alles umkehrbar.

Gebaut aus den Ideen von [dumbtv](https://github.com/humblemuzzu/dumbtv) (Debloat-Listen,
HOME-Übernahme, Bau ohne Gradle) und
[cleanyourtv-firetv](https://github.com/GaneshVarma1/cleanyourtv-firetv) (Apple-TV-artiger
Launcher), mit eigenem Design für OLED-Fernseher.

| Start | Zuletzt verwendet | Ordner & alle Apps |
|---|---|---|
| ![Start](docs/screenshots/1-start.png) | ![Zuletzt](docs/screenshots/2-zuletzt-verwendet.png) | ![Alle Apps](docs/screenshots/3-alle-apps.png) |
| **App-Menü (☰)** | **Optionen** | **Licht (Philips Hue)** |
| ![Menü](docs/screenshots/4-app-menue.png) | ![Optionen](docs/screenshots/5-optionen.png) | ![Licht](docs/screenshots/6-licht.png) |
| **Streamen** | **Suche** | **Wetter-Vorschau** |
| ![Streamen](docs/screenshots/7-streamen.png) | ![Suche](docs/screenshots/8-suche.png) | ![Wetter](docs/screenshots/9-wetter.png) |

*(Screenshots aus dem Android-TV-Emulator mit Platzhalter-Apps; auf dem Fire TV stehen dort deine Apps mit ihren Bannern, Datum und Zeitangaben auf Deutsch.)*

## Was FoxTV ist

- **Rund 200 KB**, reines Java, keine Bibliotheken (davon ~64 KB für die Schrift Inter).
- **Zwei Berechtigungen:** *Wake Lock*, nur damit beim Ausschalten des Fernsehers das Licht noch
  zurückgesetzt wird, bevor der Stick einschläft – und *Internet*, nur für diese Ziele (alles in `Net.java`): die **Hue Bridge** bzw.
  **Home Assistant im Heimnetz** und **Open-Meteo** fürs Wetter (nur die Koordinaten deines Orts, höchstens alle 30 Min. und
  wenn du die Vorhersage öffnest).
  Keine Analyse, kein Konto, keine anderen Server, kein Speicherzugriff.
  Prüfen: `aapt2 dump permissions launcher/build/foxtv-home.apk`
- **OLED-Design:** reines Schwarz als Basis (Pixel aus), darüber ein weicher Farbverlauf aus der
  Farbe der gewählten App (wie bei Google TV) und ihr stark weichgezeichnetes Artwork.
- **Tiefe wie bei Apple TV:** einheitliche Karten ohne Rahmen; die gewählte hebt sich mit feinem hellem
  Rand, Farbglühen und Lichtreflex ab, kippt beim Ansteuern leicht aus der Richtung, aus der du kommst,
  und zeigt ihren Namen darunter. Am Ende einer Reihe „stößt“ sie sanft an; Apps öffnen mit Zoom aus der Karte.
- **Aufbau wie Apple TV / Google TV:** oben Datum, Knöpfe und Uhrzeit; darunter der „Top Shelf“ mit
  Name und Info der gewählten App („Favorit · Zuletzt geöffnet vor 2 Std.“); dann **Favoriten**
  (große Karten, deine Reihenfolge), **Zuletzt verwendet** und Ordner (kompakte Reihen) und
  **Alle Apps** (A–Z). Keine Werbung, keine Empfehlungen. Der Verlauf bleibt nur auf dem Gerät und
  lässt sich in den Optionen löschen.
- **Typografie:** Inter (frei, SIL OFL), auf lateinische Zeichen gekürzt.
- **Tiefe:** Die Reihe, in der du bist, steht vorne, die anderen treten leicht zurück; die gewählte Kachel
  wirft einen weichen Schatten in ihrer Farbe, jede Kachel hat einen feinen Lichtsaum oben. Öffnet sich ein
  Menü oder eine App, weicht die Startseite ein Stück nach hinten.
- **Bewegung mit Maß:** Der App-Name oben gleitet aus der Richtung, in die du drückst; die Seite federt beim
  Reihenwechsel leicht nach; beim Zurückkommen blenden die Reihen gestaffelt ein. Der Hintergrund wandert
  und atmet langsam (abschaltbar: Optionen › Bewegter Hintergrund). Läuft eine App, zeichnet FoxTV nichts.
- **Töne:** die Navigationstöne von Fire TV selbst (Einstellungen › Display & Audio › Audio).
- **Flüssige Animationen:** Karten heben sich mit leichter Federung, Reihen und Seite gleiten weich
  statt zu springen, beim Zurückkehren blendet der Startbildschirm sanft ein.
- **Schwebende Menüs** (☰ und Optionen) wie bei tvOS: eine Milchglas-Karte rechts mit Abstand zum Rand
  (die Startseite scheint unscharf durch), ein weißes Auswahlfeld gleitet von Zeile zu Zeile; geht eine
  Liste weiter, läuft sie unten weich aus.
- **Bildschirmschoner:** der von Fire TV bzw. der **Ambient-Modus** (Fotos, Widgets auf dem 4K Max) –
  FoxTV und `debloat` fassen ihn nicht an. Einstellen: Fire-TV-Einstellungen › Display & Audio.

### Funktionen

- **Philips Hue „Kino-Licht“** (Glühbirne oben): Bridge wird automatisch gefunden, per Knopf gekoppelt;
  Raum/Zone wählen, Szenen schalten, Licht an/aus. **Kino-Automatik:** beim Start einer App (nur
  Favoriten oder alle; AirPlay zählt immer; immer oder ab Sonnenuntergang bis -aufgang, berechnet für
  den Wetter-Ort, ohne Ort ab 18 Uhr) eine Szene oder Licht aus, zurück auf FoxTV „Wie vorher“,
  „Kachelfarbe“ oder eine andere Szene – jeweils sanft über 3 Sekunden. Schaltest du den Fernseher
  aus, kommt das Licht wie vorher zurück (oder geht aus, einstellbar). Ein dunkler Raum bleibt dunkel, und ausgeschaltetes Licht
  schaltet FoxTV nie von selbst ein. Das Zertifikat der Bridge wird beim Koppeln gemerkt und danach geprüft.
  **Licht folgt Bild** (unter „Beim Schauen“): die Lampen eines Entertainment-Bereichs aus der Hue-App
  nehmen 25-mal pro Sekunde die Farben an ihrer Stelle im Bild an – über die Hue Entertainment API,
  verschlüsselt (DTLS), ohne Zusatzbibliothek. Gilt für Apps ohne Kopierschutz (YouTube, Mediatheken,
  Plex/Jellyfin/Kodi, AirPlay, Spiele); Netflix, Prime Video, Disney+ & Co. liefern jeder Bildaufnahme
  nur Schwarz, dort bleibt es dunkel wie im Kino. Für diese ist die Hue Play HDMI Sync Box der Weg.
  Wer vor Version 1.5 gekoppelt hat, koppelt dafür einmal neu. Zeigt eine App wegen Kopierschutz nur
  Schwarz, nimmt das Licht nach 3 Sekunden gedimmt die Farbe der App an (Netflix rot, Disney+ blau …).
- **Home Assistant statt Hue Bridge** (`./foxtv.sh homeassistant`, Adresse und langlebiges Zugriffstoken):
  dann steuert FoxTV die Lampen eines Bereichs aus Home Assistant – Zigbee, Matter, IKEA, Hue, WLED und
  alles andere, was Home Assistant kennt. Szenen, Licht an/aus und die ganze Kino-Automatik funktionieren
  gleich; „Licht folgt Bild“ gibt dort allen Lampen eine gemeinsame Farbe, höchstens zweimal pro Sekunde,
  damit das Zigbee-Netz nicht überlastet. Andere Zigbee-Lampen direkt an der Hue Bridge funktionieren
  ohnehin; „Licht folgt Bild“ über Hue Entertainment braucht entertainment-fähige Hue-Lampen.
- **Streamen** (Bildschirm-Symbol oben): iPhone/iPad per **AirPlay** über den quelloffenen Empfänger
  [jqssun/android-airplay-server](https://github.com/jqssun/android-airplay-server) (`./foxtv.sh airplay`),
  Android-Handys per Fire-TV-Bildschirmspiegelung, YouTube/Netflix wie gewohnt per Cast-Symbol.
- **App-Ordner:** ☰ auf einer App › Ordner. Ein Ordner bekommt eine eigene Reihe; ab zwei Ordnern teilen sie
  sich eine Reihe „Ordner“ mit kleinen Karten samt Vorschau ihrer Apps – OK öffnet einen Ordner, ☰ bearbeitet ihn.
- **Wetter** neben der Uhr (Optionen › Wetter › Ort suchen). Die Pille lässt sich anwählen (rechts neben
  den Einstellungen): OK zeigt die nächsten Stunden und vier Tage, sofort aus der letzten Vorhersage, während die neue lädt.
- **Speicher:** Optionen zeigen den freien Platz, das App-Menü (☰) die Größe der App samt Daten und Cache
  (dafür erlaubt `foxtv.sh` einmalig den Nutzungszugriff).
- **Hilfe zu den Pro-Tasten 1 & 2** in den Optionen.
- **App-Suche** (Lupe oben): Namen eintippen, App starten. Filme & Serien weiter per Mikrofon-Taste.
- **Hintergründe:** **Ambient** (wie bei Google TV: Licht in der Farbe der gewählten Kachel, dazu eine
  zweite Farbe aus ihrem Bild), **Glow** (ein leuchtendes Licht in der App-Farbe), **Himmel** (Tageszeit und
  Wetter am Wetter-Ort, wie die Wetter-App des iPhones, nur ruhiger: ziehende Wolken, Nebel, Niesel, Regen,
  Schnee, Blitze, funkelnde Sterne), **Graphit** (für Fernseher ohne OLED, angelehnt an den
  klassischen Fire-TV-Hintergrund) und **Schwarz**. Unter feinem Filmkorn.
- **Zurück-Taste** führt in Menüs eine Ebene höher (z. B. Szenen › Licht), wie bei tvOS.
- **Sprache:** System (Standard), Deutsch oder English.
- **Schnell:** Der Hintergrund wird pro Kachelwechsel einmal vorgerechnet, statt bei jedem Bild neu gezeichnet.
- **AirPlay auf Abruf:** Der Empfänger startet nicht mit dem Fernseher, sondern erst, wenn du in Streamen
  „iPhone & iPad“ wählst – wie bei Android öffnet sich dann seine Oberfläche; verbindest du vom iPhone,
  geht er sofort ins Vollbild. Verlässt du ihn ohne Verbindung, stoppt er wieder. Am iPhone heißt er „FoxTV“.
  Gehst du während der Übertragung zur Startseite, läuft sie klein weiter, und die Pille
  „AirPlay läuft · Vollbild“ holt sie mit einem Druck auf OK zurück.

### Bedienung (Alexa Sprachfernbedienung Pro)

| Taste | Wirkung |
|---|---|
| OK | App öffnen |
| ☰ Menü oder OK lange drücken | App-Menü: Favorit an/aus, Verschieben, Ausblenden, App-Info |
| ☰ auf den runden Knöpfen oben | FoxTV-Optionen |
| Zurück / Home | zurück zur ersten Favoriten-App |
| Home lange drücken | Fire-OS-Schnellmenü (unverändert) |

**Optionen:** Sprache (System · Deutsch · English), Hintergrund (Ambient · Glow · Himmel · Graphit · Schwarz), bewegter Hintergrund, Uhr (24 h/12 h),
Wetter-Ort, Ordner, ausgeblendete Apps zurückholen, freier Speicher, Verlauf löschen, Hilfe zu den Pro-Tasten,
Fire-TV-Einstellungen, Amazon-Startseite öffnen.

Die zwei frei belegbaren Tasten der Pro-Fernbedienung belegst du in den Fire-TV-Einstellungen
(Fernbedienungen) mit deinen Lieblings-Apps – das funktioniert unabhängig von FoxTV.
Der **Fernbedienungs-Finder** („Alexa, finde meine Fernbedienung“) braucht Alexa; deshalb bleibt
Alexa beim Aufräumen standardmäßig an.

## Einrichtung (ca. 10 Minuten)

Voraussetzung auf dem PC: `adb` (Android platform-tools) – zum Selbstbauen außerdem JDK 17 und das
Android-SDK (`platforms;android-25`, `build-tools`). Auf diesem Rechner liegt alles unter `~/Android`.

**Am Fire TV:**
1. Einstellungen → Mein Fire TV → Info → 7× auf den Gerätenamen drücken („Du bist jetzt Entwickler“).
2. Einstellungen → Mein Fire TV → Entwickleroptionen → **ADB-Debugging: AN**.
3. Einstellungen → Mein Fire TV → Info → Netzwerk: **IP-Adresse** notieren.

**Am PC:**
```sh
./foxtv.sh connect 192.168.178.50   # deine IP; am TV „Immer zulassen“ bestätigen
./foxtv.sh all                      # fragt vor jedem Schritt
```

Oder einzeln:

| Befehl | Was passiert |
|---|---|
| `./foxtv.sh install` | FoxTV bauen und installieren, HOME-Taste übernehmen |
| `./foxtv.sh debloat` | ~40 Amazon-Pakete für Werbung, Tracking (ACR), Telemetrie, Experimente deaktivieren |
| `./foxtv.sh privacy` | Werbe-ID/Nutzungsdaten aus, geschützte Amazon-Dienste im Hintergrund sperren, optional **Private DNS** |
| `./foxtv.sh update` | neue FoxTV-Version einspielen – Favoriten, Ordner, Hue, Wetter bleiben |
| `./foxtv.sh airplay` | AirPlay-Empfänger fürs iPhone/iPad installieren (von F-Droid, Signatur wird geprüft) |
| `./foxtv.sh homeassistant` | Home Assistant als Lichtquelle verbinden (Adresse und Token, wird sofort geprüft) |
| `./foxtv.sh status` | aktueller Stand |
| `./foxtv.sh undo` | alles exakt zurück (aus `backup/<Seriennummer>.state`) |
| `./foxtv.sh backup` | sichert die FoxTV-Einstellungen (Favoriten, Ordner, Look, Wetter-Ort, Licht-Kopplung) nach `backup/<Seriennummer>.foxtv` |
| `./foxtv.sh restore` | spielt sie zurück, z. B. nach einem Werksreset oder auf einen zweiten Stick |

**Danach ADB wieder ausschalten** (Entwickleroptionen → ADB-Debugging: AUS). FoxTV läuft ohne ADB weiter;
ein offener Port 5555 im Heimnetz ist ein Sicherheitsrisiko.

### Private DNS
Blockt Tracker für das ganze Gerät, verschlüsselt (DNS-over-TLS), ohne Zusatz-App auf dem Stick:
- **NextDNS** (empfohlen): kostenloses Konto, „Native Tracking Protection → Amazon“ einschalten,
  bei Problemen einzelne Domains erlauben.
- **AdGuard DNS** oder **Mullvad**: ohne Konto, sofort.

Falls Ambient-Fotos danach nicht mehr laden, blockt der DNS-Filter Amazons Bilderserver – bei NextDNS
die betroffene Domain erlauben (Protokoll zeigt sie), oder Private DNS mit `./foxtv.sh undo` zurücknehmen.

## Wie die HOME-Taste funktioniert

Fire OS lässt keinen anderen Standard-Launcher zu. FoxTV nutzt deshalb (wie dumbtv) eine
Bedienungshilfe, die **nur** bemerkt, wann Amazons Startseite erscheint, und sie sofort durch FoxTV
ersetzt (Amazons Seite wird dabei schwarz abgedeckt). Sie liest keine Bildschirminhalte.
**Licht folgt Bild** nutzt Androids Bildschirmaufnahme in 64×36 Pixeln, nur solange eine App läuft und die
Funktion gewählt ist; die Bilder verlassen das Gerät nicht, zur Hue-Bridge gehen nur die gemittelten Farben
je Lampe. `foxtv.sh install`/`update` erlaubt die Aufnahme einmalig (`appops … PROJECT_MEDIA allow`), damit
Fire OS nicht bei jedem Start fragt. Aus der Liste der offenen Fenster nutzt FoxTV nur eine Angabe: ob der AirPlay-Empfänger gerade als Bild-im-Bild-Fenster läuft (für die Pille „AirPlay läuft · Vollbild“). Solange der Empfänger vorne ist, prüft FoxTV außerdem nur, ob sein Menü einen ausgewählten Tab hat: So erkennt es, dass die Übertragung geendet hat oder sich der Empfänger ungefragt ohne Bild geöffnet hat, und kehrt zur Startseite zurück. Texte werden dabei nicht gelesen.
`min_futurity=0` sorgt dafür, dass der Wechsel ohne Android-typische 5-Sekunden-Verzögerung passiert.
Getestet ist dieses Verfahren bei dumbtv u. a. auf dem **Fire TV Stick 4K Max** (1. Gen. Fire OS 7.7,
2. Gen. Fire OS 8.1).

Grenzen: Ein kurzer schwarzer Moment (~0,3 s) nach HOME ist normal. Nach Fire-OS-Updates kann Amazon
deaktivierte Pakete wieder einschalten – dann `./foxtv.sh debloat` erneut ausführen.

## Projekt

```
foxtv.sh                  Setup, Debloat, Datenschutz, Undo
tools/make_logo.py        erzeugt Logo und Banner
data/                     Paketlisten (aus dumbtv, MIT)
launcher/build.sh         baut die APK mit aapt2/javac/d8 – kein Gradle
launcher/src/…/Home.java      Startbildschirm, Tasten, Menüs
launcher/src/…/Tile.java      Kachel: Tiefe, Glühen, Lichtreflex
launcher/src/…/Ambient.java   Hintergrund: Ambient, Glow, Himmel, Graphit, Schwarz
launcher/src/…/SkyFx.java     das bewegte Wetter von „Himmel“
launcher/src/…/Art.java       Banner/Icons laden, Farbe bestimmen, Weichzeichnen
launcher/src/…/Sheet.java     seitliches Menü-Panel und eigene Tastatur
launcher/src/…/Glass.java     Milchglas-Hintergrund der Menüs
launcher/src/…/Chip.java      Knöpfe oben (Icon → Pille mit Text)
launcher/src/…/Ui.java        Schrift (assets/fonts, Inter, OFL)
launcher/src/…/Guard.java     HOME-Übernahme (Port aus dumbtv)
launcher/src/…/Hue.java       Philips Hue: Koppeln, Räume, Szenen, Kino-Automatik, Sonnenuntergang
launcher/src/…/HueSync.java   Licht folgt Bild: Bildaufnahme 64×36, Farben je Lampe
launcher/src/…/Dtls.java      kleiner DTLS-1.2-PSK-Client für die Hue Entertainment API
launcher/src/…/Ha.java        Home Assistant: Bereiche, Szenen, Lampen (REST-API)
launcher/src/…/HaSetup.java   nimmt Adresse und Token von foxtv.sh entgegen (nur über adb)
launcher/src/…/Backup.java    Sicherung und Wiederherstellung der Einstellungen für foxtv.sh (nur über adb)
launcher/src/…/Weather.java   Wetter (Open-Meteo) und seine Symbole
launcher/src/…/Net.java       der einzige Netzwerk-Code (Hue Bridge, Open-Meteo)
```

`launcher/foxtv.keystore` aufheben: Updates müssen mit demselben Schlüssel signiert sein.

## Lizenz

MIT. Schrift: Inter © The Inter Project Authors, SIL Open Font License
(`launcher/assets/fonts/OFL-Inter.txt`). Symbole: [Lucide](https://lucide.dev), ISC-Lizenz
(`launcher/LICENSE-Lucide-ISC.txt`). Enthält Code und Listen aus dumbtv (MIT, © dumbtv contributors,
`licenses/dumbtv-MIT.txt`); Konzepte aus cleanyourtv-firetv (MIT, © Gathin,
`licenses/cleanyourtv-firetv-MIT.txt`).

FoxTV ist ein privates Hobbyprojekt und steht in keiner Verbindung zu Amazon, Apple, Google, Philips/Signify
oder Fox. Fire TV, Alexa, AirPlay, Apple TV, Google TV und Philips Hue sind Marken ihrer jeweiligen Inhaber
und werden nur genannt, um zu beschreiben, womit FoxTV zusammenarbeitet. Nutzung auf eigene Verantwortung;
`./foxtv.sh undo` macht die Änderungen am Fire TV rückgängig.
