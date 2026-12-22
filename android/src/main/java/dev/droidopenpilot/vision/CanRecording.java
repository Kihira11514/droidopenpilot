package dev.droidopenpilot.vision;

import java.io.*;
import java.util.Locale;

/**
 * Offline candump -L reader. No reference to a live Signals, USB, calibration or simulator.
 * Accept standard, non-error frames on can0 (Golf85 keeps can0/1/2 separate). A sample does not prove the
 * identity of a vehicle, a DBC match or a correct OEM checksum.
 */
final class CanRecording {
    private static final int MAX_BYTES=32*1024*1024, MAX_LINE=256;
    private final Signals signals=new Signals();
    private final Signals.Profile profile;
    private final Golf85 golf;
    private final byte[] payload=new byte[64];
    private long last=-1;
    private int frames, skipped, speedSamples, angles, wheelSamples;
    private double minSpeed=Double.POSITIVE_INFINITY, maxSpeed=Double.NEGATIVE_INFINITY;
    private double minAngle=Double.POSITIVE_INFINITY, maxAngle=Double.NEGATIVE_INFINITY;

    record Summary(int frames, int skipped, int speeds, int wheels, int angles,
                   double minKph, double maxKph, double minAngle, double maxAngle, String golfReport) {
        String describe() {
            if (golfReport!=null) return "記録  "+frames+" 件　形式・時刻除外 "+skipped+" 件\n"+golfReport;
            String speed=speeds==0 ? "車速なし" : String.format(Locale.US,"車速 %.1f 〜 %.1f km/h（%d件）",minKph,maxKph,speeds);
            String angle=angles==0 ? "操舵角なし" : String.format(Locale.US,"操舵角 %+.1f 〜 %+.1f°（%d件）",minAngle,maxAngle,angles);
            return String.format(Locale.US,"can0  %d件  除外 %d件\n%s\n%s\nCAN FD 四輪速 %d件  •  記録の解析のみ",
                    frames,skipped,speed,angle,wheels);
        }
    }

    private CanRecording(Signals.Profile profile) {
        this.profile=profile;
        golf=profile==Signals.Profile.GOLF85 ? new Golf85() : null;
        signals.select(profile);
    }

