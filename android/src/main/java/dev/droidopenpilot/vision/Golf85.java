package dev.droidopenpilot.vision;

import java.util.Locale;

/**
 * MQB Evo 2024 receive-only candidate. No live Signals or control interface.
 * IDs, layout and CRC constants from empatidf/opendbc de623f68 (MIT, see assets).
 * Compared against infiniteCable2 e2144d1d and xiaoxx970 7ea3db25. See README.
 * Bus numbers identify the capture channel, not which ECU produced a message.
 */
final class Golf85 {
    // VW CRC-8/H2F data IDs indexed by the rolling counter. Some Gen2 data sets
    // cover only the leading bytes. The fork accepts the full-length CRC too.
    private enum Frame {
        ANGLE(0x086, 8, "LWI_01", "ハンドル角", "°", "86"),
        TORQUE(0x09f, 8, "LH_EPS_03", "操舵トルク", "Nm", "F5"),
        WHEELS(0x0fc, 64, "ESC_51", "四輪平均", "km/h", "775CA0894B7CBBD61F6C4FF6202B43DD", "69DCF9646ACE552CC4388FD1C643B4B1"),
        SPEED(0x0fd, 8, "ESP_21", "車速", "km/h", "B4EFF8491EE5C2C097193CC9F198D661"),
        YAW(0x102, 48, "ESC_50", "ヨー角速度", "°/s", "D712857E0B34FA167A252D8F048E5D35", "D712857E0B34FA167A252D8F048E5D35"),
        CRUISE(0x10b, 48, "Motor_51", "純正クルーズ", "", "775CA0894B7CBBD61F6C4FF6202B43DD", "2CB11A75BB657947812BCC9617DBC094"),
        RACK(0x13d, 32, "QFK_01", "操舵状態", "", "20CA68D51B31E2DA080AD4DE9CE4355B", "1871108DD7AAB078AC12AE0CDDF18568"),
        ACC(0x14d, 32, "ACC_18", "ACC", "", "1A658196C0DF1192D361C6958C2921B5"),
        TRAVEL(0x26b, 8, "TA_01", "Travel Assist", "", "CECCBD69A13C18760F04F23A93241951"),
        HUD(0x300, 48, "ACC_19", "ACC 設定値", "km/h", null);

        final int id, size;
        final String dbc, label, unit;
        final int[] full, prefix;
        Frame(int id, int size, String dbc, String label, String unit, String dataIds, String... alt) {
            this.id=id; this.size=size; this.dbc=dbc; this.label=label; this.unit=unit;
            full=table(dataIds);
            prefix=alt.length==0 ? null : table(alt[0]);
        }
        private static int[] table(String hex) {
            if (hex==null) return null;
            int[] ids=new int[16];
            for (int i=0;i<16;i++) {
                int j=hex.length()==2 ? 0 : 2*i;
                ids[i]=Integer.parseInt(hex.substring(j,j+2),16);
            }
            return ids;
        }
    }

    private static final Frame[] FRAMES=Frame.values();
    private static final Frame[] LOOKUP=new Frame[0x800];
    private static final int[] H2F=new int[256];
    static {
        for (Frame f:FRAMES) LOOKUP[f.id]=f;
        for (int i=0;i<256;i++) {
            int v=i;
            for (int j=0;j<8;j++) v=(v<<1)^((v&128)==0 ? 0 : 0x2f);
            H2F[i]=v&255;
        }
    }
    private static boolean valid(byte[] data,int off,int size,int[] ids) {
        int crc=255;
        for (int i=1;i<size;i++) crc=H2F[crc^(data[off+i]&255)];
        return (H2F[crc^ids[data[off+1]&15]]^255)==(data[off]&255);
    }

