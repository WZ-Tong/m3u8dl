# M3U8 下载器

基于 Android 原生 + Jetpack Compose Material3 的极简 M3U8 下载工具，应用 ID 为 `wzto.ng.m3u8dl`。

## 功能

- 解析 M3U8 播放列表并下载分片，支持主播放列表自动选择最高码率清晰度。
- 支持相对/绝对分片地址、`#EXT-X-MAP`（fMP4，输出 `.mp4`）、`#EXT-X-BYTERANGE`、`#EXT-X-DEFINE` 变量替换。
- 支持无加密与 `AES-128`（自动处理密钥轮换、`#EXT-X-MEDIA-SEQUENCE` 默认 IV、`data:` 内嵌密钥）；可选手动密钥链接、16 字节 Hex/Base64 密钥及手动 IV。
- 下载前可“预览分片”，查看清晰度、时长、分片数、加密与格式等概要信息。
- 长按分片菜单：从此续传 / 继续下载、跳过此分片、恢复此分片、下载此分片（单分片保存）、重试此分片、分片详情。
- 断点续传：暂停或进程退出后保留已下载分片与任务元数据；重新预览后长按进度分片继续下载，已完成分片不会重复请求。
- 线程数滑块（0=自动 3–6 线程，默认 1 线程），请求间隔滑块（0–2000 ms，按全局间隔节流以避免触发限流）。
- 自定义文件名（留空自动识别），通过 MediaStore 保存到系统 `Download` 目录。
- 请求头校验与实时输入检查：支持粘贴浏览器请求头（自动忽略 HTTP/2 伪头、Host 与连接级头），管理任务级 Cookie 与透明 gzip 解压。
- 下载状态与错误提示中间状态持久化，断流等网络错误转换为可读提示。

## 构建

要求：

- JDK 17
- Android SDK，`compileSdk = 37`（含 `37.1`）、`build-tools 36.0.0`
- Gradle Wrapper（仓库已包含）

在工程根目录创建 `local.properties`：

```properties
sdk.dir=D\:/AndroidSDK
```

构建 Release（默认开启 R8 代码与资源收缩）：

```bash
./gradlew :app:assembleRelease
```

签名：`app/build.gradle.kts` 会读取 `~/.codex/android-signing.properties`；文件不存在时自动回退到 debug 签名，便于本地构建。产物为 `app/build/outputs/apk/release/app-release.apk`。

## 说明与限制

- 目前主要支持 VOD 型 HLS（m3u8）。暂不支持 DASH(MPD)、`SAMPLE-AES`、DRM、独立音频 rendition 或直播滚动列表。
- 下载内容请遵守所在地法律法规及内容平台的版权与使用条款。
