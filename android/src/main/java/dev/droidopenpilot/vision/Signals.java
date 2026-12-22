package dev.droidopenpilot.vision;

/** Receive-only telemetry. All timestamps use elapsedRealtimeNanos, never wall time. */
final class Signals {
    enum Profile {
        NONE("車速信号なし"), MQB("VW MQB"), EVO("VW MQB Evo"), MEB("VW MEB（ID.4 2021〜23）"),
        MEB24("VW MEB 2024（ID.4 2024〜25）"),
        GOLF85("VW Golf 8.5 日本仕様候補（診断のみ）"),
        MLB("VW MLB"), PQ("VW PQ"),
        BMW("BMW E9x / E8x · opendbc"), BMW_FORK("BMW E82 / E90 · BMW-E8x-E9x fork"), TOYOTA("Toyota 2017"), HONDA("Honda 共通"), SUBARU("Subaru Global"), HYUNDAI("Hyundai Classic");
        final String name;
        Profile(String label) { name=label; }
        static Profile parse(String name) {
            for (Profile p:values()) if (p.name().equals(name)) return p;
            return NONE;
        }
    }

    static final class Ring {
        private final long[] times = new long[128];
        private final double[] values = new double[128];
        private int next;
        synchronized void add(long when, double value) {
            if (when <= 0 || !Double.isFinite(value)) return;
            times[next]=when;
            values[next]=value;
            next=(next+1)%times.length;
        }
        synchronized double at(long stamp, int maxMs) {
            for (int n=1; n<=times.length; n++) {
                int i=(next+times.length-n)%times.length;
                if (times[i] > stamp || times[i] == 0) continue;
                if (stamp-times[i] <= maxMs*1_000_000L) return values[i];
            }
            return Double.NaN;
        }
        synchronized void clear() { java.util.Arrays.fill(times,0); }
    }

    final Ring gyro = new Ring(), acceleration = new Ring(), gnss = new Ring(), can = new Ring(), steering = new Ring();
    final Ring unitFlag = new Ring(), yawRate = new Ring();
    private Profile profile = Profile.NONE;
    volatile int frames;
    synchronized void select(Profile p) {
        profile=p;
        disconnect();
        gyro.clear(); acceleration.clear(); gnss.clear();
    }

    synchronized void disconnect() {
        can.clear(); steering.clear(); unitFlag.clear(); yawRate.clear();
        frames=0;
    }

    // An unavailable or stale IMU must never be interpreted as zero motion.
    static boolean stable(double gyro, double acceleration, double vehicleYaw) {
        double limit=Math.toRadians(2);
        return Math.abs(gyro)<=limit && Math.abs(acceleration-9.81)<=2
                && (Double.isNaN(vehicleYaw) || Math.abs(vehicleYaw)<=limit);
    }

    // Classic CAN bus 0. Layouts from opendbc at 66b40028. No CAN FD claim.
    synchronized void accept(int bus, int id, byte[] data, int pos, int size, long time) {
        if (profile==Profile.GOLF85) return; // Isolated in Golf85. No calibration or standstill signal.
        frames++;
        if (bus!=0 || time<=0 || pos<0 || size<0 || pos>data.length-size || profile==Profile.NONE) return;
        long bits=0;
        if (size>8) return;
        for (int i=0; i<size; i++) bits|=(data[pos+i]&255L)<<(8*i);
        // BMW-E8x-E9x/opendbc e5996c8. Different angle scale and speed source
        // from commaai/opendbc. Do not mix the two encodings automatically.
        if (profile==Profile.BMW_FORK) {
            if (id==196 && size==7) {
                double angle=(short)bits*.04395;
                if (Math.abs(angle)<=600) steering.add(time,angle);
                else steering.clear();
            }
            if (id==416 && size==8) {
                double speed=((int)bits<<20>>20)*.103;
                int direction=(int)(bits>>>12)&3;
                if (direction==1 && speed>=0 || direction==0 && speed==0) {
                    can.add(time,speed/3.6);
                    yawRate.add(time,Math.toRadians(((int)(bits>>>40)<<20>>20)*.05));
                } else {
                    can.clear();
                    yawRate.clear();
                }
            }
            return;
        }
        if (profile==Profile.BMW && id==196 && size==7) steering.add(time,(short)bits*.0428316886);
        if (profile==Profile.HYUNDAI && id==688 && size==5) steering.add(time,(short)bits*.1);
        if (profile==Profile.PQ && id==208 && size==6) {
            double a=((bits>>>32)&4095)*.15;
            steering.add(time,((bits>>>44)&1)!=0 ? -a : a);
        }
        if (size!=8) return;
        if (profile==Profile.PQ && id==416) {
            double speed=((bits>>>17)&32767)*.01;
            if (speed<300) can.add(time,speed/3.6);
            else can.clear();
            return;
        }
        if (profile==Profile.MLB && id==259 && ((bits>>>12)&15)!=0) { can.clear(); return; }
        boolean meb=profile==Profile.MEB || profile==Profile.MEB24;
        if ((profile==Profile.MQB || profile==Profile.EVO || meb) && id==1603)
            unitFlag.add(time,(bits>>>5)&1);
        if (profile==Profile.MQB || profile==Profile.EVO || meb || profile==Profile.MLB) {
            if (id==134) {
                if (((bits>>15)&1)!=0) { steering.clear(); return; }
                int magnitude=(int)(bits>>16)&8191;
                if (magnitude>=8190) { steering.clear(); return; }
                double angle=magnitude*(meb ? .0843 : .1);
                if (angle<=800) steering.add(time, ((bits>>29)&1)==1 ? -angle : angle);
                else steering.clear();
            }
            if (meb && id==253) {
                double speed=((bits>>32)&65535)*.01;
                if (((bits>>>55)&1)==0 && speed<300) can.add(time,speed/3.6);
                else can.clear();
                return;
            }
        }
        if (profile==Profile.TOYOTA && id==37) {
            int raw=((data[pos]&15)<<8)|(data[pos+1]&255);
            steering.add(time, ((raw<<20)>>20)*1.5+(data[pos+4]>>4)*.1);
        }
        int address=switch(profile) {
            case MQB,EVO -> 178;
            case MLB -> 259;
            case BMW -> 206;
            case TOYOTA -> 170;
            case HONDA -> 464;
            case SUBARU -> 314;
            case HYUNDAI -> 902;
            default -> -1;
        };
        if (id!=address) return;
        double sum=0, min=Double.POSITIVE_INFINITY, max=0;
        for (int wheel=0; wheel<4; wheel++) {
            int v=(int)(bits>>>(16*wheel))&65535;
            double kph=switch(profile) {
                case MQB,EVO -> v*.0075;
                case MLB -> ((bits>>>(16+12*wheel))&4095)*.1;
                case BMW -> (short)v*.0625;
                case TOYOTA -> (v&128)!=0 ? -1 : (Short.reverseBytes((short)v)-6767)*.01;
                case SUBARU -> ((bits>>>(12+13*wheel))&8191)*.057;
                case HONDA -> ((Long.reverseBytes(bits)>>>(49-15*wheel))&32767)*.01;
                case HYUNDAI -> (v&16383)*.03125;
                default -> -1;
            };
            if (kph<0 || kph>300) { can.clear(); return; }
            min=Math.min(min,kph); max=Math.max(max,kph);
            sum+=kph;
        }
        if (max-min<12) can.add(time,sum/14.4);
        else can.clear();
    }
}
