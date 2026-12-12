#!/usr/bin/env bash
# FoxTV – Fire TV aufräumen und FoxTV als Startseite einrichten. Ohne Root, alles umkehrbar.
#
#   ./foxtv.sh connect <IP>   mit dem Fire TV verbinden (ADB über WLAN)
#   ./foxtv.sh all            install + debloat + privacy, fragt vor jedem Schritt
#   ./foxtv.sh install        FoxTV bauen/installieren, HOME-Taste übernehmen
#   ./foxtv.sh debloat        Werbung, Tracking und Telemetrie von Amazon abschalten
#   ./foxtv.sh privacy        Datenschutz-Einstellungen, geschützte Dienste bremsen, Private DNS
#   ./foxtv.sh update         neue FoxTV-Version bauen und einspielen (Einstellungen bleiben)
#   ./foxtv.sh airplay        AirPlay-Empfänger fürs iPhone/iPad installieren (F-Droid, Open Source)
#   ./foxtv.sh homeassistant  Home Assistant als Lichtquelle verbinden (statt Hue Bridge)
#   ./foxtv.sh status         was gerade eingestellt ist
#   ./foxtv.sh backup         FoxTV-Einstellungen sichern (Favoriten, Ordner, Look, Licht) nach backup/
#   ./foxtv.sh restore        gesicherte FoxTV-Einstellungen zurückspielen, z. B. nach einem Werksreset
#   ./foxtv.sh undo           alles zurück wie vorher (aus backup/<Seriennummer>.state)
#
# Mehrere Geräte: ADB_SERIAL=<ip:5555> ./foxtv.sh ...
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

PKG=app.foxtv.home
GUARD=$PKG/$PKG.Guard
DREAM=$PKG/$PKG.ClockDream          # frühere FoxTV-Uhr (entfernt), nur noch zum Zurücksetzen
APK=launcher/build/foxtv-home.apk
AMAZON_DREAM=com.amazon.ftv.screensaver/.app.services.ScreensaverService

ADB=${ADB:-adb}
command -v "$ADB" >/dev/null || ADB=$HOME/Android/Sdk/platform-tools/adb
[[ -x $ADB ]] || command -v "$ADB" >/dev/null || { echo "Fehler: adb nicht gefunden (Android platform-tools)" >&2; exit 1; }

a() { "$ADB" ${ADB_SERIAL:+-s "$ADB_SERIAL"} "$@"; }
sh_() { a shell "$@" </dev/null | tr -d '\r'; }
say() { printf '\n\033[1;38;5;208m▸ %s\033[0m\n' "$*"; }
info() { printf '  %s\n' "$*"; }
row() { printf '  %-46s %s\n' "$1" "$2"; }
# Fragt am Terminal; mit FOXTV_YES=1 gilt jeweils die Standardantwort (für Skripte).
input() {
  local r=""
  if [[ ${FOXTV_YES:-0} == 1 ]]; then printf '  %s (Standard)\n' "$1" >&2
  else read -r -p "  $1 " r </dev/tty; fi
  printf '%s' "$r"
}
ask() { local r; r=$(input "$1 [J/n]"); [[ -z $r || $r =~ ^[JjYy] ]]; }
ask_no() { local r; r=$(input "$1 [j/N]"); [[ $r =~ ^[JjYy] ]]; }
# Paketnamen einer Liste: Kommentare und Leerzeilen weg, erstes Wort.
list() { sed -e 's/#.*//' "$1" | awk 'NF {print $1}'; }

need_device() {
  # Mehrere Geräte (z. B. ein Emulator nebenbei): das einzige echte Gerät nehmen, sonst nachfragen.
  if [[ -z ${ADB_SERIAL:-} ]]; then
    local all real
    all=$("$ADB" devices | awk 'NR > 1 && $2 == "device" {print $1}')
    if (( $(printf '%s\n' "$all" | grep -c .) > 1 )); then
      real=$(printf '%s\n' "$all" | grep -v '^emulator-' || true)
      if (( $(printf '%s\n' "$real" | grep -c .) == 1 )); then ADB_SERIAL=$real
      else
        echo "Fehler: mehrere Geräte verbunden ($(echo $all)). Wähle eins: ADB_SERIAL=<Gerät> ./foxtv.sh …" >&2; exit 1
      fi
    fi
  fi
  [[ $(a get-state 2>/dev/null || true) == device ]] || {
    echo "Fehler: kein Fire TV verbunden. Erst: ./foxtv.sh connect <IP-Adresse>" >&2; exit 1; }
  SDK=$(sh_ getprop ro.build.version.sdk)
  SERIAL=$(sh_ getprop ro.serialno)
  [[ -n $SERIAL ]] || SERIAL=unknown
  mkdir -p backup
  STATE=backup/$SERIAL.state
  touch "$STATE"
}

