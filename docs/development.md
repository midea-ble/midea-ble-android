# 开发文档

本文面向参与 `midea-ble-android` 开发的人员，说明本地环境、构建验证、蓝牙调试和协议 AAR 更新方式。应用使用 Kotlin、Jetpack Compose 和 Android BluetoothGatt；设备协议由 Go 核心以 `midea-mobile.aar` 的形式提供。

## 环境要求

- Android Studio（建议使用稳定版）或可用的 Gradle 命令行环境；
- JDK 22；
- Android SDK 35；
- Android NDK `27.2.12479018`；
- 一台 Android 6.0（API 23）或更高版本的实体设备。

`app/build.gradle.kts` 固定了 NDK 版本及 Java/Kotlin 22 字节码目标。使用其他版本的 JDK 或 NDK 时，应先确认 Gradle 和 Android Gradle Plugin 兼容性。

## 首次准备

配置 Android SDK 路径；以下示例为 macOS 默认安装位置：

```bash
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
```

用 Android Studio 打开项目后，等待 Gradle 同步完成。若 Android Studio 未自动识别 NDK，在 SDK Manager 中安装上述精确版本。

## 构建、安装与运行

构建 debug APK：

```bash
./gradlew --no-daemon :app:assembleDebug
```

生成文件位于 `app/build/outputs/apk/debug/app-debug.apk`。连接设备并安装：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p com.sorinyang.mideable.demo 1
```

在应用内授予所需权限后，执行“扫描设备”→“连接”。Android 12 及以上需要附近设备中的 `BLUETOOTH_SCAN` 和 `BLUETOOTH_CONNECT` 权限；Android 11 及以下使用定位权限进行扫描。

## 蓝牙链路说明

扫描器仅处理公司 ID 为 `0x06A8` 的厂商广播。完整广播含有构建握手材料所需的信息；若设备只发送短广播，应用会使用 Android 扫描结果中的蓝牙地址补齐。界面会明确标记该来源。

连接后，Android Transport 会：

1. 连接设备并优先协商 MTU 247；
2. 发现 `FFA0` 服务及 `FFA1`（写入）、`FFA2`（通知/指示）特征；
3. 配置 FFA2 的 CCCD 并串行化 FFA1 写入；
4. 将 FFA2 数据交给 AAR 的协议状态机完成握手、查询与控制。

协商 MTU 是必要的兼容性措施：默认 MTU 23 会把较长协议帧拆成 ATT long write，部分设备会因此无法返回业务数据。MTU 协商未被接受时，Transport 仍会回退到标准服务发现流程。

## 调试连接问题

先确认手机能够扫描到正确的序列号和 Android 地址。广播数据不足时，地址变化会直接影响握手材料；不要仅凭设备名判断设备身份。

抓取应用与系统蓝牙日志：

```bash
adb logcat -c
adb logcat -v threadtime | rg -i "BluetoothGatt|BtGatt|bt_stack|mideable"
```

排查顺序通常如下：

1. 检查权限是否被授予、蓝牙是否已开启；
2. 检查是否发现了 `FFA0`、`FFA1` 和 `FFA2`；
3. 确认 MTU 协商和服务发现均返回成功；
4. 检查 CCCD 写入、GATT 断开状态及协议层返回的错误；
5. 使用主仓库的 macOS/Linux 工具与同一设备、同一广播地址交叉验证。

避免在设备已被官方应用或另一台手机占用连接时调试；多数空调 BLE 模块一次只能稳定服务于一条连接。

## 更新协议 AAR

协议 AAR 来自主仓库 [midea-ble-go](https://github.com/sorinyang/midea-ble-go)。在主仓库中执行：

```bash
gomobile bind -target android -androidapi 23 \
  -javapkg com.sorinyang.mideable \
  -o build/midea-mobile.aar ./mobile
```

然后将产物替换为本项目依赖的 AAR：

```bash
cp ../midea-ble-go/build/midea-mobile.aar app/libs/midea-mobile.aar
./gradlew --no-daemon :app:assembleDebug
```

主仓库路径不同则按实际位置调整。更新 AAR 后，应至少在一台真实设备上完成扫描、连接、状态读取和一项不改变状态的控制验证。

## 提交前检查

```bash
./gradlew --no-daemon :app:assembleDebug
git diff --check
```

涉及 BLE 的改动应附带真机验证结果，包括 Android 版本、设备序列号（必要时脱敏）以及失败或成功的关键日志信息。不要提交本地 IDE 配置、APK、构建缓存或未经脱敏的个人数据。
