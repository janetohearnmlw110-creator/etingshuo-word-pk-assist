# 第三方组件声明

本项目原生版（v3.1.0 起）为支持 Shizuku 与自建无线调试模式，内置以下第三方组件。它们各自保留原许可证；本项目整体仍采用 MIT + NO CLAUDE License（MITNC-1.0）。

| 组件 | 版本 | 来源 | 许可证 | 用途 |
| --- | --- | --- | --- | --- |
| Shizuku API | 13.0.0 | https://github.com/RikkaApps/Shizuku-API | Apache-2.0 | 通过 Shizuku 服务以 shell 身份执行命令 |
| Shizuku Provider | 13.0.0 | https://github.com/RikkaApps/Shizuku-API | Apache-2.0 | 接收 Shizuku binder |
| Shizuku AIDL / Shared | 13.0.0 | https://github.com/RikkaApps/Shizuku-API | Apache-2.0 | Shizuku API 依赖 |
| Conscrypt | 2.10.0 | https://github.com/google/conscrypt | Apache-2.0 | 无线调试配对的 TLS 1.3 keying material 导出（含 arm64-v8a / armeabi-v7a 原生库） |
| androidx.annotation | 1.3.0 | https://developer.android.com/jetpack/androidx | Apache-2.0 | 编译期注解依赖 |
| android-wireless-debug（适配） | main 分支（2026-08） | https://github.com/xswl369/android-wireless-debug | Apache-2.0 | ADB 协议客户端、SPAKE2 配对与配对客户端实现 |
| Rust 标准库 | 1.101.0 stable | https://www.rust-lang.org | MIT OR Apache-2.0 | UI dump 解析核心（静态链接进 `libwordpk_core.so`，未使用第三方 crate） |

## 修改说明

- `native/java/com/ets100/secondary/assist/wireless/AdbClient.java`、`Spake2.java`、`AdbPairClient.java` 由 android-wireless-debug 的对应源码适配而来：修改包名、移除 ShizukuBootstrap/WdbContext 依赖、改为使用本项目运行时生成并保存在应用私有目录的 ADB 密钥与自签名证书、改为使用 `java.util.Base64` 并接入 `WirelessDebug`。
- 其余组件以二进制 jar / `.so` 形式原样内置在 `native/libs/`，未修改其代码。
- Apache-2.0 许可证全文见同目录 `Apache-2.0.txt`。

> 说明：本项目整体许可证（MITNC-1.0）仅适用于本项目作者拥有版权的部分；上述第三方组件继续适用其各自的 Apache-2.0 条款。