# Merkt sich den Zustand vor der ersten Änderung, damit undo genau dorthin zurückkehrt.
# Format (Tab-getrennt): pkg <name> | setting <ns> <key> <alter Wert> | appops <pkg>
remember() {
  local key=$1 line=$2
  grep -qF -- "$key" "$STATE" || printf '%s\n' "$line" >> "$STATE"
}
remember_setting() {
  local old
  old=$(sh_ settings get "$1" "$2")
  remember "$(printf 'setting\t%s\t%s\t' "$1" "$2")" "$(printf 'setting\t%s\t%s\t%s' "$1" "$2" "$old")"
}

# Fire OS 6 verwirft "settings put" auf enabled_accessibility_services still; der Content-Provider nimmt es.
put_secure() {
  sh_ settings put secure "$1" "${2:-\"\"}" >/dev/null
  local got; got=$(sh_ settings get secure "$1")
  [[ $got == "$2" || ( -z $2 && $got == null ) ]] && return 0
  sh_ content insert --uri content://settings/secure --bind "name:s:$1" --bind "value:s:$2" >/dev/null
}

# Trägt FoxTVs Dienst ein (oder aus) und lässt andere Bedienungshilfen unangetastet.
set_guard() {
  local orig cur
  orig=$(sh_ settings get secure enabled_accessibility_services); [[ $orig == null ]] && orig=
  cur=$(printf '%s' "$orig" | tr ':' '\n' | { grep -vxF -e "$GUARD" -e "$PKG/.Guard" -e '' || true; } | paste -sd: -)
  [[ $1 == on ]] && cur=${cur:+$cur:}$GUARD
  # Erst leeren, dann setzen: so bindet Android einen Dienst neu, dessen Prozess beendet wurde.
  put_secure accessibility_enabled 0
  put_secure enabled_accessibility_services ""
  sleep 1
  if [[ -n $cur ]]; then
    put_secure enabled_accessibility_services "$cur"
    put_secure accessibility_enabled 1
  fi
}

# Alarme feuern normalerweise frühestens nach 5 s; der HOME-Wechsel braucht sie sofort.
# Bis Android 11 (Fire OS 7/8): settings global alarm_manager_constants; ab 12: device_config.
set_futurity() {
  local cur
  if (( SDK >= 31 )); then
    if [[ $1 == on ]]; then sh_ device_config put alarm_manager min_futurity 0 >/dev/null
    else sh_ device_config delete alarm_manager min_futurity >/dev/null || true; fi
    return
  fi
  cur=$(sh_ settings get global alarm_manager_constants); [[ $cur == null ]] && cur=
  cur=$(printf '%s' "$cur" | tr ',' '\n' | { grep -v '^min_futurity=' || true; } | paste -sd, -)
  [[ $1 == on ]] && cur=${cur:+$cur,}min_futurity=0
  if [[ -n $cur ]]; then sh_ settings put global alarm_manager_constants "$cur" >/dev/null
  else sh_ settings delete global alarm_manager_constants >/dev/null; fi
}

bg() {  # bg <pkg> allow|ignore : Hintergrundausführung
  sh_ appops set "$1" RUN_IN_BACKGROUND "$2" >/dev/null 2>&1 || true
  (( SDK >= 28 )) && { sh_ appops set "$1" RUN_ANY_IN_BACKGROUND "$2" >/dev/null 2>&1 || true; }
  return 0
}

# ------------------------------------------------------------------------------------------

