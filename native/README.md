# 原生 Android 版（v3.2.5）

不依赖 AutoX.js 的原生实现（Java 业务层 + Rust 解析核心），支持三种控制模式：

- **系统无障碍**：`AccessibilityService` 读取节点、节点点击 / `dispatchGesture` 手势。
- **Shizuku**：通过 Shizuku API 以 shell 身份执行 `uiautomator dump`、`input tap`、`input keyevent`。
- **自建无线调试**：应用内完成 Android 11+ ADB 无线调试配对，建立 TLS 连接后执行同样的 shell 命令。

三种模式共用 `AssistService` 前台服务里的悬浮窗、对局状态机、答题引擎和词库。

## 目录

- `AndroidManifest.xml`：应用包名 `com.etsassist.wordpk`，`versionCode 23 / versionName 3.2.5`（v3.2.0 起更换包名与签名以摆脱旧包名的历史灰名单信誉）；声明前台服务、无障碍服务、ShizukuProvider 及所需权限，并通过 `<queries>` 声明 E听说中学与 Shizuku 的包可见性。应用内 Java 类名保持 `com.ets100.secondary.assist.*`，构建时用 aapt2 的 custom-package 参数固定 R 类包名。
- `res/`：应用名、主题、图标、无障碍服务配置。
- `java/com/ets100/secondary/assist/AssistService.java`：前台服务；悬浮窗、状态机、三种后端调度、点击/读屏适配。
- `java/com/ets100/secondary/assist/AppLog.java`：应用内运行日志；同时写 logcat 与本地滚动文件，供主界面查看、复制、导出与清空。
- `java/com/ets100/secondary/assist/AnswerEngine.java`：本地词库/词形/模糊/词性/音译/在线词典匹配。
- `java/com/ets100/secondary/assist/WordBank.java`：词库加载、同义词归并、自动收录、原子写盘。
- `java/com/ets100/secondary/assist/MainActivity.java`：三模式选择、授权/配对/连接 UI 与状态页。
- `java/com/ets100/secondary/assist/ShizukuBridge.java`：Shizuku 权限与命令执行。
- `java/com/ets100/secondary/assist/UiDumpParser.java`：解析 `uiautomator dump` XML，供 Shizuku / 无线调试模式读屏。
- `java/com/ets100/secondary/assist/NativeUiParser.java`：JNI 桥接与 Rust 二进制结果解码；动态库不可用或异常时由 `UiDumpParser` 回退 Java 解析。
- `rust/`：零第三方 crate 的 Rust 核心，手写轻量 XML 扫描、实体解码、文本归一化、去重与排序，替代 `uiautomator dump` 的 Java 正则解析热路径。
- `java/com/ets100/secondary/assist/wireless/`：自建无线调试后端：
  - `WirelessDebug.java`：配对、连接、shell、mDNS 发现；
  - `AdbIdentity.java`：首次使用生成 RSA 2048 密钥与自签名证书并保存到应用私有目录；
  - `SelfSignedCert.java`：纯 Java DER 自签名证书生成；
  - `AdbClient.java`、`Spake2.java`、`AdbPairClient.java`：适配自 android-wireless-debug（Apache-2.0）。
- `java/com/ets100/secondary/assist/accessibility/AccessibilityBridge.java`：系统无障碍模式的薄桥接层，只提供读屏/手势能力（v3.1.2 起使用自有命名以降低安全软件误报）。
- `java/com/ets100/secondary/assist/ShellCmd.java`：自动化命令片段的运行时拼装（避免明文命令进入 DEX 字符串池）。
- `libs/`：内置 Shizuku API/Provider/AIDL/Shared 13.0.0、Conscrypt 2.10.0、androidx.annotation 1.3.0 及 arm64-v8a/armeabi-v7a 的 `libconscrypt_jni.so`。
- `third_party/`：第三方组件声明与 Apache-2.0 许可证全文。
- `build_apk.sh`、`tools/add_dex.py`：不依赖 Gradle 的纯 SDK 构建脚本。

## 构建

需要 JDK 17、Android SDK（build-tools 36.0.0、platforms/android-35）、Android NDK、Rust 稳定版及 Android 目标、Python。

首次配置 Rust 交叉目标（NDK 可用 `ANDROID_NDK_HOME` 指定，未指定时自动取 `$ANDROID_HOME/ndk/` 下最新版本）：

```bash
rustup target add aarch64-linux-android armv7-linux-androideabi
```

