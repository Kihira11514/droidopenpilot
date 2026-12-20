package dev.droidopenpilot.vision;

import java.util.Locale;

/** Port of openpilot/selfdrive/locationd/calibrationd.py at 1b90e80 (mici limits).
 * Coordinates here use forward, right, down. Positive pitch points up.
 */
final class Alignment {
    static final int BLOCK = 100, NEEDED = 5, WANTED = 50;
    static final double SPEED = 15 * .44704, YAW = .06912048084718224;
    static final double PITCH_MIN = -.143101, PITCH_MAX = .22235988;
    enum Status { LEARNING, CALIBRATED, INVALID, RECALIBRATING }
    interface Store { void write(String state); }
    static final class Angles {
        final double roll, pitch, yaw, height, wideRoll, widePitch, wideYaw, pitchSpread, yawSpread;
        final int percent, blocks;
        final Status status;
        final boolean valid;
        Angles(double[] a, int done, int blocks, Status status, double dp, double dy) {
            roll = a[0]; pitch = a[1]; yaw = a[2];
            wideRoll = a[3]; widePitch = a[4]; wideYaw = a[5]; height = a[6];
            percent = Math.min(100, done * 100 / ((NEEDED + 1) * BLOCK));
            this.blocks = blocks;
            this.status = status;
            valid = status == Status.CALIBRATED;
            pitchSpread = dp; yawSpread = dy;
        }
        String label() {
            return switch (status) {
                case LEARNING -> "校正 " + percent + "%";
                case CALIBRATED -> "校正済み";
                case INVALID -> "取付角を確認";
                case RECALIBRATING -> "取付ずれ・再校正 " + percent + "%";
            };
        }
    }

    private final double[][] history = new double[WANTED][7];
    private double[] pose = {0,0,0,0,0,0,1.22}, old;
    private int index, block, valid, smooth;
    private boolean seeded;
    private Status status = Status.LEARNING;
    private double pitchSpread, yawSpread;
    private volatile Angles current;
    private final Store store;

    Alignment() { this(null, null); }

    Alignment(String saved, Store store) {
        this.store = store;
        if (saved != null) {
            try {
                String[] fields = saved.split(",");
                if (fields.length != 8) throw new IllegalArgumentException();
                int count = Integer.parseInt(fields[0]);
                if (count < 1 || count > WANTED) throw new IllegalArgumentException();
                double[] start = new double[7];
                for (int i = 0; i < 7; i++) {
                    start[i] = Double.parseDouble(fields[i + 1]);
                    if (!Double.isFinite(start[i]) || Math.abs(start[i]) > (i == 6 ? 4 : .3))
                        throw new IllegalArgumentException();
                }
                if (start[6] < .3) throw new IllegalArgumentException();
                pose = start;
                seeded = true;
                valid = count;
                for (double[] h : history) System.arraycopy(start, 0, h, 0, 7);
                evaluate();
            } catch (IllegalArgumentException ignored) { /* Ignore corrupt preferences. */ }
        }
        publish();
    }

    Angles get() { return current; }

    private double[] smoothPose() {
        if (smooth == 0) return pose;
        double[] a = pose.clone();
        for (int i = 0; i < 3; i++) a[i] += smooth * .1 * (old[i] - pose[i]);
        return a;
    }

    private void publish() {
        current = new Angles(smoothPose(), ((seeded ? 1 : 0) + valid) * BLOCK + index,
                valid, status, pitchSpread, yawSpread);
    }

    // Rz(yaw) Ry(pitch) Rx(roll). Compose the observation before extracting XYZ Euler angles.
    static double[] rotation(double r, double p, double y) {
        double c = Math.cos(y), s = Math.sin(y), a = Math.cos(p), b = Math.sin(p);
        double u = Math.cos(r), v = Math.sin(r);
        return new double[]{c*a,c*b*v-s*u,c*b*u+s*v,s*a,s*b*v+c*u,s*b*u-c*v,-b,a*v,a*u};
    }

