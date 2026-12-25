#!/usr/bin/env bash
# Standalone build for the chat-rendering prototype. Runs in the same Docker image as
# tools/docker-build.sh, using the SDK and JDK there. No Gradle.
set -euo pipefail
cd "$(dirname "$0")"
if [ -z "${CHAT_PROTO_IN_IMAGE:-}" ] && command -v docker >/dev/null 2>&1; then
  docker image inspect agentlab-build >/dev/null 2>&1 || \
    docker build --load -q --platform linux/amd64 -t agentlab-build ../../docker >/dev/null
  exec docker run --rm --platform linux/amd64 -v "$PWD:/src" --user "$(id -u):$(id -g)" \
    -e HOME=/tmp -e CHAT_PROTO_IN_IMAGE=1 agentlab-build ./build.sh
fi
SDK=${ANDROID_SDK_ROOT:-/opt/android-sdk}
BT=$SDK/build-tools/35.0.0
ANDROID=$SDK/platforms/android-35/android.jar
OUT=build
mkdir -p "$OUT"
rm -rf "$OUT/jars" "$OUT/classes" "$OUT/dex" "$OUT/assets" "$OUT/resources" \
  "$OUT/classes.jar" "$OUT/base.apk" "$OUT/unsigned.apk" "$OUT/aligned.apk" \
  "$OUT/ChatRenderingProto.apk"
mkdir -p "$OUT/jars" "$OUT/classes" "$OUT/dex" \
  "$OUT/assets/org/commonmark/internal/util" "$OUT/resources/org/commonmark/internal/util"
while read -r sha url; do
  f=$OUT/jars/${url##*/}
  curl -fsSL --retry 2 -o "$f" "$url"
  echo "$sha  $f" | sha256sum -c --quiet
done < jars.lock
# commonmark-java reads entities.txt with Class.getResourceAsStream; the APK needs the file as a
# root zip entry, and keeping it in assets too makes the packaging visible to aapt2.
unzip -p "$OUT/jars/commonmark-0.33.0.jar" org/commonmark/internal/util/entities.txt \
  > "$OUT/resources/org/commonmark/internal/util/entities.txt"
cp "$OUT/resources/org/commonmark/internal/util/entities.txt" \
  "$OUT/assets/org/commonmark/internal/util/entities.txt"
CP=$(printf '%s:' "$OUT"/jars/*.jar)
javac -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$ANDROID:$BT/core-lambda-stubs.jar" -classpath "$CP" \
  -d "$OUT/classes" $(find src -name '*.java')
(cd "$OUT/classes" && zip -qr ../classes.jar .)
"$BT/d8" --release --min-api 28 --lib "$ANDROID" --output "$OUT/dex" "$OUT/classes.jar" "$OUT"/jars/*.jar
"$BT/aapt2" link -I "$ANDROID" --manifest AndroidManifest.xml -A "$OUT/assets" \
  --version-code 1 --version-name 0.1 --replace-version -o "$OUT/base.apk"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q ../unsigned.apk classes*.dex)
(cd "$OUT/resources" && zip -qr ../unsigned.apk org)
"$BT/zipalign" -f -P 16 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
KEYSTORE=$OUT/debug.keystore
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias chatproto -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Chat Rendering Prototype'
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/ChatRenderingProto.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/ChatRenderingProto.apk"
ls -lh "$OUT/ChatRenderingProto.apk"
