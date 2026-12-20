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
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** A bounded pipeline. The encoder and recurrent head each consume frames in image timestamp order. */
final class VisionEngine implements StereoCamera.Listener {
    interface Sink {
        void status(String text, boolean error);
        void frame(int[][] rgb, float[] output, Stats stats);
        void finished(long frames);
    }

    static final class Stats {
        final float cameraHz, modelHz, skewMs, latencyMs, inputMs;
        final double gyro, acceleration, ego, steer, height;
        final String speedSource;
        final SteeringSimulation.Sample simulation;
        final Network network;
        final long frames, timeUs, durationUs, completedNs;
        final boolean mono, gpu, physicalTime;
        final int thermal;
        final Alignment.Angles angles;
        Stats(Frame f, float rate, float latency, long frames, boolean gpu, Alignment.Angles angles, double height,
              Network network, SteeringSimulation.Sample simulation, long completedNs) {
            this.completedNs=completedNs;
            this.network=network;
            this.simulation=simulation;
            inputMs=f.inputMs;
            gyro=f.gyro; acceleration=f.acceleration; ego=f.speed; steer=f.steer;
            speedSource=f.source;
            this.height=height;
            thermal = f.thermal;
            cameraHz = f.hz;
            modelHz = rate;
            skewMs = f.skew;
            latencyMs = latency;
            this.frames = frames;
            mono = f.mono;
            physicalTime=f.physicalTime;
            timeUs = f.time;
            durationUs = f.duration;
            this.gpu = gpu;
            this.angles = angles;
        }
    }