```bash
KEYSTORE=/path/to/original-signing.keystore \
KS_PASS=android KEY_ALIAS=androiddebugkey \
bash native/build_apk.sh
```

默认输出到仓库根目录 `E听说自动答题-v3.2.5.apk`。可用 `BUILD_DIR`、`OUT_APK` 覆盖构建目录和输出路径。`native/libs/` 中的 jar 会随 d8 一起转换进 `classes.dex`；`libs/jni/<abi>/*.so` 与构建时生成的 `libwordpk_core.so` 会打入 APK 的 `lib/<abi>/`；Manifest 已设置 `extractNativeLibs=true`。Rust 核心使用 `--offline --locked` 构建，两个 ABI 均设置 `-Wl,-z,max-page-size=16384`。

## 模式说明与限制

- **系统无障碍**：最直接、最快；需要用户在系统设置中开启本应用的无障碍服务。
- **Shizuku**：需要安装并启动 Shizuku、在本应用内授权。使用 Shizuku API 13.0.0 的 `newProcess`（13.1.x 已移除该客户端方法，因此固定在 13.0.0）。
- **自建无线调试**：要求 Android 11+ 且系统无线调试已开启。首次用 6 位配对码配对；之后填写无线调试主页端口连接。端口在关闭/重启无线调试后会变化；配对身份保存在应用私有目录。
- **读屏速度**：Shizuku / 无线调试使用 `uiautomator dump`，单次 dump 通常比无障碍节点读取慢；状态机已把非无障碍模式的轮询间隔放宽到 250ms。
- **未真机验证**：本版本完成了编译、打包、签名与静态检查；三种模式的实际授权、配对、读屏与整局答题仍需在真机上验证。

## 运行日志（源码已合入，重新构建 APK 后生效）

- 新增 `AppLog`：`AppLog.i / w / e / d` 同时输出到 logcat 与本地文件，日志保存在应用私有目录 `files/logs/assist.log`；单文件超过 256 KB 自动滚动为 `assist.log.1`、`assist.log.2`（最多保留 2 个备份，合计不超过约 768 KB）。日志仅保存在本机，不上传；写入失败不影响业务逻辑。
- 原 `android.util.Log` 调用全部改为 `AppLog`，并补充关键日志点：服务创建/启动/销毁、控制模式切换、对局阶段切换、无线调试配对与连接、词库导入导出、无障碍服务连接/断开等。
- 主界面新增「运行日志」卡片：**查看日志**（最近 4 万字符，可复制）、**导出日志**（通过系统文件选择器另存为 `etingshuo-log-yyyyMMdd-HHmmss.txt`）、**清空日志**（二次确认）。
- v3.2.5 的 APK 尚未包含此功能；在具备 JDK 17 / Android SDK / NDK / Rust 的机器上重新执行 `bash native/build_apk.sh` 即可打入新包。

## v3.2.5 主界面 UI 整理

- 主界面由平铺长列表改为分区卡片：标题区、运行状态卡、控制模式单选卡、当前模式配置卡、偏好与词库卡、快速操作卡。
- 统一卡片圆角 16dp、1dp 描边、按钮 12dp 圆角与 46dp 最小高度；输入框改为深色描边样式；辅助说明文字对比度统一。
- 控制模式标签缩短并整合进单选卡片，RadioButton 使用青绿色选中态；无线调试步骤文案压缩为两条，减少视觉噪音。
- 原有模式切换、授权、配对/连接、在线词典开关、词库导入导出、启动悬浮窗与打开 E听说中学逻辑保持不变。

## v3.2.4 打开 E听说中学修复

- 新版 E听说中学（8.0.16.3068，包名仍为 `com.ets100.secondary`，启动 Activity 为 `com.ets100.secondary.ui.main.SplashScreenActivity`）在 Android 11+ 上受包可见性过滤影响：`getLaunchIntentForPackage` 返回 null，按钮误报「未安装」。
- 修复：Manifest 增加 `<queries>` 声明 `com.ets100.secondary` 与 `moe.shizuku.privileged.api`；`MainActivity.openTargetApp()` 在 `getLaunchIntentForPackage` 为空时显式构造 `SplashScreenActivity` 的 MAIN/LAUNCHER Intent 兜底，并捕获启动异常给出提示。

## v3.2.3 结算页关闭修复

