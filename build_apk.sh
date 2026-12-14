#!/usr/bin/env bash
# LiteFerry (轻渡) Dual-ABI Build Script (Apache-2.0)
# Usage:
#   ./build_apk.sh 64   -> Build arm64-v8a (Android 8.0+, v2/v3 signing)
#   ./build_apk.sh 32   -> Build armeabi-v7a Legacy Edition (Android 5.0+, v1+v2+v3 signing)
set -euo pipefail

ARCH="${1:-64}"
ANDROID_SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
BT="${ANDROID_SDK}/build-tools/34.0.0"
ANDROID_JAR="${ANDROID_SDK}/platforms/android-34/android.jar"
KEYSTORE="${KEYSTORE_PATH:-lanshare_persistent.jks}"
KS_ALIAS="${KEYSTORE_ALIAS:-lanshare}"
KS_PASS="${KEYSTORE_PASS:-lanshare123}"

if [ "$ARCH" = "32" ]; then
  ABI="armeabi-v7a"
  MIN_API="21"
  MANIFEST="AndroidManifest_32bit.xml"
  V1_SIGN="true"
  OUT_APK="LiteFerry_v5.0.0_Legacy_32bit.apk"
else
  ABI="arm64-v8a"
  MIN_API="26"
  MANIFEST="AndroidManifest.xml"
  V1_SIGN="false"
  OUT_APK="LiteFerry_v5.0.0.apk"
fi

BUILD="build_${ABI}"
rm -rf "$BUILD"
mkdir -p "$BUILD/res_flat" "$BUILD/gen" "$BUILD/obj" "$BUILD/dex" "$BUILD/stage/lib/$ABI"

"$BT/aapt2" compile --dir res -o "$BUILD/res_flat/res.zip"
"$BT/aapt2" link -o "$BUILD/base.apk" -I "$ANDROID_JAR" \
  --manifest "$MANIFEST" -A assets --java "$BUILD/gen" --auto-add-overlay "$BUILD/res_flat/res.zip"

find src "$BUILD/gen" -name "*.java" > "$BUILD/sources.txt"
CP="$ANDROID_JAR"
for jar in libs/*.jar; do CP="$CP:$jar"; done
javac -encoding UTF-8 -source 1.8 -target 1.8 -classpath "$CP" -d "$BUILD/obj" @"$BUILD/sources.txt"
jar cf "$BUILD/app_classes.jar" -C "$BUILD/obj" .

java -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 \
  --release --min-api "$MIN_API" --lib "$ANDROID_JAR" \
  --pg-conf proguard-rules.pro --output "$BUILD/dex" \
  "$BUILD/app_classes.jar" libs/*.jar

unzip -q -o "$BUILD/base.apk" -d "$BUILD/stage"
cp "$BUILD"/dex/classes*.dex "$BUILD/stage/"
cp "lib/$ABI/"*.so "$BUILD/stage/lib/$ABI/"

(
  cd "$BUILD/stage"
  7z a -tzip -mx=0 "../ultra_deflate.zip" resources.arsc >/dev/null
  7z a -tzip -mx=9 -mfb=258 -mpass=15 "../ultra_deflate.zip" AndroidManifest.xml assets classes*.dex lib res >/dev/null
)

"$BT/zipalign" -f 4 "$BUILD/ultra_deflate.zip" "$BUILD/aligned.apk"
"$BT/apksigner" sign \
  --ks "$KEYSTORE" --ks-key-alias "$KS_ALIAS" \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --v1-signing-enabled "$V1_SIGN" --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT_APK" "$BUILD/aligned.apk"

"$BT/apksigner" verify --print-certs "$OUT_APK"
echo "Built: $OUT_APK"
