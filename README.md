# BiliDown · B站下载器

一个 Android 端哔哩哔哩视频下载器：内置 yt-dlp + Python + ffmpeg，手机本地即可解析下载；另带一个可选的「云下载」自建服务（VPS 代下，每天每账号 50MB 额度）。

> 仅供个人学习与离线观看，请勿传播下载内容或用于商业用途。本项目与哔哩哔哩官方无关。

## 功能

- 链接解析：普通视频（BV / av）、多 P 视频、番剧 / 国创 / 影视（按集选择）、b23.tv 短链接、系统分享导入
- 清晰度：最高画质 / 1080P / 720P / 480P / 360P / 仅音频（m4a）；可优先 H.264
- 分 P 多选 / 全选，每个选中 P 生成一个任务
- 下载队列：进度 / 速度 / 剩余时间，支持取消、重试、打开；前台服务 + 通知 + WakeLock，切后台/锁屏继续下
- 历史记录：打开、分享、删除文件
- 设置：默认画质、优先 H.264、仅 Wi-Fi、字幕（SRT）、下载引擎状态 / yt-dlp 更新
- 账号（可选）：WebView 登录 B 站或手动粘贴 Cookie；登录状态检测、可用清晰度检测（yt-dlp 探测）
- 云下载（可选，需自建服务端）：VPS 代下后 App 取回；设置 → 云下载 可看云端账号 / 今日剩余额度、上传本机登录信息
- 应用内更新（需自建服务端）：每次启动静默检查服务器上的新版本；设置 → 关于 →「下载更新」下载并校验 sha256，再交给系统安装器安装

## 目录结构

```
app/src/main/java/com/bilidown/app/
  data/       数据模型、B 站接口（解析）、偏好设置、历史存储
  download/   下载引擎封装（yt-dlp）、前台下载服务
  cloud/      云下载服务客户端（CloudApi）
  update/     应用内更新（AppUpdater）
  ui/         Compose 界面（首页 / 设置 / 历史）
  util/       格式化、文件打开 / 分享
cloud/        可选的云下载服务端（Python，跑在 VPS 上）
```

## 编译

环境：JDK 17、Android SDK（compileSdk 35 / build-tools 35.0.0）、Gradle 8.11+（或 Android Studio 打开）。
仓库里没有提交 Gradle wrapper，需本机安装 Gradle 8.11（或用 Android Studio 自带 Gradle）。

1. 复制 `local.properties.sample` 为 `local.properties`，改成本机 SDK 路径（云下载部分可选）：

```properties
sdk.dir=/path/to/Android/sdk
# 可选：云下载服务（见 cloud/README.md）
cloud.base=https://your-cloud-host/cloud
cloud.token=your-cloud-token
```

2. （可选）发布签名：复制 `keystore.properties.sample` 为 `keystore.properties`，填自己的 keystore。
   没有该文件时，release 构建为未签名包（可直接用 debug 包）。

3. 构建：

```bash
# Linux / macOS
./gradlew :app:assembleRelease

# Windows（已装 gradle 并加入 PATH）
gradle.bat -p . :app:assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`。
模拟器 x86_64：构建时加 `-PabiList=x86_64`（默认只打 arm64-v8a）。

> 不提交 `local.properties`、`keystore.properties`、`keystore/`（都在 `.gitignore` 里）。

## 云下载

见 [cloud/README.md](cloud/README.md)：一个 Python 小服务（`cloud_server.py`）+ nginx 反代 + systemd。
它用 B 站 Web API 拿 DASH 流、ffmpeg 合并 mp4，并按 B 站账号 uid 记每天 50MB 额度。

服务端配好后，把 `cloud.base` 和 `cloud.token` 写进 `local.properties` 重新编译，App 里就会出现云下载入口；未配置时该入口自动隐藏。

发新版时：把新 APK 放到服务端 `/opt/bili-cloud/app/` 并更新同目录的 `version.json`（`versionCode` / `versionName` / `apk` / `sha256` / `notes`），已装旧版的用户启动 App 时就会看到更新提示，无需手动找安装包。

## 已知限制

- 云下载仅支持普通视频；番剧 / 国创受版权地区限制（服务端在海外时接口返回 -10403），请用本地下载
- 每天 50MB / 账号（北京时间 0 点重置）；预计大小超过剩余额度的任务会被拒绝
- 云下载依赖 B 站网页接口，可能随 B 站改版失效；下载速度取决于 VPS 带宽
- 未在模拟器上验证（开发机无硬件虚拟化），以真机使用为准

## 第三方组件与许可证

本项目以 **GPL-3.0** 许可证发布（见 [LICENSE](LICENSE)），主要因为依赖了 GPL-3.0 的
[youtubedl-android](https://github.com/yausername/youtubedl-android)（内置 yt-dlp / Python / ffmpeg 运行环境）。
其他组件：yt-dlp（Unlicense）、FFmpeg（LGPL/GPL，视构建而定）、Python（PSF）、Jetpack Compose / Coil / AndroidX（Apache-2.0）。
云下载服务端使用 Python、ffmpeg 与 [curl_cffi](https://github.com/lexiforest/curl_cffi)（MIT）。

## 免责声明

仅供个人学习与离线观看，请勿传播下载内容或用于商业用途；请遵守哔哩哔哩的服务条款及当地法律法规。