cmd_connect() {
  local ip=${1:?Aufruf: ./foxtv.sh connect <IP-Adresse des Fire TV>}
  [[ $ip == *:* ]] || ip=$ip:5555
  info "Auf dem Fernseher erscheint gleich „USB-Debugging zulassen?“ – „Immer zulassen“ wählen."
  a connect "$ip"
  sleep 2
  a -s "$ip" get-state >/dev/null 2>&1 || { info "Noch nicht autorisiert: auf dem TV bestätigen und erneut ausführen."; exit 1; }
  ADB_SERIAL=$ip
  printf '  verbunden: %s · %s · Android-SDK %s\n' "$(sh_ getprop ro.product.model)" \
    "$(sh_ getprop ro.build.version.name)" "$(sh_ getprop ro.build.version.sdk)"
}

cmd_install() {
  need_device
  say "FoxTV installieren"
  if (( SDK < 28 )); then
    info "Hinweis: Fire OS 6 lässt keine fremden Bedienungshilfen zu – die HOME-Taste bleibt dort bei Amazon."
  fi
  if [[ ! -f $APK || ${REBUILD:-0} == 1 ]] || [[ -n $(find launcher/src launcher/res launcher/AndroidManifest.xml -newer "$APK" 2>/dev/null | head -1) ]]; then
    launcher/build.sh
  fi
  local out; out=$(a install -r "$APK" 2>&1 | grep -m1 -E 'Success|Failure|failed' || true)
  row "App" "${out:-?}"
  [[ $out == Success* ]] || { info "Installation fehlgeschlagen. Bei Signatur-Konflikt: adb uninstall $PKG"; exit 1; }

  remember_setting global alarm_manager_constants
  set_futurity on
  row "sofortiger HOME-Wechsel (min_futurity=0)" an
  remember_setting secure enabled_accessibility_services
  remember_setting secure accessibility_enabled
  set_guard on
  row "HOME-Taste → FoxTV" "an"
  # Damit Android FoxTV nicht im Hintergrund beendet.
  sh_ dumpsys deviceidle whitelist +$PKG >/dev/null 2>&1 || true
  # "Licht folgt Bild": einmal erlauben, damit Fire OS nicht bei jedem Start nachfragt.
  sh_ appops set $PKG PROJECT_MEDIA allow >/dev/null 2>&1 || true
  # App-Größen im App-Menü (☰): Android nennt sie nur mit Nutzungszugriff.
  sh_ appops set $PKG GET_USAGE_STATS allow >/dev/null 2>&1 || true

  # Der Bildschirmschoner bleibt der von Fire TV (Ambient Experience, Fotos).
  sh_ input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
  sh_ am start -n "$PKG/.Home" >/dev/null 2>&1 || true
  info "Fertig. Drück HOME auf der Fernbedienung."
}

cmd_debloat() {
  need_device
  say "Werbung, Tracking und Telemetrie abschalten"
  info "Pakete werden nur deaktiviert (pm disable-user), nie gelöscht. ./foxtv.sh undo holt alles zurück."
  local all disabled never targets p out
  all=$(sh_ pm list packages | sed 's/^package://')
  disabled=$(sh_ pm list packages -d | sed 's/^package://')
  never=$(list data/never-disable.txt)
  targets=$(list data/debloat.txt)
  if ask_no "Alexa abschalten? (Sprachtaste, „Alexa, finde meine Fernbedienung“ und Smart Home gehen dann nicht mehr)"; then
    targets+=$'\n'$(list data/alexa.txt)
  fi
  for p in $targets; do
    if grep -qxF "$p" <<<"$never"; then row "$p" "übersprungen (Systemkern)"; continue; fi
    # Ambient Experience and the screensaver are never touched, whatever a list says.
    case $p in *ambient*|*screensaver*|*dream*) row "$p" "übersprungen (Ambient/Bildschirmschoner)"; continue ;; esac
    grep -qxF "$p" <<<"$all" || continue
    if grep -qxF "$p" <<<"$disabled"; then row "$p" "schon aus"; continue; fi
    remember "$(printf 'pkg\t%s' "$p")" "$(printf 'pkg\t%s' "$p")"
    out=$(sh_ pm disable-user --user 0 "$p" 2>&1 || true)
    case $out in
      *"new state: disabled"*) row "$p" "aus" ;;
      *protected*|*Security*)
        remember "$(printf 'appops\t%s' "$p")" "$(printf 'appops\t%s' "$p")"
        bg "$p" ignore; row "$p" "geschützt → Hintergrund gesperrt" ;;
      *) row "$p" "Fehler: ${out:0:40}" ;;
    esac
  done
  info "Nach einem Fire-OS-Update kann Amazon Pakete wieder einschalten – dann einfach erneut ausführen."
}

