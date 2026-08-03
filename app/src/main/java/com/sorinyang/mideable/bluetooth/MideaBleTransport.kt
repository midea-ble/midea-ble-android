package com.sorinyang.mideable.bluetooth

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.ArrayDeque
import java.util.UUID
import kotlin.math.max

/** Android BluetoothGatt implementation of the core Transport contract. */
class MideaBleTransport(context: Context, listener: Listener?) : AutoCloseable {
    interface Listener {
        fun onReady()
        fun onNotification(data: ByteArray)
        fun onWriteComplete(success: Boolean, status: Int)
        fun onError(message: String, cause: Throwable?)
        fun onClosed()
    }

    private val context = context.applicationContext
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val writes = ArrayDeque<ByteArray>()
    private val callback: BluetoothGattCallback = Callback()
    private var listener = listener
    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var ready = false
    private var writeInFlight = false
    private var closedNotified = false
    private var descriptorWriteAttempts = 0
    private var serviceDiscoveryStarted = false

    fun setListener(listener: Listener?) {
        synchronized(lock) { this.listener = listener }
    }

    /** Starts a new LE GATT connection. Bluetooth permissions must be granted by the host. */
    fun connect(device: MideaBleDevice) {
        synchronized(lock) {
            closeLocked(notify = false)
            serviceDiscoveryStarted = false
            try {
                val bluetoothDevice = device.bluetoothDevice()
                gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    bluetoothDevice.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                } else {
                    bluetoothDevice.connectGatt(context, false, callback)
                }
                if (gatt == null) notifyError("connectGatt returned null", null)
            } catch (error: SecurityException) {
                notifyError("Bluetooth connect permission is missing", error)
            }
        }
    }

    fun isReady(): Boolean = synchronized(lock) { ready }

    /** Enqueues one FFA1 write. Writes are serialized until notifications are ready. */
    fun write(data: ByteArray): Boolean = synchronized(lock) {
        if (gatt == null) return false
        writes += data.clone()
        drainWritesLocked()
        true
    }

    /** Disconnects and releases the GATT object. Safe to call more than once. */
    override fun close() = synchronized(lock) { closeLocked(notify = true) }

    private fun closeLocked(notify: Boolean) {
        ready = false
        writeInFlight = false
        writes.clear()
        writeCharacteristic = null
        gatt?.let { current ->
            gatt = null
            runCatching { current.disconnect() }
            current.close()
        }
        if (notify) notifyClosed()
    }

    private fun drainWritesLocked() {
        if (!ready || writeInFlight) return
        val currentGatt = gatt ?: return
        val characteristic = writeCharacteristic ?: return
        if (writes.isEmpty()) return

        val value = writes.removeFirst()
        characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            writeInFlight = true
            val status = currentGatt.writeCharacteristic(
                characteristic,
                value,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
            )
            if (status != BluetoothGatt.GATT_SUCCESS) {
                writeInFlight = false
                notifyWrite(false, status)
                drainWritesLocked()
            }
        } else {
            characteristic.value = value
            writeInFlight = currentGatt.writeCharacteristic(characteristic)
            if (!writeInFlight) {
                notifyWrite(false, BluetoothGatt.GATT_FAILURE)
                drainWritesLocked()
            }
        }
    }

    private inner class Callback : BluetoothGattCallback() {
        override fun onConnectionStateChange(callbackGatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                synchronized(lock) { ready = false }
                notifyError("GATT connection state error, status=$status", null)
                close()
                return
            }
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                synchronized(lock) { ready = false }
                notifyError("Device disconnected (newState=DISCONNECTED, status=0)", null)
                close()
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP &&
                        callbackGatt.requestMtu(PREFERRED_MTU)
                    ) {
                        return
                    }
                    discoverServices(callbackGatt)
                } catch (error: SecurityException) {
                    notifyError("Bluetooth permission is missing during connection setup", error)
                    close()
                }
            }
        }

        override fun onMtuChanged(callbackGatt: BluetoothGatt, mtu: Int, status: Int) {
            discoverServices(callbackGatt)
        }

        override fun onServicesDiscovered(callbackGatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                notifyError("service discovery failed, status=$status", null)
                close()
                return
            }
            val service = callbackGatt.getService(SERVICE_UUID)
            val write = service?.getCharacteristic(WRITE_UUID)
            val notify = service?.getCharacteristic(NOTIFY_UUID)
            val cccd = notify?.getDescriptor(CCCD_UUID)
            if (write == null || notify == null || cccd == null) {
                notifyError("Midea FFA0/FFA1/FFA2 characteristics were not found", null)
                close()
                return
            }
            synchronized(lock) {
                gatt = callbackGatt
                writeCharacteristic = write
                descriptorWriteAttempts = 0
            }
            try {
                if (!callbackGatt.setCharacteristicNotification(notify, true)) {
                    notifyError("setCharacteristicNotification returned false", null)
                    close()
                    return
                }
                scheduleDescriptorWrite(callbackGatt, cccd, 0)
            } catch (error: SecurityException) {
                notifyError("Bluetooth notification permission is missing", error)
                close()
            }
        }

        override fun onDescriptorWrite(
            callbackGatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (descriptor.uuid != CCCD_UUID) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                val attempt = synchronized(lock) { descriptorWriteAttempts }
                if (attempt < DESCRIPTOR_WRITE_RETRIES) {
                    scheduleDescriptorWrite(callbackGatt, descriptor, attempt)
                } else {
                    notifyError("CCCD write failed after retries, status=$status", null)
                    close()
                }
                return
            }
            synchronized(lock) {
                ready = true
                descriptorWriteAttempts = 0
                closedNotified = false
                drainWritesLocked()
            }
            notifyReady()
        }

        override fun onCharacteristicChanged(
            callbackGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (characteristic.uuid == NOTIFY_UUID) characteristic.value?.let(::notifyBytes)
        }

        override fun onCharacteristicChanged(
            callbackGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (characteristic.uuid == NOTIFY_UUID) notifyBytes(value)
        }

        override fun onCharacteristicWrite(
            callbackGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (characteristic.uuid != WRITE_UUID) return
            synchronized(lock) {
                writeInFlight = false
                drainWritesLocked()
            }
            notifyWrite(status == BluetoothGatt.GATT_SUCCESS, status)
        }
    }

    private fun discoverServices(callbackGatt: BluetoothGatt) {
        val shouldDiscover = synchronized(lock) {
            if (gatt != callbackGatt || serviceDiscoveryStarted || closedNotified) {
                false
            } else {
                serviceDiscoveryStarted = true
                true
            }
        }
        if (!shouldDiscover) return
        try {
            if (!callbackGatt.discoverServices()) {
                notifyError("discoverServices returned false", null)
                close()
            }
        } catch (error: SecurityException) {
            notifyError("Bluetooth permission is missing during service discovery", error)
            close()
        }
    }

    private fun scheduleDescriptorWrite(
        callbackGatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        attempt: Int,
    ) {
        mainHandler.postDelayed({
            if (!synchronized(lock) { gatt == callbackGatt && !closedNotified }) return@postDelayed
            try {
                synchronized(lock) {
                    descriptorWriteAttempts = max(descriptorWriteAttempts, attempt + 1)
                }
                val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    callbackGatt.writeDescriptor(descriptor, cccdValue(descriptor)) == BluetoothGatt.GATT_SUCCESS
                } else {
                    descriptor.value = cccdValue(descriptor)
                    callbackGatt.writeDescriptor(descriptor)
                }
                if (!accepted) {
                    if (attempt + 1 < DESCRIPTOR_WRITE_RETRIES) {
                        scheduleDescriptorWrite(callbackGatt, descriptor, attempt + 1)
                    } else {
                        notifyError("CCCD write was rejected after retries", null)
                        close()
                    }
                }
            } catch (error: SecurityException) {
                notifyError("Bluetooth notification permission is missing", error)
                close()
            }
        }, if (attempt == 0) 50L else 150L)
    }

    private fun notifyReady() = listenerSnapshot()?.onReady()

    private fun notifyBytes(value: ByteArray) = listenerSnapshot()?.onNotification(value.clone())

    private fun notifyWrite(success: Boolean, status: Int) = listenerSnapshot()?.onWriteComplete(success, status)

    private fun notifyError(message: String, cause: Throwable?) = listenerSnapshot()?.onError(message, cause)

    private fun notifyClosed() {
        val current: Listener?
        synchronized(lock) {
            if (closedNotified) return
            closedNotified = true
            current = listener
        }
        current?.onClosed()
    }

    private fun listenerSnapshot(): Listener? = synchronized(lock) { listener }

    companion object {
        private const val DESCRIPTOR_WRITE_RETRIES = 3
        private const val PREFERRED_MTU = 247
        val SERVICE_UUID: UUID = UUID.fromString("0000ffa0-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID: UUID = UUID.fromString("0000ffa1-0000-1000-8000-00805f9b34fb")
        val NOTIFY_UUID: UUID = UUID.fromString("0000ffa2-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private fun cccdValue(descriptor: BluetoothGattDescriptor): ByteArray =
            if (descriptor.characteristic?.properties?.and(BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
    }
}
