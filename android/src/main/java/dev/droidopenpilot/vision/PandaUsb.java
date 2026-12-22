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
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** User-initiated USB identification and optional receive-only Panda sampling. */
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
    private final AtomicFile lastCheck;
    private boolean background;
    void pause() { background = true; streaming = false; }
    void resume() { background = false; }

    PandaUsb(Activity activity, Signals signals, android.widget.Button button) {
        this.signals = signals;
        this.button = button;
        this.activity = activity;
        usb = activity.getSystemService(UsbManager.class);
        lastCheck = new AtomicFile(new File(activity.getCacheDir(), "panda-check.txt"));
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
        String message = "Panda が見つかりません。Pixel などの USB ホスト端子に OTG で直接接続してください。";
        if (lastCheck.getBaseFile().isFile()) {
            try {
                message += "\n\n前回の診断（現在の接続ではありません）\n"
                        + new String(lastCheck.readFully(), StandardCharsets.UTF_8);
            } catch (IOException ignored) { /* Evictable cache. */ }
        }
        show(message);
    }

    private void read(UsbDevice device) {
        reading = true;
        new Thread(() -> {
            UsbDeviceConnection connection = null;
            String result;
            int supportedType = 0;
            try {
                connection = usb.openDevice(device);
                if (connection == null) throw new IOException("USB を開けません");
                byte[] hw = query(connection, 0xc1, 64);
                byte[] version = query(connection, 0xd6, 64);
                byte[] packets = query(connection, 0xdd, 8);
                byte[] health = query(connection, 0xd2, 64);
                result = describe(hw[0] & 255, new String(version, StandardCharsets.US_ASCII).trim(),
                        packets, health.length);
                if (supported(hw[0],packets,profile())) supportedType=hw[0];
            } catch (IOException | RuntimeException e) {
                result = "USB 読み取りエラー  " + e.getMessage();
            } finally {
                if (connection != null) connection.close();
            }
            String text = result;
            int type = supportedType;
            activity.runOnUiThread(() -> {
                reading = false;
                show(text, type==0 ? null : device,type);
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
                versions[0] & 255, versions[1] & 255, versions[2] & 255) : versions.length==8 ?
                String.format(Locale.US,"Health %08X · CAN %08X",word(versions,0),word(versions,4)) : "パケット情報 " + versions.length + " B";
        // Some legacy builds advertise health v11 but return 57 bytes instead of 55.
        // Deliberately report the response length without interpreting the payload.
        String note=type==7 ? (supported(7,versions,Signals.Profile.GOLF85)
                ? "\nGolf 8.5 の受信形式で10秒テストのみ利用できます。"
                : "\n未確認の受信形式です。USB 機器情報のみ表示します。") : "";
        return hardware + "\nFW  " + firmware + "\n" + protocol + note + "\n状態応答  " + length
                + " B（未解析）\n\nCAN 送信・設定変更・ファーム更新は行いません。";
    }

    private boolean remember(String message) {
        FileOutputStream out = null;
        try {
            out = lastCheck.startWrite();
            out.write(message.getBytes(StandardCharsets.UTF_8));
            lastCheck.finishWrite(out);
            return true;
        } catch (IOException e) {
            lastCheck.failWrite(out);
            return false;
        }
    }

    private Signals.Profile profile() {
        return Signals.Profile.parse(activity.getSharedPreferences("vision",0).getString("profile",""));
    }

    private static int word(byte[] bytes,int i) {
        return (bytes[i]&255) | (bytes[i+1]&255)<<8 | (bytes[i+2]&255)<<16 | (bytes[i+3]&255)<<24;
    }

    static boolean supported(int type,byte[] versions,Signals.Profile profile) {
        boolean v4=versions.length==3 && versions[1]==4;
        if (type==3) return v4;
        if (type!=7 || profile!=Signals.Profile.GOLF85) return false;
        // New firmware uses two little-endian version words, not the legacy byte triple.
        // Exact CAN layout hashes from opendbc ce427b03 and empatidf de623f68.
        return v4 || versions.length==8 && (word(versions,4)==0x83e460b9 || word(versions,4)==0x75abf276);
    }

    private void sample(UsbDevice device, boolean timed, int type) {
        if (reading || closed || background) return;
        Signals.Profile selected=profile();
        if (!timed && (type!=3 || selected==Signals.Profile.GOLF85)) return;
        reading = true;
        streaming = true;
        button.setText(timed ? "診断中止" : "受信停止");
        PandaCheck check = timed ? new PandaCheck(selected,type==7) : null;
        new Thread(() -> {
            String message;
            String stamp = timed ? String.format(Locale.US, "%1$tF %1$tT%n", System.currentTimeMillis()) : "";
            if (timed) remember(stamp + "診断開始（未完了）");
            try {
                message = receive(device, check, type,selected);
            } catch (IOException | RuntimeException e) {
                message = "受信エラー  " + e.getMessage();
            }
            if (timed && !remember(stamp + message)) message += "\n結果を端末に保存できませんでした。";
            String text = message;
            activity.runOnUiThread(() -> {
                reading = false;
                streaming = false;
                if (!timed) signals.disconnect();
                if (closed) return;
                button.setText("Panda");
                if (!background) show(text);
            });
        }, "panda-can-in").start();
    }

    private String receive(UsbDevice device, PandaCheck check, int type, Signals.Profile selected) throws IOException {
        UsbDeviceConnection connection = usb.openDevice(device);
        if (connection == null) throw new IOException("Panda が切断されました");
        try {
            byte[] versions = query(connection, 0xdd, 8);
            if (query(connection, 0xc1, 64)[0] != type || !supported(type,versions,selected)) {
                throw new IOException("Panda の機種または CAN パケット版が一致しません");
            }
            for (int i = 0; i < device.getInterfaceCount(); i++) {
                UsbInterface iface = device.getInterface(i);
                if (iface.getId() != 0 || iface.getAlternateSetting() != 0) continue;
                for (int j = 0; j < iface.getEndpointCount(); j++) {
                    UsbEndpoint ep = iface.getEndpoint(j);
                    if (ep.getAddress() != 0x81 || ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                    if (!connection.claimInterface(iface, false)) throw new IOException("USB が使用中です");
                    try {
                        PandaCan can = check != null ? null : new PandaCan((bus, id, data, start, n) ->
                                signals.accept(bus, id, data, start, n, SystemClock.elapsedRealtimeNanos()));
                        byte[] input = new byte[16384];
                        int failures = 0;
                        long start = SystemClock.elapsedRealtime();
                        while (!closed && streaming) {
                            int n = connection.bulkTransfer(ep, input, input.length, 200);
                            if (check != null) check.transfer(input, n);
                            if (n < 0) {
                                if (++failures >= 5) throw new IOException("USB 応答なし。接続を確認してください");
                                SystemClock.sleep(40);
                                continue;
                            }
                            failures = 0;
                            if (n == 0) SystemClock.sleep(10);
                            else if (can != null) can.accept(input, n);
                            if (check != null && SystemClock.elapsedRealtime() - start >= PandaCheck.DURATION_MS) {
                                // An empty read is normal on the bench. Recheck the device before reporting.
                                if (query(connection, 0xc1, 64)[0] != type) throw new IOException("Panda を再確認できません");
                                if (!streaming || closed) break;
                                return check.report(SystemClock.elapsedRealtime() - start,versions.length==8 ?
                                        String.format(Locale.US,"%08X",word(versions,4)) : "v4");
                            }
                        }
                        return can != null ? can.summary() : "診断を中止しました。";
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

    private void show(String message) { show(message, null,0); }

    private void show(String message, UsbDevice device, int type) {
        if (closed || activity.isFinishing() || activity.isDestroyed()) return;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("Panda  /  USB 診断")
                .setMessage(message).setPositiveButton("閉じる", null);
        if (device != null) {
            if (profile()!=Signals.Profile.GOLF85 && type==3)
                builder.setNeutralButton("CAN 受信開始", (dialog, which) -> sample(device, false,type));
            builder.setNegativeButton("10秒テスト", (dialog, which) -> sample(device, true,type))
                .setMessage(message+"\n"+profile().name+"\n"+(type==7 ? "Red Panda は未検証。現在のバス設定のまま受信します。" : "黒Panda は Classic CAN 専用です。")
                        +"\n10秒テストは端末に直近の集計のみを残します。");
        }
        dialog = builder.show();
    }
}
