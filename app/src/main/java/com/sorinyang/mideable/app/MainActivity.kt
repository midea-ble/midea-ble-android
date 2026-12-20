package com.sorinyang.mideable.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sorinyang.mideable.bluetooth.MideaBleDevice

class MainActivity : ComponentActivity() {
    private val viewModel: MideaDemoViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.values.all { it }) {
            viewModel.startScan()
        } else {
            Toast.makeText(this, "需要蓝牙权限才能扫描空调", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            MideaDemoTheme {
                MideaDemoScreen(
                    state = state,
                    onTimer = viewModel::setTimer,
                    onCurve = viewModel::setSleepCurve,
                    onRefresh = viewModel::refreshSchedule,
                    onScan = ::scanWithPermission,
                    onStopScan = viewModel::stopScan,
                    onConnect = viewModel::connect,
                    onDisconnect = viewModel::disconnect,
                    onSetPower = viewModel::setPower,
                    onSetMode = viewModel::setMode,
                    onSetTemperature = viewModel::setTemperature,
                    onSetFan = viewModel::setFan,
                    onSetSwing = viewModel::setSwing,
                )
            }
        }
    }

    private fun scanWithPermission() {
        val missing = requiredBlePermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            viewModel.startScan()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun requiredBlePermissions(): List<String> = if (Build.VERSION.SDK_INT >= 31) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun MideaDemoScreen(
    onTimer: (TimerSettings) -> Unit,
    onCurve: (String) -> Unit,
    onRefresh: () -> Unit,
    state: DemoUiState,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (MideaBleDevice) -> Unit,
    onDisconnect: () -> Unit,
    onSetPower: (Boolean) -> Unit,
    onSetMode: (String) -> Unit,
    onSetTemperature: (Double) -> Unit,
    onSetFan: (String) -> Unit,
    onSetSwing: (upDown: Boolean, leftRight: Boolean) -> Unit,
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text("Midea-BLE/美的 BLE") }) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.error != null) {
                item {
                    Text(
                        text = state.error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (state.connection == ConnectionState.Idle) {
                item {
                    Spacer(Modifier.height(4.dp))
                    ScanCard(
                        state = state,
                        onScan = onScan,
                        onStopScan = onStopScan,
                    )
                }
                items(state.devices, key = { it.address }) { device ->
                    DeviceCard(device = device, onConnect = { onConnect(device) })
                }
            } else if (state.connection == ConnectionState.Connected) {
                item(key = "schedule-" + state.selected?.address) {
                    ScheduleCard(state, onTimer, onCurve, onRefresh)
                }
            }
            if (state.connection != ConnectionState.Idle) {
                item {
                    ControlsCard(
                        state = state,
                        onDisconnect = onDisconnect,
                        onSetPower = onSetPower,
                        onSetMode = onSetMode,
                        onSetTemperature = onSetTemperature,
                        onSetFan = onSetFan,
                        onSetSwing = onSetSwing,
                    )
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun ScanCard(
    state: DemoUiState,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("设备发现", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("扫描美的/华凌空调的 0x06A8 广播。", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.scanning) {
                    OutlinedButton(onClick = onStopScan) { Text("停止扫描") }
                } else {
                    Button(onClick = onScan) { Text("扫描设备") }
                }
                Text("已发现 ${state.devices.size} 台", Modifier.align(Alignment.CenterVertically))
            }
            if (state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun DeviceCard(device: MideaBleDevice, onConnect: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = device.serialNumber
                        .ifBlank { device.serialPrefix }
                        .ifBlank { device.name ?: "未命名设备" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text("Android 地址/MAC：${device.address}", style = MaterialTheme.typography.bodySmall)
                Text(
                    "广播 MAC：${device.advertisedMac.ifBlank { "--" }}" +
                        if (device.isAdvertisDataFromDeviceAddress) "（由 Android 地址补齐）" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "RSSI ${device.rssi} · 0x06A8 payload ${device.manufacturerDataLength} 字节",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    when {
                        device.advertisData == null -> "广播数据不完整（需要序列号和 MAC）"
                        device.isAdvertisDataFromDeviceAddress -> "可握手（MAC 使用 Android 地址补齐）"
                        else -> "可握手（MAC 来自广播）"
                    },
                    color = if (device.advertisData == null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Button(onClick = onConnect, enabled = device.advertisData != null) { Text("连接") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControlsCard(
    state: DemoUiState,
    onDisconnect: () -> Unit,
    onSetPower: (Boolean) -> Unit,
    onSetMode: (String) -> Unit,
    onSetTemperature: (Double) -> Unit,
    onSetFan: (String) -> Unit,
    onSetSwing: (upDown: Boolean, leftRight: Boolean) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("空调控制", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                if (state.connection == ConnectionState.Connecting) {
                    Text("握手中…", color = MaterialTheme.colorScheme.primary)
                } else if (state.connection == ConnectionState.Connected) {
                    if (state.pendingAction) {
                        Text("操作中…", color = MaterialTheme.colorScheme.tertiary)
                    } else {
                        Text("已连接", color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = onDisconnect) { Text("断开") }
                } else {
                    Text("未连接", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider()
            if (state.connection == ConnectionState.Connecting || state.pendingAction) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            val enabled = state.connection == ConnectionState.Connected && !state.scheduleBusy
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (state.power) "运行中" else "已关机", Modifier.weight(1f))
                Switch(checked = state.power, onCheckedChange = onSetPower, enabled = enabled)
            }
            Text("模式", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                mapOf("auto" to "自动", "cool" to "制冷", "dry" to "除湿", "heat" to "制热", "fan" to "送风").forEach { (mode, label) ->
                    FilterChip(
                        selected = state.mode == mode,
                        onClick = { onSetMode(mode) },
                        enabled = enabled,
                        label = { Text(label) },
                    )
                }
            }
            Text("设定温度：${"%.1f".format(state.temperature)}℃")
            var sliderValue by remember(state.temperature) { mutableFloatStateOf(state.temperature.toFloat()) }
            Slider(
                value = sliderValue,
                onValueChange = { sliderValue = it },
                onValueChangeFinished = { onSetTemperature(sliderValue.toDouble()) },
                valueRange = 16f..30f,
                steps = 27,
                enabled = enabled,
            )
            Text("风速", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                mapOf("auto" to "自动", "low" to "低", "mid" to "中", "high" to "高", "full" to "全速").forEach { (fan, label) ->
                    FilterChip(
                        selected = state.fan == fan,
                        onClick = { onSetFan(fan) },
                        enabled = enabled,
                        label = { Text(label) },
                    )
                }
            }
            Text("摆风", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.upDown,
                    onClick = { onSetSwing(!state.upDown, state.leftRight) },
                    enabled = enabled,
                    label = { Text("上下风") },
                )
                FilterChip(
                    selected = state.leftRight,
                    onClick = { onSetSwing(state.upDown, !state.leftRight) },
                    enabled = enabled,
                    label = { Text("左右风") },
                )
            }
            val indoor = state.indoor?.let { "室内 ${"%.1f".format(it)}℃" } ?: "室内 --"
            val outdoor = state.outdoor?.let { "室外 ${"%.1f".format(it)}℃" } ?: "室外 --"
            Text("$indoor · $outdoor", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun MideaDemoTheme(content: @Composable () -> Unit) {
    MaterialTheme(content = content)
}
