package dev.droidopenpilot.vision;

import android.Manifest;
import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.CancellationSignal;
import android.net.Uri;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.car.app.connection.CarConnection;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import java.io.*;
import java.util.*;

/** Staged edits. Changing overlays alone must not discard a live model history or restart a video. */
final class VisionSettings {
    private final VisionActivity activity;
    private final SharedPreferences prefs;
    private final LinearLayout body;
    private final Map<String,CheckBox> flags = new LinkedHashMap<>();
    private final ProgressBar progress;
    private final TextView telemetry, host;
    private final LiveData<Integer> connection;
    private final Observer<Integer> listener=this::showConnection;
    private final EditText height, wheelbase;
    private final Spinner networks, profile, recording;
    private final Button vehicle, suggestion, logButton;
    private final TextView logSummary;
    private VehicleSpecs specs;
    private Thread reader;
    private CancellationSignal cancellation;
    private AlertDialog vehiclePicker;
    static final int OPEN_LOG=4;
    private String selection;
    private boolean reset;
    final AlertDialog dialog;

    VisionSettings(VisionActivity activity) {
        this.activity=activity;
        prefs=activity.getSharedPreferences("vision",0);
        ScrollView scroll=new ScrollView(activity);
        body=new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20),dp(8),dp(20),dp(8));
        scroll.addView(body);
        section("推論モデル");
        networks=spinner(R.id.networks,Arrays.stream(Network.values()).map(m -> m.title).toArray(String[]::new),
                Network.selected(prefs.getString("network","")).ordinal());
        note("名称は取得元を示します。公式と同じ重みの4項目は共通データを読み込みます。旧単眼は標準側のみで高さは推定しません。切り替えると履歴を初期化し、動画は先頭から再開します。");
        section("録画の入力画角");
        recording=spinner(R.id.video_lens,Arrays.stream(VideoOptics.Lens.values()).map(l -> l.title).toArray(String[]::new),
                VideoOptics.Lens.selected(prefs.getString("videoLens","")).ordinal());
        note("補正済みの横向き映像用です。最初の約0.8秒から消失点を推定します。推定できない場合は固定値を使います。センサー型番の設定は原寸と同じ画角・比率の録画専用です。");
        flag("sourcePreview","動画を元の画角で表示（オフでモデルの全景入力）",true);
        section("取り付け確認");
        progress=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        body.addView(progress,-1,dp(12));
        telemetry=note("");
        note("基準  OS04C10  1344×760  焦点距離 1141.5 / 425.25 px\nモデル入力  512×256  焦点距離 910 / 455 px\n自動校正には約24 km/hを超える直進と車速が必要です。動画の推定は保存しません。");
        switch (android.os.Build.DEVICE) {
            case "bramble" -> note("Google 公称画角  •  Pixel 4a (5G)\n標準 77°  /  超広角 118.7°");
            case "bluejay" -> note("Google 公称画角  •  Pixel 6a\n標準 77°  /  超広角 114°");
        }
        if (StereoCamera.PIXEL)
            note("上の水平画角は実際の切り出しと各レンズの工場値から求めた概算です。公称画角は仕様の参考値です。");
        height=number("地面からレンズ中心までの高さ（m）  空欄で自動",prefs.getFloat("height",0));
        height.setId(R.id.mount_height);
        flag("gps","GNSS 車速を使用（正確な位置情報の許可が必要）",false);
        note("前面表示中のみ車速を取得します。位置の保存・送信はしません。");
        Button clear=button("全モデルの取付校正をリセット");
        clear.setId(R.id.reset_mount);
        clear.setOnClickListener(v -> {
            reset=!reset;
            clear.setText(reset ? "適用時にリセット  •  取り消す" : "全モデルの取付校正をリセット");
        });
        note("校正用の実車速は GNSS または受信 CAN から取得します。録画はモデル推定のため、取り付け状態の判定には使用できません。");
        section("VW App-Connect  /  車載接続");
        connection=new CarConnection(activity.getApplicationContext()).getType();
        host=note("Android Auto の接続を確認中");
        host.setId(R.id.host_status);
        note("車載機の接続状態を検出します。VW の画面世代からは車台や CAN の方式は決まりません。USB 端子を黒Panda に使う場合、対応車ではワイヤレスの Android Auto を選んでください。");
        section("車両  /  Black Panda 受信専用");
        selection=prefs.getString("vehicle","");
        vehicle=button(selection.isEmpty() ? "車名・年式・fork を検索" : selection);
        vehicle.setId(R.id.vehicle);
        vehicle.setOnClickListener(v -> chooseVehicle());
        try (var in=new InputStreamReader(activity.getAssets().open("platforms.tsv"))) {
            specs=new VehicleSpecs(in);
        } catch (IOException ignored) { note("車両定義の読み込みに失敗しました。手動で指定してください。"); }
        suggestion=button("");
        suggestion.setId(R.id.spec_suggestion);
        note("一覧は各プロジェクトの掲載情報です。車名だけで信号を決められないため、車両の仕様と一致する場合のみ下で受信形式を指定してください。");
        profile=spinner(R.id.profile,Arrays.stream(Signals.Profile.values()).map(p -> p.name).toArray(String[]::new),
                Signals.Profile.parse(prefs.getString("profile","")).ordinal());
        note("VW の車台とインフォテインメントは別の仕様です。黒Pandaの MEB は従来形式の ESP_21 が届く場合のみ車速を取得します。CAN FD の四輪速は読めません。受信開始は Panda から行います。");
        wheelbase=number("操舵シミュレーション用ホイールベース（m）",prefs.getFloat("wheelbase",2.7f));
        wheelbase.setId(R.id.wheelbase);
        showSuggestion();
        logButton=button("CAN 記録を調べる  •  candump -L");
        logButton.setId(R.id.can_recording);
        logButton.setOnClickListener(v -> {
            if (selectedProfile()==Signals.Profile.NONE) {
                logSummaryMessage("先に受信形式を指定してください");
                return;
            }
            try {
                activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY,true),OPEN_LOG);
            } catch (ActivityNotFoundException e) { logSummaryMessage("ファイル選択を開けません"); }
        });
        logSummary=note("can0 のログを端末内で集計します。最大32 MiB。CAN FD 記録の四輪速は MEB と MQB Evo が48バイト、MEB 2024 は64バイトです。MQB Evo の車種適合と車両固有の検査符号は未検証です。校正には使いません。");
        logSummary.setId(R.id.can_summary);
        section("表示");
        flag("lanes","車線  •  白",true);
        flag("edges","道路端  •  オレンジ",true);
        flag("plan","予測進路  •  ミント",true);
        flag("lead","先行車  •  距離と確率",true);
        flag("uncertainty","不確かさ  •  左右車線と先行車の ±1σ",false);
        flag("simulation","模擬前輪角と1.5秒先までの軌跡  •  黄の点列（車両への出力なし）",true);
        flags.get("simulation").setId(R.id.simulation);
        flag("monitor","停車時の診断を外部画面にも表示",false);
        note("Android の外部ディスプレイ用です。VW App-Connect / Android Auto への直接投影には対応していません。");
        section("背面カメラと放熱");
        if ("A015".equals(android.os.Build.MODEL)) {
            note("このOSでは背面の広角レンズがシステムアプリ専用です。中央・全景は同じ背面カメラから切り出します。");
        } else if ("M07".equals(android.os.Build.MODEL)) {
            note("2台の同時利用は端末が拒否します。カメラ画面で標準と広角を切り替えられます。");
        }
        if (StereoCamera.BEAM) {
            flag("beam","背面のステレオカメラを同時に使用",true);
            note("同じ画角の2台を中央と全景の入力に使います。XREAL Beam Pro の公称レンズ間隔は50 mmです。カメラを開けない場合はオフにしてください。");
        }
        if (android.os.Build.DEVICE.equals("bramble") || android.os.Build.DEVICE.equals("bluejay")) {
            flag("fastCapture","低遅延の二眼撮影  •  60 fps 優先（推論・描画は20 Hz）",true);
        }
        if (android.os.Build.DEVICE.equals("bramble")) {
            flag("steady","連続性能を優先  •  推論と描画の目標はともに20 Hz",true);
            flag("dim","このアプリを暗くして消費電力を抑える",true);
            flag("light","低負荷の二眼入力  640×480（オフで 1024×768）",true);
        }
        note("高温時は推論目標を15 Hzに下げ、3秒続くと10 Hzに制限します。危険温度で停止します。");
        dialog=new AlertDialog.Builder(activity).setTitle("Droidpilot  /  設定").setView(scroll)
                .setNegativeButton("キャンセル",null).setPositiveButton("適用",null).create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> apply());
            if (dialog.isShowing()) connection.observeForever(listener);
            refresh();
        });
    }

    private void showConnection(Integer type) {
        if (type==null) return;
        host.setText(switch(type) {
            case CarConnection.CONNECTION_TYPE_PROJECTION -> "Android Auto 接続中  •  認識結果は端末側に表示";
            case CarConnection.CONNECTION_TYPE_NATIVE -> "Android Automotive OS 上で実行中";
            default -> "Android Auto 未接続";
        });
    }

    void dismiss() {
        connection.removeObserver(listener);
        if (vehiclePicker!=null) vehiclePicker.dismiss();
        if (reader!=null) reader.interrupt();
        if (cancellation!=null) cancellation.cancel();
    }

    private Signals.Profile selectedProfile() {
        return Signals.Profile.values()[profile.getSelectedItemPosition()];
    }

    private void logSummaryMessage(String s) { logSummary.setText(s); }

    void openLog(Uri uri) {
        if (reader!=null || !dialog.isShowing()) return;
        Signals.Profile format=selectedProfile();
        CancellationSignal signal=new CancellationSignal();
        cancellation=signal;
        logButton.setEnabled(false);
        logSummaryMessage("記録を読み込み中…");
        reader=new Thread(() -> {
            String summary;
            try (var asset=activity.getContentResolver().openAssetFileDescriptor(uri,"r",signal)) {
                if (asset==null) throw new IOException("記録を開けません");
                try (var in=asset.createInputStream()) {
                    summary=CanRecording.read(in,format).describe();
                }
            } catch (IOException e) { summary="読み取り失敗  "+e.getMessage(); }
              catch (RuntimeException | OutOfMemoryError e) { summary="記録を開けません"; }
            String text=format.name+"  •  オフライン\n"+summary;
            activity.runOnUiThread(() -> {
                if (signal.isCanceled() || !dialog.isShowing()) return;
                reader=null;
                cancellation=null;
                logButton.setEnabled(true);
                logSummaryMessage(text);
            });
        },"local-can-log");
        reader.start();
    }

    private int dp(int n) { return Math.round(n*activity.getResources().getDisplayMetrics().density); }
    private TextView note(String text) {
        TextView t=new TextView(activity);
        t.setTextSize(14);
        t.setTextColor(0xffd1dce4);
        t.setLineSpacing(dp(3),1);
        t.setText(text);
        t.setPadding(0,dp(6),0,dp(6));
        body.addView(t);
        return t;
    }
    private void section(String s) {
        TextView t=note(s);
        t.setTextSize(17);
        t.setTextColor(0xff71f0ca);
        t.setPadding(0,dp(12),0,dp(4));
    }
    private Button button(String s) {
        Button b=new Button(activity);
        b.setAllCaps(false);
        b.setText(s);
        body.addView(b,-1,-2);
        return b;
    }
    private EditText number(String name,float v) {
        note(name);
        EditText e=new EditText(activity);
        e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
        if (v>0) e.setText(Float.toString(v));
        body.addView(e);
        return e;
    }
    private void flag(String key,String name,boolean value) {
        CheckBox b=new CheckBox(activity);
        b.setText(name);
        b.setChecked(prefs.getBoolean(key,value));
        flags.put(key,b);
        body.addView(b);
    }
    private Spinner spinner(int id,String[] values,int index) {
        Spinner s=new Spinner(activity);
        s.setId(id);
        var list=new ArrayAdapter<>(activity,android.R.layout.simple_spinner_item,values);
        list.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(list);
        s.setSelection(index);
        body.addView(s,-1,dp(48));
        return s;
    }

    private void showSuggestion() {
        VehicleSpecs.Spec spec=specs==null ? null : specs.suggest(selection);
        suggestion.setVisibility(spec==null ? View.GONE : View.VISIBLE);
        if (spec==null) {
            suggestion.setOnClickListener(null);
            return;
        }
        suggestion.setText(String.format(Locale.US,"%s  •  %s m\n%s の候補を入力",
                spec.platform(),Float.toString(spec.wheelbase()),spec.profile().name));
        suggestion.setOnClickListener(v -> {
            wheelbase.setText(Float.toString(spec.wheelbase()));
            profile.setSelection(spec.profile().ordinal());
        });
    }

    void selectVehicle(String item) {
        selection=item.equals("未選択") ? "" : item;
        vehicle.setText(selection.isEmpty() ? "車名・年式・fork を検索" : selection);
        profile.setSelection(0);
        wheelbase.setText("2.7");
        showSuggestion();
    }

    private void chooseVehicle() {
        List<String> entries=new ArrayList<>();
        entries.add("未選択");
        try (var file=new BufferedReader(new InputStreamReader(activity.getAssets().open("vehicles.tsv")))) {
            String row;
            while ((row=file.readLine())!=null) entries.add(row.replace("\t","\n"));
        } catch (IOException e) {
            Toast.makeText(activity,"一覧を読み込めません",Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> search=new ArrayList<>(entries.size());
        for (String entry:entries) search.add(VehicleSpecs.searchKey(entry));
        EditText input=new EditText(activity);
        input.setId(R.id.vehicle_search);
        input.setSingleLine();
        input.setHint("例  Volkswagen   BMW   FrogPilot");
        ListView list=new ListView(activity);
        list.setId(R.id.vehicle_list);
        ArrayAdapter<String> adapter=new ArrayAdapter<>(activity,android.R.layout.simple_list_item_1,new ArrayList<>(entries));
        list.setAdapter(adapter);
        LinearLayout column=new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(input);
        column.addView(list,-1,dp(190));
        AlertDialog picker=new AlertDialog.Builder(activity).setView(column).create();
        vehiclePicker=picker;
        picker.setOnDismissListener(d -> vehiclePicker=null);
        list.setOnItemClickListener((p,v,i,id) -> {
            selectVehicle(adapter.getItem(i));
            picker.dismiss();
        });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence t,int start,int count,int after) {}
            public void afterTextChanged(Editable t) {}
            public void onTextChanged(CharSequence t,int start,int before,int count) {
                String[] words=VehicleSpecs.query(t.toString());
                adapter.setNotifyOnChange(false);
                adapter.clear();
                for (int i=0;i<search.size();i++) if (VehicleSpecs.matches(search.get(i),words)) adapter.add(entries.get(i));
                adapter.notifyDataSetChanged();
            }
        });
        picker.show();
    }

    private static String value(double n) {
        return Double.isFinite(n) ? String.format(Locale.US,"%.2f",n) : "—";
    }
    private void refresh() {
        if (!dialog.isShowing()) return;
        VisionEngine.Stats s=activity.last;
        if (s!=null) {
            var a=s.angles;
            progress.setProgress(a.percent);
            Intent i=activity.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            String power=i==null ? "—" : i.getIntExtra(BatteryManager.EXTRA_LEVEL,0)+"%  "+
                    (i.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0 ? "給電中" : "バッテリー")+
                    "  電池 "+i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,0)/10f+"°C";
            String sync=s.mono ? "" : String.format(Locale.US,"\n%s %.2f ms",
                    Float.isFinite(s.mainRowMs+s.wideRowMs) ? "中央行の露光差" : s.physicalTime ? "先頭行の露光差" : "画像の時刻差",s.skewMs);
            String advice=s.thermal>=3 ? "\n高温  冷却が必要です" : "";
            if (s.timeUs>=0) advice+="\n録画用の一時校正";
            else if (!Double.isFinite(s.ego)) advice+="\n車速が確定するまで校正を保留";
            else if (s.ego<=Alignment.SPEED) advice+="\n低速のため校正を保留";
            else if (!Double.isFinite(s.gyro+s.acceleration)) advice+="\nIMU の同期を待機中";
            telemetry.setText(String.format(Locale.US,
                    "%s   %d / 50 ブロック   高さ %.2f m\n左右 %+.2f°   上下 %+.2f°   ロール %+.2f°\n角度のばらつき  左右 %.2f° / 上下 %.2f°\n%s%s\n%s  %s km/h  操舵角 %s°  CAN %d 件\nジャイロ %s °/s  加速度 %s m/s²\n入力 %s ms   推論まで %s ms   描画提出まで %s ms\n%s  熱状態 %d%s",
                    a.label(),a.blocks,s.height,Math.toDegrees(a.yaw),Math.toDegrees(a.pitch),Math.toDegrees(a.roll),
                    Math.toDegrees(a.yawSpread),Math.toDegrees(a.pitchSpread),activity.optics(),sync,s.speedSource,value(s.ego*3.6),value(s.steer),activity.received(),
                    value(Math.toDegrees(s.gyro)),value(s.acceleration),value(s.inputMs),value(s.inputMs+s.latencyMs),value(activity.display.latencyMs()),power,s.thermal,advice+activity.vwStatus()));
        } else telemetry.setText("入力待ち");
        telemetry.postDelayed(this::refresh,1000);
    }
    private float read(EditText field,float min,float max,boolean optional) {
        String text=field.getText().toString().trim();
        if (optional && text.isEmpty()) return 0;
        try {
            float n=Float.parseFloat(text);
            if (n>=min && n<=max) return n;
        } catch (NumberFormatException ignored) {}
        field.requestFocus();
        field.setError(min+" 〜 "+max+" m");
        return Float.NaN;
    }
    private void apply() {
        float h=read(height,.4f,3.5f,true), base=read(wheelbase,1.5f,5,false);
        if (!Float.isFinite(h+base)) return;
        Network n=Network.values()[networks.getSelectedItemPosition()];
        VideoOptics.Lens lens=VideoOptics.Lens.values()[recording.getSelectedItemPosition()];
        Signals.Profile p=selectedProfile();
        boolean gps=flags.get("gps").isChecked();
        boolean reload=reset || n!=Network.selected(prefs.getString("network",""))
                || activity.replaying() && lens!=VideoOptics.Lens.selected(prefs.getString("videoLens",""))
                || activity.replaying() && flags.get("sourcePreview").isChecked()!=prefs.getBoolean("sourcePreview",true)
                || p!=Signals.Profile.parse(prefs.getString("profile",""))
                || gps!=prefs.getBoolean("gps",false) || h!=prefs.getFloat("height",0)
                || base!=prefs.getFloat("wheelbase",2.7f)
                || flags.containsKey("beam") && flags.get("beam").isChecked()!=prefs.getBoolean("beam",true)
                || flags.containsKey("fastCapture") && flags.get("fastCapture").isChecked()!=prefs.getBoolean("fastCapture",true)
                || flags.containsKey("steady") && flags.get("steady").isChecked()!=prefs.getBoolean("steady",true)
                || flags.containsKey("light") && flags.get("light").isChecked()!=prefs.getBoolean("light",true);
        SharedPreferences.Editor edit=prefs.edit().putString("vehicle",selection).putString("profile",p.name())
                .putString("network",n.name()).putString("videoLens",lens.name()).putFloat("height",h).putFloat("wheelbase",base);
        flags.forEach((key,b) -> edit.putBoolean(key,b.isChecked()));
        dialog.dismiss();
        activity.applySettings(edit,reload,reset);
        if (gps && activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)
            activity.requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},3);
    }
}
