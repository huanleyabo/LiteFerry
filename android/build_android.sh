#!/usr/bin/env bash
set -euo pipefail
ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)"
PLAT="$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -n 1)"
BUILD_DIR="build"
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex"

"$BT/aapt2" compile --dir res -o "$BUILD_DIR/res_flat.zip"
"$BT/aapt2" link -o "$BUILD_DIR/base.apk" -I "$PLAT" \
  --manifest AndroidManifest.xml -A assets --java "$BUILD_DIR/gen" \
  --min-sdk-version 23 --target-sdk-version 34 "$BUILD_DIR/res_flat.zip"

javac -g:none -source 11 -target 11 -encoding UTF-8 -cp "$PLAT" \
  -d "$BUILD_DIR/classes" $(find "$BUILD_DIR/gen" src -name "*.java")

"$BT/d8" --release --min-api 23 --lib "$PLAT" \
  --output "$BUILD_DIR/dex" $(find "$BUILD_DIR/classes" -name "*.class")

python3 - << 'PY'
import zipfile
with zipfile.ZipFile("build/base.apk", "r") as zin, zipfile.ZipFile("build/unsigned.apk", "w") as zout:
    for info in zin.infolist():
        data = zin.read(info.filename)
        if info.filename == "resources.arsc" or info.filename.lower().endswith(".png"):
            zi = zipfile.ZipInfo(info.filename); zi.compress_type = zipfile.ZIP_STORED
            zout.writestr(zi, data)
        else:
            zi = zipfile.ZipInfo(info.filename); zi.compress_type = zipfile.ZIP_DEFLATED
            zout.writestr(zi, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    zi = zipfile.ZipInfo("classes.dex"); zi.compress_type = zipfile.ZIP_DEFLATED
    with open("build/dex/classes.dex", "rb") as f:
        zout.writestr(zi, f.read(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
PY

"$BT/zipalign" -f -p 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -v -keystore debug.keystore -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=LiteFerry,O=OpenSource"
fi
"$BT/apksigner" sign --ks debug.keystore --ks-key-alias androiddebugkey \
  --ks-pass pass:android --key-pass pass:android \
  --out LiteFerry_Android.apk "$BUILD_DIR/aligned.apk"
echo "Built LiteFerry_Android.apk ($(du -h LiteFerry_Android.apk | cut -f1))"
