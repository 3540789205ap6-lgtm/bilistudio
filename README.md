# BiliStudio

把 B 站 App 的离线缓存（`video.m4s` / `audio.m4s`）导出成能随便播放的 **MP4**、**MP3** 或 **M4A**。

一个 6 MB 的 Android 应用，**没有任何服务端**：界面、接口、转码全在手机本地完成，断网也能用。

> 读取 `Android/data/tv.danmaku.bili/download` 需要 shell 身份，所以依赖 [Shizuku](https://shizuku.rikka.app/)（不需要 root）。

## 功能

- 扫描缓存、封面网格浏览、搜索 / 筛选 / 排序
- **MP4**：`MediaExtractor` 读两条轨 → `MediaMuxer` 直接封装，不重新编码
- **M4A**：只封装音频轨，无损、秒出
- **MP3**：纯 Java LAME（jump3r）编码 192 kbps，写入封面、标题、UP 主、歌词（ID3v2.3）
- **歌词**：内置 Vosk 离线识别，模型按需下载（42 MB，可选）
- 应用内播放（本地 HTTP 服务 + Range 请求）
- 多 P 视频归组、按 UP 主 / 年月分文件夹、失败重试
- 缓存体检、清理已导出视频的原缓存
- 导出后自动登记到系统媒体库
- 浅色 / 深色主题

## 构建

不需要 Gradle。只要 JDK 17、Android SDK（build-tools 34 + platform 34）、`aapt` / `zipalign`。

> 注意：Google 官方的 `aapt2` / `zipalign` 只有 x86_64 版。在 arm64 机器上可以用 Ubuntu 打包的 `aapt` / `zipalign`（`apt install android-sdk-build-tools`），而 `d8` / `apksigner` 是 jar，架构无关。

```bash
# 需要设置 SDK 路径（默认 /root/androidsdk）
export ANDROID_SDK=/path/to/android-sdk
export AAPT=/usr/lib/android-sdk/build-tools/29.0.3/aapt
export ZIPALIGN=/usr/lib/android-sdk/build-tools/29.0.3/zipalign

./build.sh          # 产出 BiliStudio.apk（首次会自动下载原生库）
```

首次构建会自动生成一个 `debug.keystore`（自用够了，上架请换自己的签名）。

## 目录

```
AndroidManifest.xml
build.sh              编译 → d8 → aapt → zipalign → 签名
src/com/bilistudio/app/
  MainActivity.java   WebView 宿主、主题、外链
  WebServer.java      本地 HTTP 服务 + 全部 /api 接口
  ShizukuBridge.java  Shizuku 授权 / newProcess / UserService
  BiliUserService.java 以 shell 身份执行命令的 UserService
  Library.java        扫描缓存、解析 entry.json
  Converter.java      MP4/M4A 封装、MP3 编码、ID3
  Lyrics.java         系统语音识别（备用）
  VoskEngine.java     离线识别 + 模型下载
  PreviewManager.java 应用内播放的临时封装
  Jobs.java           任务队列、命名、输出
  ConvertService.java 前台服务
  Store.java          设置与导出记录
assets/web/           打包进 APK 的界面（原生 JS，无框架）
libs/                 第三方 jar 与 .so（见 libs/README.md）
third_party/          第三方许可证与源码
```

## 隐私

- 没有后端服务器；应用内的 HTTP 服务只绑定 `127.0.0.1`，外部访问不到
- 不上传任何数据，没有统计 / 埋点 SDK
- 申请的权限只有：`INTERNET`、`ACCESS_NETWORK_STATE`、Shizuku 的 `API_V23`、`POST_NOTIFICATIONS`、`FOREGROUND_SERVICE`
- 唯一的对外请求：封面缩略图（B 站图床，失败回落本地 `cover.jpg`）、可选的语音模型下载

## 许可

本项目自有代码以 **MIT** 发布，见 [LICENSE](LICENSE)。

但**整体产物包含 LGPL 组件**（MP3 编码器 jump3r / LAME），所以：

- 使用本仓库源码构建、并保留 `third_party/` 下的许可证与源码，即满足 LGPL 的源码公开义务
- 如果你要分发 APK，请同时附上 `third_party/LICENSES/` 与本仓库地址

第三方组件清单见 [NOTICE.md](NOTICE.md)。

---

*不是哔哩哔哩官方产品，与上海幻电信息科技有限公司无任何关联。导出的内容版权归原作者所有，请勿用于转载或商用。*
