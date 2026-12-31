#!/usr/bin/env bash
# WaveBeat manual APK build (no Gradle): aapt2 + javac + d8 +
# zipalign + apksigner. Used locally and by GitHub Actions.
#
# Required environment:
#   ANDROID_HOME        Android SDK root (prefers platforms/android-34
#                       + build-tools/34.0.0, falls back to the newest
#                       platform/build-tools actually installed)
#   KEYSTORE_PATH       path to the release keystore (.jks)
#   KEYSTORE_PASSWORD   keystore password
#   KEY_ALIAS           signing key alias (default: music)
#   KEY_PASSWORD        key password (default: KEYSTORE_PASSWORD)
# Optional:
#   OUT                 output APK path (default: WaveBeat.apk)
#   VERSION_NAME / VERSION_CODE  override manifest version
set -euo pipefail
cd "$(dirname "$0")"

OUT="${OUT:-$HOME/workspace/goals/music-player-refinement/files/Music.apk}"
# Local defaults (CI sets these explicitly; secret unchanged)
[ -d "$HOME/workspace/android-toolchain/android-sdk" ] && ANDROID_HOME="${ANDROID_HOME:-$HOME/workspace/android-toolchain/android-sdk}"
KEYSTORE_PATH="${KEYSTORE_PATH:-$PWD/keystore/music-release.jks}"
if [ -z "${KEYSTORE_PASSWORD:-}" ] && [ -f "$PWD/keystore/keystore-password.txt" ]; then KEYSTORE_PASSWORD="$(cat "$PWD/keystore/keystore-password.txt")"; fi
BUILD="$PWD/build"
# Stale classes/dex must never leak into a build
rm -rf "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$(dirname "$OUT")" "$(dirname "$OUT")"

for d in "$HOME"/workspace/android-toolchain/jdk-*/bin; do [ -x "$d/javac" ] && PATH="$d:$PATH"; done
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
  for candidate in /usr/local/lib/android/sdk "$HOME/Android/Sdk"; do
    if [ -d "$candidate" ]; then SDK="$candidate"; break; fi
  done
fi
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
  echo "Android SDK not found (ANDROID_HOME='${ANDROID_HOME:-}' ANDROID_SDK_ROOT='${ANDROID_SDK_ROOT:-}')"
  exit 1
fi
echo "Using Android SDK: $SDK"

# Platform: prefer android-34, else newest android-<n> with android.jar.
ANDROID_JAR=""
if [ -f "$SDK/platforms/android-34/android.jar" ]; then
  ANDROID_JAR="$SDK/platforms/android-34/android.jar"
else
  for d in "$SDK"/platforms/android-*; do
    [ -f "$d/android.jar" ] || continue
    n="${d##*android-}"; case "$n" in *[!0-9]*|'') continue;; esac
    if [ -z "$ANDROID_JAR" ] || [ "$n" -gt "${ANDROID_JAR_N:-0}" ]; then
      ANDROID_JAR="$d/android.jar"; ANDROID_JAR_N="$n"
    fi
  done
fi

# Build-tools: prefer 34.0.0, else newest version dir that has ALL
# of aapt2, d8, zipalign, apksigner (version-sorted, not lexical).
BT_DIR=""
if [ -x "$SDK/build-tools/34.0.0/aapt2" ] && [ -x "$SDK/build-tools/34.0.0/d8" ] \
   && [ -x "$SDK/build-tools/34.0.0/zipalign" ] && [ -x "$SDK/build-tools/34.0.0/apksigner" ]; then
  BT_DIR="$SDK/build-tools/34.0.0"
else
  for d in $(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V); do
    d="${d%/}"
    if [ -x "$d/aapt2" ] && [ -x "$d/d8" ] && [ -x "$d/zipalign" ] && [ -x "$d/apksigner" ]; then
      BT_DIR="$d"
    fi
  done
fi
if [ -z "$ANDROID_JAR" ] || [ ! -f "$ANDROID_JAR" ]; then
  echo "MISSING: no platforms/android-*/android.jar under $SDK"
  ls "$SDK/platforms" 2>/dev/null || true
  exit 1
fi
if [ -z "$BT_DIR" ]; then
  echo "MISSING: no build-tools dir with aapt2+d8+zipalign+apksigner under $SDK"
  ls "$SDK/build-tools" 2>/dev/null || true
  exit 1
fi
AAPT2="$BT_DIR/aapt2"; D8="$BT_DIR/d8"
ZIPALIGN="$BT_DIR/zipalign"; APKSIGNER="$BT_DIR/apksigner"
echo "Using platform jar: $ANDROID_JAR"
echo "Using build-tools:  $BT_DIR"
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
# Beta (tools/build-beta.sh): manifest package beda
# (com.denny.music.beta) tetapi R tetap paket kode
# com.denny.music. Stabil/CI tidak menyetel ini.
[ -n "${CUSTOM_PACKAGE:-}" ] && AAPT_ARGS+=(--custom-package "$CUSTOM_PACKAGE")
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
"$AAPT2" dump badging "$OUT" | head -20
"$AAPT2" dump badging "$OUT" | grep -q "package: name='${EXPECT_PACKAGE:-com.denny.music}'" || { echo "PACKAGE SALAH"; exit 1; }
"$AAPT2" dump permissions "$OUT"
ls -lh "$OUT"
