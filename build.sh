#!/usr/bin/env bash
# Manual APK build (no Gradle): aapt2 + javac + d8 + zipalign + apksigner.
set -euo pipefail
cd "$(dirname "$0")"
TC="$HOME/workspace/android-toolchain"
OUT="$HOME/workspace/goals/music-player-refinement/files/Music.apk"
BUILD="$PWD/build"
# Kelas/dex lama dibuang dulu: build lokal tidak boleh
# membawa kelas basi yang tidak ada di CI (G58).
rm -rf "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$(dirname "$OUT")"

# --- locate toolchain ---
JAVA_BIN="$(find "$TC" -path '*/bin/java' -type f | head -1)"
JAVAC="$(dirname "$JAVA_BIN")/javac"
AAPT2="$(find "$TC" -name aapt2 -type f | head -1)"
D8="$(find "$TC" -name d8 -type f | head -1)"
ZIPALIGN="$(find "$TC" -name zipalign -type f | head -1)"
APKSIGNER="$(find "$TC" -name apksigner -type f | head -1)"
ANDROID_JAR="$(find "$TC" -path '*platforms/android-34/android.jar' | head -1)"
for v in JAVA_BIN JAVAC AAPT2 D8 ZIPALIGN APKSIGNER ANDROID_JAR; do
  if [ -z "${!v}" ]; then echo "MISSING: $v"; exit 1; fi
  echo "$v=${!v}"
done
export JAVA_HOME="$(dirname "$(dirname "$JAVA_BIN")")"
export PATH="$JAVA_HOME/bin:$PATH"

APP=app/src/main
# --- binary assets from base64 sources (icons/avatar) ---
[ -f tools/materialize-assets.sh ] && bash tools/materialize-assets.sh
# --- resources + manifest + assets ---
"$AAPT2" compile --dir "$APP/res" -o "$BUILD/compiled.zip"
"$AAPT2" link -o "$BUILD/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$APP/AndroidManifest.xml" \
  -A "$APP/assets" \
  --java "$BUILD/gen" \
  --min-sdk-version 26 --target-sdk-version 34 \
  "$BUILD/compiled.zip"

# --- compile Java (source 8 for clean d8 desugaring) ---
find "$APP/java" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$ANDROID_JAR" \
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

# --- align + sign (persistent release keystore: same key for every update,
# so a new APK installs over the old one without losing data/login) ---
"$ZIPALIGN" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
KS="$PWD/keystore/music-release.jks"
KS_PW="$(cat "$PWD/keystore/keystore-password.txt")"
"$APKSIGNER" sign --ks "$KS" --ks-key-alias music \
  --ks-pass "pass:$KS_PW" --key-pass "pass:$KS_PW" \
  --out "$OUT" "$BUILD/aligned.apk"

echo "=== verify ==="
"$APKSIGNER" verify --verbose "$OUT"
"$AAPT2" dump badging "$OUT" | head -20
"$AAPT2" dump badging "$OUT" | grep -q "package: name='com.denny.music'" \
  || { echo "PACKAGE SALAH"; exit 1; }
"$AAPT2" dump permissions "$OUT"
ls -lh "$OUT"
