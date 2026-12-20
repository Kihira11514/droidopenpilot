package dev.droidopenpilot.vision;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.Locale;

public final class VisionActivity extends Activity implements VisionEngine.Sink {
    private static final int WHITE = 0xfff1f7f8, MINT = 0xff71f0ca, MUTED = 0xffadbbc3;
    private static final int FILL = -1;
    private RoadView primary, secondary;
    private TextView state, message, model, camera, timing, skew;
    private Button toggle;
    private VisionEngine engine;
    private boolean resumed, paused, requested, wideFirst = true;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setDecorFitsSystemWindows(false);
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

    private TextView metric(LinearLayout parent, String name) {
        LinearLayout r = row();
        r.addView(label(name, 12, MUTED, false), new LinearLayout.LayoutParams(0, FILL, 1));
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
        top.addView(label(Build.MODEL + "     /     観測専用・車両制御なし", 12, MUTED, false));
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
        side.addView(secondary, new LinearLayout.LayoutParams(FILL, 0, 5));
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
            if (paused) {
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
        foot.addView(label("●  車線     /     未校正", 11, WHITE, false), new LinearLayout.LayoutParams(0, FILL, 1));
        foot.addView(label("小画面をタップして切替", 11, MUTED, false));
        root.addView(foot, FILL, dp(28));
        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        startIfReady();
    }

    private void startIfReady() {
        if (!resumed || paused || engine != null) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!requested) {
                requested = true;
                requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
            } else {
                status("設定でカメラの使用を許可してください", true);
            }
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        engine = new VisionEngine(getApplicationContext(), this);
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
        message.setText(text);
        toggle.setText(paused ? "開始" : "停止");
        model.setText("—");
        camera.setText("—");
        timing.setText("—");
        skew.setText("—");
    }

    @Override public void frame(int[][] rgb, float[] output, VisionEngine.Stats stats) {
        primary.update(rgb[wideFirst ? 1 : 0], wideFirst, output, true);
        secondary.update(rgb[wideFirst ? 0 : 1], !wideFirst, output, false);
        if (stats.frames == 1) {
            message.setText("");
            state.setText("     ●  2眼ライブ");
            state.setTextColor(MINT);
        }
        if (stats.frames % 4 == 1) {
            camera.setText(stats.cameraHz == 0 ? "…" : String.format(Locale.US, "%.1f Hz", stats.cameraHz));
            skew.setText(String.format(Locale.US, "%.2f ms", stats.skewMs));
            model.setText(stats.modelHz == 0 ? "…" : String.format(Locale.US, "%.1f Hz", stats.modelHz));
            timing.setText(String.format(Locale.US, "%.0f ms", stats.latencyMs));
        }
    }
}
