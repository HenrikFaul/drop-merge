#!/usr/bin/env bash
#
# Builds the DROP & MERGE native Android APK from source with only a JDK plus
# the Debian/Ubuntu Android tools (aapt, zipalign, apksigner) — no Android
# Studio or Gradle required.
#
#   sudo apt-get install -y aapt zipalign apksigner default-jdk
#   ./build.sh
#
# android.jar (compile stubs) and the dexer are fetched on first run and cached
# under app/.build/. Override with ANDROID_JAR=… and DX_JAR=… if you already
# have an Android SDK ($ANDROID_HOME/platforms/*/android.jar is auto-detected).
#
set -euo pipefail
cd "$(dirname "$0")"
ROOT="$(cd .. && pwd)"
BUILD=".build"
mkdir -p "$BUILD"

OUT_APK="$ROOT/DropAndMerge.apk"
R8_VERSION="8.2.47"
API="33"

say() { printf '\033[1;36m▸ %s\033[0m\n' "$*"; }

# --- 1. android.jar (compile-time framework stubs) ---------------------------
if [ -z "${ANDROID_JAR:-}" ]; then
    if [ -n "${ANDROID_HOME:-}" ] && ls "$ANDROID_HOME"/platforms/*/android.jar >/dev/null 2>&1; then
        ANDROID_JAR="$(ls "$ANDROID_HOME"/platforms/*/android.jar | sort -V | tail -1)"
    elif [ -f "$BUILD/android.jar" ]; then
        ANDROID_JAR="$BUILD/android.jar"
    else
        say "Fetching android.jar (API $API)…"
        curl -fSL -o "$BUILD/android.jar" \
            "https://raw.githubusercontent.com/Sable/android-platforms/master/android-$API/android.jar"
        ANDROID_JAR="$BUILD/android.jar"
    fi
fi
say "android.jar: $ANDROID_JAR"

# --- 2. dexer: Google d8 (from the public R8 release bucket) -----------------
# d8 produces modern, fully ART-compatible dex (the legacy `dx` could yield dex
# that crashes on launch on recent Android). Override with D8_JAR=… (e.g. an
# r8.jar / d8.jar from a local SDK) to skip the download.
if [ -z "${D8_JAR:-}" ]; then
    if [ -f "$BUILD/r8.jar" ]; then
        D8_JAR="$BUILD/r8.jar"
    else
        say "Fetching dexer (d8 from R8 $R8_VERSION)…"
        curl -fSL -o "$BUILD/r8.jar" \
            "https://storage.googleapis.com/r8-releases/raw/$R8_VERSION/r8.jar"
        D8_JAR="$BUILD/r8.jar"
    fi
fi

# --- 3. compile Java -> bytecode (Java 8, no lambdas for dx compatibility) ---
say "Compiling sources…"
rm -rf "$BUILD/classes"; mkdir -p "$BUILD/classes"
javac -source 1.8 -target 1.8 -encoding UTF-8 \
    -bootclasspath "$ANDROID_JAR" -classpath "$ANDROID_JAR" \
    -d "$BUILD/classes" $(find src -name '*.java')

# --- 4. dex with d8 ----------------------------------------------------------
say "Dexing (d8)…"
jar cf "$BUILD/app-classes.jar" -C "$BUILD/classes" .
rm -f "$BUILD/classes.dex"
java -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api 21 \
    --lib "$ANDROID_JAR" --output "$BUILD" "$BUILD/app-classes.jar"

# --- 5. package manifest + resources into an APK -----------------------------
say "Packaging resources…"
aapt package -f -M AndroidManifest.xml -S res -I "$ANDROID_JAR" -F "$BUILD/app.unsigned.apk"

# --- 6. add classes.dex (run from .build so it stores at the archive root) ----
( cd "$BUILD" && aapt add app.unsigned.apk classes.dex >/dev/null )

# --- 7. zipalign -------------------------------------------------------------
say "Aligning…"
zipalign -f 4 "$BUILD/app.unsigned.apk" "$BUILD/app.aligned.apk"

# --- 8. debug keystore -------------------------------------------------------
KS="$BUILD/debug.keystore"
if [ ! -f "$KS" ]; then
    say "Generating debug keystore…"
    keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
        -alias dropmerge -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Drop and Merge, O=DropMerge, C=US" >/dev/null 2>&1
fi

# --- 9. sign (APK Signature Scheme v1+v2) ------------------------------------
say "Signing…"
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --v4-signing-enabled false \
    --min-sdk-version 21 --out "$OUT_APK" "$BUILD/app.aligned.apk"

# --- 10. verify --------------------------------------------------------------
apksigner verify "$OUT_APK" && say "Signature OK"
printf '\033[1;32m✓ Built %s (%s)\033[0m\n' "$OUT_APK" "$(du -h "$OUT_APK" | cut -f1)"
