package dev.droidopenpilot.vision;

import android.content.Context;
import android.media.Image;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Drop busy live pairs. File input instead waits for each 20 Hz sample, preserving model time. */
final class VisionEngine implements StereoCamera.Listener {
    interface Sink {
        void status(String text, boolean error);
        void frame(int[][] rgb, float[] output, Stats stats);
        void finished(long frames);
    }

    static final class Stats {
        final float cameraHz, modelHz, skewMs, latencyMs;
        final long frames, timeUs, durationUs;
        final boolean mono;
        Stats(float camera, float model, float skew, float latency, long frames, boolean mono, long time, long duration) {
            cameraHz = camera;
            modelHz = model;
            skewMs = skew;
            latencyMs = latency;
            this.frames = frames;
            this.mono = mono;
            timeUs = time;
            durationUs = duration;
        }
    }

    private final Sink sink;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean(true);
    private final StereoCamera camera;
    private final FramePacker packer = new FramePacker();
    private final int[][] rgb = new int[2][Projection.W * Projection.H];
    private volatile boolean stopped, paused;
    private Supercombo model;
    private long previousNs, count, lastInputNs;
    private float rate;

    VisionEngine(Context context, Sink sink, Uri video) {
        this.sink = sink;
        camera = video == null ? new StereoCamera(context, this) : null;
        sink.status("openpilot 1.0 を読み込み中", false);
        worker.execute(() -> {
            try {
                model = new Supercombo(context.getAssets());
                if (stopped) return;
                if (video != null) {
                    VideoFrames.read(context, video, () -> !stopped, this::replay);
                    ui.post(() -> {
                        if (!stopped) {
                            sink.finished(count);
                            stop();
                        }
                    });
                } else {
                    ui.post(() -> {
                        if (stopped) return;
                        sink.status("カメラを起動中", false);
                        busy.set(false);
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
        if (stopped) return;
        long start = SystemClock.elapsedRealtimeNanos();
        packer.video(image);
        infer(start, 0, 0, true, timeUs, durationUs);
    }

    @Override public void pair(Image main, Image wide, StereoCamera.Lens[] lenses, float hz) {
        long stamp = main.getTimestamp();
        if (stopped || stamp - lastInputNs < 45_000_000 || !busy.compareAndSet(false, true)) return;
        lastInputNs = stamp;
        long start = SystemClock.elapsedRealtimeNanos();
        float skew = wide == null ? 0 : Math.abs(stamp - wide.getTimestamp()) / 1e6f;
        packer.camera(main, wide, lenses);
        boolean mono = wide == null;
        synchronized (this) {
            if (!stopped) worker.execute(() -> {
                try {
                    infer(start, hz, skew, mono, -1, -1);
                } catch (Exception e) {
                    Log.e(StereoCamera.TAG, "Prediction error", e);
                    error("推論エラー  " + e.getMessage());
                }
            });
        }
    }

    private void infer(long start, float hz, float skew, boolean mono, long timeUs, long durationUs) throws Exception {
        float[] data = model.predict(packer.bytes);
        for (int i = 0; i < 2; i++) Projection.preview(packer.bytes, i * Projection.FRAME, rgb[i]);
        long end = SystemClock.elapsedRealtimeNanos();
        float elapsed = (end - start) / 1e6f;
        if (previousNs != 0) {
            float instant = 1e9f / (end - previousNs);
            rate = rate == 0 ? instant : rate * .9f + instant * .1f;
        }
        previousNs = end;
        Stats stats = new Stats(hz, rate, skew, elapsed, ++count, mono, timeUs, durationUs);
        if (count == 1 || count % 20 == 0) {
            Log.i(StereoCamera.TAG, String.format(Locale.US,
                    "model frames=%d %.2f Hz latency=%.1f ms mono=%b skew=%.2f ms videoUs=%d",
                    count, rate, elapsed, mono, skew, timeUs));
        }
        // Both bitmap buffers belong to the worker again only after UI setPixels.
        CountDownLatch displayed = new CountDownLatch(1);
        ui.post(() -> {
            try {
                if (!stopped) sink.frame(rgb, data, stats);
            } finally {
                busy.set(false);
                displayed.countDown();
            }
        });
        if (timeUs >= 0) displayed.await();
    }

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
        if (camera != null) camera.close();
        worker.execute(() -> {
            try {
                if (model != null) model.close();
            } catch (Exception e) {
                Log.w(StereoCamera.TAG, "Session close", e);
            }
        });
        worker.shutdown();
    }
}
