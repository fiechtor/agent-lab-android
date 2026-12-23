#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT}"
BT=${BUILD_TOOLS_DIR:-$ANDROID_SDK_ROOT/build-tools/35.0.0}
ANDROID=${ANDROID_JAR:-$ANDROID_SDK_ROOT/platforms/android-35/android.jar}
mkdir -p build
if [ "${REUSE_ENGINE_PACK:-0}" != "1" ]; then
APK=${PI_BOLT_APK:-build/upstream.apk}
if [ ! -f "$APK" ]; then
  curl -fL --retry 2 -o "$APK.tmp" https://github.com/opensec-git/Pi-Bolt/releases/download/android-v0.7.2/pi-bolt-android-0.7.2.apk
  mv "$APK.tmp" "$APK"
fi
"$BT/apksigner" verify --print-certs "$APK" | grep -q f752464c8b6d5906d7fd467346b89316518e3ddfe77843f66b1fa673818a2c90
python3 prepare_engine.py "$APK"
else
  test -s build/engine-pack/lib/arm64-v8a/libpibolt.so
  test -s build/engine-pack/assets/engine/manifest.json
fi
rm -rf build/classes build/dex build/combined-assets
mkdir -p build/classes build/dex build/combined-assets
cp -a assets/. build/combined-assets/
cp -a build/engine-pack/assets/. build/combined-assets/
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$ANDROID" --manifest AndroidManifest.xml -A build/combined-assets -o build/base.apk build/res.zip
if command -v javac >/dev/null; then
  javac -source 8 -target 8 -bootclasspath "$ANDROID" -d build/classes $(find src -name '*.java')
else
  : "${ECJ_JAR:?Set ECJ_JAR when javac is unavailable}"
  java -jar "$ECJ_JAR" -source 8 -target 8 -proc:none -classpath "$ANDROID" -d build/classes $(find src -name '*.java')
fi
(cd build/classes && zip -qr ../classes.jar .)
"$BT/d8" --min-api 28 --lib "$ANDROID" --output build/dex build/classes.jar
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
(cd build/engine-pack && zip -qr ../unsigned.apk lib)
"$BT/zipalign" -f -P 16 4 build/unsigned.apk build/aligned.apk
if [ ! -f build/debug.keystore ]; then
  keytool -genkeypair -keystore build/debug.keystore -storepass android -keypass android -alias agentlab -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Agent Lab Prototype'
fi
"$BT/apksigner" sign --ks build/debug.keystore --ks-pass pass:android --key-pass pass:android --out build/AgentLab.apk build/aligned.apk
"$BT/apksigner" verify --verbose build/AgentLab.apk
