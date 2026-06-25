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
DX_VERSION="16.0.1"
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

# --- 2. dexer (.class -> .dex) -----------------------------------------------
if [ -z "${DX_JAR:-}" ]; then
    if [ -f "$BUILD/dalvik-dx.jar" ]; then
        DX_JAR="$BUILD/dalvik-dx.jar"
    else
        say "Fetching dexer (dalvik-dx $DX_VERSION)…"
        curl -fSL -o "$BUILD/dalvik-dx.jar" \
            "https://repo1.maven.org/maven2/com/jakewharton/android/repackaged/dalvik-dx/$DX_VERSION/dalvik-dx-$DX_VERSION.jar"
        DX_JAR="$BUILD/dalvik-dx.jar"
    fi
fi

# --- 3. compile Java -> bytecode (Java 8, no lambdas for dx compatibility) ---
say "Compiling sources…"
rm -rf "$BUILD/classes"; mkdir -p "$BUILD/classes"
javac -source 1.8 -target 1.8 -encoding UTF-8 \
    -bootclasspath "$ANDROID_JAR" -classpath "$ANDROID_JAR" \
    -d "$BUILD/classes" $(find src -name '*.java')

# --- 4. dex ------------------------------------------------------------------
say "Dexing…"
java -cp "$DX_JAR" com.android.dx.command.Main \
    --dex --min-sdk-version=21 --output="$BUILD/classes.dex" "$BUILD/classes"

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
