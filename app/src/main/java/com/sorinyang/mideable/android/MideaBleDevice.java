package com.sorinyang.mideable.android;

import android.bluetooth.BluetoothDevice;

import java.nio.charset.StandardCharsets;

/** A scan result together with the advertisData required by the Midea handshake. */
public final class MideaBleDevice {
    private final BluetoothDevice bluetoothDevice;
    private final String address;
    private final String name;
    private final int rssi;
    private final byte[] manufacturerData;
    private final byte[] advertisData;

    MideaBleDevice(
            BluetoothDevice bluetoothDevice,
            String address,
            String name,
            int rssi,
            byte[] manufacturerData,
            byte[] advertisData) {
        this.bluetoothDevice = bluetoothDevice;
        this.address = address;
        this.name = name;
        this.rssi = rssi;
        this.manufacturerData = copy(manufacturerData);
        this.advertisData = advertisData == null ? null : copy(advertisData);
    }

    BluetoothDevice bluetoothDevice() {
        return bluetoothDevice;
    }

    public String getAddress() {
        return address;
    }

    public String getName() {
        return name;
    }

    public int getRssi() {
        return rssi;
    }

    public byte[] getManufacturerData() {
        return copy(manufacturerData);
    }

    /** Returns 0xAC + SN8 + reversed MAC, or null for an incomplete payload. */
    public byte[] getAdvertisData() {
        return advertisData == null ? null : copy(advertisData);
    }

    /** Returns the normal byte-order MAC encoded in advertisData. */
    public String getAdvertisedMac() {
        if (advertisData == null || advertisData.length < 15) {
            return "";
        }
        StringBuilder result = new StringBuilder(17);
        for (int i = 9; i <= 14; i++) {
            if (result.length() > 0) {
                result.append(':');
            }
            result.append(String.format("%02X", advertisData[i] & 0xFF));
        }
        return result.toString();
    }

    /** Returns the raw manufacturer payload length delivered by Android. */
    public int getManufacturerDataLength() {
        return manufacturerData.length;
    }

    /** True when the MAC was reconstructed from Android's device address. */
    public boolean isAdvertisDataFromDeviceAddress() {
        return advertisData != null && manufacturerData.length < 25;
    }

    /** Returns the 14-byte serial number embedded in the manufacturer payload. */
    public String getSerialNumber() {
        if (manufacturerData.length < 15) {
            return "";
        }
        return new String(manufacturerData, 1, 14, StandardCharsets.US_ASCII).trim();
    }

    /** Returns the first eight serial bytes, which are still available in short payloads. */
    public String getSerialPrefix() {
        if (manufacturerData.length < 9 || manufacturerData[0] != 0x01) {
            return "";
        }
        for (int i = 1; i < 9; i++) {
            int value = manufacturerData[i] & 0xFF;
            if (value < 0x20 || value > 0x7E) {
                return "";
            }
        }
        return new String(manufacturerData, 1, 8, StandardCharsets.US_ASCII).trim();
    }

    private static byte[] copy(byte[] value) {
        return value == null ? new byte[0] : value.clone();
    }
}
