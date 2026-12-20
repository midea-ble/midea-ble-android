package com.sorinyang.mideable.app

import android.Manifest
import android.app.Application
import androidx.annotation.RequiresPermission
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sorinyang.mideable.bluetooth.MideaBleDevice
import com.sorinyang.mideable.bluetooth.MideaBleScanner
import com.sorinyang.mideable.bluetooth.MideaBleTransport
import com.sorinyang.mideable.mobile.Device as GoDevice
import com.sorinyang.mideable.mobile.Dialer
import com.sorinyang.mideable.mobile.Notify
import com.sorinyang.mideable.mobile.StateListener
import com.sorinyang.mideable.mobile.Transport
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update

enum class ConnectionState {
    Idle,
    Connecting,
    Connected,
}

data class DemoUiState(
    val scanning: Boolean = false,
    val devices: List<MideaBleDevice> = emptyList(),
    val selected: MideaBleDevice? = null,
    val connection: ConnectionState = ConnectionState.Idle,
    val power: Boolean = false,
    val mode: String = "cool",
    val temperature: Double = 26.0,
    val fan: String = "auto",
    val upDown: Boolean = false,
    val leftRight: Boolean = false,
    val indoor: Double? = null,
    val outdoor: Double? = null,
    val error: String? = null,
    val timer: TimerSettings? = null,
    val sleep: Boolean? = null,
    val scheduleBusy: Boolean = false,
    val scheduleMessage: String? = null,
    val scheduleError: String? = null,
    val pendingAction: Boolean = false,
)

class MideaDemoViewModel(application: Application) : AndroidViewModel(application) {
    private var scanner: MideaBleScanner? = null
    private val _uiState = MutableStateFlow(DemoUiState())
    val uiState: StateFlow<DemoUiState> = _uiState.asStateFlow()

    @Volatile private var goDevice: GoDevice? = null
    private var activeTransport: MideaBleTransport? = null

    fun startScan() {
        val bleScanner = scanner ?: MideaBleScanner(getApplication()).also { scanner = it }
        bleScanner.stop()
        _uiState.update { it.copy(scanning = true, devices = emptyList(), error = null) }
        bleScanner.start(object : MideaBleScanner.Listener {
            override fun onDevice(device: MideaBleDevice) {
                val current = _uiState.value.devices.toMutableList()
                val index = current.indexOfFirst { it.address == device.address }
                if (index >= 0) current[index] = device else current += device
                _uiState.value =
                    _uiState.value.copy(devices = current.sortedByDescending { it.rssi })
            }

            override fun onError(errorCode: Int, message: String) {
                _uiState.update { it.copy(scanning = false, error = message) }
            }
        })
    }

    fun stopScan() {
        scanner?.stop()
        _uiState.update { it.copy(scanning = false) }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connect(device: MideaBleDevice) {
        val advertisData = device.advertisData
        if (advertisData == null) {
            _uiState.update { it.copy(error = "该设备广播数据不完整，无法握手") }
            return
        }
        stopScan()
        disconnect()
        _uiState.value = _uiState.value.copy(
            selected = device,
            connection = ConnectionState.Connecting,
            error = null,
        )
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dialer = AndroidDialer(device)
                val connected = GoDevice(dialer, advertisData, null)
                goDevice = connected
                connected.connect()
                connected.setStateListener(CoreStateListener())
                refresh(connected)
                if (goDevice !== connected) return@launch
                _uiState.update { it.copy(connection = ConnectionState.Connected) }
                refreshSchedule()
            } catch (error: Throwable) {
                goDevice?.close()
                goDevice = null
                _uiState.value = _uiState.value.copy(
                    connection = ConnectionState.Idle,
                    error = error.message ?: "连接失败",
                )
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnect() {
        val previous = goDevice
        goDevice = null
        previous?.close()
        _uiState.update {
            it.copy(timer = null, sleep = null, scheduleBusy = false, scheduleError = null, scheduleMessage = null)
        }
        activeTransport?.close()
        activeTransport = null
        if (_uiState.value.connection != ConnectionState.Connecting) {
            _uiState.update { it.copy(connection = ConnectionState.Idle) }
        }
    }

    fun refreshSchedule() = schedule()

    fun setTimer(value: TimerSettings) = schedule(timer = value)

    fun setSleepCurve(curve: String) = schedule(curve = curve)

    private fun schedule(timer: TimerSettings? = null, curve: String? = null) {
        val device = goDevice ?: return
        if (_uiState.value.scheduleBusy) return
        _uiState.update { it.copy(scheduleBusy = true, scheduleError = null, scheduleMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val actual = timer?.let { device.setTimer(it.clock, it.on.toLong(), it.off.toLong()) }
                val sleeping = curve?.let { device.setSleepCurve(it) }
                // getTimer triggers a fresh query. getSleep reads the same status cache.
                val report = actual ?: if (curve == null) device.getTimer() else null
                val readTimer = report?.let { TimerSettings(it.clock, it.on.toInt(), it.off.toInt()) }
                val readSleep = sleeping ?: device.getSleep()
                val warning = when {
                    timer != null && !timer.matches(readTimer) -> "定时回报与设置不符，请刷新核对"
                    curve != null && readSleep != (curve != "off") -> "睡眠开关与设置不符，请刷新核对"
                    else -> null
                }
                _uiState.update {
                    if (goDevice !== device) it else it.copy(
                        timer = readTimer ?: it.timer,
                        sleep = readSleep,
                        scheduleBusy = false,
                        scheduleError = warning,
                        scheduleMessage = when {
                            warning != null -> null
                            timer != null -> "已收到定时回报"
                            curve == "off" -> "设备已回报睡眠关闭"
                            curve != null -> "曲线已发送，设备仅回报睡眠开关"
                            else -> "已读取设备状态"
                        },
                    )
                }
            } catch (error: Exception) {
                _uiState.update {
                    if (goDevice !== device) it else it.copy(
                        scheduleBusy = false,
                        scheduleError = "操作未确认，请刷新核对。" + (error.message ?: "蓝牙通信失败"),
                    )
                }
            }
        }
    }

    fun setPower(on: Boolean) {
        _uiState.update { it.copy(power = on, error = null, pendingAction = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = goDevice?.setPower(on) ?: return@launch
                _uiState.update { it.copy(power = result) }
            } catch (error: Throwable) {
                _uiState.update { it.copy(error = error.message ?: "操作失败") }
            }
        }
        clearPendingAfter(1200)
    }

    fun setMode(mode: String) {
        _uiState.update { it.copy(mode = mode, error = null, pendingAction = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = goDevice?.setMode(mode) ?: return@launch
                _uiState.update { it.copy(mode = result) }
            } catch (error: Throwable) {
                _uiState.update { it.copy(error = error.message ?: "操作失败") }
            }
        }
        clearPendingAfter(1200)
    }

    fun setTemperature(celsius: Double) {
        _uiState.value =
            _uiState.value.copy(temperature = celsius, error = null, pendingAction = true)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = goDevice?.setTemperature(celsius) ?: return@launch
                _uiState.update { it.copy(temperature = result) }
            } catch (error: Throwable) {
                _uiState.update { it.copy(error = error.message ?: "操作失败") }
            }
        }
        clearPendingAfter(1200)
    }

