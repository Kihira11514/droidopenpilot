package dev.droidopenpilot.vision;

import android.os.PowerManager;

/** Live target only. The platform's thermal controls remain active at every level. */
final class ThermalPacing {
    private long severeSince = -1;

    synchronized void update(int status, long nowMs) {
        if (status < PowerManager.THERMAL_STATUS_SEVERE) severeSince = -1;
        else if (severeSince < 0) severeSince = nowMs;
    }

    synchronized long interval(int status, long nowMs) {
        if (status >= PowerManager.THERMAL_STATUS_CRITICAL) return 0;
        if (status < PowerManager.THERMAL_STATUS_SEVERE) return 50_000_000L;
        // Reduce work immediately. Drop further when the camera also shifts to its cooling rate.
        if (severeSince >= 0 && nowMs >= severeSince && nowMs - severeSince < 3000) return 66_666_667L;
        return 100_000_000L;
    }
}
