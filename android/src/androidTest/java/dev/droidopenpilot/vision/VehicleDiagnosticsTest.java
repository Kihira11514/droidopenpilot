package dev.droidopenpilot.vision;

import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** No vehicle, adapter, Wi-Fi or external service required. Only a loopback peer is opened. */
public class VehicleDiagnosticsTest {
    private static void result(String s) {
        Bundle b=new Bundle();
        b.putString("stream","\n"+s+"\n");
        InstrumentationRegistry.getInstrumentation().sendStatus(0,b);
    }
    private static String done(ActivityScenario<VehicleActivity> scene) {
        AtomicReference<String> text=new AtomicReference<>();
        long deadline=SystemClock.elapsedRealtime()+12000;
        do {
            scene.onActivity(a -> {
                if (!a.findViewById(R.id.obd_stop).isEnabled())
                    text.set(((TextView)a.findViewById(R.id.vehicle_report)).getText().toString());
            });
            if (text.get()!=null) return text.get();
            SystemClock.sleep(40);
        } while (SystemClock.elapsedRealtime()<deadline);
        throw new AssertionError("No report");
    }

    @Test public void exampleAndCancellationInScreen() {
        try (var scene=ActivityScenario.launch(VehicleActivity.class)) {
            scene.onActivity(a -> {
                assertTrue(a.findViewById(R.id.vehicle_demo).performClick());
                assertTrue(a.findViewById(R.id.obd_stop).isEnabled());
                assertTrue(a.findViewById(R.id.obd_stop).performClick());
            });
            assertTrue(done(scene).contains("停止しました"));
            scene.onActivity(a -> assertTrue(a.findViewById(R.id.vehicle_demo).performClick()));
            String demo=done(scene);
            for (String part:new String[]{"模擬 OBD2","P0133","800 rpm","18 件","CRC 一致 14","四輪平均  36.00","Travel Assist  作動中"})
                assertTrue(demo,demo.contains(part));
            result("Synthetic OBD + MQB Evo 2024: cancel, restart, 18 frames, status and wheel speed OK");
            scene.onActivity(a -> {
                ((EditText)a.findViewById(R.id.obd_host)).setText("127.0.0.1");
                a.findViewById(R.id.obd_adapter).performClick();
            });
            assertTrue(done(scene).contains("プライベート"));
        }
    }

    @Test public void fragmentedAdapterRepliesOnLoopback() throws Exception {
        String[] commands={"ATI","ATRV","0100","ATDPN","0101","010D","010C","03"};
        String[] responses={"ELM327 v2.1","12.4V","SEARCHING...\r41 00 80 18 00 00","A6",
                "41 01 84 00 00 00","41 0D 00","41 0C 0D 48","00A\r0: 43 04 01 33 52 34\r1: A1 0B C2 22"};
        try (ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(5000);
            FutureTask<Void> responder=new FutureTask<>(() -> {
                try (Socket connection=server.accept()) {
                    connection.setSoTimeout(5000);
                    InputStream read=connection.getInputStream();
                    for(int i=0;i<commands.length;i++) {
                        for(byte b:(commands[i]+"\r").getBytes(StandardCharsets.US_ASCII)) assertEquals(b,read.read());
                        byte[] b=(commands[i]+"\r"+responses[i]+"\r>").getBytes(StandardCharsets.US_ASCII);
                        connection.getOutputStream().write(b,0,4);
                        SystemClock.sleep(8);
                        connection.getOutputStream().write(b,4,b.length-4);
                    }
                    assertEquals(-1,read.read());
                }
                return null;
            });
            new Thread(responder,"loopback-elm").start();
            String report;
            try (Socket s=new Socket(server.getInetAddress(),server.getLocalPort())) {
                report=ElmSession.scan(s,true,v->{});
            }
            responder.get(6,TimeUnit.SECONDS);
            assertTrue(report,report.contains("850 rpm") && report.contains("P0133  C1234  B210B  U0222"));
            result("ELM TCP loopback: "+commands.length+" queries, split responses, ISO-TP codes and EOF OK");
        }
    }

    @Test public void wifiBindingOrMissingNetworkWithoutSending() throws Exception {
        try (var scene=ActivityScenario.launch(VehicleActivity.class)) {
            AtomicReference<android.net.Network> network=new AtomicReference<>();
            scene.onActivity(a -> {
                try { network.set(a.wifi(null)); }
                catch(IOException e) { assertTrue(e.getMessage(),e.getMessage().contains("Wi-Fi")); }
            });
            if (network.get()==null) {
                result("No Wi-Fi: correctly reported, no mobile fallback");
                return;
            }
            try (Socket s=network.get().getSocketFactory().createSocket()) {
                assertFalse(s.isConnected());
                result("Wi-Fi socket created on Android, no external target contacted");
            }
        }
    }

