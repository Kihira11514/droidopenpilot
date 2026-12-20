package dev.droidopenpilot.vision;

import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class PandaCheckTest {
    private static final byte[] MQB_WHEELS = {-128,-112,5,0,0,21, -64,18,-64,18,-64,18,-64,18};

    @Test public void idleBenchDistinguishesEmptyUsbReadsFromTimeouts() throws Exception {
        PandaCheck check = new PandaCheck(Signals.Profile.NONE);
        byte[] empty = new byte[0];
        check.transfer(empty, -1);
        assertThrows(IOException.class, () -> check.report(10_000));
        check.transfer(empty, 0);
        assertThrows(IOException.class, () -> check.report(9_999));
        String report = check.report(10_000);
        assertTrue(report.contains("USB 応答 1 回　読取エラー 1 回"));
        assertTrue(report.contains("CAN 受信 0 件"));
        assertTrue(report.contains("未確認"));
    }

    @Test public void countOnlyNewMatchingSamplesOnBusZero() throws Exception {
        PandaCheck check = new PandaCheck(Signals.Profile.EVO);
        check.transfer(MQB_WHEELS, MQB_WHEELS.length);
        byte[] otherBus = MQB_WHEELS.clone();
        otherBus[0] ^= 2;
        otherBus[5] ^= 2;
        check.transfer(otherBus, otherBus.length);
        // Unrelated valid packet, echo, rejected, and an incomplete next header.
        byte[] more = {0,0,0,0,0,0, 0,2,0,0,0,2, 0,1,0,0,0,1, -128};
        check.transfer(more, more.length);
        String report = check.report(10_005);
        assertTrue(report.contains("CAN 受信 3 件"));
        assertTrue(report.contains("バス 0　2 件"));
        assertTrue(report.contains("バス 1　1 件"));
        assertTrue(report.contains("エコー 1 件　拒否 1 件"));
        assertTrue(report.contains("車速候補 1 件　操舵角候補 0 件"));
        assertFalse(report.contains("0x"));
    }

    @Test public void profileDoesNotDefaultToGuessing() throws Exception {
        PandaCheck check = new PandaCheck(Signals.Profile.NONE);
        check.transfer(MQB_WHEELS, MQB_WHEELS.length);
        String report = check.report(10_000);
        assertTrue(report.contains("CAN 受信 1 件"));
        assertTrue(report.contains("受信形式を選んでください"));
        assertFalse(report.contains("車速候補"));
    }
}
