package dev.droidopenpilot.vision;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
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
    static final boolean BEAM = "X4100".equals(android.os.Build.MODEL);
    static final String TAG = "Droidpilot";
    static final long SKEW_NS = 17_500_000;
    // Camera2 may stamp both buffers with the logical capture time in APPROXIMATE mode.
    private final ExposureClock exposures = new ExposureClock();
    interface Listener {
        // Called on camera thread. The images are valid only until the method returns.
        void pair(Image main, Image wide, Lens[] lenses, float hz, long stamp, long skew, boolean physicalTime, long mainDelay, long wideDelay);
        void error(String message);
    }

    static final class Lens {
        final String id;
        final float mm;
        final SizeF sensor;
        final List<Size> sizes;

        final float[] k, distortion, rotation, translation;
        private float[] currentK;
        final Integer reference;
        final boolean realtime;
        final Rect active;
        Rect crop;
        boolean halCorrected;
        int revision;

        Lens(String id, float mm, SizeF sensor, Size[] sizes, CameraCharacteristics c) {
            k = c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION);
            currentK = k;
            distortion = c.get(CameraCharacteristics.LENS_DISTORTION);
            rotation = c.get(CameraCharacteristics.LENS_POSE_ROTATION);
            translation = c.get(CameraCharacteristics.LENS_POSE_TRANSLATION);
            reference = c.get(CameraCharacteristics.LENS_POSE_REFERENCE);
            realtime = Integer.valueOf(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME)
                    .equals(c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE));
            Rect array = c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE);
            if (array==null) array=c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            active = array==null ? null : new Rect(0,0,array.width(),array.height());
            crop = active;
            this.id = id;
            this.mm = mm;
            this.sensor = sensor;
            this.sizes = Arrays.asList(sizes);
        }

        float focal(Size size) {
            return mm * Math.max(size.getWidth() / sensor.getWidth(), size.getHeight() / sensor.getHeight());
        }

        float ratio() { return mm / sensor.getWidth(); }

        // Keep just the crop and correction flags for each request, not the camera result
        // or its native buffers. The closest exposure can belong to a different request.
        private final long[] stamps = new long[16];
        private final Rect[] crops = new Rect[16];
        private final boolean[] corrected = new boolean[16];
        private final float[][] measuredK = new float[16][];
        private final long[] centerDelays = new long[16];
        private int slot;

        void capture(long logical, CaptureResult result) {
            stamps[slot] = logical;
            crops[slot] = result.get(CaptureResult.SCALER_CROP_REGION);
            Rect area=crops[slot]!=null ? crops[slot] : active;
            centerDelays[slot]=area==null || active==null ? -1 : ExposureClock.middleDelay(
                    result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW),area.top,area.height(),active.height());
            measuredK[slot]=result.get(CaptureResult.LENS_INTRINSIC_CALIBRATION);
            Integer mode = result.get(CaptureResult.DISTORTION_CORRECTION_MODE);
            corrected[slot] = mode != null && mode != CaptureResult.DISTORTION_CORRECTION_MODE_OFF;
            slot = (slot+1)%stamps.length;
        }

        long delay(long stamp) {
            for (int i=0;i<stamps.length;i++) if (stamps[i]==stamp) return centerDelays[i];
            return -1;
        }

        void match(long stamp) {
            int i = 0;
            while (i < stamps.length && stamps[i] != stamp) i++;
            if (i == stamps.length) return;
            if (active!=null) {
                float[] next=Optics.selectIntrinsics(k,currentK,measuredK[i],active.width(),active.height());
                if (next!=currentK) { currentK=next; revision++; }
            }
            Rect rect = crops[i];
            // Small crop jitter from the HAL must not trigger full map regeneration every frame.
            if (rect != null && active != null && active.contains(rect) &&
                    (Math.abs(rect.left-crop.left)>4 || Math.abs(rect.top-crop.top)>4 ||
                    Math.abs(rect.right-crop.right)>4 || Math.abs(rect.bottom-crop.bottom)>4)) {
                crop = new Rect(rect);
                revision++;
            }
            if (corrected[i] != halCorrected) { halCorrected = corrected[i]; revision++; }
        }

        Optics optics(Size size, Lens main, double height) {
            boolean common = this != main && reference != null && reference.equals(main.reference)
                    && reference != CameraCharacteristics.LENS_POSE_REFERENCE_UNDEFINED;
            Rect r = crop == null ? new Rect() : crop;
            Optics camera = Optics.create(size.getWidth(),size.getHeight(),r.left,r.top,r.width(),r.height(),
                    focal(size),currentK,halCorrected ? null : distortion,common ? main.rotation : null,
                    rotation,main.translation,translation,height);
            return BEAM && "0".equals(main.id) && "2".equals(id) ? camera.beamBaseline() : camera;
        }
    }

    private final Listener listener;
    private final boolean preferWide, lowPower, beamPair, fastCapture;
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
    private Range<Integer> frameRate, coolRate;
    private Range<Integer> standardRate;
    private int lateResults;
    private CaptureRequest.Builder request;
    private CameraCaptureSession.CaptureCallback resultCallback;
    private boolean hot;
    private long maxSkew = SKEW_NS;

    private final Runnable coolDown = () -> switchRate(true);
    private final Runnable recover = () -> switchRate(false);

    void reduceRate(boolean reduced) {
        // HAL restarts incur hundreds of milliseconds of delay. A fluctuating thermal
        // sensor must not reconfigure the cameras on every event. Inference is capped
        // immediately in VisionEngine, independently of these camera stream changes.
        handler.post(() -> {
            if (closed) return;
            handler.removeCallbacks(reduced ? recover : coolDown);
            Runnable change=reduced ? coolDown : recover;
            if (hot!=reduced && !handler.hasCallbacks(change))
                handler.postDelayed(change,reduced ? 3000 : 10000);
        });
    }

    private void switchRate(boolean reduced) {
        if (closed || reduced==hot) return;
        hot=reduced;
        if (coolRate!=null && resultCallback!=null) {
            try { repeat(); }
            catch (CameraAccessException | RuntimeException e) { fail("撮影レート変更エラー",e); }
        }
    }

    private void repeat() throws CameraAccessException {
        Range<Integer> fps=hot && coolRate!=null ? coolRate : frameRate;
        if (fps!=null) {
            request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,fps);
            maxSkew=500_000_000L/fps.getUpper()+850_000L;
        }
        Log.i(TAG,"requested zoom="+zoom+" fps="+fps);
        session.setRepeatingRequest(request.build(),resultCallback,handler);
    }
    private volatile boolean closed;
    private boolean opening, distortionOff;
    private static final boolean BRAMBLE = android.os.Build.DEVICE.equals("bramble");
    static final boolean PIXEL = BRAMBLE || "bluejay".equals(android.os.Build.DEVICE);
    private long lastPairMs, rateStartMs;
    private int count;
    private float hz;

    StereoCamera(Context context, Listener listener, boolean preferWide) {
        this.preferWide = preferWide;
        beamPair = BEAM && context.getSharedPreferences("vision",0).getBoolean("beam",true);
        fastCapture = PIXEL && context.getSharedPreferences("vision",0).getBoolean("fastCapture",true);
        lowPower = context.getSharedPreferences("vision",0).getBoolean("light",true);
        this.listener = listener;
        manager = context.getSystemService(CameraManager.class);
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    private boolean selectBeam() {
        // On Beam Pro getCameraIdList() omits the Camera2 stereo device. Check the logical
        // camera and its physical back lenses on each open, including after firmware updates.
        if (!beamPair) return false;
        try {
            var logical=manager.getCameraCharacteristics("3");
            if (!logical.getPhysicalCameraIds().containsAll(List.of("0","2"))) return false;
            var a=manager.getCameraCharacteristics("0");
            var b=manager.getCameraCharacteristics("2");
            for (var c:List.of(logical,a,b)) {
                if (!Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(c.get(CameraCharacteristics.LENS_FACING))) return false;
                int[] capabilities=c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
                if (capabilities==null) return false;
                for (int cap:capabilities) if (cap==CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_SYSTEM_CAMERA) return false;
            }
            Lens primary=readLens("0",a), other=readLens("2",b);
            if (primary==null || other==null) return false;
            var ranges=logical.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            if (ranges!=null) for (var range:ranges) {
                if (range.getLower()==30 && range.getUpper()==30) frameRate=range;
                if (range.getLower()==15 && range.getUpper()==15) coolRate=range;
            }
            lenses=new Lens[]{primary,other};
            return true;
        } catch (CameraAccessException | IllegalArgumentException | SecurityException e) {
            Log.w(TAG, "Beam Pro rear pair unavailable",e);
            return false;
        }
    }

    private String select() throws CameraAccessException {
        if (selectBeam()) return "3";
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
                for (Range<Integer> r : fps) if (r.getLower() == 30 && r.getUpper() == 30) standardRate = frameRate = r;
                for (Range<Integer> r : fps) {
                    if (fastCapture && standardRate!=null && r.getLower()==60 && r.getUpper()==60) frameRate=r;
                    if (BRAMBLE && lowPower && !fastCapture && r.getLower()==24 && r.getUpper()==24) frameRate=r;
                    if (r.getLower()==15 && r.getUpper()==15) coolRate=r;
                }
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
        return new Lens(id, mm[0], sensor, sizes, c);
    }

    @SuppressLint("MissingPermission") // Requested in the activity before start.
    void start() {
        handler.post(() -> {
            if (closed) return;
            try {
                String id = select();
                int[] modes = manager.getCameraCharacteristics(id).get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES);
                if (modes != null) for (int mode : modes) distortionOff |= mode == CaptureRequest.DISTORTION_CORRECTION_MODE_OFF;
                Size size = (BRAMBLE ? (lowPower ? List.of(new Size(640,480),new Size(1024,768),new Size(1280,720))
                        : List.of(new Size(1024,768),new Size(1280,720),new Size(640,480)))
                        : List.of(new Size(1280,720),new Size(960,720),new Size(640,480)))
                        .stream().filter(s -> lenses[0].sizes.contains(s) && (lenses.length == 1 || lenses[1].sizes.contains(s)))
                        .findFirst().orElseThrow(() -> new IllegalStateException("共通のYUV解像度がありません"));
                Log.i(TAG, "logical=" + id + " main=" + lenses[0].id + "/" + lenses[0].mm
                        + (lenses.length == 1 ? " mono" : " wide=" + lenses[1].id + "/" + lenses[1].mm)
                        + " size=" + size);
                for (int i = 0; i < lenses.length; i++) {
                    final int index = i;
                    readers[i] = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 5);
                    readers[i].setOnImageAvailableListener(r -> onImage(index, r), handler);
                }
                manager.openCamera(id, callback, handler);
                opening = true;
                lastPairMs = rateStartMs = SystemClock.elapsedRealtime();
                handler.postDelayed(this::watchdog, 5000);
            } catch (OutOfMemoryError e) {
                fail("メモリ不足でカメラを停止しました", null);
            } catch (CameraAccessException | RuntimeException e) {
                fail("カメラを開けません", e);
            }
        });
    }

    private boolean retryStandard() {
        if (closed || standardRate==null || frameRate.getUpper()<=30 || device==null) return false;
        frameRate=standardRate;
        Log.w(TAG,"Retrying dual rear capture at 30 fps");
        configure(device);
        return true;
    }

    private void configure(CameraDevice d) {
        try {
            List<OutputConfiguration> configs = new ArrayList<>();
            for (int i = 0; i < lenses.length; i++) {
                OutputConfiguration output = new OutputConfiguration(readers[i].getSurface());
                if (lenses.length == 2) output.setPhysicalCameraId(lenses[i].id);
                configs.add(output);
            }
            var setup=new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                    configs, handler::post, configured);
            if (fastCapture && frameRate!=null) {
                var initial=d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                initial.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,frameRate);
                initial.set(CaptureRequest.CONTROL_ZOOM_RATIO,zoom);
                setup.setSessionParameters(initial.build());
            }
            device.createCaptureSession(setup);
        } catch (CameraAccessException | RuntimeException e) {
            if (!retryStandard()) fail("2眼セッションを作成できません", e);
        }
    }

    private final CameraDevice.StateCallback callback = new CameraDevice.StateCallback() {
        @Override public void onOpened(CameraDevice d) {
            opening = false;
            if (closed) { d.close(); thread.quitSafely(); return; }
            device = d;
            configure(d);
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
                CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                if (distortionOff && !BEAM) b.set(CaptureRequest.DISTORTION_CORRECTION_MODE, CaptureRequest.DISTORTION_CORRECTION_MODE_OFF);
                if (BRAMBLE || fastCapture) {
                    b.set(CaptureRequest.CONTROL_ENABLE_ZSL, false);
                    if (fastCapture) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF);
                    b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF);
                    b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
                }
                for (ImageReader r : readers) if (r != null) b.addTarget(r.getSurface());
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
                request=b;
                b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
                resultCallback=new CameraCaptureSession.CaptureCallback() {
                    private int captures;
                    @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult result) {
                        if (closed) return;
                        Long logical = result.get(CaptureResult.SENSOR_TIMESTAMP);
                        long first = 0, last = 0;
                        for (Lens lens : lenses) {
                            CaptureResult info = lenses.length == 1 ? result : result.getPhysicalCameraResults().get(lens.id);
                            if (info == null) continue;
                            if (logical != null) lens.capture(logical,info);
                            Long stamp = info.get(CaptureResult.SENSOR_TIMESTAMP);
                            Long exposure = info.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                            if (stamp == null || exposure == null) continue;
                            if (lens == lenses[0]) first = stamp + exposure / 2;
                            else last = stamp + exposure / 2;
                        }
                        if (logical != null && lenses.length == 2) {
                            exposures.put(logical,first,last);
                            try { drain(); }
                            catch (OutOfMemoryError e) { fail("メモリ不足で画像処理を停止しました",null); }
                            catch (RuntimeException ex) { fail("露光同期エラー", ex); }
                        }
                        if (++captures % 120 == 1 && first != 0 && last != 0)
                            Log.i(TAG,"exposureMidSkewUs=" + Math.abs(first-last)/1000);
                        if (captures != 1 && captures != 60) return;
                        result.getPhysicalCameraResults().forEach((id, info) -> Log.i(TAG,
                                "physical=" + id + " focal=" + info.get(CaptureResult.LENS_FOCAL_LENGTH)
                                        + " crop=" + info.get(CaptureResult.SCALER_CROP_REGION)));
                    }
                };
                repeat();
            } catch (CameraAccessException | RuntimeException e) {
                if (!retryStandard()) fail("同時撮影を開始できません", e);
            }
        }
        @Override public void onConfigureFailed(CameraCaptureSession s) {
            s.close();
            // Some OS revisions advertise 60 Hz but reject a pair at this rate.
            if (!retryStandard()) fail("この機種では2眼出力が拒否されました", null);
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
            Image next = reader.acquireLatestImage();
            if (next == null) return;
            received[i]++;
            ArrayDeque<Image> incoming = pending.get(i);
            incoming.addLast(next);
            // The two physical streams can arrive in bursts even when their timestamps agree.
            if (incoming.size() > 3) incoming.removeFirst().close();
            drain();
        } catch (OutOfMemoryError e) {
            fail("メモリ不足で画像処理を停止しました", null);
        } catch (RuntimeException e) {
            fail("フレーム取得エラー", e);
        }
    }

    private void drain() {
        boolean mono = lenses.length == 1;
        ArrayDeque<Image> main = pending.get(0), wide = pending.get(1);
        while (!main.isEmpty() && (mono || !wide.isEmpty())) {
            long a = main.getFirst().getTimestamp(), b = mono ? a : wide.getFirst().getTimestamp();
            long ta = exposures.get(a,0), tb = exposures.get(b,1);
            boolean known = !mono && ta!=0 && tb!=0;
            // Wait up to one frame for the slower capture-result callback.
            if (!mono && ExposureClock.awaitMetadata(ta,tb,main.size(),wide.size())) return;
            // Both Pixels provide physical exposure metadata. An overloaded HAL may
            // deliver two images before their results. Never pass equal logical stamps
            // off as simultaneous exposures, and do not backlog a third frame.
            if (PIXEL && !mono && !known) {
                if (ta==0) main.removeFirst().close();
                if (tb==0) wide.removeFirst().close();
                lateResults++;
                continue;
            }
            long mainDelay=known ? lenses[0].delay(a) : -1;
            long wideDelay=known ? lenses[1].delay(b) : -1;
            long skew = known ? ExposureClock.skew(ta,tb,mainDelay,wideDelay) : a-b;
            if (Math.abs(skew)>maxSkew) {
                (skew<0 ? main : wide).removeFirst().close();
                continue;
            }
            try (Image first = main.removeFirst(); Image second = mono ? null : wide.removeFirst()) {
                lenses[0].match(a);
                if (!mono) lenses[1].match(b);
                deliver(first,second,skew,mono,known,mainDelay,wideDelay);
            }
        }
    }

    private void deliver(Image main, Image wide, long skew, boolean mono, boolean known, long mainDelay, long wideDelay) {
        lastPairMs = SystemClock.elapsedRealtime();
        count++;
        if (lastPairMs - rateStartMs >= 2000) {
            hz = count * 1000f / (lastPairMs - rateStartMs);
            Log.i(TAG, String.format(Locale.US, mono ? "mono=%.1f Hz main=%d" : "pairs=%.1f Hz main=%d wide=%d skew=%.2f ms late=%d",
                    hz, received[0], received[1], skew / 1e6, lateResults));
            rateStartMs = lastPairMs;
            count = 0;
        }
        long stamp = known ? exposures.get(main.getTimestamp(),0) : main.getTimestamp();
        listener.pair(main,wide,lenses,hz,stamp,skew,known,mainDelay,wideDelay);
    }

    private void fail(String message, Exception e) {
        if (closed) return;
        Log.e(TAG, message, e);
        listener.error(message + (e == null ? "" : "  " + e.getMessage()));
        close();
    }

    private static void release(AutoCloseable resource) {
        if (resource == null) return;
        try { resource.close(); }
        catch (Exception e) { Log.w(TAG,"Camera resource close",e); }
    }

    synchronized void close() {
        if (closed) return;
        closed = true;
        handler.post(() -> {
            release(session);
            release(device);
            for (int i = 0; i < 2; i++) {
                while (!pending.get(i).isEmpty()) release(pending.get(i).removeFirst());
                release(readers[i]);
            }
            // onOpened must be able to close a camera even after a fast onPause.
            if (!opening) thread.quitSafely();
        });
    }
}
