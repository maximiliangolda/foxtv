#!/usr/bin/env bash
# Builds launcher/build/foxtv-home.apk from the bare SDK tools: no Gradle, no libraries.
# Same approach as dumbtv home (MIT): aapt2, javac, d8, zipalign, apksigner.
# Needs a JDK (17+) and an Android SDK with platforms;android-25 and any build-tools.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

VERSION_CODE=6
VERSION_NAME=1.5
MIN_SDK=25

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
JAR=$SDK/platforms/android-$MIN_SDK/android.jar
BT=$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1 || true)
[[ -f $JAR ]] || { echo "Fehler: $JAR fehlt – sdkmanager 'platforms;android-$MIN_SDK'" >&2; exit 1; }
[[ -x $BT/aapt2 ]] || { echo "Fehler: keine build-tools in $SDK – sdkmanager 'build-tools;35.0.0'" >&2; exit 1; }

if [[ -z ${JAVA_HOME:-} || ! -x ${JAVA_HOME:-}/bin/javac ]]; then
  if [[ -x $HOME/Android/jdk-17/bin/javac ]]; then JAVA_HOME=$HOME/Android/jdk-17
  elif JAVAC=$(command -v javac); then JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$JAVAC")")")
  else echo "Fehler: kein JDK gefunden (JDK 17 empfohlen)" >&2; exit 1
  fi
fi
export JAVA_HOME

KEYSTORE=${FOXTV_KEYSTORE:-$PWD/foxtv.keystore}
KEYPASS=${FOXTV_KEYPASS:-foxtvhome}
if [[ ! -f $KEYSTORE ]]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" -alias home -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass "$KEYPASS" -keypass "$KEYPASS" -dname "CN=FoxTV" >/dev/null 2>&1
  echo "Signierschlüssel erzeugt: $KEYSTORE (aufheben: Updates brauchen denselben Schlüssel)"
fi

WORK=$(mktemp -d "${TMPDIR:-/tmp}/foxtv.XXXXXX")
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/gen" "$WORK/classes" build

"$BT/aapt2" compile --dir res -o "$WORK/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -A assets "$WORK/res.zip" \
  --min-sdk-version "$MIN_SDK" --target-sdk-version 28 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --java "$WORK/gen" -o "$WORK/app.apk"

find src "$WORK/gen" -name '*.java' > "$WORK/sources.txt"
"$JAVA_HOME/bin/javac" --release 8 -Xlint:all -Xlint:-options -Werror -encoding UTF-8 \
  -classpath "$JAR" -d "$WORK/classes" @"$WORK/sources.txt"

find "$WORK/classes" -name '*.class' > "$WORK/classes.txt"
"$BT/d8" --release --min-api "$MIN_SDK" --lib "$JAR" --output "$WORK" @"$WORK/classes.txt"
(cd "$WORK" && python3 -I -c "import zipfile; zipfile.ZipFile('app.apk', 'a', zipfile.ZIP_DEFLATED).write('classes.dex')")

"$BT/zipalign" -f -p 4 "$WORK/app.apk" "$WORK/aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEYPASS" --key-pass "pass:$KEYPASS" \
  --out build/foxtv-home.apk "$WORK/aligned.apk"

perms=$("$BT/aapt2" dump permissions build/foxtv-home.apk | grep -c 'uses-permission' || true)
printf 'gebaut: launcher/build/foxtv-home.apk  %s KB  %s Berechtigungen\n' \
  "$(( $(wc -c < build/foxtv-home.apk) / 1024 ))" "$perms"
