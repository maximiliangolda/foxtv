# FoxTV

**English** · [Deutsch](README.de.md)

A lean, ad-free home screen for the Fire TV Stick, plus a script that switches off Amazon's ads,
tracking and telemetry. No root, everything reversible.

Built from the ideas of [dumbtv](https://github.com/humblemuzzu/dumbtv) (debloat lists, HOME
takeover, building without Gradle) and
[cleanyourtv-firetv](https://github.com/GaneshVarma1/cleanyourtv-firetv) (Apple-TV-style
launcher), with its own design for OLED TVs.

| Home | Recently used | Folders & all apps |
|---|---|---|
| ![Home](docs/screenshots/1-start.png) | ![Recently used](docs/screenshots/2-zuletzt-verwendet.png) | ![All apps](docs/screenshots/3-alle-apps.png) |
| **App menu (☰)** | **Options** | **Lights (Philips Hue)** |
| ![Menu](docs/screenshots/4-app-menue.png) | ![Options](docs/screenshots/5-optionen.png) | ![Lights](docs/screenshots/6-licht.png) |
| **Cast** | **Search** | **Weather forecast** |
| ![Cast](docs/screenshots/7-streamen.png) | ![Search](docs/screenshots/8-suche.png) | ![Weather](docs/screenshots/9-wetter.png) |

*(Screenshots from the Android TV emulator with placeholder apps, in German. FoxTV also speaks
English: Options › Language. On a Fire TV you see your own apps with their banners.)*

## What FoxTV is

- **About 200 KB**, plain Java, no libraries (about 64 KB of it is the Inter font).
- **Two permissions:** *wake lock*, only so that the light can be set back when the TV is switched off,
  before the stick falls asleep – and *Internet*, only for these destinations (all in `Net.java`): the **Hue Bridge** or
  **Home Assistant on your home network** and **Open-Meteo** for the weather (only your place's coordinates, at most every
  30 minutes and when you open the forecast).
  No analytics, no account, no other servers, no storage access.
  Check it: `aapt2 dump permissions launcher/build/foxtv-home.apk`
- **OLED design:** pure black as the base (pixels off), with a soft gradient in the color of the
  focused app on top (like Google TV) and its heavily blurred artwork.
- **Depth like Apple TV:** uniform cards without frames; the focused one stands out with a fine light
  ring, a glow in its color and a sheen, swings in slightly from the direction you came from, and shows
  its name underneath. At the end of a row it gently bumps; apps open with a zoom out of the card.
- **Layout like Apple TV / Google TV:** date, buttons and time at the top; below, the "top shelf" with
  the focused app's name and info ("Favorite · Opened 2 hr ago"); then **Favorites** (large cards,
  your order), **Recently used** and folders (compact rows) and **All apps** (A–Z). No ads, no
  recommendations. The history stays on the device and can be cleared in the options.
- **Typography:** Inter (free, SIL OFL), trimmed to Latin characters.
- **Depth:** the row you are in stands in front, the others step back a little; the focused card casts a
  soft shadow in its color, and every card has a fine light along its top edge. When a menu or an app
  opens, the home screen moves back a little.
- **Measured motion:** the app name at the top slides in from the direction you press; the page settles
  with a slight spring between rows; when you come back, the rows arrive one after another. The
  background drifts and breathes slowly (can be switched off: Options › Moving background). While an app
  runs, FoxTV draws nothing.
- **Sounds:** Fire TV's own navigation sounds (Settings › Display & Audio › Audio).
- **Smooth animations:** cards lift with a light spring, rows and the page glide instead of jumping,
  and the home screen fades in softly when you come back.
- **Floating menus** (☰ and options) like tvOS: a frosted-glass card on the right with a margin to the
  edge (the home screen shows through, blurred), a white highlight glides from row to row; when a list
  goes on, it fades out softly at the bottom.
- **Screensaver:** Fire TV's own, or the **Ambient Experience** (photos, widgets on the 4K Max) –
  FoxTV and `debloat` leave it alone. Set it in Fire TV Settings › Display & Audio.

### Features

