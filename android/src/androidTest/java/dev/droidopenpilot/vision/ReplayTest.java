package dev.droidopenpilot.vision;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.BufferedWriter;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.File;
import java.io.FileWriter;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Optional fixture: adb shell -T run-as dev.droidopenpilot.vision ... into cache/, then pass -e clip NAME. */
public class ReplayTest {
    @Test public void decodeAndPredict() throws Exception {
        String name = InstrumentationRegistry.getArguments().getString("clip", "");
        assumeTrue(!name.isEmpty());
        assertTrue(name.matches("[A-Za-z0-9_-]+"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File input = new File(context.getCacheDir(), name + ".mp4");
        assertTrue(input.isFile());
        FramePacker packer = new FramePacker();
        byte[] pair = new byte[2*Projection.FRAME];
        var args = InstrumentationRegistry.getArguments();
        Network net = Network.valueOf(args.getString("network", "RELEASE"));
        VideoOptics.Lens preset=VideoOptics.Lens.valueOf(args.getString("videoLens",VideoOptics.Lens.selected("").name()));
        VideoOptics camera=VideoFrames.probe(context,Uri.fromFile(input),() -> true,preset);
        packer.configureVideo(camera);
        String outName = args.getString("export", name);
        assertTrue(outName.matches("[A-Za-z0-9_-]+"));
        File result = new File(context.getCacheDir(), outName + ".csv");
        File raw = new File(context.getCacheDir(), outName + ".dat");
        boolean full = args.containsKey("export");
        if (full) {
            assertTrue(result.createNewFile());
            assertTrue(raw.createNewFile());
        }
        long[] last = {-1, 0};
        SteeringSimulation simulation=new SteeringSimulation(2.7);
        try (Supercombo model = Supercombo.open(context.getAssets(), net);
             DataOutputStream stream = full ? new DataOutputStream(new BufferedOutputStream(new FileOutputStream(raw))) : null;
             BufferedWriter writer = new BufferedWriter(new FileWriter(result))) {
            writer.write("pts_us,left_logit,right_logit,plan_x9,plan_y9,yaw,pitch,gpu,roll,height,progress,focal_ratio,center,horizon,detected,wheel_deg\n");
            VideoFrames.read(context, Uri.fromFile(input), () -> true, (image, time, duration) -> {
                assertTrue(time > last[0]);
                last[0] = time;
                last[1]++;
                Alignment.Angles angles = packer.alignment.get();
                packer.video(image,pair);
                float[] y = model.predict(pair);
                assertEquals(2580, y.length);
                var shadow=simulation.step(y,net.usesPlan(),time,y[887]);
                writer.write(time + "," + y[531] + "," + y[533] + "," + y[1052] + "," + y[1053]
                        + "," + angles.yaw + "," + angles.pitch + "," + (model.accelerated() ? 1 : 0)
                        + "," + angles.roll + "," + packer.height() + "," + angles.percent
                        + "," + camera.lens.ratio + "," + camera.center + "," + camera.horizon + "," + (camera.detected ? 1 : 0)
                        + "," + (shadow==null ? "" : shadow.wheel()) + "\n");
                if (full) for (float value : y) stream.writeFloat(value);
                packer.alignment.observe(y, null);
                if (last[1] % 100 == 0) {
                    writer.flush();
                    Log.i("DroidpilotTest", "video samples=" + last[1] + " timeUs=" + time);
                }
            });
        }
        assertTrue(last[1] > 1);
        Log.i("DroidpilotTest", "completed samples=" + last[1] + " timeUs=" + last[0]);
    }
}
