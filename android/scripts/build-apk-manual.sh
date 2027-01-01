#!/bin/sh
# Fallback APK build without Gradle (no daemon, no localhost service, no network).
# Used in the sandbox where Gradle's single-use daemon died / prompted for
# localhost approval. On a normal machine prefer: ./gradlew assembleDebug
# Requires: ANDROID_HOME with platforms;android-34 and build-tools;34.0.0, JDK 17.
set -e
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-$HOME/.cache/pt-sdk/sdk}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
export _JAVA_OPTIONS="-Xmx512m"
rm -rf build/manual && mkdir -p build/manual/gen build/manual/classes build/manual/dex
"$BT/aapt2" compile --dir app/src/main/res -o build/manual/res.zip
# aapt2 needs a package attribute; AGP injects it from namespace, so the
# manual route adds it to a temp copy only (source manifest stays AGP-clean).
sed 's|<manifest |<manifest package="com.asif.phonetransfer" |' \
  app/src/main/AndroidManifest.xml > build/manual/AndroidManifest.xml
"$BT/aapt2" link -o build/manual/unsigned.apk -I "$ANDROID_JAR" \
  --manifest build/manual/AndroidManifest.xml \
  --java build/manual/gen \
  --min-sdk-version 29 --target-sdk-version 34 \
  --version-code 29 --version-name 1.3.25 \
  build/manual/res.zip
find app/src/main/java build/manual/gen -name '*.java' > build/manual/sources.txt
javac -encoding UTF-8 -source 11 -target 11 -classpath "$ANDROID_JAR" \
  -d build/manual/classes @build/manual/sources.txt
"$BT/d8" --lib "$ANDROID_JAR" --min-api 29 --output build/manual/dex \
  $(find build/manual/classes -name '*.class')
cp build/manual/unsigned.apk build/manual/with-dex.apk
(cd build/manual/dex && zip -q ../with-dex.apk classes.dex)
"$BT/zipalign" -f 4 build/manual/with-dex.apk build/manual/aligned.apk
KEYSTORE="${DEBUG_KEYSTORE:-$HOME/.cache/pt-sdk/debug.keystore}"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=PhoneTransfer,C=IN" >/dev/null 2>&1
fi
mkdir -p app/build/outputs/apk/debug
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out app/build/outputs/apk/debug/app-debug.apk build/manual/aligned.apk
"$BT/apksigner" verify app/build/outputs/apk/debug/app-debug.apk
cp app/build/outputs/apk/debug/app-debug.apk PhoneTransfer-debug.apk
"$BT/aapt2" dump badging PhoneTransfer-debug.apk | head -5
ls -la PhoneTransfer-debug.apk