cmd_privacy() {
  need_device
  say "Datenschutz-Einstellungen"
  local ns key val p
  while read -r ns key val; do
    [[ -z $ns || $ns == \#* ]] && continue
    remember_setting "$ns" "$key"
    sh_ settings put "$ns" "$key" "$val" >/dev/null
    row "$key" "$val"
  done < data/privacy-settings.txt

  say "Geschützte Amazon-Dienste (lassen sich nicht abschalten) im Hintergrund sperren"
  local all; all=$(sh_ pm list packages | sed 's/^package://')
  for p in $(list data/protected.txt); do
    grep -qxF "$p" <<<"$all" || continue
    remember "$(printf 'appops\t%s' "$p")" "$(printf 'appops\t%s' "$p")"
    bg "$p" ignore
    sh_ am force-stop "$p" >/dev/null 2>&1 || true
    row "$p" "Hintergrund gesperrt"
  done

  say "Private DNS (verschlüsselt, blockt Tracker für das ganze Gerät)"
  info "1) NextDNS – eigene Konfig-ID, Amazon-Tracking-Schutz einschaltbar (empfohlen)"
  info "2) AdGuard DNS – dns.adguard-dns.com, sofort, ohne Konto"
  info "3) Mullvad – adblock.dns.mullvad.net, ohne Konto"
  info "4) nichts ändern"
  local c host="" id; c=$(input "Auswahl [4]")
  case $c in
    1) id=$(input "NextDNS-ID (z. B. abc123):"); [[ -n $id ]] && host=$id.dns.nextdns.io ;;
    2) host=dns.adguard-dns.com ;;
    3) host=adblock.dns.mullvad.net ;;
  esac
  if [[ -n $host ]]; then
    remember_setting global private_dns_mode
    remember_setting global private_dns_specifier
    sh_ settings put global private_dns_specifier "$host" >/dev/null
    sh_ settings put global private_dns_mode hostname >/dev/null
    row "Private DNS" "$host"
    info "Falls eine App danach streikt: Prime Video & Co. bei NextDNS auf die Allowlist, oder ./foxtv.sh undo."
  fi
}

cmd_update() {
  need_device
  say "FoxTV aktualisieren"
  local before out
  before=$(sh_ dumpsys package $PKG | sed -n 's/^ *versionName=//p' | head -1)
  launcher/build.sh
  out=$(a install -r "$APK" 2>&1 | grep -m1 -E 'Success|Failure|failed' || true)
  row "App" "${before:-?} → $(grep -m1 '^VERSION_NAME=' launcher/build.sh | cut -d= -f2)  ${out:-?}"
  [[ $out == Success* ]] || { info "Fehlgeschlagen. Bei Signatur-Konflikt: launcher/foxtv.keystore ist nicht der ursprüngliche Schlüssel."; exit 1; }
  # Nach dem Update den HOME-Dienst sicher neu binden.
  set_guard on
  row "HOME-Taste → FoxTV" "an"
  # "Licht folgt Bild": einmal erlauben, damit Fire OS nicht bei jedem Start nachfragt.
  sh_ appops set $PKG PROJECT_MEDIA allow >/dev/null 2>&1 || true
  # App-Größen im App-Menü (☰): Android nennt sie nur mit Nutzungszugriff.
  sh_ appops set $PKG GET_USAGE_STATS allow >/dev/null 2>&1 || true
  # AirPlay-Empfänger: nicht mehr mit dem Fernseher starten (FoxTV startet ihn bei Bedarf).
  if [[ -n $(sh_ pm path io.github.jqssun.airplay 2>/dev/null) ]]; then
    for k in boot_auto_start run_in_background; do
      sh_ am broadcast -n io.github.jqssun.airplay/.SettingsReceiver -a io.github.jqssun.airplay.SET_SETTING \
        --es key "$k" --es value false >/dev/null 2>&1 || true
    done
    row "AirPlay" "nur auf Abruf über Streamen"
  fi
  # Die frühere FoxTV-Uhr gibt es nicht mehr: war sie eingestellt, kommt Amazons zurück.
  if [[ $(sh_ settings get secure screensaver_components 2>/dev/null) == "$DREAM" ]]; then
    sh_ settings put secure screensaver_components "$AMAZON_DREAM" >/dev/null 2>&1 || true
    row "Bildschirmschoner" "wieder der von Fire TV"
  fi
  sh_ am start -n "$PKG/.Home" >/dev/null 2>&1 || true
  info "Fertig. Favoriten, Ordner, Hue und Wetter bleiben erhalten."
}

