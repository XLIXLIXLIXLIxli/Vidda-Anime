#!/bin/bash
# Ручная сборка Vida Anime без Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Использование: bash build-apk.sh <versionCode> <versionName>
set -euo pipefail
cd "$(dirname "$0")"
VC="${1:?versionCode}"; VN="${2:?versionName}"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
PLATFORM="$SDK/platforms/$(ls "$SDK/platforms" | sort -V | tail -1)/android.jar"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
JAVAC="$JAVA_HOME/bin/javac"
LIBS="libs/webkit-1.10.0.jar:libs/core-1.1.0.jar:libs/annotation-1.2.0.jar"
OUT=build/manual
APK="build/outputs/apk/debug/vida-anime-$VN.apk"

rm -rf "$OUT/classes" "$OUT/generated" "$OUT/dex"
mkdir -p "$OUT/classes" "$OUT/generated" "$OUT/dex" "$(dirname "$APK")"

"$BT/aapt2" compile --dir src/main/res -o "$OUT/resources.zip"
sed 's/<manifest /<manifest package="ru.vida.anime" /' src/main/AndroidManifest.xml > "$OUT/AndroidManifest.xml"
"$BT/aapt2" link -I "$PLATFORM" --manifest "$OUT/AndroidManifest.xml" \
  --min-sdk-version 23 --target-sdk-version 35 --debug-mode \
  --version-code "$VC" --version-name "$VN" \
  --java "$OUT/generated" -o "$OUT/base.apk" "$OUT/resources.zip"

"$JAVAC" --release 17 -nowarn -encoding UTF-8 -cp "$PLATFORM:$LIBS" -d "$OUT/classes" \
  $(find src/main/java "$OUT/generated" -name '*.java')
(cd "$OUT/classes" && jar cf ../classes.jar .) 2>/dev/null || \
  (cd "$OUT/classes" && "$JAVA_HOME/bin/jar" cf ../classes.jar .)

"$BT/d8" --min-api 23 --lib "$PLATFORM" --output "$OUT/dex" \
  "$OUT/classes.jar" libs/webkit-1.10.0.jar libs/core-1.1.0.jar libs/annotation-1.2.0.jar

cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -qj ../unsigned.apk classes*.dex)
rm -f "$OUT/aligned.apk"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
if [ ! -f "$OUT/debug.keystore" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$OUT/debug.keystore" \
    -storepass android -keypass android -alias androiddebugkey -dname 'CN=Android Debug,O=Android,C=US' \
    -keyalg RSA -validity 10000
fi
"$BT/apksigner" sign --ks "$OUT/debug.keystore" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --out "$APK" "$OUT/aligned.apk"
echo "APK: $APK"
