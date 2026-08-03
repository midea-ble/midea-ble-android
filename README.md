# Midea-BLE/美的 BLE

[![Android Release](actions/workflows/android-release.yml/badge.svg)](actions/workflows/android-release.yml)

这是美的/华凌空调 BLE 协议的独立 Android 示例应用。应用使用 Jetpack
Compose 构建界面，使用 Android BluetoothGatt 扫描和连接设备，并通过
`midea-mobile.aar` 调用 Go 协议实现。

协议实现位于主仓库
[`midea-ble-go`](https://github.com/sorinyang/midea-ble-go)，本项目只负责
Android API、BluetoothGatt Transport 和演示界面。

## 能力

- 扫描美的/华凌空调的 `0x06A8` 厂商广播
- 显示设备序列号、Android 蓝牙地址（MAC）和广播中的设备地址
- 对不完整广播使用 Android 扫描地址重建握手所需的 `advertisData`
- 连接 `FFA0` 服务，向 `FFA1` 写入协议帧，从 `FFA2` 接收 indication
- 通过 Go 协议完成 C1 → C2 → C3 握手、查询和控制
- Compose 控制开关、模式、温度和风速

## 依赖关系

```mermaid
flowchart LR
    APP[Compose Android App] --> GATT[BluetoothGatt Transport]
    GATT --> AAR[midea-mobile.aar]
    AAR --> AC[Go internal/ac]
    AC --> PROTO[Go internal/proto]
```

`mobile` AAR 只暴露 Java 友好的 `Device`、`Dialer`、`Transport` 和状态监听
接口；平台侧的 BluetoothGatt 实现由本项目提供。这样主仓库不需要包含
`platform/android` 或 Android app 模块。

## 目录结构

```text
midea-ble-android/
├── app/src/main/java/com/sorinyang/mideable/demo/
│   ├── MainActivity.kt                 # Compose 界面
│   └── MideaDemoViewModel.kt            # 扫描、连接和控制状态
├── app/src/main/java/com/sorinyang/mideable/android/
│   ├── MideaBleScanner.java             # 0x06A8 广播解析
│   ├── MideaBleTransport.java           # BluetoothGatt Transport
│   └── MideaBleDevice.java              # 扫描设备模型
├── app/libs/midea-mobile.aar            # Go 协议 AAR
├── app/build.gradle.kts
├── .github/workflows/android-release.yml
└── gradlew
```

## 环境要求

- Android Studio（或命令行 Gradle）
- JDK 22（项目的 Java/Kotlin 目标版本为 22）
- Android SDK 35
- Android NDK `27.2.12479018`
- Android 6.0（API 23）或更高版本的实体设备

首次运行时需要授予蓝牙权限。Android 12 及以上使用附近设备权限；Android
11 及以下使用定位权限。空调本身必须处于可发现状态。

## 本地构建

```bash
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"

./gradlew --no-daemon :app:assembleDebug
```

APK 输出路径：

```text
app/build/outputs/apk/debug/app-debug.apk
```

## 更新 Go 协议 AAR

在主仓库 `midea-ble-go` 中执行：

```bash
gomobile bind -target android -androidapi 23 \\
  -javapkg com.sorinyang.mideable \\
  -o build/midea-mobile.aar ./mobile
```

将生成文件复制到本项目：

```bash
cp ../midea-ble-go/build/midea-mobile.aar app/libs/midea-mobile.aar
```

如果主仓库与本项目不在同一父目录，请按实际路径调整复制命令。AAR 是
当前 Android 项目的本地二进制依赖，协议更新后应同步替换并提交。

## 自动发布

GitHub Actions 工作流位于
`.github/workflows/android-release.yml`。推送版本 tag（例如 `v0.1.0`）后，
工作流会：

1. 安装 JDK 22、Android SDK 35 和指定 NDK；
2. 执行 `:app:assembleDebug`；
3. 上传 Actions 构建产物；
4. 创建或更新同名 GitHub Release，并附加带版本号的 debug APK。

发布命令：

```bash
git tag v0.1.0
git push origin v0.1.0
```

仓库设置中需要允许 Actions 使用 `contents: write` 权限；工作流使用内置的
`GITHUB_TOKEN`，不需要额外配置发布密钥。

## 相关项目

- [midea-ble-go](https://github.com/sorinyang/midea-ble-go)：协议、Go 核心库、
  macOS/Linux CLI 和 `mobile` AAR 适配层
- [协议说明](https://github.com/sorinyang/midea-ble-go/blob/main/docs/protocol.md)
- [架构说明](https://github.com/sorinyang/midea-ble-go/blob/main/docs/architecture.md)

## 免责声明

本项目基于对设备行为的公开研究，仅供技术学习和合法研究使用。使用前请确认
符合设备厂商条款及当地法律法规。项目代码以 MIT License 授权。