    private static double[] compose(double[] a, double p, double y) {
        double[] m = rotation(a[0], a[1], a[2]), n = rotation(0,p,y);
        double[] r = new double[9];
        for (int i = 0; i < 9; i++) for (int j = 0; j < 3; j++)
            r[i] += m[i/3*3+j]*n[3*j+i%3];
        return new double[]{Math.atan2(r[7],r[8]), Math.atan2(-r[6],Math.hypot(r[0],r[3])),
                Math.atan2(r[3],r[0]),0,0,0,0};
    }

    // Recorded files lack a second speed source. Never write their estimates into live calibration.
    void observe(float[] out, byte[] livePair) {
        observe(out, livePair == null ? out[887] : Double.NaN);
    }

    void observe(float[] o, double ego) {
        if (smooth > 0) { smooth--; publish(); }
        double f = o[887];
        if (!(ego > SPEED && Double.isFinite(ego) && f > SPEED && Math.abs(o[892]) < Math.toRadians(2))) return;
        for (int i = 887; i < 917; i++) if (!Float.isFinite(o[i])) return;
        if (valid >= NEEDED && (Math.atan2(Math.exp(o[894]), f) >= Math.toRadians(.25)
                || o[913] >= -3.5)) return;
        // calibrationd publishes the triggering spread during the transition. Its next
        // accepted observation recomputes the spread over the now-empty valid window.
        if (status==Status.RECALIBRATING && valid==0) pitchSpread=yawSpread=0;
        double[] sample = compose(smoothPose(), -Math.atan2(o[889], f), Math.atan2(o[888], f));
        sample[1] = Math.max(PITCH_MIN - .005, Math.min(PITCH_MAX + .005, sample[1]));
        sample[2] = Math.max(-YAW - .005, Math.min(YAW + .005, sample[2]));
        for (int k = 0; k < 3; k++) sample[k+3] = o[899+k];
        sample[6] = o[907];
        double[] h = history[block];
        for (int k = 0; k < 7; k++) h[k] = (index*h[k] + (BLOCK-index)*sample[k])/BLOCK;
        if (++index == BLOCK) {
            index = 0;
            if (!seeded) {
                seeded = true;
                // The initial block only changes the warp. Do not let it bias the valid window.
                System.arraycopy(h, 0, pose, 0, 3);
            } else {
                valid = Math.max(valid, ++block);
                block %= WANTED;
                evaluate();
                if (store != null) {
                    StringBuilder b = new StringBuilder().append(valid);
                    for (double v : pose) b.append(',').append(v);
                    store.write(valid == 0 ? null : b.toString());
                }
            }
        }
        publish();
    }

    private void evaluate() {
        double[] mean = new double[7];
        double loP = 10, hiP = -10, loY = 10, hiY = -10;
        int n = 0;
        for (int i = 0; i < valid; i++) if (i != block) {
            double[] row = history[i];
            for (int j = 0; j < 7; j++) mean[j] += row[j];
            loP = Math.min(loP,row[1]); hiP = Math.max(hiP,row[1]);
            loY = Math.min(loY,row[2]); hiY = Math.max(hiY,row[2]);
            n++;
        }
        if (n > 0) {
            for (int j = 0; j < 7; j++) mean[j] /= n;
            pose = mean;
            pitchSpread = hiP - loP; yawSpread = hiY - loY;
        }
        if (valid < NEEDED) return;
        status = pose[1] > PITCH_MIN && pose[1] < PITCH_MAX && Math.abs(pose[2]) < YAW
                ? Status.CALIBRATED : Status.INVALID;
        if (status == Status.CALIBRATED && (pitchSpread > Math.toRadians(4) || yawSpread > Math.toRadians(2))) {
            old = pose; smooth = 10;
            double[] last = history[(block + WANTED - 1) % WANTED];
            pose = new double[]{last[0],last[1],last[2],0,0,0,1.22};
            block = valid = 0;
            status = Status.RECALIBRATING;
        }
    }
}
