package dev.droidopenpilot.vision;

import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class PandaCanTest {
    @Test public void splitHeaderAndPayloadWithAdjacentFrames() throws Exception {
        // Two synthetic captures, first one on bus 1 at standard ID 0x123.
        byte[] first = {0x22, 0x18, 9};
        byte[] second = {0, 0, 0x30, 1};
        byte[] third = {2, 0, 0, 0, 0, 0, 0};
        PandaCan can = new PandaCan();
        can.accept(first, first.length);
        can.accept(second, second.length);
        assertEquals(0, can.received);
        can.accept(third, 1);
        assertEquals(0x123, can.lastAddress);
        assertEquals(2, can.lastLength);
        assertEquals(1, can.lastBus);
        can.accept(new byte[6], 6);
        assertEquals(2, can.received);
        assertEquals(1, can.counts[0]);
        assertEquals(1, can.counts[1]);
    }

    @Test public void separatesEchoesAndRejectsDamagedPackets() throws Exception {
        PandaCan can = new PandaCan();
        can.accept(new byte[]{0,2,0,0,0,2,0,1,0,0,0,1}, 12);
        assertEquals(0, can.received);
        assertEquals(1, can.returned);
        assertEquals(1, can.rejected);
        assertThrows(IOException.class, () -> can.accept(new byte[]{0,0,0,0,0,1}, 6));
        assertEquals(0, can.received);
    }

    @Test public void handlesExtendedIdsAndLongPayloads() throws Exception {
        PandaCan can = new PandaCan();
        byte[] packet = new byte[70];
        packet[0] = (byte)0xf4;
        packet[1] = 4;
        packet[4] = (byte)0x80;
        packet[5] = 0x70;
        can.accept(packet, packet.length);
        assertEquals(0x10000000, can.lastAddress);
        assertEquals(64, can.lastLength);
        assertEquals(2, can.lastBus);
    }
}
