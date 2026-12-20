# Midea-BLE / 美的 BLE

一个用于研究和控制美的、华凌空调 BLE 协议的 Android 示例应用。它提供可直接运行的 Jetpack Compose 界面，并将 Android 的蓝牙能力与 Go 协议核心组合起来。

> 本项目仅面向你拥有或获授权测试的设备。使用前请确认符合设备厂商条款及所在地法律法规。

## 能做什么

- 扫描美的/华凌空调的 `0x06A8` BLE 厂商广播；
- 显示设备序列号、Android 蓝牙地址和用于握手的广播地址；
- 建立 `FFA0` GATT 服务连接，完成协议握手；
- 查询空调当前状态；
- 控制开关机、模式、设定温度、风速和摆风；
- 设置开关机倒计时（1～1440 分钟）或指定时刻。保存会同时替换两项，全部关掉后可清除定时；
- 编辑 1～10 小时的睡眠曲线，每小时可在 17～30℃ 间调节，步长 0.5℃。

连接后点击“刷新状态”可查询设备当前定时与睡眠开关。倒计时显示上次查询的结果。睡眠温度点为本地草稿，设备只回报睡眠开关。两项功能的支持情况取决于机型和固件。

应用会在建立 GATT 连接时协商合适的 MTU，以兼容需要较大协议帧的设备。

## 已验证设备

下列型号已完成扫描、连接、状态读取和控制验证：

- `KFR-72LW/PH2`
- `KFR-35G/N8HE1`
- `KFR-35G/N8HE1Pro`

不同批次、固件版本和配网状态可能影响 BLE 行为。如果你在其他型号上完成验证，欢迎提交 PR 补充型号、固件信息（如可获取）和验证范围。

## 快速开始

1. 从 [Releases](https://github.com/midea-ble/midea-ble-android/releases) 下载并安装 debug APK，或按[开发文档](docs/development.md)本地构建。
2. 打开应用并授予附近设备/蓝牙权限；Android 11 及以下还需要定位权限。
3. 点击“扫描设备”，在列表中确认目标空调的序列号与蓝牙地址。
4. 点击“连接”，连接成功后即可查看状态和操作控制项。

建议使用 Android 6.0（API 23）及以上的实体设备，并让空调处于可被发现、可连接的状态。

## 进一步使用

这个示例既可以作为可用的空调控制工具，也可以作为 Android BLE 集成参考：

- 将扫描器和 GATT Transport 接入自己的 Android 应用；
- 使用 `midea-mobile.aar` 提供的 `Device`、`Dialer` 和 `Transport` 接口调用协议能力；
- 在 Go 主仓库扩展协议、设备类型或控制能力，再更新本项目使用的 AAR。

开发环境、构建、调试和更新协议 AAR 的具体步骤见[开发文档](docs/development.md)。

## 与其他项目的关系

本项目负责 Android 平台适配与示例界面：扫描广播、建立 BluetoothGatt 连接，并把 BLE 字节流交给协议层处理。

协议实现、macOS/Linux 命令行工具以及供 Android 调用的 `mobile` 适配层位于主仓库 [midea-ble-go](https://github.com/sorinyang/midea-ble-go)。本项目以其中构建的 `midea-mobile.aar` 作为本地二进制依赖；两者可以独立演进与发布。

相关资料：

- [协议说明](https://github.com/sorinyang/midea-ble-go/blob/main/docs/protocol.md)
- [架构说明](https://github.com/sorinyang/midea-ble-go/blob/main/docs/architecture.md)

## 开源协议

本项目采用 [MIT License](LICENSE) 开源。
