#!/usr/bin/env bash
# Runs inside the agentlab-build image; writes build/profileproto.apk.
set -euo pipefail
cd "$(dirname "$0")"
BT=$ANDROID_SDK_ROOT/build-tools/35.0.0
ANDROID=$ANDROID_SDK_ROOT/platforms/android-35/android.jar
rm -rf build/classes build/dex; mkdir -p build/classes build/dex
"$BT/aapt2" link -I "$ANDROID" --manifest AndroidManifest.xml --version-code 1 --version-name 0 -o build/base.apk
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID:$BT/core-lambda-stubs.jar" -d build/classes $(find src -name '*.java')
"$BT/d8" --min-api 30 --lib "$ANDROID" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk
[ -f build/debug.keystore ] || keytool -genkeypair -keystore build/debug.keystore -storepass android -keypass android -alias p -keyalg RSA -keysize 2048 -validity 100 -dname CN=profileproto
"$BT/apksigner" sign --ks build/debug.keystore --ks-pass pass:android --out build/profileproto.apk build/aligned.apk