cmd_airplay() {
  need_device
  say "AirPlay-Empfänger (io.github.jqssun.airplay, GPL-3.0, über F-Droid)"
  local id=io.github.jqssun.airplay code dir apk out
  if [[ ${1:-} != --neu ]] && sh_ pm path "$id" | grep -q '^package:'; then
    row "Installation" "schon vorhanden (neu laden: ./foxtv.sh airplay --neu)"
  else
    code=$(curl -fsS "https://f-droid.org/api/v1/packages/$id" | python3 -I -c 'import sys,json;print(json.load(sys.stdin)["suggestedVersionCode"])') \
      || { info "F-Droid nicht erreichbar."; exit 1; }
    dir=$(mktemp -d); apk=$dir/airplay.apk
    info "Lade Version $code von f-droid.org …"
    curl -fsSL -o "$apk" "https://f-droid.org/repo/${id}_${code}.apk" || { info "Download fehlgeschlagen."; exit 1; }
    local bt; bt=$(find "${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1)
    if [[ -x $bt/apksigner ]]; then
      "$bt/apksigner" verify "$apk" >/dev/null 2>&1 || { info "Signatur ungültig – abgebrochen."; rm -rf "$dir"; exit 1; }
      row "Signatur" "gültig"
    fi
    out=$(a install -r "$apk" 2>&1 | grep -m1 -E 'Success|Failure|failed' || true)
    rm -rf "$dir"
    row "Installation" "${out:-?}"
    [[ $out == Success* ]] || exit 1
  fi

  # Unsichtbar einbinden: einmal starten (sonst nimmt Android keine Einstellungen an), Namen
  # und Verhalten setzen, neu starten, zurück zu FoxTV. Danach läuft der Empfänger nur, wenn er
  # über Streamen › iPhone & iPad geöffnet ist; verbindet ein iPhone, geht er ins Vollbild.
  local name=${AIRPLAY_NAME:-FoxTV} k got
  sh_ am start -n "$id/.MainActivity" >/dev/null 2>&1; sleep 4
  set_ap() { sh_ am broadcast -n "$id/.SettingsReceiver" -a "$id.SET_SETTING" --es key "$1" --es value "$2" 2>&1; }
  set_ap server_name "$name" >/dev/null
  for k in auto_start launch_on_connect auto_fullscreen; do set_ap "$k" true >/dev/null; done
  # Nur auf Abruf, wie bei Android: nicht mit dem Fernseher starten, und beim Verlassen stoppen
  # (eine laufende Übertragung bricht nie ab). Geöffnet wird er über Streamen › iPhone & iPad.
  set_ap boot_auto_start false >/dev/null
  set_ap run_in_background false >/dev/null
  # Kontrolle: den Namen aus dem Empfänger zurücklesen.
  got=$(sh_ am broadcast -n "$id/.SettingsReceiver" -a "$id.LIST_SETTINGS" 2>&1 \
        | sed -n 's/.*"server_name":{"value":"\([^"]*\)".*/\1/p')
  row "Name am iPhone" "${got:-nicht lesbar}"
  [[ $got == "$name" ]] || info "Hinweis: Der Name wurde nicht übernommen – FoxTV setzt ihn beim nächsten Start selbst."
  # Fire OS 8 verbietet Hintergrund-Apps, sich selbst zu öffnen – außer sie dürfen über anderen
  # Apps einblenden. Ohne das erscheint die Übertragung erst, wenn man den Empfänger öffnet.
  sh_ appops set "$id" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true
  row "Bei Verbindung öffnen" "$(sh_ appops get "$id" SYSTEM_ALERT_WINDOW | grep -q allow && echo erlaubt || echo 'nicht möglich')"
  sh_ dumpsys deviceidle whitelist +"$id" >/dev/null 2>&1 || true
  sh_ am force-stop "$id" >/dev/null 2>&1
  sh_ am start -n "$id/.MainActivity" >/dev/null 2>&1; sleep 4
  sh_ am start -n "$PKG/.Home" >/dev/null 2>&1 || true
  row "Hintergrundbetrieb" "an (startet mit dem Fire TV)"
  info "Am iPhone: Kontrollzentrum › Bildschirmsynchronisierung › $name"
}

cmd_status() {
  need_device
  say "$(sh_ getprop ro.product.model) · $(sh_ getprop ro.build.version.name) · SDK $SDK"
  local v; v=$(sh_ dumpsys package $PKG | sed -n 's/^ *versionName=//p' | head -1)
  row "FoxTV" "${v:-nicht installiert}"
  row "HOME-Übernahme" "$(sh_ settings get secure enabled_accessibility_services | grep -qF "$GUARD" && echo an || echo aus)"
  row "Bildschirmschoner" "$(sh_ settings get secure screensaver_components)"
  row "Private DNS" "$(sh_ settings get global private_dns_mode) $(sh_ settings get global private_dns_specifier)"
  row "deaktivierte Pakete" "$(sh_ pm list packages -d | wc -l)"
  row "Sicherung" "$STATE ($(wc -l < "$STATE") Einträge)"
}

cmd_undo() {
  need_device
  say "Alles zurücksetzen"
  set_guard off
  row "HOME-Taste" "wieder bei Amazon"
  local kind x y z
  # Rückwärts, damit die ältesten Werte zuletzt gewinnen.
  while IFS=$'\t' read -r kind x y z; do
    case $kind in
      pkg) sh_ pm enable "$x" >/dev/null 2>&1 || true; row "$x" "an" ;;
      appops) bg "$x" allow; row "$x" "Hintergrund erlaubt" ;;
      setting)
        [[ $y == enabled_accessibility_services || $y == accessibility_enabled ]] && continue
        if [[ $z == null || -z $z ]]; then sh_ settings delete "$x" "$y" >/dev/null 2>&1 || true
        else sh_ settings put "$x" "$y" "$z" >/dev/null; fi
        row "$y" "$([[ $z == null || -z $z ]] && echo gelöscht || echo "$z")" ;;
    esac
  done < <(tac "$STATE")
  (( SDK >= 31 )) && set_futurity off
  # Ohne gemerkten Wert: Amazons Bildschirmschoner zurück, falls noch unserer aktiv ist.
  [[ $(sh_ settings get secure screensaver_components) == "$DREAM" ]] && sh_ settings put secure screensaver_components "$AMAZON_DREAM"
  sh_ dumpsys deviceidle whitelist -$PKG >/dev/null 2>&1 || true
  mv "$STATE" "$STATE.$(date +%Y%m%d-%H%M%S).undone"
  sh_ am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1 || true
  if ask_no "FoxTV auch deinstallieren?"; then a uninstall $PKG; fi
  info "Zurückgesetzt."
}

