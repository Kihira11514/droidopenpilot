package dev.droidopenpilot.vision;

import java.io.IOException;

/** Streaming decoder for Panda USB CAN packet version 4 (6-byte header). */
final class PandaCan {
    private static final int[] LENGTHS = {0,1,2,3,4,5,6,7,8,12,16,20,24,32,48,64};
    private final byte[] packet = new byte[70];
    interface Receiver { void packet(int bus, int id, byte[] data, int start, int n); }
    private final Receiver receiver;
    private final Receiver fdReceiver;
    PandaCan() { this(null); }
    PandaCan(Receiver receiver) { this(receiver,null); }
    PandaCan(Receiver receiver, Receiver fdReceiver) {
        this.receiver = receiver;
        this.fdReceiver = fdReceiver;
    }
    private int used, size;
    final int[] counts = new int[8];
    int received, returned, rejected, lastBus, lastAddress, lastLength;

    void accept(byte[] bytes, int n) throws IOException {
        if (n < 0 || n > bytes.length) throw new IOException("USB 受信長エラー");
        for (int i = 0; i < n; i++) {
            if (used == 0) size = 6 + LENGTHS[(bytes[i] & 255) >>> 4];
            packet[used++] = bytes[i];
            if (used != size) continue;
            used = 0;
            int xor = 0;
            for (int j = 0; j < size; j++) xor ^= packet[j] & 255;
            if (xor != 0) throw new IOException("CAN チェックサム不一致。受信を停止しました");
            int header = (packet[1] & 255) | ((packet[2] & 255) << 8)
                    | ((packet[3] & 255) << 16) | ((packet[4] & 255) << 24);
            if ((header & 1) != 0) { rejected++; continue; }
            if ((header & 2) != 0) { returned++; continue; }
            lastAddress = header >>> 3;
            if ((header & 4) == 0 && lastAddress > 0x7ff) throw new IOException("CAN ID エラー");
            lastBus = (packet[0] >>> 1) & 7;
            lastLength = size - 6;
            counts[lastBus]++;
            received++;
            if ((header & 4) != 0) continue;
            // On older packet-v4 firmware bit 0 was reserved, so >8 bytes alone also
            // identifies FD. A short packet with bit 0 set cannot feed Classic consumers.
            if ((packet[0]&1)!=0 || lastLength>8) {
                if (fdReceiver!=null) fdReceiver.packet(lastBus,lastAddress,packet,6,lastLength);
            } else if (lastLength<=8 && receiver!=null) receiver.packet(lastBus,lastAddress,packet,6,lastLength);
        }
    }

    String summary() {
        StringBuilder s = new StringBuilder("Black Panda  /  CAN v4\n受信 ").append(received).append(" 件");
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] > 0) s.append("\nバス ").append(i).append("    ").append(counts[i]).append(" 件");
        }
        if (received == 0) s.append("\n有効な車両データは確認できませんでした。");
        else s.append("\n最終 ID  0x").append(Integer.toHexString(lastAddress)).append("  ").append(lastLength).append(" B");
        if (used != 0) s.append("\n未完のパケットは集計から除外しました。");
        return s.toString();
    }
}