    @Test public void stalledPeerTimesOutAndSocketCloses() throws Exception {
        try (ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
             Socket client=new Socket(server.getInetAddress(),server.getLocalPort());
             Socket peer=server.accept()) {
            peer.setSoTimeout(1500);
            try (client) {
                try {
                    ElmSession.scan(client,true,v->{});
                    fail("no prompt");
                } catch (SocketTimeoutException expected) { /* End scan */ }
            }
            for (byte b:"ATI\r".getBytes(StandardCharsets.US_ASCII)) assertEquals(b,peer.getInputStream().read());
            assertEquals(-1,peer.getInputStream().read());
        }
    }

    // Test-only USB receive fixtures. The source log may have lost FD flags on short
    // frames, so this exercises the two decoders and cannot predict bus compatibility.
    private static void compareUsb(InputStream input,String expected,int shortCount,int fdCount) throws Exception {
        PandaCheck black=new PandaCheck(Signals.Profile.GOLF85);
        PandaCheck red=new PandaCheck(Signals.Profile.GOLF85,true);
        byte[] packet=new byte[70];
        int seq=0;
        try (var reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.US_ASCII))) {
            String row;
            while ((row=reader.readLine())!=null) {
                int channel=row.indexOf("can")+3, hash=row.indexOf('#');
                int id=Integer.parseInt(row.substring(channel+2,hash),16);
                boolean fd=row.charAt(hash+1)=='#';
                int start=hash+(fd ? 3 : 1), length=(row.length()-start)/2;
                int dlc=switch(length) {
                    case 8 -> 8; case 32 -> 13; case 48 -> 14; case 64 -> 15;
                    default -> throw new AssertionError("unexpected fixture length");
                };
                packet[0]=(byte)(dlc<<4 | (row.charAt(channel)-'0')<<1 | (fd ? 1 : 0));
                packet[1]=(byte)(id<<3);
                packet[2]=(byte)(id>>5);
                packet[5]=(byte)(packet[0]^packet[1]^packet[2]);
                for (int i=0;i<length;i++) {
                    int index=start+i*2;
                    packet[6+i]=(byte)Integer.parseInt(row.substring(index,index+2),16);
                    packet[5]^=packet[6+i];
                }
                int split=seq++%(length+7);
                byte[] rest=java.util.Arrays.copyOfRange(packet,split,length+6);
                for (PandaCheck receiver:new PandaCheck[]{black,red}) {
                    receiver.transfer(packet,split);
                    receiver.transfer(rest,rest.length);
                }
            }
        }
        String classic=black.report(PandaCheck.DURATION_MS);
        String mixed=red.report(PandaCheck.DURATION_MS);
        assertTrue(classic,classic.contains("標準 Classic CAN "+shortCount+" 件"));
        assertTrue(classic,classic.contains("ハンドル角") && !classic.contains("四輪平均"));
        assertTrue(mixed,mixed.contains("標準 CAN FD "+fdCount+" 件"));
        assertTrue(mixed,mixed.endsWith(expected));
        result("Simulated Panda RX: "+seq+" frames, "+fdCount+" marked FD, complete CAN report matches recording");
    }

    @Test public void golfUsbAndFileAgree() throws Exception {
        var assets=InstrumentationRegistry.getInstrumentation().getTargetContext().getAssets();
        String report;
        try (var in=assets.open("golf85-example.txt")) {
            report=CanRecording.read(in,Signals.Profile.GOLF85).golfReport();
        }
        compareUsb(assets.open("golf85-example.txt"),report,8,10);
    }

    @Test public void optionalRecordedCrossCheck() throws Exception {
        assumeTrue("1".equals(InstrumentationRegistry.getArguments().getString("crossCheck")));
        File file=new File(InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir(),"cross-golf85.log");
        try (var scene=ActivityScenario.launch(VehicleActivity.class)) {
            long start=SystemClock.elapsedRealtime();
            scene.onActivity(a -> a.openLog(Uri.fromFile(file)));
            String s=done(scene);
            result("ID.4 Mk2 cross-check, "+(SystemClock.elapsedRealtime()-start)+" ms\n"+s);
            for (String part:new String[]{"55603 件","can0    CRC 一致 30002","can1    CRC 一致 21001",
                    "can2    CRC 一致 3600","検査対象外 1000","実車未確認"})
                assertTrue(s,s.contains(part));
            compareUsb(new FileInputStream(file),s.substring(s.indexOf("Golf 8.5")),24601,31002);
        } finally {
            assertTrue(file.delete());
        }
    }
}