cmd_homeassistant() {
  need_device
  say "Home Assistant als Lichtquelle"
  info "Token: Home Assistant › dein Profil › Sicherheit › Langlebige Zugriffstokens › Token erstellen."
  local url token host ip out
  url=${HA_URL:-$(input "Adresse [http://homeassistant.local:8123]:")}
  url=${url:-http://homeassistant.local:8123}
  [[ $url == http* ]] || url="http://$url"
  # .local-Namen kann Fire OS nicht auflösen: hier am PC in die IP-Adresse übersetzen.
  host=$(printf '%s' "$url" | sed -E 's#^[a-zA-Z]+://([^/:]+).*#\1#')
  if [[ $host == *.local ]]; then
    ip=$(getent ahostsv4 "$host" 2>/dev/null | awk 'NR==1 {print $1}')
    if [[ -n $ip ]]; then url=${url/$host/$ip}; row "$host" "$ip"
    else info "$host nicht gefunden – bitte die IP-Adresse angeben."; return 1; fi
  fi
  if [[ -n ${HA_TOKEN:-} ]]; then token=$HA_TOKEN
  else read -r -s -p "  Token (bleibt unsichtbar): " token </dev/tty; echo; fi
  [[ -n $token ]] || { info "Abgebrochen."; return 1; }
  out=$(sh_ am broadcast -n "$PKG/.HaSetup" -a "$PKG.HOME_ASSISTANT" --es url "$url" --es token "$token" 2>&1 \
    | sed -n 's/.*data="\(.*\)".*/\1/p')
  if [[ $out == ok ]]; then
    row "Home Assistant" "verbunden ($url)"
    info "Jetzt in FoxTV: Licht › Bereich wählen."
  else
    row "Home Assistant" "${out:-keine Antwort – FoxTV aktuell? ./foxtv.sh update}"
    return 1
  fi
}

# FoxTV-Einstellungen als base64-JSON direkt aus der App (Empfänger nur für die ADB-Shell).
cmd_backup() {
  need_device
  say "FoxTV-Einstellungen sichern"
  local data file=backup/$SERIAL.foxtv
  data=$(sh_ am broadcast -n "$PKG/.Backup" -a "$PKG.EXPORT" 2>&1 | sed -n 's/.*data="\(.*\)".*/\1/p')
  [[ $data =~ ^[A-Za-z0-9+/=]+$ ]] || { row "Sicherung" "keine Antwort – FoxTV aktuell? ./foxtv.sh update"; return 1; }
  ( umask 077; printf '%s\n' "$data" > "$file" )
  row "Sicherung" "$file"
  info "Enthält auch die Kopplung mit Hue bzw. Home Assistant: nicht weitergeben."
}

cmd_restore() {
  need_device
  say "FoxTV-Einstellungen zurückspielen"
  local file=${1:-backup/$SERIAL.foxtv} out
  if [[ ! -f $file ]]; then
    # Nach einem Werksreset kann die Seriennummer dieselbe sein, sonst die neueste Sicherung.
    file=$(ls -t backup/*.foxtv 2>/dev/null | head -1 || true)
  fi
  [[ -n $file && -f $file ]] || { row "Sicherung" "keine gefunden (erst ./foxtv.sh backup)"; return 1; }
  [[ -n $(sh_ pm path $PKG 2>/dev/null) ]] || { row "FoxTV" "nicht installiert (erst ./foxtv.sh install)"; return 1; }
  ask "Einstellungen aus $file übernehmen? Die jetzigen werden ersetzt." || return 0
  out=$(sh_ am broadcast -n "$PKG/.Backup" -a "$PKG.IMPORT" --es data "$(tr -d '\n' < "$file")" 2>&1 \
    | sed -n 's/.*data="\(.*\)".*/\1/p')
  [[ $out == ok ]] || { row "Sicherung" "${out:-keine Antwort – FoxTV aktuell? ./foxtv.sh update}"; return 1; }
  # Neu starten, damit FoxTV die Einstellungen liest; danach den HOME-Dienst neu binden.
  sh_ am force-stop $PKG >/dev/null
  set_guard on
  sh_ am start -n "$PKG/.Home" >/dev/null 2>&1 || true
  row "Sicherung" "übernommen ($file)"
}

cmd_all() {
  need_device
  ask "FoxTV installieren und HOME-Taste übernehmen?" && cmd_install
  ask "Werbung/Tracking-Pakete abschalten?" && cmd_debloat
  ask "Datenschutz-Einstellungen setzen?" && cmd_privacy
  say "Zum Schluss: ADB wieder ausschalten"
  info "Einstellungen → Mein Fire TV → Entwickleroptionen → ADB-Debugging: AUS."
  info "FoxTV läuft auch ohne ADB weiter. Port 5555 offen zu lassen ist ein Sicherheitsrisiko."
}

case ${1:-} in
  connect) shift; cmd_connect "$@" ;;
  airplay) shift; cmd_airplay "$@" ;;
  homeassistant) cmd_homeassistant ;;
  install|update|debloat|privacy|status|undo|all|backup) "cmd_$1" ;;
  restore) shift; cmd_restore "$@" ;;
  *) sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'; exit 2 ;;
esac
