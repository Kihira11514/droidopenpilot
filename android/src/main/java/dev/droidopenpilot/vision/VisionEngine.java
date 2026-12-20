package dev.droidopenpilot.vision;

import android.content.Context;
import android.media.Image;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns one camera session and a single in-flight inference. Never queue old frames. */
final class VisionEngine implements StereoCamera.Listener {
    interface Sink {
        void status(String text, boolean error);
        void frame(int[][] rgb, float[] output, Stats stats);
    }

    static final class Stats {
        final float cameraHz, modelHz, skewMs, latencyMs;
        final long frames;
        Stats(float camera, float model, float skew, float latency, long frames) {
            cameraHz = camera;
            modelHz = model;
            skewMs = skew;
            latencyMs = latency;
            this.frames = frames;
        }
    }

    private final Sink sink;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean(true);
    private final StereoCamera camera;
    private final Projection[] projections = new Projection[2];
    private final byte[] frame = new byte[Projection.FRAME * 2];
    private final int[][] rgb = new int[2][Projection.W * Projection.H];
    private volatile boolean stopped;
    private Supercombo model;
    private long previousNs, count;
    private float rate;
    private long lastInputNs;

    VisionEngine(Context context, Sink sink) {
        this.sink = sink;
        camera = new StereoCamera(context, this);
        sink.status("モデルを読み込み中", false);
        worker.execute(() -> {
            try {
                model = new Supercombo(context.getAssets());
                ui.post(() -> {
                    if (stopped) return;
                    sink.status("2つのカメラを同期中", false);
                    busy.set(false);
                    camera.start();
                });
            } catch (Exception | LinkageError e) {
                Log.e(StereoCamera.TAG, "Model init", e);
                error("モデル初期化エラー  " + e.getMessage());
            }
        });
    }

    private void pack(int i, Image image, StereoCamera.Lens lens) {
        if (projections[i] == null) {
            Size size = new Size(image.getWidth(), image.getHeight());
            projections[i] = new Projection(i == 1, size.getWidth(), size.getHeight(), lens.focal(size));
        }
        Image.Plane[] planes = image.getPlanes();
        for (int p = 0; p < 3; p++) {
            Image.Plane plane = planes[p];
            projections[i].pack(p, plane.getBuffer(), plane.getRowStride(), plane.getPixelStride(),
                    frame, i * Projection.FRAME);
        }
    }

    @Override public void pair(Image main, Image wide, StereoCamera.Lens[] lenses, float hz) {
        long stamp = main.getTimestamp();
        if (stopped || stamp - lastInputNs < 45_000_000 || !busy.compareAndSet(false, true)) return;
        lastInputNs = stamp;
        long start = SystemClock.elapsedRealtimeNanos();
        float skew = Math.abs(stamp - wide.getTimestamp()) / 1e6f;
        pack(0, main, lenses[0]);
        pack(1, wide, lenses[1]);
        synchronized (this) {
            if (!stopped) worker.execute(() -> infer(start, hz, skew));
        }
    }

    private void infer(long start, float hz, float skew) {
        try {
            float[] data = model.predict(frame);
            for (int i = 0; i < 2; i++) Projection.preview(frame, i * Projection.FRAME, rgb[i]);
            long end = SystemClock.elapsedRealtimeNanos();
            float elapsed = (end - start) / 1e6f;
            if (previousNs != 0) {
                float instant = 1e9f / (end - previousNs);
                rate = rate == 0 ? instant : rate * .9f + instant * .1f;
            }
            previousNs = end;
            Stats stats = new Stats(hz, rate, skew, elapsed, ++count);
            if (count == 1 || count % 20 == 0) {
                Log.i(StereoCamera.TAG, String.format(Locale.US,
                        "model frames=%d %.2f Hz latency=%.1f ms skew=%.2f ms finite=true", count, rate, elapsed, skew));
            }
            ui.post(() -> {
                if (!stopped) sink.frame(rgb, data, stats);
                busy.set(false);
            });
        } catch (Exception e) {
            Log.e(StereoCamera.TAG, "Prediction error", e);
            error("推論エラー  " + e.getMessage());
        }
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
        camera.close();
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