    fun setFan(fan: String) {
        _uiState.update { it.copy(fan = fan, error = null, pendingAction = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = goDevice?.setFan(fan) ?: return@launch
                _uiState.update { it.copy(fan = result) }
            } catch (error: Throwable) {
                _uiState.update { it.copy(error = error.message ?: "操作失败") }
            }
        }
        clearPendingAfter(1200)
    }

    fun setSwing(upDown: Boolean, leftRight: Boolean) {
        _uiState.value =
            _uiState.value.copy(upDown = upDown, leftRight = leftRight, error = null, pendingAction = true)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = goDevice?.setSwing(upDown, leftRight) ?: return@launch
                _uiState.value =
                    _uiState.value.copy(upDown = result.upDown, leftRight = result.leftRight)
            } catch (error: Throwable) {
                _uiState.update { it.copy(error = error.message ?: "操作失败") }
            }
        }
        clearPendingAfter(1200)
    }

    /** Clears the pending-action indicator after [delayMs] so it doesn't
     *  linger while doBiz waits for the device's GATT response. */
    private fun clearPendingAfter(delayMs: Long) {
        viewModelScope.launch {
            kotlinx.coroutines.delay(delayMs)
            _uiState.update { it.copy(pendingAction = false) }
        }
    }

    private fun refresh(device: GoDevice) {
        val swing = device.getSwing()
        _uiState.value = _uiState.value.copy(
            power = device.getPower(),
            mode = device.getMode(),
            temperature = device.getTemperature(),
            fan = device.getFan(),
            upDown = swing.upDown,
            leftRight = swing.leftRight,
        )
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    override fun onCleared() {
        scanner?.stop()
        goDevice?.close()
        activeTransport?.close()
        super.onCleared()
    }

    private inner class AndroidDialer(
        private val device: MideaBleDevice,
    ) : Dialer {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun open(): Transport {
            val transport =
                MideaBleTransport(getApplication(), object : MideaBleTransport.Listener {
                    override fun onReady() = Unit
                    override fun onNotification(data: ByteArray) = Unit
                    override fun onWriteComplete(success: Boolean, status: Int) = Unit
                    override fun onError(message: String, cause: Throwable?) = Unit
                    override fun onClosed() = Unit
                })
            activeTransport = transport
            transport.connect(device)
            return GoTransport(transport)
        }
    }

    private class GoTransport(
        private val transport: MideaBleTransport,
    ) : Transport {
        private val closed = AtomicBoolean(false)

        override fun setNotify(notify: Notify) {
            transport.setListener(object : MideaBleTransport.Listener {
                override fun onReady() = Unit

                override fun onNotification(data: ByteArray) {
                    notify.onNotify(data)
                }

                override fun onWriteComplete(success: Boolean, status: Int) = Unit

                override fun onError(message: String, cause: Throwable?) = Unit

                override fun onClosed() {
                    closed.set(true)
                }
            })
        }

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun write(data: ByteArray) {
            check(!closed.get() && transport.write(data)) { "BLE transport is closed" }
        }

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun close() {
            if (closed.compareAndSet(false, true)) transport.close()
        }
    }

    private inner class CoreStateListener : StateListener {
        override fun onPowerChanged(on: Boolean) {
            _uiState.update { it.copy(power = on) }
        }

        override fun onModeChanged(mode: String) {
            _uiState.update { it.copy(mode = mode) }
        }

        override fun onTemperatureChanged(celsius: Double) {
            _uiState.update { it.copy(temperature = celsius) }
        }

        override fun onFanChanged(fan: String) {
            _uiState.update { it.copy(fan = fan) }
        }

        override fun onSwingChanged(upDown: Boolean, leftRight: Boolean) {
            _uiState.update { it.copy(upDown = upDown, leftRight = leftRight) }
        }

        override fun onEcoChanged(on: Boolean) = Unit

        override fun onStrongChanged(on: Boolean) = Unit

        override fun onAmbientChanged(indoor: Double, outdoor: Double) {
            _uiState.update { it.copy(indoor = indoor, outdoor = outdoor) }
        }
    }
}