- **Philips Hue "cinema light"** (light bulb at the top): the bridge is found automatically and paired
  with its button; pick a room or zone, switch scenes, lights on/off. **Cinema automation:** when an app
  starts (favorites only or all; AirPlay always counts; always, or from sunset to sunrise as calculated
  for the weather place, from 6 pm without one) a scene or lights off; back on FoxTV "as before",
  "tile color" or another scene – each gliding over 3 seconds. Switch the TV off and the light comes back
  as before (or goes off, as you choose). A dark room stays dark, and FoxTV never switches on a light that is
  off. The bridge's certificate is remembered when pairing and checked afterwards.
  **Light follows picture** (under "While watching"): the lamps of an entertainment area from the Hue
  app take on the colors at their place in the picture, 25 times a second – over the Hue
  Entertainment API, encrypted (DTLS), without any extra library. Works for apps without copy
  protection (YouTube, public broadcasters' apps, Plex/Jellyfin/Kodi, AirPlay, games); Netflix, Prime
  Video, Disney+ & co. give any screen capture only black, so the room stays dark like a cinema. For
  those, the Hue Play HDMI Sync Box is the way. If you paired before version 1.5, pair once more for this.
  When an app shows only black because of copy protection, after 3 seconds the light takes on the app's
  own color, dimmed (Netflix red, Disney+ blue …).
- **Home Assistant instead of a Hue Bridge** (`./foxtv.sh homeassistant`, address and long-lived access
  token): FoxTV then controls the lamps of a Home Assistant area – Zigbee, Matter, IKEA, Hue, WLED and
  anything else Home Assistant knows. Scenes, lights on/off and the whole cinema automation work the
  same; "light follows picture" gives all lamps one shared color there, at most twice a second, so the
  Zigbee network is not flooded. Other Zigbee lamps paired directly to the Hue Bridge work anyway;
  "light follows picture" over Hue Entertainment needs entertainment-capable Hue lamps.
- **Cast** (screen icon at the top): iPhone/iPad via **AirPlay** with the open-source receiver
  [jqssun/android-airplay-server](https://github.com/jqssun/android-airplay-server) (`./foxtv.sh airplay`),
  Android phones via Fire TV screen mirroring, YouTube/Netflix as usual via the cast icon.
- **App folders:** ☰ on an app › Folder. One folder gets a row of its own; from two folders on they share
  one "Folders" row of small cards with a preview of their apps – OK opens a folder, ☰ edits it.
- **Weather** next to the clock (Options › Weather › Search place). The pill can be selected (right of
  the settings): OK shows the next hours and four days, at once from the last forecast while the new one loads.
- **Storage:** the options show the free space, the app menu (☰) the size of the app including data
  and cache (for that, `foxtv.sh` grants usage access once).
- **Help for the Pro buttons 1 & 2** in the options.
- **App search** (magnifier at the top): type a name, start the app. Films and series still via the
  microphone button.
- **Backgrounds:** **Ambient** (like Google TV: light in the selected card's colour, with a second
  colour from its artwork), **Glow** (one luminous light in the app's colour), **Sky** (time of day and
  weather at your weather place, like the iPhone Weather app but quieter: drifting clouds, fog, drizzle,
  rain, snow, lightning, twinkling stars), **Graphite** (for TVs without OLED, like Fire TV's
  classic background) and **Black**. Under a fine film grain.
- **Back button** goes up one level in menus (e.g. Scenes › Lights), as on tvOS.
- **Language:** System (default), Deutsch or English.
- **Fast:** the background is painted once per tile change instead of on every frame.
- **AirPlay on demand:** the receiver does not start with the TV, only when you choose
  "iPhone & iPad" under Cast – like Android, its own screen then opens; connect from the iPhone and it
  goes full screen at once. Leave it without a connection and it stops again. On the iPhone it is
  called "FoxTV". If you go to the home screen during a stream, it keeps playing small, and the pill
  "AirPlay playing · Full screen" brings it back with one press of OK.

### Controls (Alexa Voice Remote Pro)

| Button | Effect |
|---|---|
| OK | open the app |
| ☰ Menu, or hold OK | app menu: favorite on/off, move, hide, app info |
| ☰ on the round buttons at the top | FoxTV options |
| Back / Home | back to the first favorite |
| Hold Home | Fire OS quick menu (unchanged) |

**Options:** Language (System · Deutsch · English), Background (Ambient · Glow · Sky · Graphite · Black), moving background, Clock (24 h/12 h), weather place, folders, bring back hidden apps, free storage,
clear history, help for the Pro buttons, Fire TV settings, open Amazon's home screen.

You assign the two free buttons of the Pro remote to your favorite apps in the Fire TV settings
(Remotes) – that works independently of FoxTV. The **remote finder** ("Alexa, find my remote") needs
Alexa; that is why Alexa stays on by default when cleaning up.

## Setup (about 10 minutes)

On the PC: `adb` (Android platform-tools) – and to build it yourself, JDK 17 and the Android SDK
(`platforms;android-25`, `build-tools`).

**On the Fire TV:**
1. Settings → My Fire TV → About → press the device name 7 times ("You are now a developer").
2. Settings → My Fire TV → Developer options → **ADB debugging: ON**.
3. Settings → My Fire TV → About → Network: note the **IP address**.

**On the PC:**
```sh
./foxtv.sh connect 192.168.178.50   # your IP; confirm "Always allow" on the TV
./foxtv.sh all                      # asks before every step
```

Or one at a time:

| Command | What happens |
|---|---|
| `./foxtv.sh install` | build and install FoxTV, take over the HOME button |
| `./foxtv.sh debloat` | disable ~40 Amazon packages for ads, tracking (ACR), telemetry, experiments |
| `./foxtv.sh privacy` | ad ID and usage data off, block protected Amazon services in the background, optional **Private DNS** |
| `./foxtv.sh update` | install a new FoxTV version – favorites, folders, Hue and weather stay |
| `./foxtv.sh airplay` | install the AirPlay receiver for iPhone/iPad (from F-Droid, signature is checked) |
| `./foxtv.sh homeassistant` | connect Home Assistant as the light source (address and token, checked at once) |
| `./foxtv.sh status` | current state |
| `./foxtv.sh undo` | everything back exactly (from `backup/<serial>.state`) |
| `./foxtv.sh backup` | saves FoxTV's settings (favourites, folders, look, weather place, light pairing) to `backup/<serial>.foxtv` |
| `./foxtv.sh restore` | puts them back, e.g. after a factory reset or on a second stick |

The script's own messages are in German.

**Switch ADB off again afterwards** (Developer options → ADB debugging: OFF). FoxTV keeps running
without ADB; an open port 5555 on your home network is a security risk.

### Private DNS
Blocks trackers for the whole device, encrypted (DNS over TLS), without an extra app on the stick:
- **NextDNS** (recommended): free account, turn on "Native Tracking Protection → Amazon", allow
  single domains if something breaks.
- **AdGuard DNS** or **Mullvad**: no account, right away.

If Ambient photos stop loading afterwards, the DNS filter blocks Amazon's image servers – with NextDNS
allow the affected domain (the log shows it), or take Private DNS back with `./foxtv.sh undo`.

## How the HOME button works

Fire OS allows no other default launcher. So FoxTV uses (like dumbtv) an accessibility service that
**only** notices when Amazon's home screen appears and replaces it with FoxTV at once (Amazon's screen
is covered in black meanwhile). It does not read screen content.
**Light follows picture** uses Android's screen capture at 64×36 pixels, only while an app runs and the
feature is chosen; the images never leave the device, only the averaged color per lamp goes to the Hue
Bridge. `foxtv.sh install`/`update` allows the capture once (`appops … PROJECT_MEDIA allow`), so Fire OS
does not ask on every start. From the list of open windows FoxTV uses one fact only: whether the AirPlay
receiver is running as a picture-in-picture window (for the pill "AirPlay playing · Full screen"). While
the receiver is in front, FoxTV also checks only whether its menu has a selected tab: that is how it
notices that a stream has ended, or that the receiver opened by itself without a picture, and returns to
the home screen. No text is read.
`min_futurity=0` makes the switch happen without Android's usual 5-second delay.
dumbtv has tested this approach on, among others, the **Fire TV Stick 4K Max** (1st gen Fire OS 7.7,
2nd gen Fire OS 8.1).

Limits: a short black moment (~0.3 s) after HOME is normal. After Fire OS updates Amazon can re-enable
disabled packages – then run `./foxtv.sh debloat` again.

## Project

```
foxtv.sh                  setup, debloat, privacy, undo
tools/make_logo.py        builds the logo and banner
data/                     package lists (from dumbtv, MIT)
launcher/build.sh         builds the APK with aapt2/javac/d8 – no Gradle
launcher/src/…/Home.java      home screen, keys, menus
launcher/src/…/Tile.java      card: depth, glow, sheen
launcher/src/…/Ambient.java   background: Ambient, Glow, Sky, Graphite, Black
launcher/src/…/SkyFx.java     the moving weather of "Sky"
launcher/src/…/Art.java       load banners/icons, find their color, blur
launcher/src/…/Sheet.java     side menu panel and FoxTV's own keyboard
launcher/src/…/Glass.java     frosted-glass background of the menus
launcher/src/…/Chip.java      buttons at the top (icon → pill with text)
launcher/src/…/Ui.java        font (assets/fonts, Inter, OFL)
launcher/src/…/Guard.java     HOME takeover (ported from dumbtv)
launcher/src/…/Hue.java       Philips Hue: pairing, rooms, scenes, cinema automation, sunset
launcher/src/…/HueSync.java   light follows picture: 64×36 capture, color per lamp
launcher/src/…/Dtls.java      small DTLS 1.2 PSK client for the Hue Entertainment API
launcher/src/…/Ha.java        Home Assistant: areas, scenes, lamps (REST API)
launcher/src/…/HaSetup.java   takes address and token from foxtv.sh (adb only)
launcher/src/…/Backup.java    settings backup and restore for foxtv.sh (adb only)
launcher/src/…/Weather.java   weather (Open-Meteo) and its icons
launcher/src/…/Net.java       the only network code (Hue Bridge, Open-Meteo)
```

Keep `launcher/foxtv.keystore`: updates must be signed with the same key.

## License

MIT. Font: Inter © The Inter Project Authors, SIL Open Font License
(`launcher/assets/fonts/OFL-Inter.txt`). Icons: [Lucide](https://lucide.dev), ISC license
(`launcher/LICENSE-Lucide-ISC.txt`). Contains code and lists from dumbtv (MIT, © dumbtv contributors,
`licenses/dumbtv-MIT.txt`); concepts from cleanyourtv-firetv (MIT, © Gathin,
`licenses/cleanyourtv-firetv-MIT.txt`).

FoxTV is a private hobby project and has no connection to Amazon, Apple, Google, Philips/Signify or Fox.
Fire TV, Alexa, AirPlay, Apple TV, Google TV and Philips Hue are trademarks of their respective owners
and are named only to describe what FoxTV works with. Use at your own risk; `./foxtv.sh undo` reverts
the changes on the Fire TV.
