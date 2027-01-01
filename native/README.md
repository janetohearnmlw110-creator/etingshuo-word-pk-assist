# 原生 Android 版（v3.0.0）

不依赖 AutoX.js 的纯 Java 实现：`AccessibilityService` + `WindowManager` 悬浮窗 + 状态机 + 本地词库/答题引擎。

## 目录

- `AndroidManifest.xml`：包名 `com.ets100.secondary.assist`，`versionCode 14 / versionName 3.0.0`，权限 `INTERNET`、`SYSTEM_ALERT_WINDOW`。
- `res/`：应用名、主题、图标、无障碍服务配置。
- `java/com/stardust/autojs/core/accessibility/AccessibilityService.java`：沿用旧版服务组件名，负责屏幕读取、状态机、点击、悬浮窗。
- `java/com/ets100/secondary/assist/AnswerEngine.java`：本地词库/词形/模糊/词性/音译/在线词典匹配。
- `java/com/ets100/secondary/assist/WordBank.java`：词库加载、同义词归并、自动收录、原子写盘。
- `java/com/ets100/secondary/assist/MainActivity.java`：权限引导与状态页。
- `build_apk.sh`、`tools/add_dex.py`：不依赖 Gradle 的纯 SDK 构建脚本。

## 构建

需要 JDK 17、Android SDK（build-tools 36.0.0、platforms/android-35）和 Python。

```bash
KEYSTORE=/path/to/original-signing.keystore \
KS_PASS=android KEY_ALIAS=androiddebugkey \
bash native/build_apk.sh
```

默认输出到仓库根目录 `E听说自动答题-v3.0.0.apk`。可用 `BUILD_DIR`、`OUT_APK` 覆盖构建目录和输出路径。

## 迁移兼容

- 包名、签名与原 AutoX 打包版一致，`versionCode 14` 可直接覆盖 `v2.1.1`（13）。
- 无障碍服务组件名保持 `com.stardust.autojs.core.accessibility.AccessibilityService`，系统可能保留已开启状态。
- 词库仍读写 `files/project/starter_unit_1_words.json`，覆盖安装后保留已收录生词。
- 原生版没有 AutoX.js 的 Rhino 引擎、脚本文件或运行时依赖。
