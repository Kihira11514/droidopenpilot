package dev.droidopenpilot.vision;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

/** Host driver for evaluate_calibration.py. Uses the same code as the APK without Camera2. */
public final class CalibrationTrace {
    public static void main(String[] args) throws Exception {
        DataInputStream input = new DataInputStream(new BufferedInputStream(System.in));
        DataOutputStream output = new DataOutputStream(new BufferedOutputStream(System.out));
        Alignment alignment = new Alignment();
        float[] y = new float[2580];
        int frames = input.readInt();
        for (int i = 0; i < frames; i++) {
            double ego = input.readFloat();
            for (int j = 887; j < 917; j++) y[j] = input.readFloat();
            alignment.observe(y, ego);
            Alignment.Angles a = alignment.get();
            for (double value : new double[]{a.roll, a.pitch, a.yaw, a.wideRoll, a.widePitch, a.wideYaw,
                    a.height, a.pitchSpread, a.yawSpread, a.blocks, a.percent, a.status.ordinal()}) {
                output.writeDouble(value);
            }
        }
        output.flush();
    }
}
