package dev.droidopenpilot.vision;

import android.os.SystemClock;
import android.view.View;

/** Counts unique pairs of rendered inputs. A commit is submission to the swap chain,
 * not the time at which the panel illuminates a pixel. All calls are on the UI thread. */
final class DisplayMeter {
    interface Listener { void submitted(VisionEngine.Stats result, long nanos); }
    Listener listener;
    private long session, count, last, windowStart, windowCount;
    private float rate;
    private volatile float submittedMs=Float.NaN;

    static final class Frame {
        final VisionEngine.Stats result;
        int drawn;
        Frame(VisionEngine.Stats result) { this.result=result; }
    }

    float hz() { return rate; }
    float latencyMs() { return submittedMs; }

    void reset() {
        ++session;
        count=last=windowStart=windowCount=0;
        rate=0;
        submittedMs=Float.NaN;
    }

    void track(View view, Frame pair) {
        if (!view.isHardwareAccelerated()) return;
        long generation=session;
        // Several invalidate() requests can share one traversal. Only the frame that
        // both views actually drew can pass this check, even if all callbacks fire.
        view.getViewTreeObserver().registerFrameCommitCallback(() -> {
            if (session!=generation || pair.drawn!=3 || pair.result.frames<=last) return;
            last=pair.result.frames;
            long now=SystemClock.elapsedRealtimeNanos();
            if (Float.isFinite(pair.result.inputMs) && pair.result.stampNs>0)
                submittedMs=(now-pair.result.stampNs)/1e6f;
            count++;
            if (windowStart==0 || now-windowStart>=2_000_000_000L) {
                if (windowStart!=0) rate=(count-windowCount)*1e9f/(now-windowStart);
                windowCount=count;
                windowStart=now;
            }
            if (listener!=null) listener.submitted(pair.result,now);
        });
    }
}
