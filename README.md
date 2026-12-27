# 流光 LumoLink Android

LumoLinkAPP 是流光 LumoLink 的原生 Android 配套播放器。使用 Kotlin 和 Jetpack Compose 构建，通过标准 WebDAV 访问 LumoLink 媒体库及兼容的 WebDAV 服务。

正式版 Android APK 与 Windows 安装包一起发布在 [LumoLink Releases](https://github.com/AchooLuv/LumoLink/releases)。Android 的显示版本与对应 Release 标签一致，内部版本编号会随每次发布递增，以支持覆盖安装。

## 支持范围

- Android 10 及以上，最低 API 29。
- 仅构建 ARM64 arm64-v8a。
- 添加多个 WebDAV 服务器，浏览远程文件夹和媒体。
- 播放常见网络视频，显示服务器提供的图片。
- 图片和视频页使用双列懒加载网格，可按 Windows 端共享文件夹筛选。
- 视频播放使用 Android Media3，支持设备可用的硬件解码、内嵌字幕和音轨。
- WebDAV 账号密码使用 Android Keystore 中的 AES-GCM 密钥加密后保存在本机。

## 构建

要求 JDK 17、Android SDK Platform 36 和 Android Gradle Plugin 支持的 Android Build Tools。

运行 gradlew.bat testDebugUnitTest 和 gradlew.bat assembleDebug。

Debug APK 位于 app/build/outputs/apk/debug/app-debug.apk。Release APK 使用 R8 收缩并使用本机 release keystore 签名。密钥文件 `lumolink-release.jks` 和 `secrets.properties` 已加入 Git 忽略，请务必备份，后续更新必须继续使用同一密钥。

## 网络安全

加入无 TLS 的 http:// WebDAV 服务器时，Basic Auth 凭据和媒体流量在网络中不加密。仅在可信局域网使用，或者使用 HTTPS WebDAV。建议避免通过不可信的公共 Wi-Fi 传输账号密码。
