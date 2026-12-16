#!/usr/bin/env bash
# WaveBeat manual APK build (no Gradle): aapt2 + javac + d8 +
# zipalign + apksigner. Used locally and by GitHub Actions.
#
# Required environment:
#   ANDROID_HOME        Android SDK root (platforms/android-34,
#                       build-tools/34.0.0)
#   KEYSTORE_PATH       path to the release keystore (.jks)
#   KEYSTORE_PASSWORD   keystore password
#   KEY_ALIAS           signing key alias (default: music)
#   KEY_PASSWORD        key password (default: KEYSTORE_PASSWORD)
# Optional:
#   OUT                 output APK path (default: WaveBeat.apk)
#   VERSION_NAME / VERSION_CODE  override manifest version
set -euo pipefail
cd "$(dirname "$0")"

OUT="${OUT:-$PWD/WaveBeat.apk}"
BUILD="$PWD/build"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$(dirname "$OUT")"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then echo "ANDROID_HOME is not set"; exit 1; fi
AAPT2="$(find "$SDK/build-tools" -name aapt2 -type f | sort | tail -1)"
D8="$(find "$SDK/build-tools" -name d8 -type f | sort | tail -1)"
ZIPALIGN="$(find "$SDK/build-tools" -name zipalign -type f | sort | tail -1)"
APKSIGNER="$(find "$SDK/build-tools" -name apksigner -type f | sort | tail -1)"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
for v in AAPT2 D8 ZIPALIGN APKSIGNER; do
  if [ -z "${!v}" ]; then echo "MISSING: $v"; exit 1; fi
done
[ -f "$ANDROID_JAR" ] || { echo "MISSING: $ANDROID_JAR"; exit 1; }
: "${KEYSTORE_PATH:?KEYSTORE_PATH is not set}"
: "${KEYSTORE_PASSWORD:?KEYSTORE_PASSWORD is not set}"
KEY_ALIAS="${KEY_ALIAS:-music}"
KEY_PASSWORD="${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"

APP=app/src/main
# --- binary assets from base64 sources (icons/avatar) ---
bash tools/materialize-assets.sh
MANIFEST="$APP/AndroidManifest.xml"
if [ -n "${VERSION_NAME:-}" ] || [ -n "${VERSION_CODE:-}" ]; then
  MANIFEST="$BUILD/AndroidManifest.xml"
  cp "$APP/AndroidManifest.xml" "$MANIFEST"
  [ -n "${VERSION_NAME:-}" ] && sed -i "s/android:versionName=\"[^\"]*\"/android:versionName=\"$VERSION_NAME\"/" "$MANIFEST"
  [ -n "${VERSION_CODE:-}" ] && sed -i "s/android:versionCode=\"[^\"]*\"/android:versionCode=\"$VERSION_CODE\"/" "$MANIFEST"
fi

# --- resources + manifest (+ assets when present) ---
"$AAPT2" compile --dir "$APP/res" -o "$BUILD/compiled.zip"
AAPT_ARGS=(-o "$BUILD/unsigned.apk" -I "$ANDROID_JAR"
  --manifest "$MANIFEST" --java "$BUILD/gen"
  --min-sdk-version 26 --target-sdk-version 34)
[ -d "$APP/assets" ] && AAPT_ARGS+=(-A "$APP/assets")
"$AAPT2" link "${AAPT_ARGS[@]}" "$BUILD/compiled.zip"

# --- compile Java (source 8 for clean d8 desugaring) ---
find "$APP/java" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -classpath "$ANDROID_JAR" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

# --- dex ---
"$D8" --release --min-api 26 --lib "$ANDROID_JAR" \
  --output "$BUILD/dex" $(find "$BUILD/classes" -name '*.class')

# --- pack dex into apk ---
python3 - "$BUILD/unsigned.apk" "$BUILD/dex" <<'PY'
import sys, zipfile, os, glob
apk, dexdir = sys.argv[1], sys.argv[2]
dexes = sorted(glob.glob(os.path.join(dexdir, '*.dex')))
assert dexes, 'no dex produced'
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    for dex in dexes:
        z.write(dex, os.path.basename(dex))
print('packed:', ', '.join(os.path.basename(d) for d in dexes))
PY

# --- align + sign ---
"$ZIPALIGN" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
"$APKSIGNER" sign --ks "$KEYSTORE_PATH" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KEYSTORE_PASSWORD" --key-pass "pass:$KEY_PASSWORD" \
  --out "$OUT" "$BUILD/aligned.apk"

echo "=== verify ==="
"$APKSIGNER" verify --verbose "$OUT"
"$AAPT2" dump badging "$OUT" | head -5
ls -lh "$OUT"
