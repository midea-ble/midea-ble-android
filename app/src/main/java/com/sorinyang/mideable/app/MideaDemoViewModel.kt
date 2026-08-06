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
    val pendingAction: Boolean = false,
)

class MideaDemoViewModel(application: Application) : AndroidViewModel(application) {
    private var scanner: MideaBleScanner? = null
    private val _uiState = MutableStateFlow(DemoUiState())
    val uiState: StateFlow<DemoUiState> = _uiState.asStateFlow()

    private var goDevice: GoDevice? = null
    private var activeTransport: MideaBleTransport? = null

    fun startScan() {
        val bleScanner = scanner ?: MideaBleScanner(getApplication()).also { scanner = it }
        bleScanner.stop()
        _uiState.value = _uiState.value.copy(scanning = true, devices = emptyList(), error = null)
        bleScanner.start(object : MideaBleScanner.Listener {
            override fun onDevice(device: MideaBleDevice) {
                val current = _uiState.value.devices.toMutableList()
                val index = current.indexOfFirst { it.address == device.address }
                if (index >= 0) current[index] = device else current += device
                _uiState.value =
                    _uiState.value.copy(devices = current.sortedByDescending { it.rssi })
            }

            override fun onError(errorCode: Int, message: String) {
                _uiState.value = _uiState.value.copy(scanning = false, error = message)
            }
        })
    }

    fun stopScan() {
        scanner?.stop()
        _uiState.value = _uiState.value.copy(scanning = false)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connect(device: MideaBleDevice) {
        val advertisData = device.advertisData
        if (advertisData == null) {
            _uiState.value = _uiState.value.copy(error = "该设备广播数据不完整，无法握手")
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
                _uiState.value = _uiState.value.copy(connection = ConnectionState.Connected)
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
        goDevice?.close()
        goDevice = null
        activeTransport?.close()
        activeTransport = null
        if (_uiState.value.connection != ConnectionState.Connecting) {
            _uiState.value = _uiState.value.copy(connection = ConnectionState.Idle)
        }
    }

    fun setPower(on: Boolean) {
        _uiState.value = _uiState.value.copy(power = on, error = null, pendingAction = true)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = goDevice?.setPower(on) ?: return@launch
                _uiState.value = _uiState.value.copy(power = result)
            } catch (error: Throwable) {
                _uiState.value = _uiState.value.copy(error = error.message ?: "操作失败")
            }
        }
        clearPendingAfter(1200)
    }

    fun setMode(mode: String) {
        _uiState.value = _uiState.value.copy(mode = mode, error = null, pendingAction = true)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = goDevice?.setMode(mode) ?: return@launch
                _uiState.value = _uiState.value.copy(mode = result)
            } catch (error: Throwable) {
                _uiState.value = _uiState.value.copy(error = error.message ?: "操作失败")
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
                _uiState.value = _uiState.value.copy(temperature = result)
            } catch (error: Throwable) {
                _uiState.value = _uiState.value.copy(error = error.message ?: "操作失败")
            }
        }
        clearPendingAfter(1200)
    }

    fun setFan(fan: String) {
        _uiState.value = _uiState.value.copy(fan = fan, error = null, pendingAction = true)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = goDevice?.setFan(fan) ?: return@launch
                _uiState.value = _uiState.value.copy(fan = result)
            } catch (error: Throwable) {
                _uiState.value = _uiState.value.copy(error = error.message ?: "操作失败")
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
                _uiState.value = _uiState.value.copy(error = error.message ?: "操作失败")
            }
        }
        clearPendingAfter(1200)
    }

    /** Clears the pending-action indicator after [delayMs] so it doesn't
     *  linger while doBiz waits for the device's GATT response. */
    private fun clearPendingAfter(delayMs: Long) {
        viewModelScope.launch {
            kotlinx.coroutines.delay(delayMs)
            _uiState.value = _uiState.value.copy(pendingAction = false)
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
            _uiState.value = _uiState.value.copy(power = on)
        }

        override fun onModeChanged(mode: String) {
            _uiState.value = _uiState.value.copy(mode = mode)
        }

        override fun onTemperatureChanged(celsius: Double) {
            _uiState.value = _uiState.value.copy(temperature = celsius)
        }

        override fun onFanChanged(fan: String) {
            _uiState.value = _uiState.value.copy(fan = fan)
        }

        override fun onSwingChanged(upDown: Boolean, leftRight: Boolean) {
            _uiState.value = _uiState.value.copy(upDown = upDown, leftRight = leftRight)
        }

        override fun onEcoChanged(on: Boolean) = Unit

        override fun onStrongChanged(on: Boolean) = Unit

        override fun onAmbientChanged(indoor: Double, outdoor: Double) {
            _uiState.value = _uiState.value.copy(indoor = indoor, outdoor = outdoor)
        }
    }
}
