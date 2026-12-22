package dev.droidopenpilot.vision;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.PowerManager;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.Locale;

public final class VisionActivity extends Activity implements VisionEngine.Sink {
    private static final int WHITE = 0xfff1f7f8, MINT = 0xff71f0ca, MUTED = 0xffadbbc3;
    private static final int FILL = -1;
    private RoadView primary, secondary;
    final DisplayMeter display=new DisplayMeter();
    private TextView displayRate;
    private long nextReadout;
    private TextView state, message, model, camera, timing, skew, cameraTitle, skewTitle, scores;
    private PandaUsb panda;
    private DiagnosticScreen external;
    private TextView legend;
    VisionSettings settings;
    private boolean showSimulation;
    boolean replaying() { return video!=null; }
    String optics() { return engine!=null ? engine.packer.details : "停止中"; }
    int received() { return signals.frames; }
    String vwStatus() {
        double unit=signals.unitFlag.at(android.os.SystemClock.elapsedRealtimeNanos(),5000);
        return Double.isFinite(unit) ? "  VW 表示単位 "+(unit==0 ? "km/h" : "mph") : "";
    }
    private final Signals signals = new Signals();
    volatile VisionEngine.Stats last;
    VisionEngine.Stats completed() {
        VisionEngine running=engine;
        return running==null ? null : running.latest;
    }
    private Uri video;
    private boolean filePaused, ended;
    private Button toggle, live;
    private boolean useWide;
    private TextView calibration;
    private String inputStatus;
    private volatile VisionEngine engine;
    private boolean resumed, paused, requested, wideFirst = true;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setDecorFitsSystemWindows(false);
        external = new DiagnosticScreen(this);
        buildUi();
        configure();
        WindowInsetsController controller = getWindow().getInsetsController();
        if (controller != null) {
            controller.hide(WindowInsets.Type.systemBars());
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private GradientDrawable panel(int color) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(10));
        return bg;
    }

    private TextView label(String title, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setTypeface(Typeface.create("sans-serif" + (bold ? "-medium" : ""), Typeface.NORMAL));
        return t;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private Button action(String title) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextColor(WHITE);
        button.setTextSize(13);
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setBackground(panel(0xff19303b));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(38));
        params.leftMargin = dp(8);
        button.setLayoutParams(params);
        return button;
    }

    private TextView metric(LinearLayout parent, String name) {
        LinearLayout r = row();
        TextView title = label(name, 12, MUTED, false);
        if (cameraTitle == null) cameraTitle = title;
        else if (skewTitle == null) skewTitle = title;
        r.addView(title, new LinearLayout.LayoutParams(0, FILL, 1));
        TextView value = label("—", 13, WHITE, true);
        r.addView(value);
        parent.addView(r, new LinearLayout.LayoutParams(FILL, 0, 1));
        return value;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(4), dp(18), dp(10));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets cut = insets.getInsets(WindowInsets.Type.displayCutout());
            v.setPadding(Math.max(dp(18), cut.left), dp(4), Math.max(dp(18), cut.right), dp(10));
            return insets;
        });
        LinearLayout top = row();
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.launcher);
        logo.setBackground(panel(0xff0b1b22));
        logo.setClipToOutline(true);
        top.addView(logo, dp(30), dp(30));
        top.addView(label("  Droidpilot", 19, WHITE, true));
        state = label("", 12, MINT, true);
        state.setMaxLines(2);
        state.setAutoSizeTextTypeUniformWithConfiguration(9,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        top.addView(state, new LinearLayout.LayoutParams(0, FILL, 1));
        live = action("カメラ");
        live.setId(R.id.camera);
        live.setOnClickListener(v -> {
            if (video == null && Build.MODEL.equals("M07")) useWide = !useWide;
            select(null);
        });
        top.addView(live);
        Button pick = action("動画");
        pick.setId(R.id.open_video);
        pick.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("video/*").addCategory(Intent.CATEGORY_OPENABLE), 2));
        top.addView(pick);
        Button usb = action("Panda");
        usb.setId(R.id.panda);
        panda = new PandaUsb(this,signals,usb);
        usb.setOnClickListener(v -> panda.inspect());
        top.addView(usb);
        Button diagnostics=action("車両");
        diagnostics.setId(R.id.diagnostics);
        diagnostics.setOnClickListener(v -> startActivity(new Intent(this,VehicleActivity.class)));
        top.addView(diagnostics);
        Button adjust=action("設定");
        adjust.setId(R.id.settings);
        adjust.setOnClickListener(v -> {
            settings=new VisionSettings(this);
            VisionSettings panel=settings;
            settings.dialog.setOnDismissListener(d -> {
                panel.dismiss();
                if (settings==panel) settings=null;
            });
            settings.dialog.show();
        });
        top.addView(adjust);
        root.addView(top, FILL, dp(48));

        LinearLayout body = row();
        FrameLayout viewer = new FrameLayout(this);
        primary = new RoadView(this);
        primary.setId(R.id.main_view);
        primary.setBackground(panel(0xff101b22));
        viewer.addView(primary, FILL, FILL);
        message = label("", 16, WHITE, false);
        message.setGravity(Gravity.CENTER);
        message.setPadding(dp(20), 0, dp(20), 0);
        viewer.addView(message, FILL, FILL);
        body.addView(viewer, new LinearLayout.LayoutParams(0, FILL, 1));
        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setPadding(dp(14), 0, 0, 0);
        secondary = new RoadView(this);
        secondary.setId(R.id.small_view);
        secondary.setBackground(panel(0xff101b22));
        secondary.setContentDescription("表示を入れ替える");
        secondary.setOnClickListener(v -> wideFirst = !wideFirst);
        side.addView(secondary, new LinearLayout.LayoutParams(FILL, 0, 4));
        camera = metric(side, "2眼同期");
        skew = metric(side, "撮影時刻差");
        model = metric(side, "推論");
        displayRate = metric(side, "描画");
        timing = metric(side, "入力＋処理");
        toggle = new Button(this);
        toggle.setId(R.id.toggle);
        toggle.setTextColor(WHITE);
        toggle.setTextSize(14);
        toggle.setBackground(panel(0xff233540));
        toggle.setOnClickListener(v -> {
            if (video != null && !ended && engine != null) {
                filePaused = !filePaused;
                engine.pauseFile(filePaused);
                toggle.setText(filePaused ? "再開" : "一時停止");
                state.setText(filePaused ? "    一時停止" : inputStatus);
            } else if (ended) {
                select(video);
            } else if (paused) {
                paused = false;
                requested = false;
                startIfReady();
            } else {
                paused = true;
                stop();
                status("カメラと推論を停止しました", false);
            }
        });
        side.addView(toggle, FILL, dp(48));
        body.addView(side, new LinearLayout.LayoutParams(0, FILL, .38f));
        root.addView(body, new LinearLayout.LayoutParams(FILL, 0, 1));
        LinearLayout foot = row();
        legend=label("●  予測進路    ",11,MINT,false);
        foot.addView(legend);
        scores = label("●  車線", 11, WHITE, false);
        foot.addView(scores, new LinearLayout.LayoutParams(0, FILL, 1));
        calibration = label("校正待ち  /  制御なし", 11, MUTED, false);
        calibration.setMaxLines(1);
        calibration.setAutoSizeTextTypeUniformWithConfiguration(8,11,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        foot.addView(calibration,new LinearLayout.LayoutParams(0,FILL,1.7f));
        calibration.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        root.addView(foot, FILL, dp(28));
        setContentView(root);
    }

    private void configure() {
        var prefs=getSharedPreferences("vision",0);
        primary.configure(prefs);
        secondary.configure(prefs);
        legend.setVisibility(prefs.getBoolean("plan",true) ? View.VISIBLE : View.GONE);
        scores.setVisibility(prefs.getBoolean("lanes",true) ? View.VISIBLE : View.INVISIBLE);
        showSimulation=prefs.getBoolean("simulation",true);
        external.enable(resumed && prefs.getBoolean("monitor",false));
        if (Build.DEVICE.equals("bramble")) {
            WindowManager.LayoutParams params=getWindow().getAttributes();
            boolean steady=prefs.getBoolean("steady",true);
            boolean sustained=getSystemService(PowerManager.class).isSustainedPerformanceModeSupported();
            if (sustained) getWindow().setSustainedPerformanceMode(steady);
            Log.i(StereoCamera.TAG,"steady="+steady+" sustainedPerformanceSupported="+sustained);
            params.screenBrightness=prefs.getBoolean("dim",true) ? (steady ? .065f : .20f)
                    : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            getWindow().setAttributes(params);
        }
    }

    void applySettings(android.content.SharedPreferences.Editor edit,boolean reload,boolean reset) {
        if (reload) stop();
        if (reset) for (String key:getSharedPreferences("vision",0).getAll().keySet())
            if (key.startsWith("mount.")) edit.remove(key);
        edit.apply();
        configure();
        if (reload && !paused) startIfReady();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (code == 2) select(data.getData());
        else if (code == VisionSettings.OPEN_LOG && settings!=null) settings.openLog(data.getData());
    }

    void select(Uri uri) {
        stop();
        video = uri;
        wideFirst = true;
        paused = requested = filePaused = ended = false;
        startIfReady();
    }

    @Override protected void onDestroy() {
        if (settings!=null) settings.dialog.dismiss();
        panda.close();
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        panda.resume();
        configure();
        startIfReady();
    }

    private void startIfReady() {
        if (!resumed || paused || engine != null) return;
        if (video == null && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!requested) {
                requested = true;
                requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
            } else {
                status("設定でカメラの使用を許可してください", true);
            }
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        filePaused = ended = false;
        live.setText(video == null && Build.MODEL.equals("M07") ? (useWide ? "標準へ" : "広角へ") : "カメラ");
        inputStatus = "    動画・単眼";
        calibration.setText("校正待ち  /  制御なし");
        last=null;
        display.reset();
        nextReadout=0;
        signals.select(Signals.Profile.parse(getSharedPreferences("vision",0).getString("profile","")));
        try {
            engine = new VisionEngine(getApplicationContext(), this, video, useWide, signals);
        } catch (OutOfMemoryError e) {
            status("メモリが不足しています。ほかのアプリを閉じて再開してください",true);
        } catch (RuntimeException | LinkageError e) {
            Log.e(StereoCamera.TAG,"Vision startup",e);
            status("入力を初期化できません。設定と権限を確認してください",true);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(code, permissions, result);
        if (code == 1) startIfReady();
        if (code==3) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED) {
                getSharedPreferences("vision",0).edit().putBoolean("gps",false).apply();
                Toast.makeText(this,"GNSS 車速はオフです",Toast.LENGTH_SHORT).show();
            }
            stop();
            startIfReady();
        }
    }

    private void stop() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (engine != null) engine.stop();
        engine = null;
        external.update(null);
        last=null;
        display.reset();
        primary.clear();
        secondary.clear();
    }

    @Override protected void onPause() {
        resumed = false;
        panda.pause();
        external.enable(false);
        stop();
        super.onPause();
    }

    @Override public void status(String text, boolean error) {
        if (error) { paused = true; stop(); }
        state.setTextColor(error ? 0xffffc181 : MUTED);
        state.setText(paused ? "     停止中" : "     起動中");
        calibration.setText(paused ? "停止中  /  制御なし" : "校正待ち  /  制御なし");
        message.setText(text);
        toggle.setText(paused ? "開始" : video == null ? "停止" : "一時停止");
        scores.setText("●  車線");
        cameraTitle.setText(video == null ? "カメラ" : "動画位置");
        skewTitle.setText(video == null ? "露光時刻差" : "動画長");
        model.setText("—");
        displayRate.setText("—");
        camera.setText("—");
        timing.setText("—");
        skew.setText("—");
    }

    @Override public void finished(long frames) {
        ended = true;
        engine = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        state.setText("    動画終了");
        toggle.setText("再解析");
        Log.i(StereoCamera.TAG, "Replay completed frames=" + frames);
    }

    private static String seconds(long us) {
        return us < 0 ? "—" : String.format(Locale.US, "%.2f s", us / 1e6);
    }

    private static int percent(float logit) {
        return (int)Math.round(100 / (1 + Math.exp(-logit)));
    }

    @Override public void frame(int[][] rgb, float[] output, VisionEngine.Stats stats) {
        last=stats;
        DisplayMeter.Frame pair=new DisplayMeter.Frame(stats);
        primary.update(rgb[wideFirst ? 1 : 0], wideFirst, output, true, pair);
        secondary.update(rgb[wideFirst ? 0 : 1], !wideFirst, output, false, pair);
        display.track(primary,pair);
        if (stats.frames == 1) {
            message.setText("");
            String source = video != null ? "動画・単眼" : stats.mono ? (useWide ? "広角・単眼" : "単眼ライブ") : StereoCamera.BEAM ? "背面ステレオ" : "2眼ライブ";
            inputStatus = getString(R.string.input_backend, source, stats.gpu ? "GPU + CPU" : "CPU")
                    + "\n   " + stats.network.title;
            state.setText(inputStatus);
            state.setTextColor(MINT);
            if (video == null) cameraTitle.setText(stats.mono ? "カメラ" : "2眼同期");
        }
        // Keep both bitmaps and overlays current. Text does not need layout at 20 Hz.
        if (stats.completedNs<nextReadout) return;
        nextReadout=stats.completedNs+200_000_000L;
        displayRate.setText(display.hz()==0 ? "…" : String.format(Locale.US,"%.1f Hz",display.hz()));
        external.update(stats);
        String sim=showSimulation && stats.simulation!=null ?
                String.format(Locale.US,"  模擬前輪 %+.2f°",stats.simulation.wheel()) : "";
        String speed=video==null ? "  "+stats.speedSource : "";
        calibration.setText(stats.angles.label()+speed+sim+"  /  制御なし");
        scores.setText(getString(R.string.lane_scores, percent(output[531]), percent(output[533])));
        if (video != null) {
            camera.setText(seconds(stats.timeUs));
            skew.setText(seconds(stats.durationUs));
        } else {
            camera.setText(stats.cameraHz == 0 ? "…" : String.format(Locale.US, "%.1f Hz", stats.cameraHz));
            skewTitle.setText(Float.isFinite(stats.mainRowMs+stats.wideRowMs) ? "中央露光差" : stats.physicalTime ? "露光時刻差" : "時刻差");
            skew.setText(stats.mono ? "—" : String.format(Locale.US, "%.2f ms", stats.skewMs));
        }
        if (stats.thermal >= PowerManager.THERMAL_STATUS_SEVERE) {
            calibration.setText("高温・処理速度を制限中  /  制御なし");
        }
        model.setText(stats.modelHz == 0 ? "…" : String.format(Locale.US, "%.1f Hz", stats.modelHz));
        timing.setText(Float.isFinite(stats.inputMs) ?
                String.format(Locale.US, "%.0f + %.0f ms", stats.inputMs,stats.latencyMs) :
                String.format(Locale.US, "%.0f ms",stats.latencyMs));
    }
}
