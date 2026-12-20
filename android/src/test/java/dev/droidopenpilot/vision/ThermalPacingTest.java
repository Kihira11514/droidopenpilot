package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;

public class ThermalPacingTest {
    @Test public void severeImmediatelyLowersTargetAndRepeatedCallbackDoesNotExtendTheRamp() {
        ThermalPacing pacing=new ThermalPacing();
        pacing.update(2,5000);
        assertEquals(50_000_000L,pacing.interval(2,5200));
        pacing.update(3,6000);
        assertEquals(66_666_667L,pacing.interval(3,6000));
        pacing.update(3,8000);
        assertEquals(66_666_667L,pacing.interval(3,8999));
        assertEquals(100_000_000L,pacing.interval(3,9000));
        assertEquals(0,pacing.interval(4,9010));
        assertEquals(0,pacing.interval(6,9020));
        pacing.update(2,10000);
        assertEquals(50_000_000L,pacing.interval(2,10000));
        pacing.update(3,12000);
        assertEquals(66_666_667L,pacing.interval(3,12500));
    }
}
