package com.sorinyang.mideable.android;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import java.util.HashMap;
import java.util.Map;

/** Scans Midea 0x06A8 manufacturer advertisements. */
public final class MideaBleScanner {
    public static final int MIDEA_COMPANY_ID = 0x06A8;

    public interface Listener {
        void onDevice(MideaBleDevice device);

        void onError(int errorCode, String message);
    }

    private final BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private final Map<String, MideaBleDevice> devices = new HashMap<>();
    private ScanCallback callback;

    public MideaBleScanner(Context context) {
        BluetoothManager manager = (BluetoothManager) context.getApplicationContext()
                .getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager == null ? null : manager.getAdapter();
    }

    /** Starts scanning. The host app must request runtime Bluetooth permissions first. */
    public synchronized void start(final Listener listener) {
        if (adapter == null) {
            listener.onError(-1, "Bluetooth LE is unavailable or disabled");
            return;
        }
        try {
            if (!adapter.isEnabled()) {
                listener.onError(-1, "Bluetooth LE is unavailable or disabled");
                return;
            }
            // Do not obtain the scanner in the constructor: Android requires
            // runtime Bluetooth permission, which the host requests only when
            // the user starts scanning.
            scanner = adapter.getBluetoothLeScanner();
        } catch (SecurityException e) {
            listener.onError(-2, "Bluetooth scan permission is missing: " + e.getMessage());
            return;
        }
        if (scanner == null) {
            listener.onError(-1, "Bluetooth LE scanner is unavailable");
            return;
        }
        if (callback != null) {
            throw new IllegalStateException("scan already started");
        }
        devices.clear();
        callback = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                MideaBleDevice device = fromResult(result);
                if (device == null) {
                    return;
                }
                synchronized (MideaBleScanner.this) {
                    MideaBleDevice previous = devices.get(device.getAddress());
                    if (previous == null
                            || device.getManufacturerData().length > previous.getManufacturerData().length) {
                        devices.put(device.getAddress(), device);
                    } else {
                        device = previous;
                    }
                }
                listener.onDevice(device);
            }

            @Override
            public void onBatchScanResults(java.util.List<ScanResult> results) {
                for (ScanResult result : results) {
                    onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, result);
                }
            }

            @Override
            public void onScanFailed(int errorCode) {
                listener.onError(errorCode, "Bluetooth LE scan failed: " + errorCode);
            }
        };
        try {
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            scanner.startScan(null, settings, callback);
        } catch (SecurityException e) {
            callback = null;
            listener.onError(-2, "Bluetooth scan permission is missing: " + e.getMessage());
        }
    }

    public synchronized void stop() {
        if (scanner == null || callback == null) {
            return;
        }
        try {
            scanner.stopScan(callback);
        } catch (SecurityException ignored) {
            // Permission may have been revoked while the scan was running.
        } finally {
            callback = null;
        }
    }

    /** Returns the currently deduplicated scan results. */
    public synchronized MideaBleDevice[] snapshot() {
        return devices.values().toArray(new MideaBleDevice[0]);
    }

    private static MideaBleDevice fromResult(ScanResult result) {
        if (result == null || result.getScanRecord() == null) {
            return null;
        }
        // Android may deliver multiple manufacturer data entries for the same
        // company ID. The longest one usually contains the full serial number.
        // getManufacturerSpecificData() returns only the first matching entry,
        // which is often the truncated one, so we parse the raw AD structures.
        byte[] payload = getLongestManufacturerData(result.getScanRecord().getBytes(), MIDEA_COMPANY_ID);
        if (payload == null) {
            return null;
        }
        // Only include devices whose manufacturer data matches the AC protocol
        // format (0x01 version byte). Other Midea devices (dehumidifiers,
        // washing machines, etc.) share company ID 0x06A8 but use different
        // protocols.
        if (payload.length == 0 || payload[0] != 0x01) {
            return null;
        }
        String address = result.getDevice().getAddress();
        byte[] advertisData = buildAdvertisData(payload, address);
        String name = result.getScanRecord().getDeviceName();
        if (name == null) {
            try {
                name = result.getDevice().getName();
            } catch (SecurityException ignored) {
                // BLUETOOTH_CONNECT is not needed to report a scan result.
            }
        }
        return new MideaBleDevice(
                result.getDevice(),
                address,
                name,
                result.getRssi(),
                payload,
                advertisData);
    }

    /**
     * Parses raw BLE AD structures and returns the longest manufacturer data
     * payload for the given company ID. Android's getManufacturerSpecificData()
     * returns only the first match, which may be truncated.
     */
    static byte[] getLongestManufacturerData(byte[] raw, int companyId) {
        if (raw == null) {
            return null;
        }
        byte[] longest = null;
        int pos = 0;
        while (pos + 1 < raw.length) {
            int length = raw[pos] & 0xFF;
            if (length == 0 || pos + length >= raw.length) {
                break;
            }
            int type = raw[pos + 1] & 0xFF;
            if (type == 0xFF && pos + 4 <= raw.length) {
                // Manufacturer Specific Data: company ID in little-endian
                int id = (raw[pos + 2] & 0xFF) | ((raw[pos + 3] & 0xFF) << 8);
                if (id == companyId) {
                    int dataLen = length - 3; // type(1) + company(2) = 3
                    byte[] data = new byte[dataLen];
                    System.arraycopy(raw, pos + 4, data, 0, dataLen);
                    if (longest == null || data.length > longest.length) {
                        longest = data;
                    }
                }
            }
            pos += length + 1;
        }
        return longest;
    }

    /** Mirrors platform/ble's advertisData reconstruction byte-for-byte. */
    static byte[] buildAdvertisData(byte[] payload) {
        return buildAdvertisData(payload, null);
    }

    /**
     * Reconstructs advertisData from the complete payload, or from the Android
     * scan address when Android delivered only the SN8 prefix.
     */
    static byte[] buildAdvertisData(byte[] payload, String deviceAddress) {
        if (payload == null || payload.length < 9 || payload[0] != 0x01) {
            return null;
        }
        byte[] result = new byte[15];
        result[0] = (byte) 0xAC;
        System.arraycopy(payload, 1, result, 1, 8);

        if (payload.length >= 25) {
            for (int i = 0; i < 6; i++) {
                result[9 + i] = payload[24 - i];
            }
            return result;
        }

        byte[] addressMac = parseMacAddress(deviceAddress);
        if (addressMac == null) {
            return null;
        }
        // The full manufacturer-data payload stores the MAC in reverse order
        // (bytes 24→19), and macOS reverses it again to restore the normal order.
        // Android uses the device address which is already in normal order, so
        // we must NOT reverse it here — just copy the six bytes as-is.
        for (int i = 0; i < addressMac.length; i++) {
            result[9 + i] = addressMac[i];
        }
        return result;
    }

    private static byte[] parseMacAddress(String address) {
        if (address == null) {
            return null;
        }
        String[] parts = address.split(":");
        if (parts.length != 6) {
            return null;
        }
        byte[] mac = new byte[6];
        try {
            for (int i = 0; i < parts.length; i++) {
                if (parts[i].length() != 2) {
                    return null;
                }
                mac[i] = (byte) Integer.parseInt(parts[i], 16);
            }
            return mac;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
