package dev.droidopenpilot.vision;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.*;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** One logical rear camera, with an explicit physical id on each output. */
final class StereoCamera {
    static final String TAG = "Droidpilot";
    static final long SKEW_NS = 16_000_000;
    interface Listener {
        // Called on camera thread. The images are valid only until the method returns.
        void pair(Image main, Image wide, Lens[] lenses, float hz);
        void error(String message);
    }

    static final class Lens {
        final String id;
        final float mm;
        final SizeF sensor;
        final List<Size> sizes;

        Lens(String id, float mm, SizeF sensor, Size[] sizes) {
            this.id = id;
            this.mm = mm;
            this.sensor = sensor;
            this.sizes = Arrays.asList(sizes);
        }

        float focal(Size size) {
            return mm * Math.max(size.getWidth() / sensor.getWidth(), size.getHeight() / sensor.getHeight());
        }

        float ratio() { return mm / sensor.getWidth(); }
    }

    private final Listener listener;
    private final boolean preferWide;
    private final CameraManager manager;
    private final HandlerThread thread = new HandlerThread("physical-cameras", android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final Handler handler;
    private final ImageReader[] readers = new ImageReader[2];
    private final List<ArrayDeque<Image>> pending = List.of(new ArrayDeque<>(), new ArrayDeque<>());
    private final int[] received = new int[2];
    private CameraDevice device;
    private CameraCaptureSession session;
    private Lens[] lenses;
    private float zoom = 1f;
    private Range<Integer> frameRate;
    private volatile boolean closed;
    private boolean opening;
    private long lastPairMs, rateStartMs;
    private int count;
    private float hz;

    StereoCamera(Context context, Listener listener, boolean preferWide) {
        this.preferWide = preferWide;
        this.listener = listener;
        manager = context.getSystemService(CameraManager.class);
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    private String select() throws CameraAccessException {
        Lens single = null, widest = null;
        Log.i(TAG, "advertised concurrent sets=" + manager.getConcurrentCameraIds());
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics logical = manager.getCameraCharacteristics(id);
            if (!Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(
                    logical.get(CameraCharacteristics.LENS_FACING))) continue;
            List<Lens> choices = new ArrayList<>();
            Lens rear = readLens(id, logical);
            if (rear != null && (widest == null || rear.ratio() < widest.ratio())) widest = rear;
            if (rear != null && (single == null || Math.abs(rear.ratio() - .76) < Math.abs(single.ratio() - .76))) {
                single = rear;
            }
            for (String physical : logical.getPhysicalCameraIds()) {
                Lens lens = readLens(physical, manager.getCameraCharacteristics(physical));
                if (lens != null) choices.add(lens);
            }
            if (choices.size() < 2) continue;
            // Main ~ 70 degrees horizontally. Compare fields of view, not focal lengths in mm.
            Lens main = choices.stream().min(Comparator.comparingDouble(l -> Math.abs(l.ratio() - .76))).get();
            Lens wide = choices.stream().min(Comparator.comparingDouble(Lens::ratio)).get();
            if (wide.ratio() >= .9f * main.ratio()) continue;
            lenses = new Lens[]{main, wide};
            // At 1x the Pixel 4a 5G HAL crops physical id 3 to the main lens FoV.
            Range<Float> range = logical.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
            if (range != null) zoom = range.getLower();
            Range<Integer>[] fps = logical.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            if (fps != null) {
                for (Range<Integer> r : fps) if (r.getLower() == 30 && r.getUpper() == 30) frameRate = r;
            }
            return id;
        }
        if (preferWide) single = widest;
        if (single == null) throw new IllegalStateException("背面カメラが使用できません");
        Range<Integer>[] fps = manager.getCameraCharacteristics(single.id).get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (fps != null) for (Range<Integer> r : fps) if (r.getLower() == 30 && r.getUpper() == 30) frameRate = r;
        lenses = new Lens[]{single};
        return single.id;
    }

    private static Lens readLens(String id, CameraCharacteristics c) {
        float[] mm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        SizeF sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map == null ? null : map.getOutputSizes(ImageFormat.YUV_420_888);
        if (mm == null || mm.length == 0 || sensor == null || sizes == null
                || !Integer.valueOf(90).equals(c.get(CameraCharacteristics.SENSOR_ORIENTATION))) return null;
        return new Lens(id, mm[0], sensor, sizes);
    }

    @SuppressLint("MissingPermission") // Requested in the activity before start.
    void start() {
        handler.post(() -> {
            if (closed) return;
            try {
                String id = select();
                Size size = List.of(new Size(1280,720), new Size(960,720), new Size(640,480))
                        .stream().filter(s -> lenses[0].sizes.contains(s) && (lenses.length == 1 || lenses[1].sizes.contains(s)))
                        .findFirst().orElseThrow(() -> new IllegalStateException("共通のYUV解像度がありません"));
                Log.i(TAG, "logical=" + id + " main=" + lenses[0].id + "/" + lenses[0].mm
                        + (lenses.length == 1 ? " mono" : " wide=" + lenses[1].id + "/" + lenses[1].mm)
                        + " size=" + size);
                for (int i = 0; i < lenses.length; i++) {
                    final int index = i;
                    readers[i] = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 6);
                    readers[i].setOnImageAvailableListener(r -> onImage(index, r), handler);
                }
                manager.openCamera(id, callback, handler);
                opening = true;
                lastPairMs = rateStartMs = SystemClock.elapsedRealtime();
                handler.postDelayed(this::watchdog, 5000);
            } catch (CameraAccessException | RuntimeException e) {
                fail("カメラを開けません", e);
            }
        });
    }

