package com.sakura.manager;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.webkit.WebView;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.io.IOException;
import java.io.OutputStream;

@SuppressWarnings("MissingPermission")
final class NativeBlePrinter {
    interface Listener {
        void onStatus(String message);
        void onConnected(String name);
        void onError(String message);
        void onPrinted();
    }

    private static final UUID SERVICE = UUID.fromString("0000ae30-0000-1000-8000-00805f9b34fb");
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final String PRINTER_ADDRESS = "17:1D:FD:71:AA:AA";
    private static final String PRINTER_NAME = "SC03h-1D17";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final Activity activity;
    private final Listener listener;
    private BluetoothLeScanner scanner;
    private ScanCallback scanCallback;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writer;
    private BluetoothSocket classicSocket;
    private OutputStream classicOutput;
    private volatile boolean classicConnected = false;
    private volatile boolean classicPaused = false;
    private boolean scanning = false;
    private boolean writing = false;
    private final List<BluetoothDevice> devices = new ArrayList<>();

    NativeBlePrinter(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    void connect() {
        if (!hasPermissions()) {
            listener.onError("يلزم السماح بصلاحية Bluetooth من إعدادات التطبيق");
            return;
        }
        BluetoothManager manager = (BluetoothManager) activity.getSystemService(Activity.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            listener.onError("فعّل Bluetooth في الهاتف أولاً");
            return;
        }
        // Prefer the paired SC03h Classic SPP connection used by Sakura Manager 1.0.19.
        BluetoothDevice pairedPrinter = findPairedPrinter(adapter);
        if (pairedPrinter != null) {
            connectClassic(pairedPrinter);
            return;
        }
        listener.onStatus("لم أجد SC03h مقترنة بالهاتف. جاري البحث عن الطابعة عبر BLE...");
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            listener.onError("لم أجد الطابعة المقترنة. اقترن بـ SC03h-1D17 من إعدادات Bluetooth ثم أعد المحاولة.");
            return;
        }
        devices.clear();
        listener.onStatus("جاري البحث عن طابعة SC03h...");
        scanCallback = new ScanCallback() {
            @Override public void onScanResult(int callbackType, ScanResult result) {
                BluetoothDevice device = result.getDevice();
                String name = result.getScanRecord() == null ? null : result.getScanRecord().getDeviceName();
                if (name == null || name.trim().isEmpty()) name = device.getName();
                // Some SC03h firmware advertises a shortened or vendor-specific name.
                // Keep discovered named BLE devices selectable instead of silently filtering them out.
                if (name != null && !name.trim().isEmpty() && !contains(device)) {
                    devices.add(device);
                }
            }
            @Override public void onScanFailed(int errorCode) {
                stopScan();
                listener.onError("فشل البحث عن الطابعة (رمز " + errorCode + ")");
            }
        };
        try {
            scanning = true;
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
                    .build();
            scanner.startScan(null, settings, scanCallback);
            MAIN.postDelayed(this::showDevices, 9000);
        } catch (Exception e) {
            scanning = false;
            listener.onError("تعذر البحث: " + e.getMessage());
        }
    }

    private BluetoothDevice findPairedPrinter(BluetoothAdapter adapter) {
        try {
            for (BluetoothDevice device : adapter.getBondedDevices()) {
                String address = device.getAddress();
                String name = device.getName();
                if (PRINTER_ADDRESS.equalsIgnoreCase(address)
                        || PRINTER_NAME.equalsIgnoreCase(name)
                        || (name != null && name.toLowerCase().contains("sc03h"))) return device;
            }
        } catch (Exception e) {
            MAIN.post(() -> listener.onError("تعذر قراءة أجهزة Bluetooth المقترنة: " + e.getMessage()));
        }
        return null;
    }

