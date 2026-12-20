package dev.droidopenpilot.vision;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** User-initiated USB identification and optional receive-only Black Panda sampling. */
final class PandaUsb {
    private static final String ACTION = "dev.droidopenpilot.vision.USB_PERMISSION";
    private final Activity activity;
    private final UsbManager usb;
    private UsbDevice pending;
    private AlertDialog dialog;
    private boolean reading;
    private volatile boolean closed, streaming;
    private final Signals signals;
    private final android.widget.Button button;
    private boolean background;
    void pause() { background = true; streaming = false; }
    void resume() { background = false; }

    PandaUsb(Activity activity, Signals signals, android.widget.Button button) {
        this.signals = signals;
        this.button = button;
        this.activity = activity;
        usb = activity.getSystemService(UsbManager.class);
        IntentFilter filter = new IntentFilter(ACTION);
        // A signature permission also protects Android 11/12, before the export flags existed.
        int flags = Build.VERSION.SDK_INT >= 33 ? Context.RECEIVER_NOT_EXPORTED : 0;
        activity.registerReceiver(permission, filter, "dev.droidopenpilot.vision.USB_RESULT", null, flags);
    }

    private final BroadcastReceiver permission = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            UsbDevice device = pending;
            if (device == null || !ACTION.equals(intent.getAction())) return;
            pending = null;
            if (usb.hasPermission(device)) read(device);
            else show("USBアクセスが許可されなかったか、切断されました。");
        }
    };

    void close() {
        closed = true;
        activity.unregisterReceiver(permission);
        if (dialog != null) dialog.dismiss();
    }

    void inspect() {
        if (streaming) { streaming = false; return; }
        if (reading || pending != null) return;
        if (usb != null) {
            for (UsbDevice device : usb.getDeviceList().values()) {
                if (device.getVendorId() != 0xbbaa && device.getVendorId() != 0x3801) continue;
                if (device.getProductId() == 0xddee) {
                    show("Panda がブートローダーモードです。書き込みは行いません。");
                    return;
                }
                if (device.getProductId() != 0xddcc) continue;
                if (usb.hasPermission(device)) read(device);
                else {
                    pending = device;
                    Intent result = new Intent(ACTION).setPackage(activity.getPackageName());
                    usb.requestPermission(device, PendingIntent.getBroadcast(activity, 0, result,
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
                }
                return;
            }
        }
        show("Panda が見つかりません。スマートフォンの USB ホスト端子に OTG で直接接続してください。");
    }

    private void read(UsbDevice device) {
        reading = true;
        new Thread(() -> {
            UsbDeviceConnection connection = null;
            String result;
            boolean canRead = false;
            try {
                connection = usb.openDevice(device);
                if (connection == null) throw new IOException("USB を開けません");
                byte[] hw = query(connection, 0xc1, 64);
                byte[] version = query(connection, 0xd6, 64);
                byte[] packets = query(connection, 0xdd, 8);
                byte[] health = query(connection, 0xd2, 64);
                result = describe(hw[0] & 255, new String(version, StandardCharsets.US_ASCII).trim(),
                        packets, health.length);
                canRead = hw[0] == 3 && packets.length == 3 && packets[1] == 4;
            } catch (IOException | RuntimeException e) {
                result = "USB 読み取りエラー  " + e.getMessage();
            } finally {
                if (connection != null) connection.close();
            }
            String text = result;
            boolean allowRead = canRead;
            activity.runOnUiThread(() -> {
                reading = false;
                show(text, allowRead ? device : null);
            });
        }, "panda-read-only").start();
    }

    private static byte[] query(UsbDeviceConnection connection, int request, int length) throws IOException {
        byte[] bytes = new byte[length];
        int n = connection.controlTransfer(0xc0, request, 0, 0, bytes, length, 1000);
        if (n <= 0) throw new IOException(String.format(Locale.US, "0x%02x (%d)", request, n));
        return Arrays.copyOf(bytes, n);
    }

    static String describe(int type, String firmware, byte[] versions, int length) {
        String hardware = switch (type) {
            case 3 -> "Black Panda（旧型・v1.0 公式対象外）";
            case 7 -> "Red Panda";
            case 9 -> "Tres";
            case 10 -> "Cuatro";
            default -> String.format(Locale.US, "Panda 0x%02x", type);
        };
        String protocol = versions.length == 3 ? String.format(Locale.US, "Health %d · CAN %d · CAN Health %d",
                versions[0] & 255, versions[1] & 255, versions[2] & 255) : "パケット情報 " + versions.length + " B";
        // Some legacy builds advertise health v11 but return 57 bytes instead of 55.
        // Deliberately report the response length without interpreting the payload.
        return hardware + "\nFW  " + firmware + "\n" + protocol + "\n状態応答  " + length
                + " B（未解析）\n\nCAN 送信・設定変更・ファーム更新は行いません。";
    }

    private void sample(UsbDevice device) {
        if (reading || closed) return;
        reading = true;
        streaming = true;
        button.setText("受信停止");
        new Thread(() -> {
            String message;
            try {
                message = receive(device);
            } catch (IOException | RuntimeException e) {
                message = "受信エラー  " + e.getMessage();
            }
            String text = message;
            activity.runOnUiThread(() -> {
                reading = false;
                streaming = false;
                signals.can.clear();
                signals.steering.clear();
                if (closed) return;
                button.setText("Panda");
                if (!background) show(text);
            });
        }, "panda-can-in").start();
    }

    private String receive(UsbDevice device) throws IOException {
        UsbDeviceConnection connection = usb.openDevice(device);
        if (connection == null) throw new IOException("Panda が切断されました");
        try {
            byte[] versions = query(connection, 0xdd, 8);
            if (query(connection, 0xc1, 64)[0] != 3 || versions.length != 3 || versions[1] != 4) {
                throw new IOException("Black Panda CAN v4 のみ対応しています");
            }
            for (int i = 0; i < device.getInterfaceCount(); i++) {
                UsbInterface iface = device.getInterface(i);
                if (iface.getId() != 0 || iface.getAlternateSetting() != 0) continue;
                for (int j = 0; j < iface.getEndpointCount(); j++) {
                    UsbEndpoint ep = iface.getEndpoint(j);
                    if (ep.getAddress() != 0x81 || ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                    if (!connection.claimInterface(iface, false)) throw new IOException("USB が使用中です");
                    try {
                        PandaCan can = new PandaCan((bus, id, data, start, n) ->
                                signals.accept(bus, id, data, start, n, SystemClock.elapsedRealtimeNanos()));
                        byte[] input = new byte[16384];
                        int failures = 0;
                        while (!closed && streaming) {
                            int n = connection.bulkTransfer(ep, input, input.length, 200);
                            if (n < 0) {
                                if (++failures >= 5) throw new IOException("USB 応答なし。接続を確認してください");
                                SystemClock.sleep(40);
                                continue;
                            }
                            failures = 0;
                            if (n == 0) SystemClock.sleep(10);
                            else can.accept(input, n);
                        }
                        return can.summary();
                    } finally {
                        connection.releaseInterface(iface);
                    }
                }
            }
            throw new IOException("CAN 受信ポートが見つかりません");
        } finally {
            connection.close();
        }
    }

    private void show(String message) { show(message, null); }

    private void show(String message, UsbDevice device) {
        if (closed || activity.isFinishing() || activity.isDestroyed()) return;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("Panda  /  USB 診断")
                .setMessage(message).setPositiveButton("閉じる", null);
        if (device != null) builder.setNeutralButton("CAN 受信開始", (dialog, which) -> sample(device));
        dialog = builder.show();
    }
}
