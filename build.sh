#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/workspace/android-sdk}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
OUT="${OUT:-$HOME/workspace/your_files/coldtune/ColdTune-v1.0.4.apk}"
if ! command -v javac >/dev/null 2>&1 && [ -x "$HOME/workspace/jdk17/bin/javac" ]; then
  export PATH="$HOME/workspace/jdk17/bin:$PATH"
fi
mkdir -p build/classes build/dex "$(dirname "$OUT")"
rm -rf build/classes/* build/dex/*

mkdir -p build/res
"$BT/aapt2" compile --dir res -o build/res/res.zip
"$BT/aapt2" link -o build/unsigned.apk \
  -I "$ANDROID_JAR" \
  build/res/res.zip \
  --manifest AndroidManifest.xml \
  --min-sdk-version 31 --target-sdk-version 34 \
  --version-code 135 --version-name 1.0.4 \
  -A assets

javac -encoding UTF-8 -source 17 -target 17 -cp "$ANDROID_JAR" -d build/classes \
  src/dev/kenjiro/coldtune/LogFmt.java \
  src/dev/kenjiro/coldtune/TuneEngine.java \
  src/dev/kenjiro/coldtune/Theme.java \
  src/dev/kenjiro/coldtune/RamClear.java \
  src/dev/kenjiro/coldtune/Thermal.java \
  src/dev/kenjiro/coldtune/CacheGuard.java \
  src/dev/kenjiro/coldtune/MemoryShield.java \
  src/dev/kenjiro/coldtune/NpuEnable.java \
  src/dev/kenjiro/coldtune/Icons.java \
  src/dev/kenjiro/coldtune/ModeController.java \
  src/dev/kenjiro/coldtune/ColdTuneService.java \
  src/dev/kenjiro/coldtune/ColdTuneTileService.java \
  src/dev/kenjiro/coldtune/BootReceiver.java \
  src/dev/kenjiro/coldtune/RestartReceiver.java \
  src/dev/kenjiro/coldtune/RevivalWatchdog.java \
  src/dev/kenjiro/coldtune/PanelTriggerCombo.java \
  src/dev/kenjiro/coldtune/StickDirection.java \
  src/dev/kenjiro/coldtune/LogFileProvider.java \
  src/dev/kenjiro/coldtune/LedRestore.java \
  src/dev/kenjiro/coldtune/FanRestore.java \
  src/dev/kenjiro/coldtune/QuickPanel.java \
  src/dev/kenjiro/coldtune/QuickPanelService.java \
  src/dev/kenjiro/coldtune/FpsMeter.java \
  src/dev/kenjiro/coldtune/FpsHudService.java \
  src/dev/kenjiro/coldtune/AutoFps.java \
  src/dev/kenjiro/coldtune/Updater.java \
  src/dev/kenjiro/coldtune/InstallReceiver.java \
  src/dev/kenjiro/coldtune/MainActivity.java

"$BT/d8" --lib "$ANDROID_JAR" --min-api 31 --output build/dex \
  $(find build/classes -name '*.class')

cp build/unsigned.apk build/with-dex.apk
(cd build/dex && zip -q ../with-dex.apk classes.dex)
"$BT/zipalign" -f 4 build/with-dex.apk build/aligned.apk

if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias coldtune-debug -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=ColdTune Debug,O=Kenjiro,C=PR"
fi
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android \
  --key-pass pass:android --out "$OUT" build/aligned.apk
echo "APK: $OUT"
