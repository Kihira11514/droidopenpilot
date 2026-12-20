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
    private TextView state, message, model, camera, timing, skew, cameraTitle, skewTitle, scores;
    private PandaUsb panda;
    private Uri video;
    private boolean filePaused, ended;
    private Button toggle, live;
    private boolean useWide;
    private TextView calibration;
    private String inputStatus;
    private VisionEngine engine;
    private boolean resumed, paused, requested, wideFirst = true;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setDecorFitsSystemWindows(false);
        panda = new PandaUsb(this);
        buildUi();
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
        top.addView(state, new LinearLayout.LayoutParams(0, FILL, 1));
        live = action("カメラ");
        live.setId(R.id.camera);
        live.setOnClickListener(v -> {
            if (video == null && Build.MODEL.equals("M07")) useWide = !useWide;
            select(null);
        });
        top.addView(live);
        Button pick = action("動画を開く");
        pick.setId(R.id.open_video);
        pick.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("video/*").addCategory(Intent.CATEGORY_OPENABLE), 2));
        top.addView(pick);
        Button usb = action("Panda");
        usb.setId(R.id.panda);
        usb.setOnClickListener(v -> panda.inspect());
        top.addView(usb);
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
        timing = metric(side, "処理時間");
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
        foot.addView(label("●  推定進路    ", 11, MINT, false));
        scores = label("●  車線", 11, WHITE, false);
        foot.addView(scores, new LinearLayout.LayoutParams(0, FILL, 1));
        calibration = label("校正待ち  /  制御なし", 11, MUTED, false);
        foot.addView(calibration);
        root.addView(foot, FILL, dp(28));
        setContentView(root);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == 2 && result == RESULT_OK && data != null && data.getData() != null) select(data.getData());
    }

    void select(Uri uri) {
        stop();
        video = uri;
        wideFirst = true;
        paused = requested = filePaused = ended = false;
        startIfReady();
    }

    @Override protected void onDestroy() {
        panda.close();
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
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
        engine = new VisionEngine(getApplicationContext(), this, video, useWide);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(code, permissions, result);
        if (code == 1) startIfReady();
    }

    private void stop() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (engine != null) engine.stop();
        engine = null;
        primary.clear();
        secondary.clear();
    }

    @Override protected void onPause() {
        resumed = false;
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
        skewTitle.setText(video == null ? "撮影時刻差" : "動画長");
        model.setText("—");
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
        primary.update(rgb[wideFirst ? 1 : 0], wideFirst, output, true, stats.mono);
        secondary.update(rgb[wideFirst ? 0 : 1], !wideFirst, output, false, stats.mono);
        if (stats.frames == 1) {
            message.setText("");
            String source = video != null ? "動画・単眼" : stats.mono ? (useWide ? "広角・単眼" : "単眼ライブ") : "2眼ライブ";
            inputStatus = getString(R.string.input_backend, source, stats.gpu ? "GPU" : "CPU");
            state.setText(inputStatus);
            state.setTextColor(MINT);
            if (video == null) cameraTitle.setText(stats.mono ? "カメラ" : "2眼同期");
        }
        if (stats.frames % 4 != 1) return;
        calibration.setText(stats.angles.valid ? String.format(Locale.US, "自動補正  左右 %+.1f°  上下 %+.1f°  /  制御なし",
                Math.toDegrees(stats.angles.yaw), Math.toDegrees(stats.angles.pitch)) : "直進映像で自動補正  /  制御なし");
        scores.setText(getString(R.string.lane_scores, percent(output[531]), percent(output[533])));
        if (video != null) {
            camera.setText(seconds(stats.timeUs));
            skew.setText(seconds(stats.durationUs));
        } else {
            camera.setText(stats.cameraHz == 0 ? "…" : String.format(Locale.US, "%.1f Hz", stats.cameraHz));
            skew.setText(stats.mono ? "—" : String.format(Locale.US, "%.2f ms", stats.skewMs));
        }
        if (stats.thermal >= PowerManager.THERMAL_STATUS_SEVERE) {
            calibration.setText("高温・処理速度を制限中  /  制御なし");
        } else if (VisionEngine.reducedPreview(stats.thermal) && video == null) {
            calibration.setText("発熱・画面更新を半減中  /  制御なし");
        }
        model.setText(stats.modelHz == 0 ? "…" : String.format(Locale.US, "%.1f Hz", stats.modelHz));
        timing.setText(String.format(Locale.US, "%.0f ms", stats.latencyMs));
    }
}
