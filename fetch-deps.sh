#!/bin/bash
# 下载构建需要的原生库（Vosk / JNA），它们体积大，不放进仓库
set -e
cd "$(dirname "$0")"
B=https://repo1.maven.org/maven2
TMP=$(mktemp -d)
echo "==> 下载 vosk-android.aar / jna.aar"
curl -L --retry 3 -o "$TMP/vosk.aar" "$B/com/alphacephei/vosk-android/0.3.47/vosk-android-0.3.47.aar"
curl -L --retry 3 -o "$TMP/jna.aar" "$B/net/java/dev/jna/jna/5.13.0/jna-5.13.0.aar"
unzip -o -q "$TMP/vosk.aar" 'jni/*' -d "$TMP/vosk"
unzip -o -q "$TMP/jna.aar" 'jni/*' -d "$TMP/jna"
mkdir -p libs/jni/arm64-v8a libs/jni/armeabi-v7a
cp "$TMP/vosk/jni/arm64-v8a/libvosk.so" libs/jni/arm64-v8a/
cp "$TMP/vosk/jni/armeabi-v7a/libvosk.so" libs/jni/armeabi-v7a/
cp "$TMP/jna/jni/arm64-v8a/libjnidispatch.so" libs/jni/arm64-v8a/
cp "$TMP/jna/jni/armeabi-v7a/libjnidispatch.so" libs/jni/armeabi-v7a/
rm -rf "$TMP"
echo "==> 原生库就绪"
