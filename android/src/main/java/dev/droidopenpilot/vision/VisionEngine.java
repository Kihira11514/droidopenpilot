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
        final long frames, timeUs, durationUs, completedNs, stampNs;
        final float packMs, imageMs, queueMs, headMs, mainRowMs, wideRowMs;
        final boolean mono, gpu, physicalTime;
        final int thermal;
        final Alignment.Angles angles;
        final RoadProjection recording;
        final boolean sourcePreview;
        Stats(Frame f, float rate, float latency, long frames, boolean gpu, Alignment.Angles angles, double height,
              Network network, SteeringSimulation.Sample simulation, long completedNs) {
            this.completedNs=completedNs;
            recording=f.recording;
            sourcePreview=f.sourcePreview;
            stampNs=f.stamp;
            mainRowMs=f.mainRowMs; wideRowMs=f.wideRowMs;
            boolean split=gpu && f.time<0;
            packMs=f.time<0 ? (f.packed-f.start)/1e6f : Float.NaN;
            imageMs=split ? (f.encoded-f.packed)/1e6f : Float.NaN;
            queueMs=split ? (f.begun-f.encoded)/1e6f : Float.NaN;
            headMs=split ? (completedNs-f.begun)/1e6f : Float.NaN;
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
        final float[] output=new float[2580];
        final FloatBuffer features;
        Frame(Network network) {
            features=ByteBuffer.allocateDirect(network.channels()*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        long start, packed, encoded, begun, stamp, time = -1, duration = -1;
        float hz, skew, inputMs=Float.NaN, mainRowMs=Float.NaN, wideRowMs=Float.NaN;
        double gyro=Double.NaN, acceleration=Double.NaN, vehicleYaw=Double.NaN, speed=Double.NaN, steer=Double.NaN;
        String source="録画";
        boolean mono, physicalTime, sourcePreview;
        RoadProjection recording;
        double mountHeight;
        int thermal;
    }

    volatile Stats latest;
    private final Sink sink;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService head = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
        if (StereoCamera.PIXEL) Pixels.preferPerformanceCores();
        r.run();
    }, "planner"));
    private final ArrayBlockingQueue<Frame> free = new ArrayBlockingQueue<>(3);
    private final StereoCamera camera;
    final FramePacker packer;
    private final Motion motion;
    private final SteeringSimulation simulator;
    private final boolean sourcePreview;
    private final Signals signals;
    final Network network;
    private volatile boolean stopped, paused;
    // Rapid surface recreation or model switching must not keep two native networks resident.
    private static final Semaphore MODEL_SLOT = new Semaphore(1,true);
    private boolean ownsSlot;  // worker only
    private Supercombo model;
    private long count, nextNs, windowNs, windowCount;
    private long originNs;
    private float rate;
    private volatile int dropped;
    private final PowerManager power;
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
        network = Network.selected(prefs.getString("network",""));
        sourcePreview=video!=null && prefs.getBoolean("sourcePreview",true);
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
                    VideoOptics.Lens preset=VideoOptics.Lens.selected(prefs.getString("videoLens",""));
                    packer.configureVideo(VideoFrames.probe(context,video,() -> !stopped,preset));
                    if (stopped) return;
                    for (int i=0;i<(model.encoder!=null ? 3 : 1);i++) free.add(new Frame(network));
                    VideoFrames.read(context, video, () -> !stopped, this::replay);
                    // The last two frames may still be on the recurrent head or UI thread.
                    head.execute(() -> ui.post(() -> {
                        if (!stopped) {
                            sink.finished(count);
                            stop();
                        }
                    }));
                } else {
                    // At most one in the encoder and one on the head/UI. During a stall
                    // drop incoming live pairs before touching either recurrent history.
                    for (int i = 0; i < (model.encoder != null ? 2 : 1); i++) free.add(new Frame(network));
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
        // Pace from media timestamps, including after a pause. No fast-forwarding or
        // repeating a previous inference to reach a target rate on a slower device.
        long mediaNs=TimeUnit.MICROSECONDS.toNanos(timeUs);
        while (!stopped) {
            if (paused) { originNs=0; Thread.sleep(30); continue; }
            long now=SystemClock.elapsedRealtimeNanos();
            if (originNs==0 || now-(originNs+mediaNs)>100_000_000L) originNs=now-mediaNs;
            long wait=originNs+mediaNs-now;
            if (wait<=0) break;
            TimeUnit.NANOSECONDS.sleep(Math.min(wait,20_000_000L));
        }
        if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) Thread.sleep(100);
        Frame f=null;
        while (!stopped && f==null) f=free.poll(40,TimeUnit.MILLISECONDS);
        if (stopped || f==null) return;
        f.start = SystemClock.elapsedRealtimeNanos();
        f.thermal = thermal;
        f.mono = true;
        f.time = timeUs;
        f.duration = durationUs;
        packer.video(image,f.pair);
        f.mountHeight=packer.height();
        f.recording=packer.viewport();
        f.sourcePreview=sourcePreview;
        if (sourcePreview) f.rgb[1]=FramePacker.sourcePreview(image,f.recording,f.rgb[1]);
        f.packed=SystemClock.elapsedRealtimeNanos();
        encode(f);
    }

    @Override public void pair(Image main, Image wide, StereoCamera.Lens[] lenses, float hz, long stamp, long skew, boolean physicalTime, long mainDelay, long wideDelay) {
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
        // Phase the grid between two adjacent captures. A sample landing right on
        // the 50 ms boundary otherwise slips a full camera period for tiny jitter.
        if (nextNs == 0 || stamp - nextNs >= 250_000_000L) nextNs = stamp - 8_333_333L;
        else nextNs = Math.max(nextNs, stamp - 50_000_000L);
        f.thermal = level;
        nextNs += interval;
        f.start = SystemClock.elapsedRealtimeNanos();
        f.mono = wide == null;
        f.inputMs = lenses[0].realtime ? (f.start-stamp)/1e6f : Float.NaN;
        f.speed = f.gyro = f.acceleration = f.vehicleYaw = f.steer = Double.NaN;
        f.source = "時刻不明";
        f.mainRowMs=mainDelay>=0 ? mainDelay/1e6f : Float.NaN;
        f.wideRowMs=wideDelay>=0 ? wideDelay/1e6f : Float.NaN;
        if (lenses[0].realtime) {
            // Keep latency anchored to the first row's exposure midpoint, comparable
            // to earlier runs. Align sensor samples to the center of the active crop.
            stamp+=Math.max(0,mainDelay);
            f.gyro=signals.gyro.at(stamp,80);
            f.acceleration=signals.acceleration.at(stamp,80);
            f.steer=signals.steering.at(stamp,250);
            f.vehicleYaw=signals.yawRate.at(stamp,100);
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
        f.mountHeight=packer.height();
        f.packed = SystemClock.elapsedRealtimeNanos();
        synchronized (this) {
            if (!stopped) worker.execute(() -> encode(f));
        }
    }

    private void encode(Frame f) {
        if (stopped) return;
        try {
            if (model.encoder == null) {
                display(f, model.predict(f.pair,f.output));
            } else {
                model.encoder.encode(f.pair, f.features);
                f.encoded = SystemClock.elapsedRealtimeNanos();
                head.execute(() -> {
                    if (stopped) return;
                    try {
                        f.begun = SystemClock.elapsedRealtimeNanos();
                        display(f, model.predictHead(f.features,f.output));
                    } catch (OutOfMemoryError e) { error("メモリ不足で進路推論を停止しました"); }
                    catch (Exception | LinkageError e) { error("進路推論エラー  " + e.getMessage()); }
                });
            }
        } catch (OutOfMemoryError e) { error("メモリ不足で画像推論を停止しました"); }
        catch (Exception | LinkageError e) { error("画像推論エラー  " + e.getMessage()); }
    }

    private void display(Frame f, float[] data) {
        Pixels.preview(f.pair,0,f.rgb[0]);
        if (!f.sourcePreview) Pixels.preview(f.pair,Projection.FRAME,f.rgb[1]);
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
            boolean stable = Signals.stable(f.gyro, f.acceleration, f.vehicleYaw);
            packer.alignment.observe(data, stable ? f.speed : Double.NaN);
        }
        boolean replay = f.time >= 0;
        SteeringSimulation.Sample shadow = simulator.step(data, network.usesPlan(),
                replay ? f.time : f.stamp / 1000, replay ? data[887] : f.speed);
        Stats stats = new Stats(f, rate, (end - f.start) / 1e6f, count, model.accelerated(), packer.alignment.get(), f.mountHeight, network, shadow, end);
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
        ui.post(() -> {
            try {
                if (!stopped) sink.frame(f.rgb, data, stats);
            } catch (OutOfMemoryError e) {
                error("メモリ不足で表示を停止しました");
            } finally {
                free.add(f);
            }
        });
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
