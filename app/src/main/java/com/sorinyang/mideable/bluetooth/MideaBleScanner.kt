package com.sorinyang.mideable.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context

/** Scans Midea 0x06A8 manufacturer advertisements. */
class MideaBleScanner(context: Context) {
    interface Listener {
        fun onDevice(device: MideaBleDevice)
        fun onError(errorCode: Int, message: String)
    }

    private val adapter: BluetoothAdapter? = context.applicationContext
        .getSystemService(Context.BLUETOOTH_SERVICE)
        ?.let { it as? BluetoothManager }
        ?.adapter
    private var scanner: BluetoothLeScanner? = null
    private val devices = hashMapOf<String, MideaBleDevice>()
    private var callback: ScanCallback? = null

    /** Starts scanning. The host app must request runtime Bluetooth permissions first. */
    @Synchronized
    fun start(listener: Listener) {
        check(callback == null) { "scan already started" }

        val activeScanner = try {
            when {
                adapter == null || !adapter.isEnabled -> {
                    listener.onError(-1, "Bluetooth LE is unavailable or disabled")
                    return
                }
                else -> adapter.bluetoothLeScanner
            }
        } catch (error: SecurityException) {
            listener.onError(-2, "Bluetooth scan permission is missing: ${error.message}")
            return
        } ?: run {
            listener.onError(-1, "Bluetooth LE scanner is unavailable")
            return
        }
        scanner = activeScanner
        devices.clear()

        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val parsed = fromResult(result) ?: return
                val device = synchronized(this@MideaBleScanner) {
                    val previous = devices[parsed.address]
                    if (previous == null || parsed.manufacturerDataLength > previous.manufacturerDataLength) {
                        devices[parsed.address] = parsed
                        parsed
                    } else {
                        previous
                    }
                }
                listener.onDevice(device)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                listener.onError(errorCode, "Bluetooth LE scan failed: $errorCode")
            }
        }
        callback = scanCallback

        try {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            activeScanner.startScan(null, settings, scanCallback)
        } catch (error: SecurityException) {
            callback = null
            listener.onError(-2, "Bluetooth scan permission is missing: ${error.message}")
        }
    }

    @Synchronized
    fun stop() {
        val activeScanner = scanner ?: return
        val activeCallback = callback ?: return
        try {
            activeScanner.stopScan(activeCallback)
        } catch (_: SecurityException) {
            // Permission may have been revoked while the scan was running.
        } finally {
            callback = null
        }
    }

    /** Returns the currently deduplicated scan results. */
    @Synchronized
    fun snapshot(): Array<MideaBleDevice> = devices.values.toTypedArray()

    companion object {
        const val MIDEA_COMPANY_ID: Int = 0x06A8

        private fun fromResult(result: ScanResult): MideaBleDevice? {
            val record = result.scanRecord ?: return null
            val payload = getLongestManufacturerData(record.bytes, MIDEA_COMPANY_ID) ?: return null
            if (payload.firstOrNull()?.toInt()?.and(0xFF) != 0x01) {
                return null
            }

            val device = result.device
            val address = device.address
            val name = record.deviceName ?: runCatching { device.name }.getOrNull()
            return MideaBleDevice(
                bluetoothDevice = device,
                address = address,
                name = name,
                rssi = result.rssi,
                manufacturerData = payload,
                advertisData = buildAdvertisData(payload, address),
            )
        }

        /** Returns the longest manufacturer payload for [companyId] in raw AD data. */
        fun getLongestManufacturerData(raw: ByteArray?, companyId: Int): ByteArray? {
            if (raw == null) return null
            var longest: ByteArray? = null
            var position = 0
            while (position + 1 < raw.size) {
                val length = raw[position].toInt() and 0xFF
                if (length == 0 || position + length >= raw.size) break
                if (raw[position + 1].toInt() and 0xFF == 0xFF && length >= 3 && position + 4 <= raw.size) {
                    val id = (raw[position + 2].toInt() and 0xFF) or
                        ((raw[position + 3].toInt() and 0xFF) shl 8)
                    if (id == companyId) {
                        val end = (position + 1 + length).coerceAtMost(raw.size)
                        val payload = raw.copyOfRange(position + 4, end)
                        if (longest == null || payload.size > longest.size) longest = payload
                    }
                }
                position += length + 1
            }
            return longest
        }

        /** Mirrors the protocol's advertisData reconstruction. */
        fun buildAdvertisData(payload: ByteArray?): ByteArray? = buildAdvertisData(payload, null)

        /** Uses the Android scan address when the manufacturer payload only has SN8. */
        fun buildAdvertisData(payload: ByteArray?, deviceAddress: String?): ByteArray? {
            if (payload == null || payload.size < 9 || payload[0].toInt() and 0xFF != 0x01) return null

            return ByteArray(15).also { result ->
                result[0] = 0xAC.toByte()
                payload.copyInto(result, destinationOffset = 1, startIndex = 1, endIndex = 9)
                if (payload.size >= 25) {
                    for (index in 0 until 6) result[9 + index] = payload[24 - index]
                } else {
                    val addressMac = parseMacAddress(deviceAddress) ?: return null
                    addressMac.copyInto(result, destinationOffset = 9)
                }
            }
        }

        private fun parseMacAddress(address: String?): ByteArray? {
            val parts = address?.split(':') ?: return null
            if (parts.size != 6 || parts.any { it.length != 2 }) return null
            return runCatching { ByteArray(6) { parts[it].toInt(16).toByte() } }.getOrNull()
        }
    }
}
