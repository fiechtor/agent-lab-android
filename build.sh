#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT}"
BT=${BUILD_TOOLS_DIR:-$ANDROID_SDK_ROOT/build-tools/35.0.0}
ANDROID=${ANDROID_JAR:-$ANDROID_SDK_ROOT/platforms/android-35/android.jar}
mkdir -p build
# version.txt is maintained by release-please. versionCode 0.1.1 -> 101.
VERSION=$(tr -d '[:space:]' < version.txt)
IFS=. read -r major minor patch <<< "$VERSION"
VERSION_CODE=$((major*10000 + minor*100 + patch))
# The release key lives outside the repo so every checkout signs the same way.
if [ -z "${KEYSTORE:-}" ] && [ -f "$HOME/.config/agentlab/release.keystore" ]; then
  KEYSTORE=$HOME/.config/agentlab/release.keystore
  KEYSTORE_PASS=$(cat "$HOME/.config/agentlab/keystore.pass")
fi
KEYSTORE=${KEYSTORE:-build/debug.keystore}
export KEYSTORE_PASS=${KEYSTORE_PASS:-android}
if [ "${REUSE_ENGINE_PACK:-0}" != "1" ]; then
APK=${PI_BOLT_APK:-build/upstream.apk}
if [ ! -f "$APK" ]; then
  curl -fL --retry 2 -o "$APK.tmp" https://github.com/opensec-git/Pi-Bolt/releases/download/android-v0.7.2/pi-bolt-android-0.7.2.apk
  mv "$APK.tmp" "$APK"
fi
"$BT/apksigner" verify --print-certs "$APK" | grep -q f752464c8b6d5906d7fd467346b89316518e3ddfe77843f66b1fa673818a2c90
ENGINE=${PI_BOLT_ENGINE:-build/pi-bolt-linux-arm64-1.6.0.tar.gz}
if [ ! -f "$ENGINE" ]; then
  curl -fL --retry 2 -o "$ENGINE.tmp" https://github.com/opensec-git/Pi-Bolt/releases/download/pi-bolt-v1.6.0/pi-bolt-linux-arm64.tar.gz
  mv "$ENGINE.tmp" "$ENGINE"
fi
python3 prepare_engine.py "$APK" "$ENGINE"
else
  test -s build/engine-pack/lib/arm64-v8a/libpibolt.so
  test -s build/engine-pack/assets/engine/manifest.json
fi
rm -rf build/classes build/dex build/combined-assets
mkdir -p build/classes build/dex build/combined-assets
cp -a assets/. build/combined-assets/
cp -a build/engine-pack/assets/. build/combined-assets/
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$ANDROID" --manifest AndroidManifest.xml -A build/combined-assets --version-code "$VERSION_CODE" --version-name "$VERSION" --replace-version -o build/base.apk build/res.zip
if command -v javac >/dev/null; then
  javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID:$BT/core-lambda-stubs.jar" -d build/classes $(find src -name '*.java')
else
  : "${ECJ_JAR:?Set ECJ_JAR when javac is unavailable}"
  java -jar "$ECJ_JAR" -encoding UTF-8 -source 8 -target 8 -proc:none -classpath "$ANDROID" -d build/classes $(find src -name '*.java')
fi
(cd build/classes && zip -qr ../classes.jar .)
"$BT/d8" --min-api 28 --lib "$ANDROID" --output build/dex build/classes.jar
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
(cd build/engine-pack && zip -qr ../unsigned.apk lib)
"$BT/zipalign" -f -P 16 4 build/unsigned.apk build/aligned.apk
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KEYSTORE_PASS" -keypass "$KEYSTORE_PASS" -alias agentlab -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Agent Lab Prototype'
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass env:KEYSTORE_PASS --key-pass env:KEYSTORE_PASS --out build/AgentLab.apk build/aligned.apk
"$BT/apksigner" verify --verbose build/AgentLab.apk