    private final CameraDevice.StateCallback callback = new CameraDevice.StateCallback() {
        @Override public void onOpened(CameraDevice d) {
            opening = false;
            if (closed) { d.close(); thread.quitSafely(); return; }
            device = d;
            try {
                List<OutputConfiguration> configs = new ArrayList<>();
                for (int i = 0; i < lenses.length; i++) {
                    OutputConfiguration output = new OutputConfiguration(readers[i].getSurface());
                    if (lenses.length == 2) output.setPhysicalCameraId(lenses[i].id);
                    configs.add(output);
                }
                device.createCaptureSession(new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                        configs, handler::post, configured));
            } catch (CameraAccessException | RuntimeException e) {
                fail("2眼セッションを作成できません", e);
            }
        }
        @Override public void onDisconnected(CameraDevice d) { lost(d, "カメラが切断されました"); }
        @Override public void onError(CameraDevice d, int code) { lost(d, "Camera error " + code); }

        private void lost(CameraDevice d, String message) {
            opening = false;
            d.close();
            if (closed) thread.quitSafely();
            else fail(message, null);
        }
    };

    private final CameraCaptureSession.StateCallback configured = new CameraCaptureSession.StateCallback() {
        @Override public void onConfigured(CameraCaptureSession s) {
            if (closed) { s.close(); return; }
            session = s;
            try {
                CaptureRequest.Builder b = device.createCaptureRequest(
                        android.os.Build.DEVICE.equals("bramble") ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW);
                for (ImageReader r : readers) if (r != null) b.addTarget(r.getSurface());
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
                if (frameRate != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, frameRate);
                Log.i(TAG, "requested zoom=" + zoom + " fps=" + frameRate);
                b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
                session.setRepeatingRequest(b.build(), new CameraCaptureSession.CaptureCallback() {
                    private int captures;
                    @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult result) {
                        if (++captures != 1 && captures != 60) return;
                        result.getPhysicalCameraResults().forEach((id, info) -> Log.i(TAG,
                                "physical=" + id + " focal=" + info.get(CaptureResult.LENS_FOCAL_LENGTH)
                                        + " crop=" + info.get(CaptureResult.SCALER_CROP_REGION)));
                    }
                }, handler);
            } catch (CameraAccessException | RuntimeException e) {
                fail("同時撮影を開始できません", e);
            }
        }
        @Override public void onConfigureFailed(CameraCaptureSession s) {
            s.close();
            fail("この機種では2眼出力が拒否されました", null);
        }
    };

    private void watchdog() {
        if (closed) return;
        if (SystemClock.elapsedRealtime() - lastPairMs > 4000) {
            fail("同期フレームなし  " + received[0] + " / " + received[1], null);
        } else {
            handler.postDelayed(this::watchdog, 1000);
        }
    }

    private void onImage(int i, ImageReader reader) {
        if (closed) return;
        try {
            Image next = reader.acquireNextImage();
            if (next == null) return;
            received[i]++;
            ArrayDeque<Image> incoming = pending.get(i);
            incoming.addLast(next);
            // The two physical streams can arrive in bursts even when their timestamps agree.
            if (incoming.size() > 3) incoming.removeFirst().close();
            boolean mono = lenses.length == 1;
            ArrayDeque<Image> main = pending.get(0), wide = pending.get(1);
            while (!main.isEmpty() && (mono || !wide.isEmpty())) {
                long skew = mono ? 0 : main.getFirst().getTimestamp() - wide.getFirst().getTimestamp();
                if (Math.abs(skew) > SKEW_NS) {
                    (skew < 0 ? main : wide).removeFirst().close();
                    continue;
                }
                try (Image a = main.removeFirst(); Image b = mono ? null : wide.removeFirst()) {
                    deliver(a, b, skew, mono);
                }
            }
        } catch (RuntimeException e) {
            fail("フレーム取得エラー", e);
        }
    }

    private void deliver(Image main, Image wide, long skew, boolean mono) {
        lastPairMs = SystemClock.elapsedRealtime();
        count++;
        if (lastPairMs - rateStartMs >= 2000) {
            hz = count * 1000f / (lastPairMs - rateStartMs);
            Log.i(TAG, String.format(Locale.US, mono ? "mono=%.1f Hz main=%d" : "pairs=%.1f Hz main=%d wide=%d skew=%.2f ms",
                    hz, received[0], received[1], skew / 1e6));
            rateStartMs = lastPairMs;
            count = 0;
        }
        listener.pair(main, wide, lenses, hz);
    }

    private void fail(String message, Exception e) {
        if (closed) return;
        Log.e(TAG, message, e);
        listener.error(message + (e == null ? "" : "  " + e.getMessage()));
        close();
    }

    synchronized void close() {
        if (closed) return;
        closed = true;
        handler.post(() -> {
            if (session != null) session.close();
            if (device != null) device.close();
            for (int i = 0; i < 2; i++) {
                while (!pending.get(i).isEmpty()) pending.get(i).removeFirst().close();
                if (readers[i] != null) readers[i].close();
            }
            // onOpened must be able to close a camera even after a fast onPause.
            if (!opening) thread.quitSafely();
        });
    }
}
