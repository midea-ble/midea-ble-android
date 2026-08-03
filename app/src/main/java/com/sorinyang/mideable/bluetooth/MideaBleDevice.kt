package com.sorinyang.mideable.bluetooth

import android.bluetooth.BluetoothDevice
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.jvm.JvmName

/** A scan result together with the advertisData required by the Midea handshake. */
class MideaBleDevice internal constructor(
    private val bluetoothDevice: BluetoothDevice,
    val address: String,
    val name: String?,
    val rssi: Int,
    manufacturerData: ByteArray?,
    advertisData: ByteArray?,
) {
    private val manufacturerData = manufacturerData?.clone() ?: ByteArray(0)
    private val advertisDataBytes = advertisData?.clone()

    fun bluetoothDevice(): BluetoothDevice = bluetoothDevice

    fun getManufacturerData(): ByteArray = manufacturerData.clone()

    /** Returns 0xAC + SN8 + MAC, or null for an incomplete payload. */
    fun getAdvertisData(): ByteArray? = advertisDataBytes?.clone()

    /** A defensive copy for Kotlin callers. */
    @get:JvmName("getAdvertisDataProperty")
    val advertisData: ByteArray?
        get() = getAdvertisData()

    /** Returns the normal byte-order MAC encoded in advertisData. */
    val advertisedMac: String
        get() = advertisDataBytes
            ?.takeIf { it.size >= ADVERTIS_DATA_LENGTH }
            ?.copyOfRange(9, ADVERTIS_DATA_LENGTH)
            ?.joinToString(":") { byte -> "%02X".format(Locale.US, byte.toInt() and 0xFF) }
            ?: ""

    /** Returns the raw manufacturer payload length delivered by Android. */
    val manufacturerDataLength: Int
        get() = manufacturerData.size

    /** True when the MAC was reconstructed from Android's device address. */
    val isAdvertisDataFromDeviceAddress: Boolean
        get() = advertisDataBytes != null && manufacturerData.size < FULL_MANUFACTURER_DATA_LENGTH

    /** Returns the 14-byte serial number embedded in the manufacturer payload. */
    val serialNumber: String
        get() = manufacturerData
            .takeIf { it.size >= SERIAL_LENGTH_WITH_VERSION }
            ?.let { String(it, 1, SERIAL_LENGTH, StandardCharsets.US_ASCII).trim() }
            ?: ""

    /** Returns the first eight serial bytes, which are available in short payloads. */
    val serialPrefix: String
        get() {
            if (manufacturerData.size < SERIAL_PREFIX_END || manufacturerData[0].toInt() and 0xFF != 0x01) {
                return ""
            }
            val prefix = manufacturerData.copyOfRange(1, SERIAL_PREFIX_END)
            return prefix
                .takeIf { bytes -> bytes.all { it.toInt() and 0xFF in 0x20..0x7E } }
                ?.let { String(it, StandardCharsets.US_ASCII).trim() }
                ?: ""
        }

    private companion object {
        const val SERIAL_LENGTH = 14
        const val SERIAL_PREFIX_END = 9
        const val SERIAL_LENGTH_WITH_VERSION = SERIAL_LENGTH + 1
        const val ADVERTIS_DATA_LENGTH = 15
        const val FULL_MANUFACTURER_DATA_LENGTH = 25
    }
}
