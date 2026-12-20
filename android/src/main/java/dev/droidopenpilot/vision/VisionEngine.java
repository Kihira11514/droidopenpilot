package dev.droidopenpilot.vision;

import android.content.Context;
import android.media.Image;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A bounded pipeline. The encoder and recurrent head each consume frames in image timestamp order. */
final class VisionEngine implements StereoCamera.Listener {
    interface Sink {
        void status(String text, boolean error);
        void frame(int[][] rgb, float[] output, Stats stats);
        void finished(long frames);
    }

    static final class Stats {
        final float cameraHz, modelHz, skewMs, latencyMs;
        final long frames, timeUs, durationUs;
        final boolean mono, gpu;
        final int thermal;
        final Alignment.Angles angles;
        Stats(Frame f, float rate, float latency, long frames, boolean gpu, Alignment.Angles angles) {
            thermal = f.thermal;
            cameraHz = f.hz;
            modelHz = rate;
            skewMs = f.skew;
            latencyMs = latency;
            this.frames = frames;
            mono = f.mono;
            timeUs = f.time;
            durationUs = f.duration;
            this.gpu = gpu;
            this.angles = angles;
        }
    }

    private static final class Frame {
        final byte[] pair = new byte[2 * Projection.FRAME];
        final int[][] rgb = new int[2][Projection.W * Projection.H];
        final FloatBuffer features = ByteBuffer.allocateDirect(512*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        long start, packed, encoded, begun, stamp, time = -1, duration = -1;
        float hz, skew;
        boolean mono;
        int thermal;
    }

