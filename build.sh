#!/usr/bin/env bash
# Builds SpicyPlayer — native Spotify-style client (own UI, catalog + preview playback) without Gradle.
set -e

SDK="D:/Tools/android-sdk"
BT="$SDK/build-tools/35.0.0"
AJ="$SDK/platforms/android-35/android.jar"
JBR="/c/Program Files/Android/Android Studio/jbr/bin"
JAVA="$JBR/java.exe"
JAVAC="$JBR/javac.exe"
KEYTOOL="$JBR/keytool.exe"

PROJ="D:/Projects/SpicyPlayer"
SRC="$PROJ/src"
BUILD="$PROJ/build"
OUT="$PROJ/dist"
KS="$PROJ/keys/spicyplayer.p12"
KS_PASS="${SPICY_KS_PASS:-spicyplayer}"
VER_FILE="$PROJ/version.properties"

VERSION_CODE=1
VERSION_NAME="2.0.0"
if [ -f "$VER_FILE" ]; then
  VERSION_CODE="$(grep -E '^VERSION_CODE=' "$VER_FILE" | head -1 | cut -d= -f2 | tr -d '\r ')"
  VERSION_NAME="$(grep -E '^VERSION_NAME=' "$VER_FILE" | head -1 | cut -d= -f2 | tr -d '\r ')"
fi
echo "[ver] SpicyPlayer v$VERSION_NAME (code $VERSION_CODE)"

mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen" "$OUT" "$PROJ/keys"

if [ ! -f "$KS" ]; then
  "$KEYTOOL" -genkeypair -keystore "$KS" -storetype PKCS12 -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -alias spicyplayer -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=SpicyPlayer, O=MrPauk, C=UA" >/dev/null 2>&1
  echo "[key] generated $KS"
fi

echo "[1/6] aapt2 compile res"
"$BT/aapt2.exe" compile --dir "$PROJ/res" -o "$BUILD/res.zip"

echo "[2/6] aapt2 link"
mkdir -p "$BUILD/gen"
"$BT/aapt2.exe" link -o "$BUILD/base.apk" --manifest "$PROJ/AndroidManifest.xml" \
  -I "$AJ" --min-sdk-version 24 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -A "$PROJ/assets" --java "$BUILD/gen" "$BUILD/res.zip"

echo "[3/6] javac"
find "$SRC" "$BUILD/gen" -name "*.java" | sort > "$BUILD/sources.txt"
"$JAVAC" --release 11 -encoding UTF-8 -nowarn -classpath "$AJ" -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "[4/6] d8"
rm -f "$BUILD/dex/classes.dex"
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --lib "$AJ" --min-api 24 \
  --output "$BUILD/dex" $(find "$BUILD/classes" -name "*.class")

echo "[5/6] package"
python - "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/unsigned.apk" <<'PY'
import sys, zipfile
base, dex, out = sys.argv[1:4]
with zipfile.ZipFile(base) as zin, zipfile.ZipFile(out, 'w') as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex, 'classes.dex')
PY

echo "[6/6] zipalign + sign"
"$BT/zipalign.exe" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
"$JAVA" -jar "$BT/lib/apksigner.jar" sign --ks "$KS" --ks-type PKCS12 \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled false \
  --out "$OUT/SpicyPlayer.apk" "$BUILD/aligned.apk"
"$JAVA" -jar "$BT/lib/apksigner.jar" verify --print-certs "$OUT/SpicyPlayer.apk" | head -2
ls -la "$OUT/SpicyPlayer.apk"
