#!/bin/bash
set -eo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/34.0.0"
AJ="$SDK/platforms/android-34/android.jar"
OUT="build/GWM-BLE-Boost.apk"

rm -rf build && mkdir -p build/stub build/obj build/dex

echo "== 1/5 编译 Xposed API 桩（只用于编译，不进 dex）=="
javac -nowarn --release 8 -encoding UTF-8 -cp "$AJ" -d build/stub \
      AndroidAppHelper.java IXposedHookLoadPackage.java XC_LoadPackage.java XC_MethodHook.java XposedBridge.java XposedHelpers.java

echo "== 2/5 编译模块 =="
javac -nowarn --release 8 -encoding UTF-8 -cp "$AJ:build/stub" -d build/obj \
      Hook.java ModuleActivity.java Versions.java Framework.java

echo "== 3/5 dex（只打模块类，桩类排除）=="
"$BT/d8" --lib "$AJ" --min-api 26 --output build/dex $(find build/obj -name '*.class')

mkdir -p build/assets
cp xposed_init build/assets
echo "== 4/5 打包资源 + assets =="
"$BT/aapt2" link -o build/base.apk -I "$AJ" \
      --manifest AndroidManifest.xml -A build/assets \
      --min-sdk-version 26 --target-sdk-version 34
( cd build/dex && zip -q -u ../base.apk classes.dex )

echo "== 5/5 对齐 + 签名 =="
"$BT/zipalign" -f -p 4 build/base.apk build/aligned.apk
if [ -z "$KEYSTORE" ]; then
    KEYSTORE="$PWD/build/debug.jks"
    export KS_PASS=android
    keytool -genkeypair -keystore "$KEYSTORE" -storepass:env KS_PASS -keypass:env KS_PASS \
        -alias debug -keyalg RSA -validity 3650 -dname CN=Debug
fi
export KEY_PASS="${KEY_PASS:-$KS_PASS}"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass env:KS_PASS --key-pass env:KEY_PASS \
      --v1-signing-enabled true --v2-signing-enabled true \
      --out "$OUT" build/aligned.apk
"$BT/apksigner" verify --print-certs "$OUT"
ls -lh "$OUT"
echo "DONE"
