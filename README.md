# 美的 BLE Android Demo

这是独立的 Android Compose 示例工程，直接通过 `app/libs/midea-mobile.aar`
依赖主仓库 `mobile` 包生成的 Go 协议 AAR。当前提交已包含经过验证的 AAR，
检出后可以直接构建；主仓库协议更新后需要重新生成并替换该文件。

BluetoothGatt 的扫描、连接和 FFA0/FFA1/FFA2 Transport 实现位于本工程的
`app/src/main/java/com/sorinyang/mideable/android`，不依赖主仓库的
`platform/android` 目录。

## 生成并引入 AAR

在 Go 主仓库执行：

```bash
gomobile bind -target android -androidapi 23 \\
  -javapkg com.sorinyang.mideable \\
  -o build/midea-mobile.aar ./mobile
```

然后将生成的 `build/midea-mobile.aar` 复制到本工程的
`app/libs/midea-mobile.aar` 并提交更新。

## 构建

使用 Android Studio 打开本目录，或在命令行执行：

```bash
ANDROID_HOME="$HOME/Library/Android/sdk" \\
ANDROID_SDK_ROOT="$HOME/Library/Android/sdk" \\
ANDROID_NDK_HOME="$HOME/Library/Android/sdk/ndk/27.2.12479018" \\
gradle --no-daemon :app:assembleDebug
```