    private void connectClassic(BluetoothDevice device) {
        listener.onStatus("جاري الاتصال بـ " + (device.getName() == null ? PRINTER_NAME : device.getName()) + " عبر Bluetooth Classic SPP...");
        new Thread(() -> {
            closeClassic();
            BluetoothSocket socket = null;
            try {
                BluetoothManager manager = (BluetoothManager) activity.getSystemService(Activity.BLUETOOTH_SERVICE);
                BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
                if (adapter != null) adapter.cancelDiscovery();
                try {
                    socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
                    socket.connect();
                } catch (IOException secureFailure) {
                    if (socket != null) try { socket.close(); } catch (IOException ignored) {}
                    socket = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
                    socket.connect();
                }
                classicSocket = socket;
                classicOutput = socket.getOutputStream();
                classicPaused = false;
                startClassicReader(socket);
                classicConnected = true;
                MAIN.post(() -> listener.onConnected("تم الاتصال بـ " + (device.getName() == null ? PRINTER_NAME : device.getName()) + " عبر Bluetooth Classic SPP"));
            } catch (Exception e) {
                if (socket != null) try { socket.close(); } catch (IOException ignored) {}
                classicConnected = false;
                classicSocket = null;
                classicOutput = null;
                String reason = e.getMessage() == null ? "تعذر إنشاء اتصال SPP" : e.getMessage();
                MAIN.post(() -> listener.onError("فشل اتصال SPP بالطابعة. تأكد أنها مقترنة وغير متصلة بتطبيق iPrint. " + reason));
            }
        }, "Sakura-SPP-Connect").start();
    }

    private void startClassicReader(BluetoothSocket socket) {
        new Thread(() -> {
            byte[] carry = new byte[2048], incoming = new byte[512];
            int used = 0;
            try {
                java.io.InputStream in = socket.getInputStream();
                while (socket.isConnected()) {
                    int n = in.read(incoming);
                    if (n < 0) break;
                    if (n == 0) continue;
                    int copy = Math.min(n, carry.length - used);
                    if (copy <= 0) { used = 0; copy = Math.min(n, carry.length); }
                    System.arraycopy(incoming, 0, carry, used, copy);
                    used += copy;
                    int at = 0;
                    while (at + 8 <= used) {
                        if ((carry[at] & 255) == 0x51 && (carry[at + 1] & 255) == 0x78) {
                            int len = (carry[at + 4] & 255) | ((carry[at + 5] & 255) << 8);
                            int frameLen = 8 + len;
                            if (at + frameLen > used) break;
                            if ((carry[at + 2] & 255) == 0xAE && len > 0)
                                classicPaused = (carry[at + 6] & 255) == 0x10;
                            at += frameLen;
                        } else at++;
                    }
                    if (at > 0) { System.arraycopy(carry, at, carry, 0, used - at); used -= at; }
                }
            } catch (Exception ignored) { classicPaused = false; }
        }, "Sakura-SPP-Reader").start();
    }

    private void closeClassic() {
        classicConnected = false;
        classicPaused = false;
        try { if (classicOutput != null) classicOutput.close(); } catch (Exception ignored) {}
        try { if (classicSocket != null) classicSocket.close(); } catch (Exception ignored) {}
        classicOutput = null;
        classicSocket = null;
    }

    private void printClassic(byte[] bytes) {
        if (!classicConnected || classicOutput == null) {
            listener.onError("اتصل بالطابعة أولاً عبر Bluetooth Classic");
            return;
        }
        if (writing) {
            listener.onError("هناك عملية طباعة جارية بالفعل");
            return;
        }
        writing = true;
        new Thread(() -> {
            try {
                for (int offset = 0; offset < bytes.length; offset += 180) {
                    int count = Math.min(180, bytes.length - offset);
                    classicOutput.write(bytes, offset, count);
                    classicOutput.flush();
                    if (offset + count < bytes.length) {
                        long deadline = System.currentTimeMillis() + 10000;
                        while (classicPaused && System.currentTimeMillis() < deadline) Thread.sleep(20);
                        if (classicPaused) throw new IOException("Printer buffer remained full");
                        Thread.sleep(4);
                    }
                }
                Thread.sleep(3200);
                writing = false;
                MAIN.post(listener::onPrinted);
            } catch (Exception e) {
                writing = false;
                closeClassic();
                MAIN.post(() -> listener.onError("انقطع اتصال الطابعة أثناء الطباعة: " + (e.getMessage() == null ? "خطأ SPP" : e.getMessage())));
            }
        }, "Sakura-SPP-Print").start();
    }

    private boolean hasPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return activity.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean contains(BluetoothDevice candidate) {
        for (BluetoothDevice d : devices) if (d.getAddress().equals(candidate.getAddress())) return true;
        return false;
    }

    private void stopScan() {
        if (scanning && scanner != null && scanCallback != null) {
            try { scanner.stopScan(scanCallback); } catch (Exception ignored) {}
        }
        scanning = false;
    }

