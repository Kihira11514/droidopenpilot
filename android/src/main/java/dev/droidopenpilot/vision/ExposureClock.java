package dev.droidopenpilot.vision;

/** Camera callback thread only. Match by capture timestamp, never callback arrival order. */
final class ExposureClock {
    private final long[][] times = new long[16][3];
    private int next;
    void put(long stamp, long main, long wide) {
        long[] row=times[next];
        row[0]=stamp; row[1]=main; row[2]=wide;
        next=(next+1)%times.length;
    }
    // Image callbacks and TotalCaptureResult can be delivered in either order. When the
    // nearest exposure is in the *next* request, one queue normally has two images.
    // Only the queue missing its own metadata can decide that the result is overdue.
    static boolean awaitMetadata(long left, long right, int mainSize, int wideSize) {
        return (left==0 && mainSize<2) || (right==0 && wideSize<2);
    }

    // Camera2 SENSOR_ROLLING_SHUTTER_SKEW spans the entire active array,
    // including the rows above and below the current output crop.
    static long middleDelay(Long readout,int cropTop,int cropHeight,int sensorHeight) {
        if (readout==null || readout<0 || readout>100_000_000L || sensorHeight<=0 ||
                cropTop<0 || cropHeight<=0 || cropTop>sensorHeight-cropHeight) return -1;
        return Math.round(readout*(cropTop+.5*cropHeight)/sensorHeight);
    }

    static long skew(long a,long b,long first,long second) {
        return a-b+(first<0 || second<0 ? 0 : first-second);
    }

    long get(long stamp, int lens) {
        for (long[] row : times) if (row[0]==stamp) return row[1+lens];
        return 0;
    }
}