    // All multi-bit signals below are Intel format. Single-bit flags use their physical bit index.
    private static int bits(byte[] data,int off,int bit,int width) {
        int p=off+(bit>>3), shift=bit&7;
        int raw=data[p]&255;
        if (width+shift>8) raw|=(data[p+1]&255)<<8;
        if (width+shift>16) raw|=(data[p+2]&255)<<16;
        return (raw>>>shift)&((1<<width)-1);
    }
    private static final class Stat {
        int count, lastCounter=-1, changes;
        double low=Double.POSITIVE_INFINITY, high=Double.NEGATIVE_INFINITY, last=Double.NaN;
        void add(double v) {
            if (count>0 && last!=v) changes++;
            count++;
            low=Math.min(low,v);
            high=Math.max(high,v);
            last=v;
        }
    }
    private static final class Bus {
        final Stat[] stats=new Stat[FRAMES.length];
        final Stat lead=new Stat(), left=new Stat(), right=new Stat(), curvature=new Stat();
        int checked, unchecked, badCrc, badLength, badValue, jumps, repeated, oldWheels, other;
        int steeringFaults, standstill, hold;
        Bus() {
            for(int i=0;i<stats.length;i++) stats[i]=new Stat();
        }

        void add(int id, boolean fd, byte[] d, int p, int n) {
            Frame f=LOOKUP[id];
            if (f==null) { other++; return; }
            if (f==Frame.WHEELS && n==48 && fd) { oldWheels++; return; }
            if (n!=f.size || (n>8 && !fd)) { badLength++; return; }
            Stat s=stats[f.ordinal()];
            if (f.full!=null) {
                if (!valid(d,p,n,f.full) && !(f.prefix!=null && valid(d,p,n-4,f.prefix))) {
                    badCrc++; return;
                }
                int counter=d[p+1]&15;
                if (counter==s.lastCounter) { repeated++; return; }
                if (s.lastCounter>=0 && counter!=((s.lastCounter+1)&15)) jumps++;
                s.lastCounter=counter;
                checked++;
            } else unchecked++;

            double v;
            switch(f) {
                case ANGLE -> {
                    int raw=bits(d,p,16,13);
                    if (bits(d,p,15,1)!=0 || raw>8000) { badValue++; return; }
                    v=raw*(bits(d,p,29,1)==1 ? -.1 : .1);
                }
                case TORQUE -> {
                    if (bits(d,p,54,1)!=0) { badValue++; return; }
                    v=bits(d,p,40,10)*(bits(d,p,55,1)==1 ? -.01 : .01);
                }
                case SPEED -> {
                    v=bits(d,p,32,16)*.01;
                    if (bits(d,p,55,1)!=0 || v>300) { badValue++; return; }
                    hold+=bits(d,p,53,1);
                }
                case WHEELS -> {
                    double max=0, min=Double.POSITIVE_INFINITY, sum=0;
                    for(int i=64;i<128;i+=16) {
                        double kph=bits(d,p,i,16)*.0075;
                        min=Math.min(min,kph); max=Math.max(max,kph); sum+=kph;
                    }
                    if (max>300 || max-min>=12) { badValue++; return; }
                    v=sum/4;
                }
                case YAW -> {
                    int raw=bits(d,p,40,14);
                    if (raw==16383) { badValue++; return; }
                    v=raw*(bits(d,p,54,1)==1 ? .01 : -.01);
                    standstill+=bits(d,p,171,1);
                }
                case CRUISE -> v=bits(d,p,88,3);
                case RACK -> {
                    v=bits(d,p,20,3);
                    if (v==3 || v==6) steeringFaults++;
                    int raw=bits(d,p,40,15);
                    if (raw!=32767) curvature.add(raw*(bits(d,p,55,1)==1 ? .0000067 : -.0000067));
                }
                case ACC -> v=bits(d,p,60,3);
                case TRAVEL -> v=bits(d,p,13,3);
                case HUD -> {
                    // ACC_19 has no CHECKSUM/COUNTER in these DBCs. Display separately.
                    int raw=bits(d,p,76,10);
                    if (bits(d,p,265,1)==1) distance(lead,d,p,287,290);
                    // xiaoxx970's Golf 8 HUD interpretation, not a tracked physical object.
                    distance(left,d,p,281,310);
                    distance(right,d,p,284,300);
                    if (raw*.32>300 || bits(d,p,268,1)!=0) return;
                    v=raw*.32;
                }
                default -> throw new AssertionError(f);
            }
            s.add(v);
        }