    private static final class Frame {
        final byte[] pair = new byte[2 * Projection.FRAME];
        final int[][] rgb = new int[2][Projection.W * Projection.H];
        final FloatBuffer features;
        Frame(Network network) {
            features=ByteBuffer.allocateDirect(network.channels()*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        long start, packed, encoded, begun, stamp, time = -1, duration = -1;
        float hz, skew, inputMs=Float.NaN;
        double gyro=Double.NaN, acceleration=Double.NaN, speed=Double.NaN, steer=Double.NaN;
        String source="録画";
        boolean mono, physicalTime;
        int thermal;
    }

    volatile Stats latest;
    private final boolean steady;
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
    final FramePacker packer;
    private final Motion motion;
    private final SteeringSimulation simulator;
    private final Signals signals;
    final Network network;
    private static final boolean BRAMBLE = android.os.Build.DEVICE.equals("bramble");
    private volatile boolean stopped, paused;
    // Rapid surface recreation or model switching must not keep two native networks resident.
    private static final Semaphore MODEL_SLOT = new Semaphore(1,true);
    private boolean ownsSlot;  // worker only
    private Supercombo model;
    private long count, nextNs, windowNs, windowCount;
    private float rate;
    private volatile int dropped;
    private final PowerManager power;
    private static final int REDUCE_PREVIEW_AT = PowerManager.THERMAL_STATUS_MODERATE;
    private volatile int thermal;
    private final ThermalPacing pacing = new ThermalPacing();
    private final PowerManager.OnThermalStatusChangedListener temperature = this::temperatureChanged;
    private void temperatureChanged(int value) {
        pacing.update(value,SystemClock.elapsedRealtime());
        thermal = value;
        if (camera != null) camera.reduceRate(value>=PowerManager.THERMAL_STATUS_SEVERE);
        Log.i(StereoCamera.TAG, "thermal=" + value);
        if (value >= PowerManager.THERMAL_STATUS_CRITICAL) error("高温のため停止しました。端末を冷ましてください");
    }

    VisionEngine(Context context, Sink sink, Uri video, boolean preferWide, Signals signals) {
        this.sink = sink;
        this.signals = signals;
        android.content.SharedPreferences prefs = context.getSharedPreferences("vision",0);
        steady=BRAMBLE && prefs.getBoolean("steady",true);
        network = Network.selected(prefs.getString("network",""));
        simulator=new SteeringSimulation(prefs.getFloat("wheelbase",2.7f));
        String key = "mount." + network.name() + "." + preferWide
                + (StereoCamera.BEAM && prefs.getBoolean("beam",true) ? ".stereo" : "");
        Alignment alignment = video != null ? new Alignment() : new Alignment(prefs.getString(key,null),
                value -> {
                    synchronized (VisionEngine.this) {
                        if (!stopped) prefs.edit().putString(key,value).apply();
                    }
                });
        packer = new FramePacker(alignment, video == null ? prefs.getFloat("height",0) : 0);
        power = context.getSystemService(PowerManager.class);
        thermal = power.getCurrentThermalStatus();
        camera = video == null ? new StereoCamera(context, this, preferWide) : null;
        Motion started = null;
        try {
            started = video == null ? new Motion(context,signals) : null;
            motion = started;
            power.addThermalStatusListener(temperature);
        } catch (RuntimeException | OutOfMemoryError e) {
            if (camera != null) camera.close();
            if (started != null) started.close();
            throw e;
        }
        temperatureChanged(thermal);
        sink.status(network.title + " を読み込み中", false);
        worker.execute(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
                while (!stopped && !ownsSlot) ownsSlot = MODEL_SLOT.tryAcquire(50, TimeUnit.MILLISECONDS);
                if (stopped || thermal >= PowerManager.THERMAL_STATUS_CRITICAL) return;
                model = Supercombo.open(context.getAssets(), network);
                Log.i(StereoCamera.TAG, "loaded=" + network.title);
                if (stopped) return;
                if (video != null) {
                    free.add(new Frame(network));
                    VideoFrames.read(context, video, () -> !stopped, this::replay);
                    ui.post(() -> {
                        if (!stopped) {
                            sink.finished(count);
                            stop();
                        }
                    });
                } else {
                    for (int i = 0; i < (model.encoder != null ? 3 : 1); i++) free.add(new Frame(network));
                    ui.post(() -> {
                        if (stopped) return;
                        sink.status("カメラを起動中", false);
                        camera.start();
                    });
                }
            } catch (OutOfMemoryError e) {
                error("メモリ不足で停止しました。ほかのアプリを閉じて再開してください");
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
        packer.video(image,f.pair);
        CountDownLatch displayed = new CountDownLatch(1);
        display(f, model.predict(f.pair), displayed);
        displayed.await();
    }

    @Override public void pair(Image main, Image wide, StereoCamera.Lens[] lenses, float hz, long stamp, long skew, boolean physicalTime) {
        if (stopped || stamp < nextNs) return;
        int level = thermal;
        long interval = pacing.interval(level,SystemClock.elapsedRealtime());
        if (interval == 0) return;
        Frame f = free.poll();
        if (f == null) { dropped++; return; }
        f.stamp = stamp;
        // Anchor to a 20 Hz grid. A minimum gap of 45 ms would discard every other 30 Hz input.
        // Keep at most one interval of phase error. Do not permanently shift the grid
        // for a single late pair or run a burst after a camera pause.
        if (nextNs == 0 || stamp - nextNs >= 250_000_000L) nextNs = stamp;
        else nextNs = Math.max(nextNs, stamp - 50_000_000L);
        f.thermal = level;
        nextNs += interval;
        f.start = SystemClock.elapsedRealtimeNanos();
        f.mono = wide == null;
        f.inputMs = lenses[0].realtime ? (f.start-stamp)/1e6f : Float.NaN;
        f.speed = f.gyro = f.acceleration = f.steer = Double.NaN;
        f.source = "時刻不明";
        if (lenses[0].realtime) {
            f.gyro=signals.gyro.at(stamp,80);
            f.acceleration=signals.acceleration.at(stamp,80);
            f.steer=signals.steering.at(stamp,250);
            double gps=signals.gnss.at(stamp,1500), can=signals.can.at(stamp,250);
            f.source = "車速待ち";
            if (Double.isFinite(can) && Double.isFinite(gps) && Math.abs(can-gps)>3) {
                f.source = "車速不一致";
            } else if (Double.isFinite(can)) {
                f.speed=can;
                f.source="CAN";
            } else if (Double.isFinite(gps)) {
                f.speed=gps;
                f.source="GNSS";
            }
        }
        f.skew = Math.abs(skew) / 1e6f;
        f.physicalTime=physicalTime;
        f.hz = hz;
        packer.camera(main,wide,lenses,f.pair);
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
                    } catch (OutOfMemoryError e) { error("メモリ不足で進路推論を停止しました"); }
                    catch (Exception | LinkageError e) { error("進路推論エラー  " + e.getMessage()); }
                });
            }
        } catch (OutOfMemoryError e) { error("メモリ不足で画像推論を停止しました"); }
        catch (Exception | LinkageError e) { error("画像推論エラー  " + e.getMessage()); }
    }

    private int previewInterval(int level) {
        if (steady) return 10;
        if (BRAMBLE) return level >= PowerManager.THERMAL_STATUS_MODERATE ? 4 : 2;
        return reducedPreview(level) ? 2 : 1;
    }

    private void display(Frame f, float[] data, CountDownLatch displayed) {
        boolean render = f.time >= 0 || count % previewInterval(f.thermal) == 0;
        if (render) for (int i = 0; i < 2; i++) Pixels.preview(f.pair, i * Projection.FRAME, f.rgb[i]);
        long end = SystemClock.elapsedRealtimeNanos();
        count++;
        if (windowNs == 0 || end - windowNs >= 2_000_000_000L) {
            if (windowNs != 0) rate = (count - windowCount) * 1e9f / (end - windowNs);
            windowCount = count;
            windowNs = end;
        }
        if (f.time >= 0) packer.alignment.observe(data, (byte[])null);
        else {
            // Independent vehicle speed is mandatory in live mode, including during bootstrap.
            boolean stable = !(Math.abs(f.gyro) > Math.toRadians(2) || Math.abs(f.acceleration-9.81)>2);
            packer.alignment.observe(data, stable ? f.speed : Double.NaN);
        }
        boolean replay = f.time >= 0;
        SteeringSimulation.Sample shadow = simulator.step(data, network.usesPlan(),
                replay ? f.time : f.stamp / 1000, replay ? data[887] : f.speed);
        Stats stats = new Stats(f, rate, (end - f.start) / 1e6f, count, model.encoder != null, packer.alignment.get(), packer.height(), network, shadow, end);
        latest=stats;
        if (count == 1 || count % 20 == 0) {
            if (f.time < 0) Log.i(StereoCamera.TAG,String.format(Locale.US,
                    "sensor frame=%d physical=%b input=%.2f total=%.2f imu=%b speed=%s thermal=%d calibrated=%d t=%d",
                    count,f.physicalTime,f.inputMs,f.inputMs+stats.latencyMs,Double.isFinite(f.gyro)&&Double.isFinite(f.acceleration),
                    f.source,thermal,stats.angles.percent,end));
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
            } catch (OutOfMemoryError e) {
                error("メモリ不足で表示を停止しました");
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
        try { power.removeThermalStatusListener(temperature); }
        catch (RuntimeException e) { Log.w(StereoCamera.TAG,"Thermal listener close",e); }
        if (camera != null) camera.close();
        if (motion != null) motion.close();
        // No new camera work can enter. Drain the GPU queue, then all submitted head work.
        // Close on the encoder's own thread, including when startup or the decoder failed.
        worker.execute(() -> {
            head.shutdown();
            boolean interrupted=false;
            while (!head.isTerminated()) {
                try { head.awaitTermination(1,TimeUnit.SECONDS); }
                catch (InterruptedException e) { interrupted=true; }
            }
            try {
                if (model != null) model.close();
            } catch (Exception | LinkageError e) {
                Log.w(StereoCamera.TAG, "Session close", e);
            } finally {
                model=null;
                free.clear();
                if (ownsSlot) {
                    ownsSlot=false;
                    MODEL_SLOT.release();
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
        });
        worker.shutdown();
    }
}