    private final Sink sink;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService head = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
        if (android.os.Build.DEVICE.equals("bramble")) Pixels.preferPerformanceCores();
        r.run();
    }, "planner"));
    private final ArrayBlockingQueue<Frame> free = new ArrayBlockingQueue<>(3);
    private final StereoCamera camera;
    private final FramePacker packer = new FramePacker();
    private volatile boolean stopped, paused;
    private Supercombo model;
    private long count, nextNs, windowNs, windowCount;
    private float rate;
    private volatile int dropped;
    private final PowerManager power;
    private static final int REDUCE_PREVIEW_AT = android.os.Build.DEVICE.equals("bramble")
            ? PowerManager.THERMAL_STATUS_LIGHT : PowerManager.THERMAL_STATUS_MODERATE;
    private volatile int thermal;
    private final PowerManager.OnThermalStatusChangedListener temperature = value -> {
        thermal = value;
        Log.i(StereoCamera.TAG, "thermal=" + value);
        if (value >= PowerManager.THERMAL_STATUS_CRITICAL) error("高温のため停止しました。端末を冷ましてください");
    };

    VisionEngine(Context context, Sink sink, Uri video, boolean preferWide) {
        this.sink = sink;
        power = context.getSystemService(PowerManager.class);
        thermal = power.getCurrentThermalStatus();
        power.addThermalStatusListener(temperature);
        camera = video == null ? new StereoCamera(context, this, preferWide) : null;
        sink.status("openpilot 1.0 を読み込み中", false);
        worker.execute(() -> {
            try {
                model = Supercombo.open(context.getAssets());
                if (stopped) return;
                if (video != null) {
                    free.add(new Frame());
                    VideoFrames.read(context, video, () -> !stopped, this::replay);
                    ui.post(() -> {
                        if (!stopped) {
                            sink.finished(count);
                            stop();
                        }
                    });
                } else {
                    for (int i = 0; i < (model.encoder != null ? 3 : 1); i++) free.add(new Frame());
                    ui.post(() -> {
                        if (stopped) return;
                        sink.status("カメラを起動中", false);
                        camera.start();
                    });
                }
            } catch (Exception | LinkageError e) {
                Log.e(StereoCamera.TAG, "Input error", e);
                error("入力エラー  " + e.getMessage());
            }
        });
    }

    void pauseFile(boolean pause) { paused = pause; }

    private void replay(Image image, long timeUs, long durationUs) throws Exception {
        while (paused && !stopped) Thread.sleep(40);
        if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) Thread.sleep(100);
        if (stopped) return;
        Frame f = free.take();
        f.start = SystemClock.elapsedRealtimeNanos();
        f.thermal = thermal;
        f.mono = true;
        f.time = timeUs;
        f.duration = durationUs;
        packer.video(image);
        System.arraycopy(packer.bytes, 0, f.pair, 0, f.pair.length);
        CountDownLatch displayed = new CountDownLatch(1);
        display(f, model.predict(f.pair), displayed);
        displayed.await();
    }

    @Override public void pair(Image main, Image wide, StereoCamera.Lens[] lenses, float hz) {
        long stamp = main.getTimestamp();
        if (stopped || stamp < nextNs) return;
        Frame f = free.poll();
        if (f == null) { dropped++; return; }
        f.stamp = stamp;
        // Anchor to a 20 Hz grid. A minimum gap of 45 ms would discard every other 30 Hz input.
        if (nextNs == 0 || stamp - nextNs >= 120_000_000) nextNs = stamp;
        f.thermal = thermal;
        nextNs += f.thermal >= PowerManager.THERMAL_STATUS_SEVERE ? 100_000_000 : 50_000_000;
        f.start = SystemClock.elapsedRealtimeNanos();
        f.mono = wide == null;
        f.skew = wide == null ? 0 : Math.abs(stamp - wide.getTimestamp()) / 1e6f;
        f.hz = hz;
        packer.camera(main, wide, lenses);
        System.arraycopy(packer.bytes, 0, f.pair, 0, f.pair.length);
        f.packed = SystemClock.elapsedRealtimeNanos();
        synchronized (this) {
            if (!stopped) worker.execute(() -> encode(f));
        }
    }

    private void encode(Frame f) {
        if (stopped) return;
        try {
            if (model.encoder == null) {
                display(f, model.predict(f.pair), null);
            } else {
                model.encoder.encode(f.pair, f.features);
                f.encoded = SystemClock.elapsedRealtimeNanos();
                head.execute(() -> {
                    if (stopped) return;
                    try {
                        f.begun = SystemClock.elapsedRealtimeNanos();
                        display(f, model.predictHead(f.features), null);
                    } catch (Exception e) { error("進路推論エラー  " + e.getMessage()); }
                });
            }
        } catch (Exception e) { error("画像推論エラー  " + e.getMessage()); }
    }

    private void display(Frame f, float[] data, CountDownLatch displayed) {
        boolean render = f.time >= 0 || f.thermal < REDUCE_PREVIEW_AT || count % 2 == 0;
        if (render) for (int i = 0; i < 2; i++) Pixels.preview(f.pair, i * Projection.FRAME, f.rgb[i]);
        long end = SystemClock.elapsedRealtimeNanos();
        count++;
        if (windowNs == 0 || end - windowNs >= 2_000_000_000L) {
            if (windowNs != 0) rate = (count - windowCount) * 1e9f / (end - windowNs);
            windowCount = count;
            windowNs = end;
        }
        packer.alignment.observe(data, f.time < 0 ? f.pair : null);
        Stats stats = new Stats(f, rate, (end - f.start) / 1e6f, count, model.encoder != null, packer.alignment.get());
        if (count == 1 || count % 20 == 0) {
            if (model.encoder != null && f.stamp != 0) Log.i(StereoCamera.TAG, String.format(Locale.US,
                    "timing in=%.1f pack=%.1f image=%.1f wait=%.1f head=%.1f missed=%d",
                    (f.start-f.stamp)/1e6, (f.packed-f.start)/1e6, (f.encoded-f.packed)/1e6, (f.begun-f.encoded)/1e6,
                    (end-f.begun)/1e6, dropped));
            Log.i(StereoCamera.TAG, String.format(Locale.US,
                    "model frames=%d %.2f Hz latency=%.1f ms mono=%b skew=%.2f ms videoUs=%d gpu=%b",
                    count, rate, stats.latencyMs, f.mono, f.skew, f.time, stats.gpu));
        }
        if (!render) {
            free.add(f);
            return;
        }
        ui.post(() -> {
            try {
                if (!stopped) sink.frame(f.rgb, data, stats);
            } finally {
                free.add(f);
                if (displayed != null) displayed.countDown();
            }
        });
    }

    static boolean reducedPreview(int thermal) { return thermal >= REDUCE_PREVIEW_AT; }

    @Override public void error(String message) {
        ui.post(() -> {
            if (stopped) return;
            stop();
            sink.status(message, true);
        });
    }

    synchronized void stop() {
        if (stopped) return;
        stopped = true;
        power.removeThermalStatusListener(temperature);
        if (camera != null) camera.close();
        // Finish submitted GPU work, drain the head, then close the delegate on its owning thread.
        worker.execute(() -> {
            head.execute(() -> {
                worker.execute(() -> {
                    try {
                        if (model != null) model.close();
                    } catch (Exception e) { Log.w(StereoCamera.TAG, "Session close", e); }
                });
                worker.shutdown();
            });
            head.shutdown();
        });
    }
}
