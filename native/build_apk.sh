#!/usr/bin/env bash
# 原生 Android 版构建脚本（不依赖 Gradle / 不联网）
# 依赖：JDK 17、Android SDK build-tools 36.0.0、platforms/android-35、python
set -euo pipefail

SDK="${ANDROID_HOME:-E:/Android/sdk}"
SDK="${SDK//\\//}"
JDK="${JAVA_HOME:-E:/Android/jdk-17}"
JAVA="$JDK/bin/java"
JAVAC="$JDK/bin/javac"
BT="$SDK/build-tools/36.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
MIN_SDK=26
TARGET_SDK=34

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if command -v cygpath >/dev/null 2>&1; then ROOT="$(cygpath -m "$ROOT")"; fi
NATIVE="$ROOT/native"
BUILD="${BUILD_DIR:-$NATIVE/build}"
OUT="${OUT_APK:-$ROOT/E听说自动答题-v3.2.0.apk}"
KS="${KEYSTORE:-$HOME/.android/debug.keystore}"
KS_PASS="${KS_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
KEY_PASS="${KEY_PASS:-$KS_PASS}"
PYTHON="${PYTHON:-python}"
LIBS="$NATIVE/libs"

echo "==> 工程: $ROOT"
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/assets"

# 内置词库直接取仓库根目录的同一份文件，避免两份词库漂移
cp "$ROOT/starter_unit_1_words.json" "$BUILD/assets/starter_unit_1_words.json"

echo "==> [1/7] 编译资源 (aapt2 compile)"
"$BT/aapt2.exe" compile --dir "$NATIVE/res" -o "$BUILD/res.zip"

echo "==> [2/7] 链接资源 (aapt2 link)"
"$BT/aapt2.exe" link \
    -o "$BUILD/base.apk" \
    -I "$PLATFORM" \
    --manifest "$NATIVE/AndroidManifest.xml" \
    -R "$BUILD/res.zip" \
    -A "$BUILD/assets" \
    --java "$BUILD/gen" \
    --min-sdk-version $MIN_SDK \
    --target-sdk-version $TARGET_SDK \
    --custom-package com.ets100.secondary.assist \
    --auto-add-overlay

echo "==> [3/7] 编译 Java (javac)"
find "$NATIVE/java" "$BUILD/gen" -name "*.java" > "$BUILD/sources.txt"
case "$(uname -s 2>/dev/null || echo unknown)" in
    MINGW*|MSYS*|CYGWIN*) CP_SEP=';' ;;
    *) CP_SEP=':' ;;
esac
CP="$PLATFORM${CP_SEP}$LIBS/*"
"$JAVAC" -encoding UTF-8 -classpath "$CP" -d "$BUILD/classes" "@$BUILD/sources.txt"

echo "==> [4/7] 转换 dex (d8)"
find "$BUILD/classes" -name "*.class" > "$BUILD/classes.txt"
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
    --release --min-api $MIN_SDK --lib "$PLATFORM" \
    --output "$BUILD/dex" \
    $(cat "$BUILD/classes.txt" | tr '\n' ' ') "$LIBS"/*.jar

echo "==> [5/7] 合并 classes.dex"
"$PYTHON" "$NATIVE/tools/add_dex.py" "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/withdex.apk" "$LIBS"

echo "==> [6/7] 对齐 (zipalign)"
"$BT/zipalign.exe" -p -f 4 "$BUILD/withdex.apk" "$BUILD/aligned.apk"

echo "==> [7/7] 签名 (apksigner)"
if [ ! -f "$KS" ]; then
    echo "找不到签名密钥：$KS（请设置 KEYSTORE / KS_PASS / KEY_ALIAS）" >&2
    exit 1
fi
"$BT/apksigner.bat" sign \
    --ks "$KS" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" \
    --v4-signing-enabled false \
    --out "$OUT" "$BUILD/aligned.apk"

echo "==> 校验"
"$BT/apksigner.bat" verify --verbose --print-certs "$OUT" | grep -E "Verifies|Verified using v[123] scheme|Signer #1 certificate SHA-256" | head -6
"$BT/aapt2.exe" dump badging "$OUT" | grep -E "^package:|^application-label:" | head -3
echo "✅ 打包完成: $OUT"