    private void showDevices() {
        stopScan();
        if (devices.isEmpty()) {
            listener.onError("لم يتم العثور على أجهزة Bluetooth ظاهرة. شغّل الطابعة واجعلها قريبة، ثم أعد البحث.");
            return;
        }
        String[] labels = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            String name = devices.get(i).getName();
            labels[i] = (name == null ? "Bluetooth printer/device" : name) + "  ·  " + devices.get(i).getAddress();
        }
        new AlertDialog.Builder(activity)
                .setTitle("اختار طابعة Sakura")
                .setItems(labels, (dialog, which) -> connectDevice(devices.get(which)))
                .setNegativeButton("إلغاء", (dialog, which) -> listener.onError("تم إلغاء اختيار الطابعة"))
                .show();
    }

    private void connectDevice(BluetoothDevice device) {
        listener.onStatus("جاري الاتصال بـ " + device.getName() + "...");
        if (gatt != null) {
            try { gatt.close(); } catch (Exception ignored) {}
            gatt = null;
        }
        gatt = device.connectGatt(activity, false, new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt current, int status, int newState) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    closeGatt();
                    MAIN.post(() -> listener.onError("فشل اتصال الطابعة (رمز " + status + ")"));
                } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                    current.discoverServices();
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    writer = null;
                    MAIN.post(() -> listener.onError("انقطع اتصال الطابعة"));
                }
            }
            @Override public void onServicesDiscovered(BluetoothGatt current, int status) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    MAIN.post(() -> listener.onError("تعذر قراءة خدمات الطابعة"));
                    return;
                }
                BluetoothGattCharacteristic selected = null;
                boolean notifyFound = false;
                for (BluetoothGattService service : current.getServices()) {
                    for (BluetoothGattCharacteristic ch : service.getCharacteristics()) {
                        int p = ch.getProperties();
                        if ((p & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                                || (p & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                            current.setCharacteristicNotification(ch, true);
                            notifyFound = true;
                        }
                        if ((p & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                                || (p & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                            if (selected == null || ch.getUuid().toString().endsWith("ae01")) selected = ch;
                        }
                    }
                }
                if (selected == null || !notifyFound) {
                    MAIN.post(() -> listener.onError("لم أجد قناة الطباعة المتوافقة داخل الطابعة"));
                    return;
                }
                writer = selected;
                MAIN.post(() -> listener.onConnected("تم الاتصال بـ " + device.getName()));
            }
            @Override public void onCharacteristicWrite(BluetoothGatt current, BluetoothGattCharacteristic characteristic, int status) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    writing = false;
                    MAIN.post(() -> listener.onError("فشل إرسال بيانات الطباعة (رمز " + status + ")"));
                } else {
                    onWriteComplete();
                }
            }
        }, BluetoothDevice.TRANSPORT_LE);
    }

    void printBase64(String base64) {
        byte[] bytes;
        try { bytes = Base64.decode(base64, Base64.DEFAULT); }
        catch (Exception e) { listener.onError("بيانات الفاتورة غير صالحة"); return; }
        if (classicConnected) {
            printClassic(bytes);
            return;
        }
        if (gatt == null || writer == null) {
            listener.onError("اتصل بالطابعة أولاً");
            return;
        }
        if (writing) {
            listener.onError("هناك عملية طباعة جارية بالفعل");
            return;
        }
        writing = true;
        writeChunk(bytes, 0);
    }

    private void writeChunk(byte[] bytes, int offset) {
        if (offset >= bytes.length) {
            writing = false;
            MAIN.postDelayed(listener::onPrinted, 1800);
            return;
        }
        int end = Math.min(offset + 180, bytes.length);
        byte[] chunk = new byte[end - offset];
        System.arraycopy(bytes, offset, chunk, 0, chunk.length);
        writer.setWriteType((writer.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        writer.setValue(chunk);
        boolean accepted = gatt.writeCharacteristic(writer);
        if (!accepted) {
            writing = false;
            listener.onError("تعذر إرسال جزء من بيانات الفاتورة");
            return;
        }
        if (writer.getWriteType() == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) {
            MAIN.postDelayed(() -> writeChunk(bytes, end), 18);
        } else {
            pendingBytes = bytes;
            pendingOffset = end;
        }
    }

    private byte[] pendingBytes;
    private int pendingOffset;

    void onWriteComplete() {
        if (writing && pendingBytes != null) {
            byte[] data = pendingBytes;
            int next = pendingOffset;
            pendingBytes = null;
            MAIN.postDelayed(() -> writeChunk(data, next), 18);
        }
    }

    private void closeGatt() {
        if (gatt != null) {
            try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) {}
            gatt = null;
        }
        writer = null;
    }

    void close() {
        stopScan();
        closeGatt();
        closeClassic();
    }
}
