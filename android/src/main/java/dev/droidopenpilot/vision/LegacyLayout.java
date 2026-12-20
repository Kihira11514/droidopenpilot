package dev.droidopenpilot.vision;

/** Output offsets from the three pinned forks' selfdrive/modeld/models/driving.cc.
 * Copy only the fields used by the display, pose calibration and offline simulator.
 */
final class LegacyLayout {
    final int length;
    private final int columns, candidates, leadSize, planGroup, line, edge, lead, prob;

    LegacyLayout(Network net) {
        if (!net.singleLens()) throw new IllegalArgumentException("Not a legacy network");
        columns=net==Network.ARNE ? 30 : 15;
        candidates=net==Network.ICHIRO ? 2 : 5;
        leadSize=net==Network.ARNE ? 4 : 24;
        planGroup=2*columns*33+1;
        line=5*planGroup;
        edge=line+528+(net==Network.ARNE ? 4 : 8);
        lead=edge+264;
        prob=lead+candidates*(leadSize*2+3);
        length=switch (net) {
            case ARNE -> 11327;
            case SATO -> 6609;
            default -> 6472;
        };
    }

    private static int best(float[] raw,int start,int n,int group,int score) {
        int winner=start;
        for (int j=1;j<n;j++) {
            int i=start+j*group;
            if (raw[i+score]>raw[winner+score]) winner=i;
        }
        return winner;
    }

    void display(float[] raw,float[] y) {
        if (raw.length!=length) throw new IllegalArgumentException("Legacy output length");
        for (float v:raw) if (!Float.isFinite(v)) throw new IllegalStateException("Non-finite output");
        if (y.length!=2580) throw new IllegalArgumentException("Display length");
        java.util.Arrays.fill(y,0);
        int plan=best(raw,0,5,planGroup,planGroup-1);
        for (int i=0;i<66;i++) System.arraycopy(raw,plan+i*columns,y,917+i*15,15);
        System.arraycopy(raw,line,y,0,528);
        for (int i=0;i<4;i++) y[529+2*i]=raw[line+528+(columns==30 ? i : 2*i+1)];
        System.arraycopy(raw,edge,y,536,264);
        System.arraycopy(raw,length-512-12,y,887,12);
        // The old models have no ground height, wide extrinsics or lateral action.
        y[907]=1.22f;
        y[913]=-10;
        for (int i=0;i<3;i++) {
            int start=best(raw,lead,candidates,2*leadSize+3,2*leadSize+i);
            System.arraycopy(raw,start,y,1907+i*24,leadSize);
            System.arraycopy(raw,start+leadSize,y,1979+i*24,leadSize);
            y[2051+i]=raw[prob+i];
        }
    }
}
