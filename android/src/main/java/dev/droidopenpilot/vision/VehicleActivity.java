package dev.droidopenpilot.vision;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.provider.Settings;
import android.text.InputType;
import android.util.AtomicFile;
import android.view.*;
import android.widget.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Independent foreground diagnostics, with the camera and projection paused. */
public final class VehicleActivity extends Activity {
    private static final int PICK_LOG=11;
    private static final int FG=0xffeff7f8, MUTED=0xffb4c7d2, TEAL=0xff71f0ca, PANEL=0xff162c36;
    private EditText ip,port;
    private Button adapter,car,example,log,stop;
    private TextView title,report,link;
    private ScrollView output;
    private Job current;
    private AtomicFile saved;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout root=column();
        root.setOnApplyWindowInsetsListener((v,insets) -> {
            var cut=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(cut.left+dp(14),cut.top+dp(5),cut.right+dp(14),cut.bottom+dp(8));
            return insets;
        });
        LinearLayout header=row(root);
        button(header,0,"戻る",v->finish());
        TextView heading=text(header,"  車両診断",19,FG);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setLayoutParams(weight(1));
        button(header,0,"Wi-Fi 設定",v -> {
            try { startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
            catch(ActivityNotFoundException e) { show("設定","端末の設定から Wi-Fi を開いてください。"); }
        });
        stop=button(header,R.id.obd_stop,"中止",v->cancel());
        stop.setEnabled(false);
        LinearLayout split=row(root);
        split.setLayoutParams(new LinearLayout.LayoutParams(-1,0,1));
        ScrollView controls=new ScrollView(this);
        split.addView(controls,new LinearLayout.LayoutParams(0,-1,1));
        LinearLayout left=column();
        left.setPadding(0,0,dp(12),0);
        controls.addView(left);
        text(left,"ELM327  /  Wi-Fi・TCP",14,TEAL);
        link=text(left,"",12,MUTED);
        var prefs=getSharedPreferences("obd",0);
        LinearLayout fields=row(left);
        ip=field(fields,R.id.obd_host,"IPv4 アドレス",prefs.getString("host","192.168.0.10"),2);
        port=field(fields,R.id.obd_port,"TCP ポート",prefs.getString("port","35000"),1);
        LinearLayout actions=row(left);
        adapter=button(actions,R.id.obd_adapter,"機器だけ確認",v->connect(false));
        car=button(actions,R.id.obd_vehicle,"停車中に診断",v->confirm());
        adapter.setLayoutParams(weight(1)); car.setLayoutParams(weight(1));
        car.setBackground(panel(0xff145b52));
        text(left,"上の入力欄は機器の IP とポートです。機器確認は識別名と電圧のみ。車両診断は標準 OBD の読み取りです。",13,MUTED);
        text(left,"Golf 8.5  /  CAN 記録",14,TEAL);
        log=button(left,R.id.vehicle_log,"記録を開く  ·  candump -L",v->chooseLog());
        example=button(left,R.id.vehicle_demo,"通信なしで試す  ·  合成データ",v->demo());
        text(left,"can0〜2、最大32 MiB。ハンドル角や四輪速の解析には CAN 記録を使います。黒Panda は Classic CAN 専用です。",13,MUTED);
        button(left,0,"データの扱いと OSS",v->notices());
        LinearLayout right=column();
        right.setBackground(panel(0xff102029));
        right.setPadding(dp(12),dp(4),dp(12),dp(4));
        split.addView(right,new LinearLayout.LayoutParams(0,-1,1.35f));
        title=text(right,"",15,TEAL);
        output=new ScrollView(this);
        right.addView(output,new LinearLayout.LayoutParams(-1,0,1));
        report=new TextView(this);
        report.setTextColor(FG);
        report.setTextSize(14);
        report.setId(R.id.vehicle_report);
        report.setLineSpacing(dp(3),1);
        output.addView(report);
        setContentView(root);
        saved=new AtomicFile(new File(getCacheDir(),"obd-check.txt"));
        show("未接続  /  自動通信なし","Wi-Fi に接続し、IP とポートを確認して「機器だけ確認」を押します。\n\n標準 OBD2 とカメラ側の CAN FD は別系統です。OBD の応答から車両制御への適合は判定できません。\n\n走行中は操作しないでください。");
        if (saved.getBaseFile().isFile()) {
            try { show("前回の結果  /  未接続",new String(saved.readFully(),StandardCharsets.UTF_8)); }
            catch (IOException ignored) { /* Evictable app cache */ }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        link.setText("Wi-Fi 未接続  ·  機器の Wi-Fi を選択してください");
        try {
            wifi(null);
        } catch (IOException | SecurityException ignored) { /* Show disconnected state */ }
    }

    private void notices() {
        StringBuilder b=new StringBuilder("自動接続や外部へのアップロードはありません。診断はローカル Wi-Fi の指定先に限定し、直近の OBD 集計だけを端末のアプリキャッシュに保存します。VIN は取得しません。テストと CAN 記録の結果は保存しません。\n\n")
                .append("pires/obd-java-api · 74c688fe  /  Apache 2.0\n")
                .append("empatidf · de623f68   infiniteCable2 · e2144d1d   xiaoxx970 · 7ea3db25\n")
                .append("This project uses software from Haibin Wen and SUNNYPILOT LLC and is licensed under a custom license requiring permission for use.\n")
                .append("This software is licensed under a custom license requiring permission for use.");
        for (String asset:new String[]{"mqbevo-LICENSE.txt","opendbc-LICENSE.txt","obd-java-LICENSE.txt"}) {
            try (BufferedReader in=new BufferedReader(new InputStreamReader(getAssets().open(asset),StandardCharsets.UTF_8))) {
                b.append("\n\n");
                String line;
                while ((line=in.readLine())!=null) b.append(line).append('\n');
            } catch(IOException e) { b.append("\n").append(asset); }
        }
        new AlertDialog.Builder(this).setTitle("車両診断  /  OSS").setMessage(b)
                .setPositiveButton("閉じる",null).show();
    }

    private void confirm() {
        new AlertDialog.Builder(this).setTitle("停車中の標準 OBD2 診断")
            .setMessage("接続先  "+ip.getText()+"  /  "+port.getText()+"\n\n対応する車速・回転数・水温・負荷・スロットル・警告灯と、保存済み排出ガス関連故障コードを1回照会します（01・03）。\n\n消去・設定変更・操舵は行いません。直近の結果がアプリ内に残ります。")
            .setNegativeButton("戻る",null).setPositiveButton("読み取る",(d,w)->connect(true)).show();
    }

    private void connect(boolean vehicle) {
        InetSocketAddress endpoint;
        try { endpoint=ElmSession.endpoint(ip.getText().toString(),port.getText().toString()); }
        catch (IOException e) { show("接続先を確認",e.getMessage()); return; }
        getSharedPreferences("obd",0).edit().putString("host",endpoint.getAddress().getHostAddress())
                .putString("port",Integer.toString(endpoint.getPort())).apply();
        start(new Job(vehicle ? "標準 OBD2" : "機器確認",endpoint,vehicle,null));
    }

    // The dongle AP may have no Internet. Bind this socket only, never the entire process.
    @SuppressWarnings("deprecation")
    Network wifi(InetSocketAddress target) throws IOException {
        ConnectivityManager manager=getSystemService(ConnectivityManager.class);
        boolean wifi=false;
        for (Network n:manager.getAllNetworks()) {
            NetworkCapabilities c=manager.getNetworkCapabilities(n);
            if (c==null || !c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue;
            LinkProperties properties=manager.getLinkProperties(n);
            if (properties==null) continue;
            wifi=true;
            for (LinkAddress a:properties.getLinkAddresses()) {
                if (!(a.getAddress() instanceof Inet4Address) || a.getPrefixLength()==0) continue;
                if (target==null) {
                    link.setText("端末の Wi-Fi　"+a.getAddress().getHostAddress()+" / "+a.getPrefixLength());
                    return n;
                }
                if (ElmSession.onLink(a.getAddress(),a.getPrefixLength(),target.getAddress())) return n;
            }
        }
        throw new IOException(wifi ? "接続先が Wi-Fi と同じサブネットにありません。IP を確認してください。" :
                "Wi-Fi 未接続です。機器の Wi-Fi を選び、インターネットなしでも接続を維持してください。");
    }

    private void demo() { start(new Job("合成例  /  車両未接続",null,false,null)); }

    private void chooseLog() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY,true),PICK_LOG);
        } catch (ActivityNotFoundException e) { show("記録","ファイルを開けません"); }
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request==PICK_LOG && result==RESULT_OK && data!=null && data.getData()!=null)
            openLog(data.getData());
    }

    void openLog(Uri uri) { start(new Job("CAN 記録  /  オフライン",null,false,uri)); }

    private void start(Job job) {
        if (current!=null) return;
        current=job;
        busy(true);
        show(job.name,job.target==null ? "読み込み中…" : "同じ Wi-Fi 内で機器に接続中…");
        job.start();
    }
    private void busy(boolean busy) {
        for (View v:new View[]{adapter,car,ip,port,example,log}) v.setEnabled(!busy);
        stop.setEnabled(busy);
    }
    private void show(String heading,String text) {
        title.setText(heading);
        report.setText(text);
        output.scrollTo(0,0);
    }
    private void cancel() {
        Job job=current;
        if (job==null) return;
        current=null;
        job.interrupt();
        job.cancellation.cancel();
        job.disconnect();
        busy(false);
        show("中止","接続と読み取りを停止しました。");
    }
    @Override protected void onPause() { cancel(); super.onPause(); }

    private final class Job extends Thread {
        final String name;
        final InetSocketAddress target;
        final boolean vehicle;
        final Uri file;
        final CancellationSignal cancellation=new CancellationSignal();
        volatile Socket socket;
        String partial="";
        Job(String name,InetSocketAddress target,boolean vehicle,Uri file) {
            super("vehicle-diagnostics");
            this.name=name; this.target=target; this.vehicle=vehicle; this.file=file;
        }
        void disconnect() {
            Socket s=socket;
            if (s!=null) try { s.close(); } catch(IOException ignored) {}
        }
        private String read() throws IOException {
            if (target!=null) {
                Network network=wifi(target);
                try (Socket s=network.getSocketFactory().createSocket()) {
                    socket=s;
                    cancellation.throwIfCanceled();
                    s.connect(target,3000);
                    return ElmSession.scan(s,vehicle,text -> {
                        partial=text;
                        runOnUiThread(() -> { if (current==this) show(name,text); });
                    });
                }
            }
            if (file!=null) {
                try(var asset=getContentResolver().openAssetFileDescriptor(file,"r",cancellation)) {
                    if (asset==null) throw new IOException("ファイルが開けません");
                    try (InputStream in=asset.createInputStream()) {
                        return CanRecording.read(in,Signals.Profile.GOLF85).describe();
                    }
                }
            }
            try (InputStream in=getAssets().open("golf85-example.txt")) {
                return "模擬 OBD2\n"+ElmSession.example()+"\n\n合成 CAN 記録\n"+
                        CanRecording.read(in,Signals.Profile.GOLF85).describe();
            }
        }
        @Override public void run() {
            String result;
            boolean success=false;
            try {
                result=read(); success=true;
            } catch(SocketTimeoutException e) { result="時間切れ。機器の電源・IP・ポートと他アプリの接続を確認してください。"; }
            catch (SocketException e) { result="TCP 接続失敗。機器の Wi-Fi と接続先を確認してください。"; }
            catch (IOException e) { result=e.getMessage(); }
            catch (RuntimeException | OutOfMemoryError e) { result="読み取りを中断しました。権限と空きメモリを確認してください。"; }
            finally { disconnect(); }
            String heading=name+(success ? "  /  完了" : "  /  未完了");
            String body=success || partial.isEmpty() ? result : partial+"\n\n"+result;
            if (target!=null && !cancellation.isCanceled()) {
                String stamp=String.format(Locale.US,"%1$tF %1$tT",System.currentTimeMillis());
                body=stamp+"  "+heading+"\n"+body;
                if (!save(body)) body+="\n結果を端末に保存できませんでした。";
            }
            String display=body;
            runOnUiThread(() -> {
                if (current!=this) return;
                current=null;
                busy(false);
                show(heading,display);
            });
        }
    }

    private synchronized boolean save(String text) {
        FileOutputStream stream=null;
        try {
            stream=saved.startWrite();
            stream.write(text.getBytes(StandardCharsets.UTF_8));
            saved.finishWrite(stream);
            return true;
        } catch(IOException e) { saved.failWrite(stream); return false; }
    }

    private int dp(int v) { return Math.round(getResources().getDisplayMetrics().density*v); }
    private LinearLayout column() {
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }
    private LinearLayout row(LinearLayout parent) {
        LinearLayout group=new LinearLayout(this);
        group.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(group,-1,-2);
        return group;
    }
    private LinearLayout.LayoutParams weight(float w) {
        var p=new LinearLayout.LayoutParams(0,dp(46),w);
        p.setMargins(0,dp(2),dp(4),dp(2));
        return p;
    }
    private GradientDrawable panel(int color) {
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(10));
        return bg;
    }
    private TextView text(LinearLayout box,String label,int size,int color) {
        TextView v=new TextView(this);
        v.setText(label); v.setTextColor(color); v.setTextSize(size);
        v.setPadding(0,dp(6),0,dp(6));
        box.addView(v,-1,-2);
        return v;
    }
    private EditText field(LinearLayout row,int id,String name,String initial,float width) {
        EditText field=new EditText(this);
        field.setId(id);
        field.setContentDescription(name);
        field.setSingleLine();
        field.setInputType(id==R.id.obd_host ? InputType.TYPE_CLASS_PHONE : InputType.TYPE_CLASS_NUMBER);
        if (id==R.id.obd_host) field.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789."));
        field.setTextSize(16);
        field.setText(initial);
        field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(id==R.id.obd_host ? 15 : 5)});
        row.addView(field,weight(width));
        return field;
    }
    private Button button(LinearLayout box,int id,String label,View.OnClickListener listener) {
        Button b=new Button(this);
        if (id!=0) b.setId(id);
        b.setText(label); b.setAllCaps(false); b.setTextSize(13); b.setTextColor(FG);
        b.setBackground(panel(PANEL)); b.setPadding(dp(10),0,dp(10),0);
        b.setOnClickListener(listener);
        var p=new LinearLayout.LayoutParams(box.getOrientation()==LinearLayout.HORIZONTAL ? -2 : -1,dp(46));
        p.setMargins(0,dp(2),dp(4),dp(2));
        box.addView(b,p);
        return b;
    }
}
