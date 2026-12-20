package dev.droidopenpilot.vision;

import android.app.Activity;
import android.app.Presentation;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.TextView;
import java.util.Locale;

/** Optional local display. Never mirror camera frames or open a link to a head unit. */
final class DiagnosticScreen implements DisplayManager.DisplayListener {
    private final Activity activity;
    private final DisplayManager manager;
    private Presentation window;
    private TextView text;
    private boolean active;

    DiagnosticScreen(Activity activity) {
        this.activity=activity;
        manager=activity.getSystemService(DisplayManager.class);
    }
    void enable(boolean enabled) {
        if (active==enabled) return;
        active=enabled;
        if (enabled) {
            manager.registerDisplayListener(this,new Handler(Looper.getMainLooper()));
            show();
        } else {
            manager.unregisterDisplayListener(this);
            hide();
        }
    }
    private void hide() {
        if (window!=null) window.dismiss();
        window=null;
        text=null;
    }
    private void show() {
        if (!active || window!=null) return;
        for (Display display:manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (!display.isValid() || (display.getFlags() & Display.FLAG_SECURE)==0) continue;
            Presentation screen=new Presentation(activity,display);
            TextView label=new TextView(screen.getContext());
            label.setGravity(Gravity.CENTER);
            label.setTextSize(24);
            label.setLineSpacing(12,1);
            label.setBackgroundColor(0xff081419);
            label.setTextColor(0xff71f0ca);
            screen.setContentView(label);
            try {
                screen.show();
                window=screen;
                text=label;
                update(null);
                break;
            } catch (WindowManager.InvalidDisplayException ignored) {}
        }
    }
    void update(VisionEngine.Stats s) {
        if (text==null) return;
        boolean stationary=s!=null && s.timeUs<0 && s.ego>=0 && s.ego<.1 && "CAN".equals(s.speedSource);
        String value=stationary ? String.format(Locale.US,"%s\n%s   %.1f Hz\n熱状態 %d  •  CAN 受信専用",
                s.network.title,s.angles.label(),s.modelHz,s.thermal) : "Droidpilot  •  停車確認待ち";
        if (!value.contentEquals(text.getText())) text.setText(value);
        text.removeCallbacks(stale);
        if (stationary) text.postDelayed(stale,750);
    }
    private final Runnable stale=() -> update(null);
    @Override public void onDisplayAdded(int id) { show(); }
    @Override public void onDisplayRemoved(int id) {
        if (window!=null && window.getDisplay().getDisplayId()==id) { hide(); show(); }
    }
    @Override public void onDisplayChanged(int id) {}
}
