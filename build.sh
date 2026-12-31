#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
# Uses ../toolchain if present (JDK 17 + Android SDK), otherwise JAVA_HOME / ANDROID_HOME from the environment.
if [ -d ../toolchain/jdk ]; then
  ROOT="$(cd ../toolchain && pwd)"
  JAVA_HOME="$ROOT/jdk"
  ANDROID_HOME="$ROOT/android-sdk"
fi
JAVA_HOME="${JAVA_HOME:?Set JAVA_HOME to a JDK 17 installation}"
ANDROID_HOME="${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with platform 34 and build-tools 34.0.0}"
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
rm -rf build
mkdir -p build/compiled build/classes build/dex build/out
"$BT/aapt2" compile --dir res -o build/compiled
"$BT/aapt2" link -o build/out/unsigned.apk \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --min-sdk-version 28 --target-sdk-version 28 \
  --version-code 336 --version-name 3.3.6 \
  build/compiled/*.flat
find src -name '*.java' > build/sources.txt
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 \
  -cp "$ANDROID_JAR:libs/jcifs-ng.jar:libs/slf4j-api.jar:libs/bcprov.jar:libs/zxing.jar" \
  -d build/classes @build/sources.txt
# Pack app classes so d8 can dex them together with libraries
(cd build/classes && "$JAVA_HOME/bin/jar" cf ../app-classes.jar .)
"$BT/d8" --min-api 28 --lib "$ANDROID_JAR" --output build/dex \
  build/app-classes.jar libs/jcifs-ng.jar libs/slf4j-api.jar libs/bcprov.jar libs/zxing.jar
cd build/out
for dex in ../dex/*.dex; do cp "$dex" .; done
# Add dex files (and assets if any) to apk
zip -q unsigned.apk ./*.dex
cd ../..
"$BT/zipalign" -f 4 build/out/unsigned.apk build/out/aligned.apk
# Fixed signing key (signing/release.keystore.b64) so CI builds can overlay-install.
# Only generate a throwaway keystore when neither the fixed key nor a local one exists.
if [ ! -f release.keystore ] && [ -f signing/release.keystore.b64 ]; then
  base64 -d signing/release.keystore.b64 > release.keystore
fi
if [ ! -f release.keystore ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -v -keystore release.keystore \
    -alias tvfilemanager -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass tvfilemanager -keypass tvfilemanager \
    -dname "CN=TV File Manager, O=Pipi, C=TW" >/dev/null
fi
"$BT/apksigner" sign --ks release.keystore --ks-pass pass:tvfilemanager \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --key-pass pass:tvfilemanager --out 小白文件管理器-3.3.6.apk build/out/aligned.apk
"$BT/apksigner" verify --verbose 小白文件管理器-3.3.6.apk
"$BT/aapt2" dump badging 小白文件管理器-3.3.6.apk | sed -n '1,20p'
ls -lh 小白文件管理器-3.3.6.apk
sha256sum 小白文件管理器-3.3.6.apk
