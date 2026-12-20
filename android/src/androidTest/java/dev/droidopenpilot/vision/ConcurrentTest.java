package dev.droidopenpilot.vision;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.*;
import android.media.ImageReader;
import android.os.*;
import android.util.Log;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Opt-in public Camera2 inventory and independent rear-pair check. No images are stored. */
public class ConcurrentTest {
    @Test public void cameraInventory() throws Exception {
        assumeTrue("1".equals(InstrumentationRegistry.getArguments().getString("concurrent")));
        var manager=InstrumentationRegistry.getInstrumentation().getTargetContext().getSystemService(CameraManager.class);
        Set<String> ids=new LinkedHashSet<>(Arrays.asList(manager.getCameraIdList()));
        StringBuilder msg=new StringBuilder("visible="+ids+" concurrent="+manager.getConcurrentCameraIds()+"\n");
        // The X4100 lists a rear stereo pair in the camera service. Query public API metadata only.
        if ("X4100".equals(Build.MODEL) || "A015".equals(Build.MODEL)) ids.addAll(List.of("2","3"));
        for (String id:ids) {
            try {
                var c=manager.getCameraCharacteristics(id);
                msg.append(id).append(" facing=").append(c.get(CameraCharacteristics.LENS_FACING))
                        .append(" physical=").append(c.getPhysicalCameraIds())
                        .append(" lenses=").append(Arrays.toString(c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)))
                        .append(" caps=").append(Arrays.toString(c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES))).append("\n");
            } catch (IllegalArgumentException | CameraAccessException | SecurityException denied) {
                msg.append(id).append(" unavailable ").append(denied.getClass().getSimpleName()).append("\n");
            }
        }
        Bundle result=new Bundle();
        result.putString("stream",msg.toString());
        InstrumentationRegistry.getInstrumentation().sendStatus(0,result);
    }

    @SuppressLint("MissingPermission")
    @Test public void probe() throws Exception {
        assumeTrue("M07".equals(Build.MODEL));
        assumeTrue("1".equals(InstrumentationRegistry.getArguments().getString("concurrent")));
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        var manager=context.getSystemService(CameraManager.class);
        boolean reverse="1".equals(InstrumentationRegistry.getArguments().getString("reverse"));
        String[] ids=reverse ? new String[]{"2","0"} : new String[]{"0","2"};
        for (String id:ids) assertEquals((Integer)CameraCharacteristics.LENS_FACING_BACK,
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING));
        Log.i("DroidpilotTest","advertised="+manager.getConcurrentCameraIds());
        HandlerThread thread=new HandlerThread("pair-probe");
        thread.start();
        Handler handler=new Handler(thread.getLooper());
        CameraDevice[] devices=new CameraDevice[2];
        ImageReader[] outputs=new ImageReader[2];
        long[] stamps=new long[2];
        int[] counts=new int[2];
        List<String> results=new CopyOnWriteArrayList<>();
        CountDownLatch done=new CountDownLatch(1);
        try (ActivityScenario<VisionActivity> scene=ActivityScenario.launch(VisionActivity.class)) {
            scene.onActivity(a -> a.findViewById(R.id.toggle).performClick());
            SystemClock.sleep(1500);
            List<CountDownLatch> opened=List.of(new CountDownLatch(1),new CountDownLatch(1));
            for (int i=0;i<2;i++) {
                int k=i;
                try {
                    manager.openCamera(ids[i],new CameraDevice.StateCallback() {
                        private void failed(CameraDevice d,String reason) {
                            results.add(ids[k]+" "+reason);
                            d.close(); opened.get(k).countDown(); done.countDown();
                        }
                        public void onOpened(CameraDevice d) { devices[k]=d; opened.get(k).countDown(); }
                        public void onDisconnected(CameraDevice d) { failed(d,"disconnected"); }
                        public void onError(CameraDevice d,int error) { failed(d,"error="+error); }
                    },handler);
                } catch (CameraAccessException e) { results.add(ids[k]+" reason="+e.getReason()); break; }
                assertTrue(opened.get(k).await(6,TimeUnit.SECONDS));
                if (!results.isEmpty()) break;
            }
            if (results.isEmpty()) for (int i=0;i<2;i++) {
                int k=i;
                ImageReader reader=outputs[i]=ImageReader.newInstance(640,480,ImageFormat.YUV_420_888,3);
                reader.setOnImageAvailableListener(r -> {
                    try (var image=r.acquireLatestImage()) {
                        if (image==null) return;
                        stamps[k]=image.getTimestamp(); counts[k]++;
                        if (counts[0]>=15 && counts[1]>=15 && Math.abs(stamps[0]-stamps[1])<60_000_000) {
                            results.add("simultaneous"); done.countDown();
                        }
                    }
                },handler);
                devices[k].createCaptureSession(List.of(reader.getSurface()),new CameraCaptureSession.StateCallback() {
                    public void onConfigured(CameraCaptureSession session) {
                        try {
                            var b=devices[k].createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                            b.addTarget(reader.getSurface());
                            session.setRepeatingRequest(b.build(),null,handler);
                        } catch (CameraAccessException | RuntimeException e) { results.add(e.toString()); done.countDown(); }
                    }
                    public void onConfigureFailed(CameraCaptureSession session) { results.add("rejected "+ids[k]); done.countDown(); }
                },handler);
            }
            if (results.isEmpty()) assertTrue(done.await(6,TimeUnit.SECONDS));
            var report=new Bundle();
            report.putString("stream","rear "+Arrays.toString(ids)+" "+results+" frames="+Arrays.toString(counts)+"\n");
            InstrumentationRegistry.getInstrumentation().sendStatus(0,report);
        } finally {
            for (var device:devices) if (device!=null) device.close();
            thread.quitSafely();
            thread.join(2000);
            for (var output:outputs) if (output!=null) output.close();
        }
    }
}
