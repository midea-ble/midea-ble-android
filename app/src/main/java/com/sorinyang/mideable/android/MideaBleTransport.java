package com.sorinyang.mideable.android;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.UUID;

/**
 * Android BluetoothGatt implementation of the core Transport contract.
 *
 * <p>Writes are serialized because Android permits only one GATT operation at a time.
 * Notifications are delivered as copied byte arrays, so callers may retain them.</p>
 */
public final class MideaBleTransport implements AutoCloseable {
    private static final int DESCRIPTOR_WRITE_RETRIES = 3;
    public static final UUID SERVICE_UUID = UUID.fromString("0000ffa0-0000-1000-8000-00805f9b34fb");
    public static final UUID WRITE_UUID = UUID.fromString("0000ffa1-0000-1000-8000-00805f9b34fb");
    public static final UUID NOTIFY_UUID = UUID.fromString("0000ffa2-0000-1000-8000-00805f9b34fb");
    public static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public interface Listener {
        void onReady();

        void onNotification(byte[] data);

        void onWriteComplete(boolean success, int status);

        void onError(String message, Throwable cause);

        void onClosed();
    }

    private final Context context;
    private final Object lock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<byte[]> writes = new ArrayDeque<>();
    private final BluetoothGattCallback callback = new Callback();
    private Listener listener;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeCharacteristic;
    private boolean ready;
    private boolean writeInFlight;
    private boolean closedNotified;
    private int descriptorWriteAttempts;

