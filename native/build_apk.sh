#!/usr/bin/env bash
# 原生 Android 版构建脚本（不依赖 Gradle / 不联网）
# 依赖：JDK 17、Android SDK build-tools 36.0.0、platforms/android-35、NDK、Rust、python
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
OUT="${OUT_APK:-$ROOT/E听说自动答题-v3.2.4.apk}"
KS="${KEYSTORE:-$HOME/.android/debug.keystore}"
KS_PASS="${KS_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
KEY_PASS="${KEY_PASS:-$KS_PASS}"
PYTHON="${PYTHON:-python}"
LIBS="$NATIVE/libs"
CARGO="${CARGO:-}"
if [ -z "$CARGO" ]; then
    if command -v cargo >/dev/null 2>&1; then
        CARGO="$(command -v cargo)"
    elif [ -x "$HOME/.cargo/bin/cargo.exe" ]; then
        CARGO="$HOME/.cargo/bin/cargo.exe"
    elif [ -x "$HOME/.cargo/bin/cargo" ]; then
        CARGO="$HOME/.cargo/bin/cargo"
    else
        echo "找不到 cargo，请安装 Rust 稳定版并添加 aarch64-linux-android / armv7-linux-androideabi 目标" >&2
        exit 1
    fi
fi

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${NDK_HOME:-}}}"
NDK="${NDK//\\//}"
if [ -z "$NDK" ]; then
    NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)"
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
    echo "找不到 Android NDK，请设置 ANDROID_NDK_HOME 或用 sdkmanager 安装 ndk" >&2
    exit 1
fi
case "$(uname -s 2>/dev/null || echo unknown)" in
    MINGW*|MSYS*|CYGWIN*) NDK_HOST="windows-x86_64"; CLANG_SUFFIX=".cmd" ;;
    Darwin*) NDK_HOST="darwin-x86_64"; CLANG_SUFFIX="" ;;
    *) NDK_HOST="linux-x86_64"; CLANG_SUFFIX="" ;;
esac
NDK_BIN="$NDK/toolchains/llvm/prebuilt/$NDK_HOST/bin"
ARM64_CLANG="$NDK_BIN/aarch64-linux-android${MIN_SDK}-clang${CLANG_SUFFIX}"
ARM32_CLANG="$NDK_BIN/armv7a-linux-androideabi${MIN_SDK}-clang${CLANG_SUFFIX}"
if [ ! -f "$ARM64_CLANG" ] || [ ! -f "$ARM32_CLANG" ]; then
    echo "NDK 工具链不完整：$NDK_BIN" >&2
    exit 1
fi

echo "==> 工程: $ROOT"
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/assets"

# 内置词库直接取仓库根目录的同一份文件，避免两份词库漂移
cp "$ROOT/starter_unit_1_words.json" "$BUILD/assets/starter_unit_1_words.json"

echo "==> [1/8] 编译资源 (aapt2 compile)"
"$BT/aapt2.exe" compile --dir "$NATIVE/res" -o "$BUILD/res.zip"

echo "==> [2/8] 链接资源 (aapt2 link)"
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

echo "==> [3/8] 编译 Java (javac)"
find "$NATIVE/java" "$BUILD/gen" -name "*.java" > "$BUILD/sources.txt"
case "$(uname -s 2>/dev/null || echo unknown)" in
    MINGW*|MSYS*|CYGWIN*) CP_SEP=';' ;;
    *) CP_SEP=':' ;;
esac
CP="$PLATFORM${CP_SEP}$LIBS/*"
"$JAVAC" -encoding UTF-8 -classpath "$CP" -d "$BUILD/classes" "@$BUILD/sources.txt"

echo "==> [4/8] 编译 Rust 核心 (cargo)"
RUST_MANIFEST="$NATIVE/rust/Cargo.toml"
RUST_TARGET_DIR="$BUILD/rust-target"
RUST_FLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
for target in aarch64-linux-android armv7-linux-androideabi; do
    if [ "$target" = "aarch64-linux-android" ]; then
        linker="$ARM64_CLANG"
        linker_env="CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
        so_rel="aarch64-linux-android/release/libwordpk_core.so"
        abi="arm64-v8a"
    else
        linker="$ARM32_CLANG"
        linker_env="CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER"
        so_rel="armv7-linux-androideabi/release/libwordpk_core.so"
        abi="armeabi-v7a"
    fi
    echo "    -> $target"
    env "$linker_env=$linker" \
        CARGO_TARGET_DIR="$RUST_TARGET_DIR" \
        RUSTFLAGS="$RUST_FLAGS" \
        "$CARGO" build --manifest-path "$RUST_MANIFEST" --release --offline --locked --target "$target"
    mkdir -p "$BUILD/jni/$abi"
    cp "$RUST_TARGET_DIR/$so_rel" "$BUILD/jni/$abi/libwordpk_core.so"
done

echo "==> [5/8] 转换 dex (d8)"
find "$BUILD/classes" -name "*.class" > "$BUILD/classes.txt"
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
    --release --min-api $MIN_SDK --lib "$PLATFORM" \
    --output "$BUILD/dex" \
    $(cat "$BUILD/classes.txt" | tr '\n' ' ') "$LIBS"/*.jar

echo "==> [6/8] 合并 classes.dex 与原生库"
"$PYTHON" "$NATIVE/tools/add_dex.py" "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/withdex.apk" "$LIBS" "$BUILD/jni"

echo "==> [7/8] 对齐 (zipalign)"
"$BT/zipalign.exe" -p -f 4 "$BUILD/withdex.apk" "$BUILD/aligned.apk"

echo "==> [8/8] 签名 (apksigner)"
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