    static Summary read(InputStream input, Signals.Profile profile) throws IOException {
        if (profile==null || profile==Signals.Profile.NONE) throw new IOException("受信形式を選択してください");
        CanRecording log=new CanRecording(profile);
        byte[] buffer=new byte[8192];
        char[] line=new char[MAX_LINE];
        int size=0,total=0,n;
        while ((n=input.read(buffer))!=-1) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if ((total+=n)>MAX_BYTES) throw new IOException("上限は32 MiBです");
            for (int i=0;i<n;i++) {
                int b=buffer[i]&255;
                if (b=='\n') {
                    if (size!=0) log.accept(line,size);
                    size=0;
                } else {
                    if (size==line.length || (b<32 && b!='\t' && b!='\r') || b>126)
                        throw new IOException("candump -L のテキストを選択してください");
                    line[size++]=(char)b;
                }
            }
        }
        if (size>0) log.accept(line,size);
        if (log.frames==0) throw new IOException((log.golf!=null ? "can0〜2" : "can0")+" の標準IDを読み取れません");
        return new Summary(log.frames,log.skipped,log.speedSamples,log.wheelSamples,log.angles,
                log.minSpeed,log.maxSpeed,log.minAngle,log.maxAngle,log.golf==null ? null : log.golf.describe());
    }

    private static int digits(char[] s, int start, int n, int radix) {
        int v=0;
        for (int i=start;i<start+n;i++) {
            int d=Character.digit(s[i],radix);
            if (d<0) return -1;
            v=v*radix+d;
        }
        return v;
    }

    private static int spaces(char[] line,int i,int end) {
        while (i<end && (line[i]==' ' || line[i]=='\t')) i++;
        return i;
    }

    // Format: (1671234567.123456) can0 0FD#00000000100E0000
    private void accept(char[] line,int end) {
        skipped++;
        if (line[end-1]=='\r') end--;
        int start=spaces(line,0,end);
        if (end-start<19 || line[start]!='(') return;
        int i=start+1;
        long seconds=0;
        while (i<end && line[i]>='0' && line[i]<='9') {
            if (i-start>10) return;
            seconds=seconds*10+line[i++]-'0';
        }
        if (seconds>9_000_000_000L || i==start+1 || i+8>=end || line[i++]!='.') return;
        int micros=digits(line,i,6,10);
        i+=6;
        if (micros<0 || line[i++]!=')') return;
        long t=seconds*1_000_000_000L+micros*1000L+1;
        if (t<last) return;
        int bus=spaces(line,i,end);
        if (bus==i || bus+5>end || line[bus]!='c' || line[bus+1]!='a' || line[bus+2]!='n') return;
        int channel=line[bus+3]-'0';
        if (channel<0 || channel>(golf==null ? 0 : 2)) return;
        i=spaces(line,bus+4,end);
        if (i==bus+4 || i+4>end || line[i+3]!='#') return;
        int id=digits(line,i,3,16);
        if (id<0 || id>0x7ff) return;
        i+=4;
        boolean fd=i<end && line[i]=='#';
        if (fd) {
            if (i+2>end || (digits(line,i+1,1,16)&~5)!=0) return;  // BRS, FDF only
            i+=2;
        }
        int length=(end-i)/2;
        if ((end-i)%2!=0 || length>(fd ? 64 : 8)) return;
        if (fd && length>8 && length!=12 && length!=16 && length!=20 && length!=24 &&
                length!=32 && length!=48 && length!=64) return;
        for (int j=0;j<length;j++) {
            int b=digits(line,i+2*j,2,16);
            if (b<0) return;
            payload[j]=(byte)b;
        }
        skipped--;
        frames++;
        last=t;
        if (golf!=null) {
            golf.accept(channel,id,fd,payload,0,length);
            return;
        }
        if (fd && id==252) {
            // MEB ESC_51 and MQB Evo ESP_NEW_1 place the four little-endian
            // wheel speeds at the same offsets. Do not infer a platform from ID 252.
            int expectedLength=switch (profile) {
                case MEB, EVO -> 48;
                case MEB24 -> 64;
                default -> -1;
            };
            if (length!=expectedLength) return;
            double sum=0,min=Double.POSITIVE_INFINITY,max=0;
            for (int p=8;p<16;p+=2) {
                double kph=((payload[p]&255) | (payload[p+1]&255)<<8)*.0075;
                if (kph>300) return;
                sum+=kph;
                min=Math.min(min,kph);
                max=Math.max(max,kph);
            }
            if (max-min>=12) return;
            recordSpeed(sum/4);
            wheelSamples++;
        } else {
            // A short FD recording does not imply Classic CAN on the wire.
            if (fd) {
                boolean known=switch (profile) {
                    case MEB, MEB24 -> id==253 || id==134;
                    case EVO -> id==178 || id==134;
                    default -> false;
                };
                if (length!=8 || !known) return;
            }
            // A timestamp may repeat in a microsecond-resolution file. Count only new samples.
            signals.can.clear();
            signals.steering.clear();
            signals.accept(0,id,payload,0,length,t);
            double v=signals.can.at(t,0), a=signals.steering.at(t,0);
            if (Double.isFinite(v)) recordSpeed(v*3.6);
            if (Double.isFinite(a)) {
                angles++;
                minAngle=Math.min(minAngle,a);
                maxAngle=Math.max(maxAngle,a);
            }
        }
    }

    private void recordSpeed(double kph) {
        speedSamples++;
        minSpeed=Math.min(minSpeed,kph);
        maxSpeed=Math.max(maxSpeed,kph);
    }
}
