# 第三方组件与许可证

BiliStudio 的 APK 里打包了下面这些第三方组件。分发 APK 时请一并保留本文件、
`third_party/LICENSES/` 目录和本仓库地址。

## 1. jump3r —— MP3 编码（LGPL-2.1-or-later）

- 项目：https://git.iem.at/sciss/jump3r
- 版本：1.0.5（Maven：`de.sciss:jump3r`）
- 许可证：LGPL-2.1-or-later（POM 声明 LGPL v2.1+；源码头部为 "LGPL version 2 or any later version"）
- 用途：`libs/lame-core.jar`，把 PCM 编码成 MP3
- 改动：**未修改**。只是重新打包，剔除依赖 `javax.sound.sampled` 的 `lowlevel/LameEncoder`、
  `LameDecoder` 和 CLI 入口 `Main`（Android 上没有 javax.sound），保留 `mp3/`、`mpg/` 两个包：

  ```bash
  unzip jump3r-1.0.5.jar 'de/sciss/jump3r/mp3/*' 'de/sciss/jump3r/mpg/*'
  jar cf lame-core.jar de
  ```

- 源码：`third_party/jump3r-1.0.5-src/`（对应 Maven 的 `jump3r-1.0.5-sources.jar`）
- 许可证全文：`third_party/LICENSES/LGPL-2.1.txt`

> LGPL 要求：分发时必须提供库的源码，并允许使用者替换该库。本仓库已全部满足
> （源码在仓库里，`libs/lame-core.jar` 可由上面的命令重新生成，替换后重新构建即可）。

## 2. LAME —— jump3r 的源头（LGPL-2.0）

jump3r 是 LAME 3.98.4 的 Java 移植，其大部分算法代码版权归：

- Copyright (c) 1999-2000 Mark Taylor
- Copyright (c) 2000-2005 Takehiro Tominaga
- Copyright (c) 2000-2005 Robert Hegemann
- Copyright (c) 2000-2005 Gabriel Bouvigne
- Copyright (c) 2000-2004 Alexander Leidinger

以 LGPL-2.0-or-later 发布，全文同 `third_party/LICENSES/LGPL-2.1.txt`（2.1 兼容 2.0 的使用）。

## 3. Vosk —— 离线语音识别（Apache-2.0）

- 项目：https://github.com/alphacep/vosk-api
- 版本：`com.alphacephei:vosk-android:0.3.47`
- 文件：`libs/vosk.jar`、`libs/jni/{arm64-v8a,armeabi-v7a}/libvosk.so`
- 许可证全文：`third_party/LICENSES/Apache-2.0.txt`

## 4. JNA —— Vosk 的 JNI 依赖（Apache-2.0 或 LGPL-2.1，双许可）

- 项目：https://github.com/java-native-access/jna
- 版本：`net.java.dev.jna:jna:5.13.0`
- 文件：`libs/jna.jar`、`libs/jni/{arm64-v8a,armeabi-v7a}/libjnidispatch.so`
- 本仓库按 Apache-2.0 使用，全文：`third_party/LICENSES/Apache-2.0.txt`

## 5. Shizuku API（MIT）

- 项目：https://github.com/RikkaApps/Shizuku-API
- 版本：`dev.rikka.shizuku:{api,provider,aidl}:13.1.5`
- 文件：`libs/shizuku-api.jar`、`libs/shizuku-provider.jar`、`libs/shizuku-aidl.jar`
- 许可证全文：`third_party/LICENSES/Shizuku-MIT.txt`

## 6. 字体与图标

界面不打包任何字体，使用系统字体（PingFang / 苹方 / Noto Sans CJK）。
应用图标为本项目自行绘制。

## 7. 关于 B 站

本项目不包含哔哩哔哩的任何代码或资源。B 站缓存的封面、标题等内容的版权归原 UP 主
及哔哩哔哩所有，本工具仅在本机做格式转换。