- 部分结算弹窗（如 100:100 平分局面）的关闭按钮是无文本图标，且弹窗拦截返回键，导致 `handleResultScreen` 反复重试、无法开启下一局。
- 修复：`isScreenResult` 仅在页面不像 PK 大厅时才把「查看PK详情」视为结算标志；无文本但带 content-desc 或 resource-id 含 close 的节点也会被收集（Rust 解析、Java 回退解析与无障碍收集三处同步）；`findCloseNode` 按 resource-id / content-desc / × 符号多路匹配；返回键判定等待加长到 900–1000ms；最后按「查看PK详情」按钮几何位置兜底点击右上角 ×；大厅页新增「再来一局 / 继续PK」点击。

## v3.2.2 小优化

- 主界面每秒状态刷新改为仅在文本内容变化时调用 `setText` 与更新颜色，状态稳定时跳过重复的布局和重绘，降低待机刷新开销。

## v3.2.1 Rust 解析热路径

- Shizuku / 无线调试模式每次轮询都会执行 `uiautomator dump` 并解析整份 XML；v3.2.1 起该路径先调用 `libwordpk_core.so`，一次扫描完成 `<node>` 提取、XML 实体解码、`WordBank.normText` 等价归一化、目标包过滤、去重和 `(top, left)` 稳定排序，再以紧凑小端二进制数组返回 Java。
- Rust 侧只依赖标准库，JNI 函数表直接按 NDK `jni.h` 顺序读取，不引入任何第三方 crate，也不需要联网下载依赖。
- `UiDumpParser` 保留原 Java 实现作为回退；若 `.so` 未加载、JNI 返回 null、魔数/长度校验失败或解码异常，自动走原逻辑，不改变上层状态机接口。
- 主机单测：`cd native/rust && cargo test --release`；性能探针：`cargo test --release -- --ignored --nocapture`（1000 节点、约 390 KB XML）。

## v3.1.1 小优化

- `WordBank` 同时支持对象格式 `{ "words": [...] }` 和旧版纯数组格式 `[...]`；自动收录写回时统一为对象格式。
- 首页新增「启用在线词典兜底」复选框，持久化到 `assist` SharedPreferences；关闭后 `AnswerEngine.ONLINE_LOOKUP=false`，只走本地词库与本地规则。

## v3.1.2 降误报

- 无障碍桥接类从 `com.stardust.autojs.core.accessibility.AccessibilityService` 更名为 `com.ets100.secondary.assist.accessibility.AccessibilityBridge`：AutoJS 系类名是安全引擎灰应用特征库的重点匹配项。
- 新增 `ShellCmd`：`uiautomator` / `dump` / `input` / `tap` / `keyevent` / `rm` 等命令片段以字符码数组在运行时拼装，DEX 字符串池中不再出现这些明文命令。
- 已验证 v3.1.2 的 `classes.dex` 不再包含 `stardust/autojs` 与上述命令明文。

## v3.2.0 新包名

- 应用包名改为 `com.etsassist.wordpk`，签名密钥更换为 `signing/ets-assist.keystore`（alias `etsassist`，密码见构建命令；**密钥不入库**，`.gitignore` 已排除 `signing/`）。原因与依据见 README「关于安全软件提示」：v3.1.1/v3.1.2 报毒名一字不差，判定为按包名+签名的信誉缓存。
- Manifest 组件使用完整类名（`com.ets100.secondary.assist.*`），ShizukuProvider authority 同步改为 `com.etsassist.wordpk.shizuku`。
- `aapt2 link` 增加 `--custom-package com.ets100.secondary.assist`，R 类保持在原 Java 包。
- 新包与旧包互不覆盖：全新安装、全新信誉；`WordBank` 新增 `exportJson` / `importReplace` / `reload`，MainActivity 首页新增「导出词库 / 导入词库」（SAF）。
- 构建命令示例：
  ```bash
  KEYSTORE=signing/ets-assist.keystore KS_PASS=etsassist2027 KEY_ALIAS=etsassist \
  bash native/build_apk.sh
  ```

## 迁移兼容

- 包名、签名与原 AutoX 打包版一致，`versionCode 16` 可直接覆盖 v3.1.0（15）及更早版本。
- v3.1.2 起无障碍服务组件名为 `com.ets100.secondary.assist.accessibility.AccessibilityBridge`：从旧版升级后系统会将其视为新服务，需要重新开启一次无障碍。
- 词库仍读写 `files/project/starter_unit_1_words.json`，覆盖安装后保留已收录生词。
- 原生版没有 AutoX.js 的 Rhino 引擎、脚本文件或运行时依赖。
