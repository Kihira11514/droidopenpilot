package dev.droidopenpilot.vision;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.HexFormat;
import org.junit.Test;
import static org.junit.Assert.*;

public class Golf85Test {
    private static final Path EXAMPLE=Path.of("src/main/assets/golf85-example.txt");
    private static String read(String text) throws IOException {
        return CanRecording.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII)),Signals.Profile.GOLF85).describe();
    }

    @Test public void threeForkExampleAndBothCrcVariants() throws Exception {
        String s=read(new String(Files.readAllBytes(EXAMPLE),StandardCharsets.US_ASCII));
        for(String expected:new String[]{"記録  18 件","can0    CRC 一致 14","can2    CRC 一致 2","検査対象外 2",
                "ハンドル角  -12.30","操舵トルク  -1.30","車速  36.00","四輪平均  36.00","ヨー角速度  2.50",
                "実測曲率候補  0.000670","操舵状態  作動中","ACC  追従中","Travel Assist  作動中","ACC 設定値  80.00",
                "先行車表示距離候補  34.0"})
            assertTrue(expected+"\n"+s,s.contains(expected));
    }

    @Test public void rejectCorruptionDuplicatesAndWrongGeneration() throws Exception {
        var lines=Files.readAllLines(EXAMPLE);
        String angle=lines.get(0);
        String input=String.join("\n",angle,angle,angle.replace("AF00","AE00"),angle.replace("can0","can1"),
            angle.replace("can0","can3"),lines.get(2).substring(0,lines.get(2).length()-32),
            "(1.000000) can0 086#00","(1.000000) can0 0FC##4"+"00".repeat(64));
        String s=read(input);
        for (String word:new String[]{"形式・時刻除外 1","can0    CRC 一致 1  /  不一致 2","重複除外 1","48 B を 1 件除外",
                "長さ不一致 1","can1    CRC 一致 1"}) assertTrue(s,s.contains(word));
        assertFalse(s.contains("四輪平均"));
        assertFalse(s.contains("can3"));
    }

    @Test public void dataNeverFeedsCalibrationOrStandstill() {
        Signals telemetry=new Signals();
        telemetry.select(Signals.Profile.GOLF85);
        for (int id:new int[]{134,178,252,253,619}) telemetry.accept(0,id,new byte[8],0,8,1);
        assertEquals(0,telemetry.frames);
        assertTrue(Double.isNaN(telemetry.can.at(1,1)));
        assertTrue(Double.isNaN(telemetry.steering.at(1,1)));
    }

    @Test public void cruiseAndOptionalNeighborIconsFromTheForks() throws Exception {
        String s=read("(1.000000) can0 10B##5B90000000000000000000003000000000000000000000000000000000000000000000000000000000000000000000000\n"+
                "(1.010000) can0 10B##5E00100000000000000000003000000000000000000000000000000000000000000000000000000000000000000000000\n"+
                "(1.010000) can2 300##5000000000000000000F03F00000000000000000000000000000000000000000000000034004006320000000000000000");
        assertTrue(s,s.contains("純正クルーズ  制御中（末尾）  変化 0 回  2 件"));
        assertFalse(s.contains("ACC 設定値"));
        assertTrue(s,s.contains("左隣表示距離候補  34.0"));
        assertTrue(s,s.contains("右隣表示距離候補  17.0"));
    }

    @Test public void pandaFdOnlyForExplicitRedV4Test() throws Exception {
        assertFalse(PandaUsb.supported(7,new byte[]{11,4,4},Signals.Profile.EVO));
        assertFalse(PandaUsb.supported(7,new byte[]{11,3,4},Signals.Profile.GOLF85));
        assertTrue(PandaUsb.supported(7,new byte[]{11,4,4},Signals.Profile.GOLF85));
        byte[] blob=HexFormat.of().parseHex(Files.readAllLines(EXAMPLE).get(2).split("##5")[1]);
        byte[] packet=new byte[70];
        packet[0]=(byte)0xf1;
        packet[1]=(byte)(252<<3);
        packet[2]=(byte)(252>>5);
        System.arraycopy(blob,0,packet,6,64);
        // XOR must skip the checksum slot while calculating it.
        packet[5]=0;
        for(int i=0;i<packet.length;i++) if (i!=5) packet[5]^=packet[i];
        PandaCheck black=new PandaCheck(Signals.Profile.GOLF85);
        black.transfer(packet,70);
        assertFalse(black.report(10000).contains("四輪平均"));
        for (int split=0;split<=70;split++) {
            PandaCheck red=new PandaCheck(Signals.Profile.GOLF85,true);
            red.transfer(packet,split);
            red.transfer(java.util.Arrays.copyOfRange(packet,split,70),70-split);
            assertTrue(red.report(10000).contains("四輪平均  36.00"));
        }
        packet[0]^=1;
        packet[5]^=1;
        PandaCheck reserved=new PandaCheck(Signals.Profile.GOLF85,true);
        reserved.transfer(packet,packet.length);
        assertTrue(reserved.report(10000).contains("四輪平均  36.00"));
        for(int flag:new int[]{1,2,4}) {
            byte[] copy=packet.clone();
            copy[1]^=flag; copy[5]^=flag;
            PandaCheck red=new PandaCheck(Signals.Profile.GOLF85,true);
            red.transfer(copy,70);
            assertFalse(red.report(10000).contains("四輪平均"));
        }
    }
}
