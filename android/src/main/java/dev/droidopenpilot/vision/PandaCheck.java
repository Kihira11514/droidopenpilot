package dev.droidopenpilot.vision;

import java.io.IOException;
import java.util.Locale;

/** One bounded, receive-only USB check. Never feed the live calibration or display. */
final class PandaCheck {
    static final int DURATION_MS = 10_000;
    private final Signals.Profile profile;
    private final Signals local = new Signals();
    private final Golf85 golf;
    private final boolean red;
    private final PandaCan packets;
    private int reads, errors, classic, speeds, angles, fd;

    PandaCheck(Signals.Profile profile) {
        this(profile,false);
    }

    PandaCheck(Signals.Profile profile,boolean red) {
        this.profile = profile;
        this.red=red;
        golf=profile==Signals.Profile.GOLF85 ? new Golf85() : null;
        packets=new PandaCan(this::packet,red && golf!=null ? this::fdPacket : null);
        local.select(profile);
    }

    private void fdPacket(int bus,int id,byte[] data,int offset,int size) {
        fd++;
        golf.accept(bus,id,true,data,offset,size);
    }

    private void packet(int bus, int id, byte[] data, int offset, int size) {
        classic++;
        if (golf!=null) {
            golf.accept(bus,id,false,data,offset,size);
            return;
        }
        if (bus != 0 || profile == Signals.Profile.NONE) return;
        // Each measurement must come from this specific packet, even in a USB batch.
        local.can.clear();
        local.steering.clear();
        local.accept(bus, id, data, offset, size, classic);
        if (Double.isFinite(local.can.at(classic, 0))) speeds++;
        if (Double.isFinite(local.steering.at(classic, 0))) angles++;
    }

    void transfer(byte[] data, int n) throws IOException {
        if (n < 0) { errors++; return; }
        reads++;
        if (n > 0) packets.accept(data, n);
    }

    String report(long ms) throws IOException {
        return report(ms,"v4");
    }

    String report(long ms,String version) throws IOException {
        if (ms < DURATION_MS || reads == 0) throw new IOException("USB の計測が完了していません");
        StringBuilder result = new StringBuilder(String.format(Locale.US,
                "%s Panda  /  CAN %s  •  %.1f 秒\nUSB 応答 %d 回　読取エラー %d 回\nCAN 受信 %d 件　標準 %s %d 件",
                red ? "Red" : "Black",version,ms / 1000., reads, errors, packets.received, red ? "8 B 以下・FD 印なし" : "Classic CAN",classic));
        if (red) result.append("　標準 CAN FD ").append(fd).append(" 件");
        for (int i = 0; i < packets.counts.length; i++) {
            if (packets.counts[i] > 0) result.append("\nバス ").append(i).append("　").append(packets.counts[i]).append(" 件");
        }
        if (packets.returned + packets.rejected != 0) {
            result.append("\n除外　エコー ").append(packets.returned).append(" 件　拒否 ").append(packets.rejected).append(" 件");
        }
        if (packets.received == 0) result.append("\nCAN 信号は未確認です。Panda 単体では通常 0 件です。");
        else if (golf!=null) result.append("\n").append(golf.describe());
        else if (profile == Signals.Profile.NONE) result.append("\n車速・操舵角の確認には設定で受信形式を選んでください。");
        else result.append("\n").append(profile.name).append("  /  バス 0\n車速候補 ").append(speeds)
                .append(" 件　操舵角候補 ").append(angles).append(" 件");
        return result.toString();
    }
}