    public MideaBleTransport(Context context, Listener listener) {
        if (context == null) {
            throw new IllegalArgumentException("context == null");
        }
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public void setListener(Listener listener) {
        synchronized (lock) {
            this.listener = listener;
        }
    }

    /** Starts a new LE GATT connection. Bluetooth permissions must be granted by the host. */
    public void connect(MideaBleDevice device) {
        if (device == null) {
            throw new IllegalArgumentException("device == null");
        }
        synchronized (lock) {
            closeLocked(false);
            try {
                BluetoothDevice bluetoothDevice = device.bluetoothDevice();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    gatt = bluetoothDevice.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE);
                } else {
                    gatt = bluetoothDevice.connectGatt(context, false, callback);
                }
                if (gatt == null) {
                    notifyError("connectGatt returned null", null);
                }
            } catch (SecurityException e) {
                notifyError("Bluetooth connect permission is missing", e);
            }
        }
    }

    public boolean isReady() {
        synchronized (lock) {
            return ready;
        }
    }

    /** Enqueues one FFA1 write. Writes issued during service setup wait until notifications are ready. */
    public boolean write(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("data == null");
        }
        synchronized (lock) {
            if (gatt == null) {
                return false;
            }
            writes.add(data.clone());
            drainWritesLocked();
            return true;
        }
    }

    /** Disconnects and releases the GATT object. Safe to call more than once. */
    @Override
    public void close() {
        synchronized (lock) {
            closeLocked(true);
        }
    }

    private void closeLocked(boolean notify) {
        ready = false;
        writeInFlight = false;
        writes.clear();
        writeCharacteristic = null;
        BluetoothGatt current = gatt;
        gatt = null;
        if (current != null) {
            try {
                current.disconnect();
            } catch (SecurityException ignored) {
                // The object is closed below even when disconnect permission was revoked.
            }
            current.close();
        }
        if (notify) {
            notifyClosed();
        }
    }

    private void drainWritesLocked() {
        if (!ready || writeInFlight || writes.isEmpty() || gatt == null || writeCharacteristic == null) {
            return;
        }
        byte[] value = writes.removeFirst();
        writeCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            writeInFlight = true;
            int status = gatt.writeCharacteristic(writeCharacteristic, value,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            if (status != BluetoothGatt.GATT_SUCCESS) {
                writeInFlight = false;
                notifyWrite(false, status);
                drainWritesLocked();
            }
            return;
        }
        writeCharacteristic.setValue(value);
        writeInFlight = gatt.writeCharacteristic(writeCharacteristic);
        if (!writeInFlight) {
            notifyWrite(false, BluetoothGatt.GATT_FAILURE);
            drainWritesLocked();
        }
    }

    private final class Callback extends BluetoothGattCallback {
        @Override
        public void onConnectionStateChange(BluetoothGatt callbackGatt, int status, int newState) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                synchronized (lock) {
                    ready = false;
                }
                notifyError("GATT connection state error, status=" + status, null);
                close();
                return;
            }
            if (newState == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                synchronized (lock) {
                    ready = false;
                }
                notifyError("Device disconnected (newState=DISCONNECTED, status=0)", null);
                close();
                return;
            }
            if (newState != android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                return;
            }
            try {
                if (!callbackGatt.discoverServices()) {
                    notifyError("discoverServices returned false", null);
                    close();
                }
            } catch (SecurityException e) {
                notifyError("Bluetooth permission is missing during service discovery", e);
                close();
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt callbackGatt, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                notifyError("service discovery failed, status=" + status, null);
                close();
                return;
            }
            BluetoothGattService service = callbackGatt.getService(SERVICE_UUID);
            BluetoothGattCharacteristic write = service == null ? null : service.getCharacteristic(WRITE_UUID);
            BluetoothGattCharacteristic notify = service == null ? null : service.getCharacteristic(NOTIFY_UUID);
            BluetoothGattDescriptor cccd = notify == null ? null : notify.getDescriptor(CCCD_UUID);
            if (service == null || write == null || notify == null || cccd == null) {
                notifyError("Midea FFA0/FFA1/FFA2 characteristics were not found", null);
                close();
                return;
            }
            synchronized (lock) {
                gatt = callbackGatt;
                writeCharacteristic = write;
                descriptorWriteAttempts = 0;
            }
            try {
                if (!callbackGatt.setCharacteristicNotification(notify, true)) {
                    notifyError("setCharacteristicNotification returned false", null);
                    close();
                    return;
                }
                // Some Android 11 Bluetooth stacks reject a descriptor write
                // when it is issued directly from the GATT callback thread.
                // Serialize it on the main looper and retry transient rejects.
                scheduleDescriptorWrite(callbackGatt, cccd, 0);
            } catch (SecurityException e) {
                notifyError("Bluetooth notification permission is missing", e);
                close();
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt callbackGatt, BluetoothGattDescriptor descriptor, int status) {
            if (!CCCD_UUID.equals(descriptor.getUuid())) {
                return;
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                int attempt;
                synchronized (lock) {
                    attempt = descriptorWriteAttempts;
                }
                if (attempt < DESCRIPTOR_WRITE_RETRIES) {
                    scheduleDescriptorWrite(callbackGatt, descriptor, attempt);
                } else {
                    notifyError("CCCD write failed after retries, status=" + status, null);
                    close();
                }
                return;
            }
            synchronized (lock) {
                ready = true;
                descriptorWriteAttempts = 0;
                closedNotified = false;
                drainWritesLocked();
            }
            notifyReady();
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt callbackGatt,
                                             BluetoothGattCharacteristic characteristic) {
            if (NOTIFY_UUID.equals(characteristic.getUuid())) {
                byte[] value = characteristic.getValue();
                notifyBytes(value);
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt callbackGatt,
                                             BluetoothGattCharacteristic characteristic,
                                             byte[] value) {
            if (NOTIFY_UUID.equals(characteristic.getUuid())) {
                notifyBytes(value);
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt callbackGatt,
                                          BluetoothGattCharacteristic characteristic,
                                          int status) {
            if (!WRITE_UUID.equals(characteristic.getUuid())) {
                return;
            }
            synchronized (lock) {
                writeInFlight = false;
                drainWritesLocked();
            }
            notifyWrite(status == BluetoothGatt.GATT_SUCCESS, status);
        }
    }

    private void scheduleDescriptorWrite(
            BluetoothGatt callbackGatt,
            BluetoothGattDescriptor descriptor,
            int attempt) {
        mainHandler.postDelayed(() -> {
            synchronized (lock) {
                if (gatt != callbackGatt || closedNotified) {
                    return;
                }
            }
            try {
                boolean accepted;
                synchronized (lock) {
                    descriptorWriteAttempts = Math.max(descriptorWriteAttempts, attempt + 1);
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    int status = callbackGatt.writeDescriptor(
                            descriptor, cccdValue(descriptor));
                    accepted = status == BluetoothGatt.GATT_SUCCESS;
                } else {
                    descriptor.setValue(cccdValue(descriptor));
                    accepted = callbackGatt.writeDescriptor(descriptor);
                }
                if (!accepted) {
                    if (attempt + 1 < DESCRIPTOR_WRITE_RETRIES) {
                        scheduleDescriptorWrite(callbackGatt, descriptor, attempt + 1);
                    } else {
                        notifyError("CCCD write was rejected after retries", null);
                        close();
                    }
                }
            } catch (SecurityException e) {
                notifyError("Bluetooth notification permission is missing", e);
                close();
            }
        }, attempt == 0 ? 50L : 150L);
    }

    private static byte[] cccdValue(BluetoothGattDescriptor descriptor) {
        BluetoothGattCharacteristic characteristic = descriptor.getCharacteristic();
        if (characteristic != null
                && (characteristic.getProperties()
                & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            return BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
        }
        return BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
    }

    private void notifyReady() {
        Listener current;
        synchronized (lock) {
            current = listener;
        }
        if (current != null) {
            current.onReady();
        }
    }

    private void notifyBytes(byte[] value) {
        Listener current;
        synchronized (lock) {
            current = listener;
        }
        if (current != null && value != null) {
            current.onNotification(value.clone());
        }
    }

    private void notifyWrite(boolean success, int status) {
        Listener current;
        synchronized (lock) {
            current = listener;
        }
        if (current != null) {
            current.onWriteComplete(success, status);
        }
    }

    private void notifyError(String message, Throwable cause) {
        Listener current;
        synchronized (lock) {
            current = listener;
        }
        if (current != null) {
            current.onError(message, cause);
        }
    }

    private void notifyClosed() {
        Listener current;
        synchronized (lock) {
            if (closedNotified) {
                return;
            }
            closedNotified = true;
            current = listener;
        }
        if (current != null) {
            current.onClosed();
        }
    }
}