        private static void distance(Stat stat,byte[] d,int p,int kind,int range) {
            int type=bits(d,p,kind,3);
            double metres=bits(d,p,range,10)*.17;
            if (type>=1 && type<=5 && metres>0 && metres<=150) stat.add(metres);
        }

        private static void describeDistance(StringBuilder out,Stat stat,String side) {
            if (stat.count>0) out.append(String.format(Locale.US,"\n%s表示距離候補  %.1f 〜 %.1f m  ※CRC対象外",side,stat.low,stat.high));
        }

        void describe(StringBuilder out,int bus) {
            out.append("\n\ncan").append(bus).append("    CRC 一致 ").append(checked)
                .append("  /  不一致 ").append(badCrc).append("  /  検査対象外 ").append(unchecked)
                .append("\n長さ不一致 ").append(badLength).append("　範囲・品質除外 ").append(badValue)
                .append("　カウンタ飛び ").append(jumps).append("　重複除外 ").append(repeated)
                .append("　他 ID ").append(other);
            if (oldWheels>0) out.append("\n0x0FC 48 B を ").append(oldWheels).append(" 件除外（64 B と区別）");
            for (Frame f:FRAMES) {
                Stat s=stats[f.ordinal()];
                if (s.count==0) continue;
                out.append("\n").append(f.dbc).append("  ").append(f.label).append("  ");
                if (f.unit.isEmpty()) {
                    out.append(state(f,(int)s.last)).append("（末尾）  変化 ").append(s.changes).append(" 回");
                } else {
                    out.append(String.format(Locale.US,"%.2f 〜 %.2f %s",s.low,s.high,f.unit));
                }
                out.append("  ").append(s.count).append(" 件");
                if (f==Frame.HUD) out.append("  ※CRC対象外");
            }
            if (curvature.count>0) out.append(String.format(Locale.US,"\n実測曲率候補  %.6f 〜 %.6f /m",curvature.low,curvature.high));
            if (steeringFaults>0) out.append("\n操舵異常状態の記録  ").append(steeringFaults).append(" 件");
            if (standstill>0) out.append("\nESC 停止フラグ  ").append(standstill).append(" 件");
            if (hold>0) out.append("\nESP 保持フラグ  ").append(hold).append(" 件");
            describeDistance(out,lead,"先行車");
            describeDistance(out,left,"左隣");
            describeDistance(out,right,"右隣");
        }
    }

    private static String state(Frame f, int code) {
        return switch(f) {
            case CRUISE -> switch(code) {
                case 0 -> "初期化中"; case 1 -> "無効"; case 2 -> "待機"; case 3 -> "制御中";
                case 4 -> "アクセル優先"; case 5 -> "制動のみ"; case 6 -> "一時異常"; default -> "異常";
            };
            case RACK -> switch(code) {
                case 0 -> "無効"; case 1 -> "初期化中"; case 2 -> "待機"; case 3,6 -> "異常";
                case 4 -> "作動中"; case 5 -> "他制御優先"; default -> "拒否";
            };
            case TRAVEL -> switch(code) {
                case 0 -> "無効"; case 2 -> "待機"; case 3 -> "準備中"; case 4 -> "作動中"; default -> "不明 "+code;
            };
            case ACC -> switch(code) {
                case 0 -> "無効"; case 1 -> "初期化中"; case 2 -> "待機"; case 3 -> "追従中";
                case 4 -> "運転者優先"; case 5 -> "停止処理中"; default -> "異常";
            };
            default -> throw new AssertionError(f);
        };
    }

    private final Bus[] buses=new Bus[3];
    void accept(int bus,int id,boolean fd,byte[] data,int start,int n) {
        if (bus<0 || bus>=buses.length || id<0 || id>=LOOKUP.length || start<0 || n<0 || start>data.length-n) return;
        if (buses[bus]==null) buses[bus]=new Bus();
        buses[bus].add(id,fd,data,start,n);
    }
    String describe() {
        StringBuilder out=new StringBuilder("Golf 8.5  /  MQB Evo 2024 候補　実車未確認");
        out.append("\n一致は車種の特定や制御対応を意味しません。");
        for (int i=0;i<buses.length;i++) if (buses[i]!=null) buses[i].describe(out,i);
        return out.toString();
    }
}
