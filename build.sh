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
  curl -fL --retry 6 -o "$APK.tmp" https://github.com/opensec-git/Pi-Bolt/releases/download/android-v0.7.2/pi-bolt-android-0.7.2.apk
  mv "$APK.tmp" "$APK"
fi
"$BT/apksigner" verify --print-certs "$APK" | grep -q f752464c8b6d5906d7fd467346b89316518e3ddfe77843f66b1fa673818a2c90
ENGINE=${PI_BOLT_ENGINE:-build/pi-bolt-linux-arm64-1.6.0.tar.gz}
if [ ! -f "$ENGINE" ]; then
  curl -fL --retry 6 -o "$ENGINE.tmp" https://github.com/opensec-git/Pi-Bolt/releases/download/pi-bolt-v1.6.0/pi-bolt-linux-arm64.tar.gz
  mv "$ENGINE.tmp" "$ENGINE"
fi
python3 prepare_engine.py "$APK" "$ENGINE"
else
  test -s build/engine-pack/lib/arm64-v8a/libpibolt.so
  test -s build/engine-pack/assets/engine/manifest.json
fi
# The libraries (droid-mcp and what it needs), each pinned by hash in deps.lock.
# tools/resolve-deps.py rewrites the list.
# Maven Central answers 429 to GitHub's shared runners, so its files come from Google's mirror of it, and from
# Central only if that fails. Both are checked against the hash in deps.lock.
mkdir -p build/deps
while read -r sha url; do
  f=build/deps/${url##*/}
  if [ ! -f "$f" ]; then
    curl -fsSL --retry 2 -o "$f.tmp" "${url/repo1.maven.org/maven-central.storage-download.googleapis.com}" ||
      curl -fsSL --retry 6 -o "$f.tmp" "$url"
    mv "$f.tmp" "$f"
  fi
  echo "$sha  $f" | sha256sum -c --quiet
done < deps.lock
# Dexing them takes about a minute, so it is done once per dependency list and dexer (ADR 0001).
DEPS_OUT=build/deps-out/$( { cat deps.lock; "$BT/d8" --version; } | sha256sum | cut -c1-16)
if [ ! -f "$DEPS_OUT/done" ]; then
  rm -rf build/deps-out
  mkdir -p "$DEPS_OUT/jars" "$DEPS_OUT/dex"
  while read -r sha url; do
    file=${url##*/}
    case $file in
      *.aar) unzip -p "build/deps/$file" classes.jar > "$DEPS_OUT/jars/${file%.aar}.jar" ;;
      *) cp "build/deps/$file" "$DEPS_OUT/jars/" ;;
    esac
  done < deps.lock
  "$BT/d8" --release --min-api 28 --lib "$ANDROID" --output "$DEPS_OUT/dex" "$DEPS_OUT"/jars/*.jar
  touch "$DEPS_OUT/done"
fi
# Wake word engine models, pinned by SHA-256 at their upstream releases. Kept in build/models like the
# other build inputs, so a cached checkout does not download them again.
mkdir -p build/models
KWS=sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20
missing=0
for f in decoder-epoch-13-avg-2-chunk-16-left-64.onnx encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx \
         joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx tokens.txt en.phone; do
  [ -s "build/models/$f" ] || missing=1
done
if [ "$missing" = 1 ]; then
  KWS_TAR=build/$KWS.tar.bz2
  if [ ! -f "$KWS_TAR" ]; then
    curl -fsSL --retry 6 -o "$KWS_TAR.tmp" "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/$KWS.tar.bz2"
    mv "$KWS_TAR.tmp" "$KWS_TAR"
  fi
  echo "68447f4fbc67e70eee3a93961f36e81e98f47aef73ce7e7ca00885c6cd3616a6  $KWS_TAR" | sha256sum -c --quiet
  python3 - "$KWS_TAR" build/models "$KWS" <<'PY'
import sys, tarfile
tar, out, root = sys.argv[1:]
with tarfile.open(tar, "r:bz2") as t:
    for name in ("decoder-epoch-13-avg-2-chunk-16-left-64.onnx", "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
                 "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx", "tokens.txt", "en.phone"):
        open(f"{out}/{name}", "wb").write(t.extractfile(f"{root}/{name}").read())
PY
fi
model() { f=build/models/$1; [ -f "$f" ] || { curl -fsSL --retry 6 -o "$f.tmp" "$3"; mv "$f.tmp" "$f"; }; echo "$2  $f" | sha256sum -c --quiet; }
model silero_vad.onnx 9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6 \
  https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx
model speaker_embedding.onnx 00eddc01af58afef93d870df1138e41711619b4b7c1c505b48106ee003daa833 \
  'https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/wespeaker_en_voxceleb_CAM%2B%2B.onnx'
while read -r sha name; do echo "$sha  build/models/$name" | sha256sum -c --quiet; done <<'EOF'
63a22dd60f40fff082ac3e09afa507f6787da36df76ded2fbe145fa233e22c21 decoder-epoch-13-avg-2-chunk-16-left-64.onnx
408bbd740838c42d5bf6d1c5b80b3c88b616c7860b92d980328b5b068c76ae48 encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx
190d4067b4cc20b72a42a1916e69d92052000fb7051a427ebb1bc72a69207dc1 joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx
2d3f32311f9b692b964da3c90e830258d3e78e013cb0c992dbfb15cd5a1a71b0 tokens.txt
f7000ec3a90544c0c7c16090d8951779c2b322e14dad5006290f498567d439ea en.phone
EOF
# espeak-ng's phonemizer for Piper voices, built from a pinned source as its own arm64
# program in the APK. Android cannot execute a program downloaded with a model, so only its
# espeak-ng-data travels with the model. The fork is the one piper-phonemize pins.
ESPEAK_COMMIT=ed530aa113046142eb5115cf2fc9157854d0ffe1
ESPEAK_ZIP=build/espeak-ng-$ESPEAK_COMMIT.zip
if [ ! -f "$ESPEAK_ZIP" ]; then
  curl -fsSL --retry 6 -o "$ESPEAK_ZIP.tmp" "https://github.com/csukuangfj/espeak-ng/archive/$ESPEAK_COMMIT.zip"
  mv "$ESPEAK_ZIP.tmp" "$ESPEAK_ZIP"
fi
echo "e4e262cbe34f7fe21f91f1ba3397f2728e1f30eafbae7853f2b753a9ed13f0dd  $ESPEAK_ZIP" | sha256sum -c --quiet
ESPEAK_SRC=build/espeak-ng-$ESPEAK_COMMIT
ESPEAK_BUILD=build/espeak-ng-build
SDK_ROOT=${ANDROID_SDK_ROOT:-/opt/android-sdk}
NDK=${ANDROID_NDK:-${ANDROID_NDK_HOME:-$SDK_ROOT/ndk/27.2.12479018}}
PHONEMIZER_CC=
for cc in "$NDK"/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android28-clang; do
  if [ -x "$cc" ]; then PHONEMIZER_CC=$cc; break; fi
done
if [ -z "$PHONEMIZER_CC" ]; then
  echo "Android NDK 27.2 is needed to build the phonemizer (set ANDROID_NDK)" >&2
  exit 1
fi
if [ ! -f "$ESPEAK_BUILD/src/libespeak-ng/libespeak-ng.a" ]; then
  if [ ! -d "$ESPEAK_SRC" ]; then unzip -q "$ESPEAK_ZIP" -d build; fi
  rm -rf "$ESPEAK_BUILD"
  cmake -S "$ESPEAK_SRC" -B "$ESPEAK_BUILD" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_ESPEAK_NG_TESTS=OFF -DBUILD_ESPEAK_NG_EXE=OFF \
    -DUSE_ASYNC=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF \
    -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF >build/espeak-ng-cmake.log
  cmake --build "$ESPEAK_BUILD" --target espeak-ng ucd -j 4 >build/espeak-ng-build.log
fi
mkdir -p build/phonemizer/lib/arm64-v8a
"$PHONEMIZER_CC" -O2 -fPIE -pie -o build/phonemizer/lib/arm64-v8a/libespeakng_phonemize.so native/phonemizer.c \
  -I"$ESPEAK_SRC/src/include" -I"$ESPEAK_SRC/src/ucd-tools/src/include" \
  -I"$ESPEAK_BUILD/src/include" -I"$ESPEAK_BUILD/src/libespeak-ng/include" \
  "$ESPEAK_BUILD/src/libespeak-ng/libespeak-ng.a" "$ESPEAK_BUILD/src/ucd-tools/libucd.a" -lm
CP=$(printf '%s:' "$DEPS_OUT"/jars/*.jar)
rm -rf build/classes build/dex build/combined-assets
mkdir -p build/classes build/dex build/combined-assets
cp -a assets/. build/combined-assets/
cp -a build/engine-pack/assets/. build/combined-assets/
mkdir -p build/combined-assets/model
cp -a build/models/. build/combined-assets/model/
# commonmark-java reads entities.txt with Class.getResourceAsStream; package it in assets and as a root zip entry.
mkdir -p build/combined-assets/org/commonmark/internal/util
unzip -p build/deps/commonmark-0.33.0.jar org/commonmark/internal/util/entities.txt \
  > build/combined-assets/org/commonmark/internal/util/entities.txt
# Notices for the libraries, shown in Settings.
mkdir -p build/combined-assets/licenses
cp licenses/LIBRARIES.md licenses/Apache-2.0 build/combined-assets/licenses/
cp licenses/LICENSE-*.txt build/combined-assets/licenses/
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$ANDROID" --manifest AndroidManifest.xml -A build/combined-assets --version-code "$VERSION_CODE" --version-name "$VERSION" --replace-version -o build/base.apk build/res.zip
if command -v javac >/dev/null; then
  javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID:$BT/core-lambda-stubs.jar" -classpath "$CP" -d build/classes $(find src -name '*.java')
else
  : "${ECJ_JAR:?Set ECJ_JAR when javac is unavailable}"
  java -jar "$ECJ_JAR" -encoding UTF-8 -source 8 -target 8 -proc:none -classpath "$ANDROID:$CP" -d build/classes $(find src -name '*.java')
fi
(cd build/classes && zip -qr ../classes.jar .)
"$BT/d8" --min-api 28 --lib "$ANDROID" --output build/dex build/classes.jar
cp build/base.apk build/unsigned.apk
# It is read as a classpath resource, not an asset path, so it also goes at the APK root.
(cd build/combined-assets && zip -q ../unsigned.apk org/commonmark/internal/util/entities.txt)
# The app's own dex comes first; the libraries' follow as classes2.dex and on.
n=2
for dex in "$DEPS_OUT"/dex/classes*.dex; do cp "$dex" "build/dex/classes$n.dex"; n=$((n+1)); done
(cd build/dex && zip -q ../unsigned.apk classes*.dex)
(cd build/engine-pack && zip -qr ../unsigned.apk lib)
# sherpa-onnx's arm64 native libraries, from the pinned AAR.
rm -rf build/apk-libs
mkdir -p build/apk-libs/lib/arm64-v8a
for lib in libonnxruntime.so libsherpa-onnx-jni.so; do
  unzip -p build/deps/sherpa-onnx-2.0.4.aar "jni/arm64-v8a/$lib" > "build/apk-libs/lib/arm64-v8a/$lib"
done
cp build/phonemizer/lib/arm64-v8a/libespeakng_phonemize.so build/apk-libs/lib/arm64-v8a/
(cd build/apk-libs && zip -qr ../unsigned.apk lib)
"$BT/zipalign" -f -P 16 4 build/unsigned.apk build/aligned.apk
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KEYSTORE_PASS" -keypass "$KEYSTORE_PASS" -alias agentlab -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Agent Lab Prototype'
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass env:KEYSTORE_PASS --key-pass env:KEYSTORE_PASS --out build/AgentLab.apk build/aligned.apk
"$BT/apksigner" verify --verbose build/AgentLab.apk
