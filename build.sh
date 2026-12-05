#!/bin/bash
# BiliStudio 构建脚本：不用 Gradle，javac + d8 + aapt + zipalign + apksigner
#
# 需要的环境变量（都有默认值）：
#   ANDROID_SDK    Android SDK 根目录（默认 /root/androidsdk）
#   BUILD_TOOLS    build-tools 目录（默认 $ANDROID_SDK/build-tools/34.0.0）
#   AAPT           aapt 可执行文件（默认 Ubuntu 的 android-sdk-build-tools 里的）
#   ZIPALIGN       zipalign 可执行文件（同上）
set -e
cd "$(dirname "$0")"

SDK="${ANDROID_SDK:-/root/androidsdk}"
BT="${BUILD_TOOLS:-$SDK/build-tools/34.0.0}"
PLATFORM="$SDK/platforms/android-34/android.jar"
AAPT="${AAPT:-/usr/lib/android-sdk/build-tools/29.0.3/aapt}"
ZIPALIGN="${ZIPALIGN:-/usr/lib/android-sdk/build-tools/29.0.3/zipalign}"

for f in "$PLATFORM" "$AAPT" "$ZIPALIGN" "$BT/d8" "$BT/apksigner"; do
    [ -e "$f" ] || { echo "缺少：$f（可通过环境变量指定）"; exit 1; }
done

# 首次构建自动生成签名
if [ ! -f debug.keystore ]; then
    echo "==> 生成 debug.keystore"
    keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=BiliStudio, O=BiliStudio, C=CN" > /dev/null 2>&1
fi

# 原生库体积大，没有就自动下载
if [ ! -f libs/jni/arm64-v8a/libvosk.so ]; then
    echo "==> 缺少原生库，自动下载"
    bash fetch-deps.sh
fi

CP="$PLATFORM:libs/shizuku-api.jar:libs/shizuku-provider.jar:libs/shizuku-aidl.jar:libs/lame-core.jar:libs/vosk.jar:libs/jna.jar"

echo "==> 清理"
rm -rf build
mkdir -p build/classes build/dex

echo "==> javac"
javac -encoding UTF-8 -source 8 -target 8 -nowarn -classpath "$CP" -d build/classes $(find src -name '*.java')

echo "==> jar"
jar cf build/classes.jar -C build/classes .

echo "==> d8"
"$BT/d8" --release --lib "$PLATFORM" --min-api 24 --output build/dex \
    build/classes.jar libs/shizuku-api.jar libs/shizuku-provider.jar libs/shizuku-aidl.jar \
    libs/lame-core.jar libs/vosk.jar libs/jna.jar

echo "==> aapt"
"$AAPT" package -f -M AndroidManifest.xml -S res -A assets -I "$PLATFORM" -F build/base.apk
cp build/dex/classes.dex build/classes.dex
cp -r libs/jni build/lib
(cd build && "$AAPT" add -f base.apk classes.dex \
    lib/arm64-v8a/libvosk.so lib/arm64-v8a/libjnidispatch.so \
    lib/armeabi-v7a/libvosk.so lib/armeabi-v7a/libjnidispatch.so > /dev/null)

echo "==> zipalign"
"$ZIPALIGN" -f 4 build/base.apk build/aligned.apk

echo "==> 签名"
"$BT/apksigner" sign --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
    --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
    --ks-key-alias androiddebugkey --out BiliStudio.apk build/aligned.apk
"$BT/apksigner" verify --print-certs BiliStudio.apk | head -3

ls -la BiliStudio.apk
