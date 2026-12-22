# Droidpilot for Android

Flowpilot の発想を引き継ぎ、スマートフォンのカメラや録画で [openpilot 1.0.1](https://github.com/commaai/openpilot/tree/1b90e806774cb4e1e00b6621da6e5e890a5c3748) の映像認識を評価する実験用アプリです。Android 版は [android/](android/) にあります。

**車両の制御は行いません。** 動画と停車中のベンチ試験に使用してください。画面の線や距離はモデルの推定値で、誤認識や遅延があります。運転判断には使用できません。下部の上流版の車種・運転支援・セットアップの説明は Android 版には適用されません。

### APK の使い方

Android 11 以上の arm64 端末に `DroidOpenpilot-debug.apk` をインストールします。0.6.0 は 8 種類のモデルを同梱し、同じ重みの配布元を含めて 12 項目から選べます。root、Termux、インターネット接続は不要です。Wi-Fi OBD2 の診断時だけアダプターのローカルネットワークを使用します。アプリはカメラ映像や位置情報を保存・送信しません。

1. 横向きでアプリを開き、ライブ撮影にはカメラの使用を許可します。小画面をタップすると表示が入れ替わります。「停止」やバックグラウンドへの移行で撮影と推論が止まります。
2. 「動画」から回転情報のない横長の動画を選びます。H.264 の MP4 で動作を確認しています。動画は単眼として扱い、音声は使いません。「設定」の「録画の入力画角」で投影条件を選びます。元の画角での表示をオフにするとモデルに渡した全景を確認できます。一時停止、再開、先頭からの再解析ができます。「カメラ」でライブに戻ります。
3. 「設定」でモデルを選び「適用」を押すと、推論履歴を初期化して読み込みます。動画は先頭から再開します。モデルの読み込み中はカメラが止まります。表示項目だけの変更では推論を継続します。
4. 白は車線、橙は道路端、緑は予測進路、黄色のマーカーは先行車候補、黄色の点列は模擬前輪角と速度を保った場合の 1.5 秒先までの軌跡です。車線と先行車はモデルの確率が 50% 以上で表示します。「不確かさ」で左右車線の横位置と先行車の距離にモデル推定の標準偏差を表示できます。確率や標準偏差から実車での安全性は判断できません。

### モデルと推論

| 選択肢 | 入力 | 実行方法 |
| --- | --- | --- |
| openpilot 1.0.1 | 標準・広角 | LiteRT GPU と ONNX Runtime CPU |
| FrogPilot Cheddar / Smoked Cheddar | 標準・広角 | 同上 |
| dragonpilot / StarPilot（NewestSunnyUpdate） | 標準・広角 | 2 段のネットワークを接続し、進路と状態を更新 |
| sunnypilot / ZoomPilot / ErichMoraga / FrogPilot Crumbly Cheddar | 標準・広角 | 照合した版の重みが公式と一致するため共有 |
| IchiroPilot / ArnePilot 0.8.3 / AlexandreSato | 標準側のみ | 旧単眼モデル。連続画像と各モデル固有の出力形式を CPU で処理。自動の高さ推定なし |

- [取得元と SHA-256](android/prepare_model.py) を固定します。選べるのは互換性を確認した版の推論モデルです。各 fork の制御や UI は含みません。Sato は [AlexandreSato/openpilot-mine](https://github.com/AlexandreSato/openpilot-mine) から取得しています。任意の外部コードや pickle は読み込みません。
- GPU の起動時に既知の入力で照合し、利用できない場合は CPU に切り替えます。M07 は CPU を使用します。NPU は使用しません。右ハンドルを想定し、対応モデルの遅延入力は 0.2 / 0.4 秒です。
- ライブでは推論と描画の両方を 20 Hz 目標にします。推論は進路の計算が完了した回数です。描画は両画面が同じ新規フレームを描き、Android の描画キューに提出した回数です。表示の数値は約 200 ms ごとに更新します。設定では実時間と同期できる機種で、主カメラ先頭行の露光中央から入力・推論完了・描画提出までの各遅延を確認できます。液晶や有機 EL パネルが発光するまでの遅延は含みません。
- Pixel 4a (5G) と 6a では「低遅延の二眼撮影」で 60 fps を優先し、50 ms 周期で選んだペアを処理します。遅れた入力は間引きます。4a (5G) は両レンズとも 640×480 が既定で、「低負荷の二眼入力」をオフにすると 1024×768 を優先します。6a は 1280×720 を優先します。連続性能や減光を選んでも描画の目標は同じです。
- Android の熱状態が SEVERE に達するとライブ推論目標を 15 Hz に制限し、3 秒続くと 10 Hz に下げます。対応カメラは 15 fps に下げます。CRITICAL では停止します。給電、日射、通風、他の発熱源で結果が変わります。連続試験では電池残量を確認し、背面に風を当てて放熱してください。

### 二眼とキャリブレーション

- Camera2 の論理カメラからセンサーの向きが 90° の背面レンズを選び、Pixel ではズーム比を下限にします。2 台の露光中央時刻に行の読み出し時間を反映して対応付けます。Pixel の二眼は両方の物理露光時刻が得られる組に限定します。他の機種では取得できなければ画像時刻で対応付けます。「露光時刻差」と「時刻差」を区別します。同期許容幅は撮影周期の半分に約 0.85 ms を加えた値です。ハードウェア同期は保証できません。
- Pixel 4a (5G) と 6a は標準と超広角の同時入力を使用します。XREAL Beam Pro（X4100）は Camera2 の論理カメラ 3 が背面 0 と 2 を含む場合に、同じ画角の 2 台を同時使用します。各レンズの映像を中央と全景の入力に分けます。端末の基線が既知の約 9.5 mm の場合に限り、方向を保って [メーカー公称 50 mm](https://www.xreal.com/beampro/) に補正します。映像から実測した外部パラメータではありません。設定で単眼に戻せます。
- Nothing A015 は OS が背面広角をシステム専用にしています。arrows M07 は背面の同時オープンが拒否されるため標準と広角を選択します。単眼の「全景側」と「中央」は同じ画像の別々の切り出しです。前面カメラは起動しません。REDMAGIC Air は未検証です。
- Google の公称画角は [4a (5G)](https://support.google.com/pixelphone/answer/16043605?hl=ja) が 77° / 118.7°、[6a](https://support.google.com/pixelphone/answer/7158570?hl=ja) が 77° / 114° です。実際の切り出し後の水平画角は設定で確認できます。Camera2 の工場校正値、撮影ごとの中心点・クロップ、歪み係数と相対回転を使います。地面の視差は取付高さと基線から補正します。端末側の歪み補正を二重にかけません。工場値がなければ焦点距離とセンサー寸法から推定し、取得状況は設定に表示します。
- [公式のカメラ定義](openpilot/common/transformations/camera.py) では OS04C10 が 1344×760、焦点距離 1141.5 / 425.25 px、AR0231 と OX03C10 が 1928×1208、2648 / 567 px です。端末ごとの実際の内部パラメータから [MEDMODEL と SBIGMODEL](openpilot/common/transformations/model.py) の各 512×256 に投影します。仮想焦点距離は 910 / 455 px、中心は (256, 47.6) / (256, 151.8) です。画角を合わせても解像力・露出・夜間の感度は機種ごとに異なります。
- [校正処理](android/src/main/java/dev/droidopenpilot/vision/Alignment.java) は [calibrationd](openpilot/selfdrive/locationd/calibrationd.py) の mici 用角度制限と更新式を使用します。前進速度と独立した車速がともに 15 mph（約 24 km/h）を超え、ヨー角速度が毎秒 2° 未満のときに学習します。初期 100 点後、100 点のブロックを 5 個集め、最大 50 個まで保持します。ばらつきが取付ずれの条件に達すると再校正します。
- 「設定」に進捗・取付角・推定高さ・時刻同期した IMU と車速を表示します。地面から主レンズ中心までの実測値は 0.4〜3.5 m で指定でき、空欄で自動に戻ります。初期値は 1.22 m です。ライブ校正はモデルとレンズ選択ごとにブロック単位で保存します。取付変更後は全モデルの校正をリセットできます。
- ライブの車速源は受信 CAN または任意の GNSS です。GNSS を有効にする場合のみ正確な位置情報の許可が必要です。フレーム時刻より前の IMU 80 ms、CAN 250 ms、GNSS 1.5 秒までを採用します。双方の速度差が 3 m/s を超えたときは学習しません。
- 動画は車速がないため、モデルの前進推定を代用します。自動設定では先頭約 0.8 秒から消失点を推定し、安定した場合は水平約 61° を仮定します。推定できなければ水平約 74°、基準点は幅の 50%・高さの 60% から開始します。消失点から焦点距離を実測する機能はありません。レンズが分かるときは補正済みの録画に合う画角を手動指定できます。動画の校正はライブに保存しません。動画の 50 ms 区間ごとに最初のフレームを処理するため、再生速度と処理速度は異なります。

### 車両情報・VW・Black Panda

「設定」で車名、年式、パッケージ、fork 名を検索できます。Golf 8.5 はこのアプリ独自の診断候補です。[車種一覧の作成元](android/vehicle_catalog.py) は公式の `docs/CARS.md` と固定した各 fork の公開情報です。掲載は当該プロジェクトでの記載を示し、この APK での車両制御や個別車種の動作保証を意味しません。検索対象は重複をまとめて 684 件です。車名と年式が固定した定義に一致する 337 件でホイールベース、そのうち 206 件で受信形式を提案します。実際の車台や信号と一致するときだけ候補を適用してください。一覧だけの項目では手動で指定します。

- VW MQB、MQB Evo、MEB、MLB、PQ、BMW E9x / E8x、Toyota、Honda、Hyundai、Subaru の一部の信号を [opendbc](https://github.com/commaai/opendbc/tree/66b4002800e30b0ca28f91f73e7dd872da147c76) に基づいて読み取ります。バス 0 の標準 ID、Classic CAN が対象です。車速・操舵角などの利用可能な項目は形式で異なります。車両のチェックサムやカウンターを全形式で検証する実装はありません。
- BMW E82 / E90 は [BMW-E8x-E9x](https://github.com/BMW-E8x-E9x/openpilot/tree/51113899d1fbe5803b2836552c55dd318a220b1c) 由来の車速・操舵角・ヨーレート用の受信形式も選べます。opendbc の BMW 定義とは信号の位置と係数が異なります。
- VW では [App-Connect](https://www.volkswagen.co.jp/ja/connectivity/app-connect.html) と車台の通信規格を分けて確認します。[CarConnection](https://developer.android.com/reference/androidx/car/app/connection/CarConnection) で Android Auto の投影接続と Android Automotive OS を区別します。認識画面はスマートフォン側に表示します。[Android Auto の対応カテゴリ](https://developer.android.com/training/cars) に車線認識画面は含まれず、純正ディスプレイへの直接表示は未対応です。外部画面オプションは Android が公開する保護されたプレゼンテーション用画面で、CAN による停車確認中のみ診断値を表示します。
- USB ホスト対応スマートフォンに Black Panda を OTG で接続し「Panda」から USB アクセスを許可します。機種・ファームウェア・パケット版・状態応答長を読み取ります。ハードウェア 3、CAN v4 で「CAN 受信開始」を選ぶと受信を続けます。「受信停止」や画面を離れる操作で停止します。USB パケットのチェックサムを検査し、送信のエコーや拒否フレームを除外します。送信、設定の書き換え、ファーム更新は行いません。
- [Black Panda](https://github.com/commaai/panda/blob/6ec0c80754cffab078001c4b73b313abbaf38629/board/boards/black.h#L191) は Classic CAN 専用です。8 バイトの信号でも CAN FD で届く場合があります。CAN パケット版 4 は Panda とホスト間の形式です。車両の CAN FD 対応を表しません。車両経由の実機受信は未検証です。
- 「CAN 記録を調べる」で、選んだ受信形式に合わせて ASCII の `candump -L` 記録（通常は `can0`、Golf 8.5 診断のみ `can0`・`can1`・`can2`、32 MiB まで）をオフラインで集計します。記録の値はライブ校正や外部画面の停車判定に入りません。

| 受信形式 | 8 バイトの車速と操舵角 | CAN FD の四輪速（記録の解析） |
| --- | --- | --- |
| MEB（ID.4 2021〜23） | ESP_21、LWI_01 | ESC_51、48 バイト |
| MEB 2024（ID.4 2024〜25） | ESP_21、LWI_01 | ESC_51、64 バイト |
| MQB Evo | ESP_19、LWI_01 | ESP_NEW_1、48 バイト |
| Golf 8.5 日本仕様候補（診断のみ） | ESP_21、LWI_01 | ESC_51、64 バイト |

ID.4 の年式区分は [opendbc の車両定義](https://github.com/commaai/opendbc/blob/66b4002800e30b0ca28f91f73e7dd872da147c76/opendbc/car/volkswagen/values.py) に基づきます。同じ CAN ID でも MEB と MQB Evo は操舵角の係数が異なります。MQB Evo は [DBC](https://github.com/commaai/opendbc/blob/66b4002800e30b0ca28f91f73e7dd872da147c76/opendbc/dbc/vw_mqbevo.dbc) に沿った解析用です。Golf 8・8.5、Passat B9 の車種適合は未確認です。Golf 7、Passat B8、Passat NMS の記録はそれぞれの世代にのみ使用します。

- 操舵はアプリ内の単軌モデルでシミュレーションします。対応モデルの横加速度と車速から曲率を求め、旧モデル・dragonpilot・StarPilot は予測進路を使います。ホイールベースの初期値 2.7 m と仮の前輪角速度上限 25°/s は試験用です。模擬前輪角と CAN から受けるハンドル角は別の値です。制御指令を生成・送信する機能はありません。

#### Black Panda の 10 秒テスト

1. まず CAN 側を接続せず、スマートフォンと Black Panda をデータ通信対応の USB OTG ケーブルで直接つなぎます。1 台の Panda はスマートフォン 1 台ずつで確認します。
2. Droidpilot で「Panda」を押し、Android の USB アクセスを許可します。Black Panda と CAN パケット版 4 が表示されたら「10秒テスト」を選び、結果が出るまでアプリを前面に保ちます。「診断中止」または画面を離れる操作で中断します。
3. USB 応答は空の読み取りも含みます。単体で USB 応答があり、読取エラーがなく、CAN 受信が 0 件なら USB の疎通まで確認できています。CAN 受信には信号が流れるベンチなどが必要です。受信件数にはエコー、拒否、末尾の未完パケットは含みません。
4. 車速や操舵角の候補を数えるときは、信号源に合う受信形式を「設定」で適用し、同じテストを繰り返します。候補はバス 0 の標準 ID の Classic CAN から集計します。テスト中の値はライブの校正・停車判定には使用しません。

アプリの専用キャッシュには直近の診断日時と集計またはエラーだけを残します。Panda を外して「Panda」を押すと前回の結果を確認できます。Android によるキャッシュ消去後は表示されません。USB で PC に戻してから開発版の結果を読む場合は `adb -s "$SERIAL" shell run-as dev.droidopenpilot.vision cat cache/panda-check.txt` を使えます。接続中も PC で確認したい場合だけ、同じ信頼できる Wi-Fi で Android のワイヤレスデバッグをペア設定します。試験後はオフにします。

#### 実車を使わない受信ベンチ

USB ホストは Panda 1 台につき 1 台です。Black Panda の物理入力を確認する場合、車両から完全に切り離した Classic CAN バスに独立した信号源を用意します。PC 側に 2 チャネルの USB-CAN を使うと、一方を信号源、もう一方を正常受信時に ACK を返すノードにできます。受信専用の Panda が ACK を返すとは限りません。ACK は CAN フレームの受信確認です。

- 機器に合うブレークアウト、短いツイストペア、信号基準線、バス両端の 120 Ω 終端を用意します。内蔵終端を含めて 2 個とし、電源を切って CAN H–L 間が約 60 Ω であることを確認します。コネクタと給電条件は機器の資料で確認してください。
- 各機器の通信速度を合わせ、Classic CAN のみのテスト信号で確認します。1 台の Black Panda を OTG でスマートフォンに順に接続します。2 台で同時に物理受信を試す場合は、受信機がもう 1 台必要です。
- CAN FD の受信には FD 対応の受信機とアプリ側の対応が必要です。Red Panda の試験機能は下記の識別条件に合う機器での受信のみです。バスの速度設定・初期化・通信モード切り替えは行いません。

### Golf 8.5 診断と Wi-Fi OBD2

上部の「車両」を開くと撮影・推論を止めます。「通信なしで試す」は合成の ELM327 応答と [18 件の CAN 例](android/src/main/assets/golf85-example.txt) を処理します。例に含まれる故障コード P0133 は架空の値です。実際の診断は安全に駐車した状態で行ってください。

#### Wi-Fi アダプターで標準 OBD を読む

1. 端末を手持ちの ELM327 互換アダプターの Wi-Fi に接続します。インターネットなしでも接続を維持し、同じ機器を使用中の他の診断アプリを終了します。ワイヤレスデバッグは不要です。
2. 「車両」の IP とポートを機器の説明書に合わせます。初期値は `192.168.0.10` と TCP `35000` です。表示される端末の IP と機器の IP は別です。端末と同じサブネットのプライベート IPv4 にだけ Wi-Fi ソケットを開きます。探索、自動再接続、モバイル通信への切り替えはありません。
3. 「機器だけ確認」は `ATI` と `ATRV` で識別名と電圧を読みます。機器の応答だけでは車両との通信を確認できません。
4. 「停車中に診断」で照会内容を確認し「読み取る」を押します。ISO 15765-4 CAN の標準 OBD2 を対象に、対応 PID、警告灯・コード数、車速、回転数、水温、エンジン負荷、スロットル開度と保存済み排出ガス関連 DTC を一度読みます。車両への要求は Mode 01 と 03 に限定します。設定変更、消去、VIN 取得、任意コマンドの送信はありません。`NO DATA` は未取得です。
5. 「中止」、画面移動、通信切断、タイムアウトで終了します。接続先をアプリ設定に、直近の機器確認または車両照会の結果を専用キャッシュに保存します。USB で戻した開発版は `adb -s "$SERIAL" shell run-as dev.droidopenpilot.vision cat cache/obd-check.txt` で結果を読めます。

[ObdDecoder](android/src/main/java/dev/droidopenpilot/vision/ObdDecoder.java) は [pires/obd-java-api 74c688fe](https://github.com/pires/obd-java-api/tree/74c688fe8d421bcfd90d1d3151161ccb1d2a86c9) の単位換算・DTC 解釈を移植しました。[Apache 2.0](android/src/main/assets/obd-java-LICENSE.txt) 適用部分です。ELM のプロンプトと分割応答に長さ・時刻の上限を設け、ヘッダーがあるときは同じ ECU の応答だけを採用します。ヘッダーのない複数 ECU は対応項目だけを合算し、矛盾する測定値を除外します。標準 OBD だけでは VW 固有のカメラ・ゲートウェイ・操舵 ECU の部品番号や CAN FD 適合は判定できません。

#### MQB Evo 2024 候補の受信解析

- 「車両」→「記録を開く」で `candump -L` を読みます。「設定」からも受信形式を指定して解析できます。車名検索で「Golf 8.5」を選ぶと、[日本仕様のハッチバック](https://www.volkswagen.co.jp/idhub/content/dam/onehub_pkw/importers/jp/pc/volkswagen/news/2025/info_250110_1_web.pdf) のホイールベース 2.62 m と診断専用形式を提案します。Variant には適用しません。
- 「設定」で「VW Golf 8.5 日本仕様候補」を適用した場合、USB は「Panda」→「10秒テスト」のみです。黒Panda は Classic CAN のみです。Red Panda はハードウェア種別 7 で、[従来の CAN v4](https://github.com/commaai/panda/blob/6ec0c80754cffab078001c4b73b313abbaf38629/board/can_definitions.h) または [新しいパケット版の識別方法](https://github.com/commaai/panda/blob/2ac5253ddb7f7533b7f082796cb7016ef71fdd1e/python/constants.py) で `83E460B9`・`75ABF276` と一致する場合だけ診断受信を許可します。赤の実機は未確認です。Panda 経由で車両に CAN フレームを送る処理はありません。
- [Golf85](android/src/main/java/dev/droidopenpilot/vision/Golf85.java) が各バスを別々に集計します。標準 ID のみを読み、長さ、CRC-8/H2F、カウンターの重複・飛び、品質フラグや範囲を照合します。CRC の対象が先頭部分だけの形式もあります。0x0FC の 48 B 版は 64 B 版と区別して除外します。車速と四輪平均の範囲は別々に表示します。
- [empatidf de623f68](https://github.com/empatidf/opendbc/tree/de623f68468d40c8a2d1af08c3c62b5e0cddb1b1) の受信定義・検査方法を元に、[infiniteCable2 e2144d1d](https://github.com/infiniteCable2/opendbc/tree/e2144d1d70a2f061cf4c1a13909a4cc4928baf38) の操舵角・トルク・ヨー角速度・曲率・停止フラグ、[xiaoxx970 golf8-release 7ea3db25](https://github.com/xiaoxx970/opendbc/tree/7ea3db25ac08bcebb5ae08aee2ceb6050bd27f26) の左右の表示距離等を照合しました。ACC、純正クルーズ、Travel Assist、操舵状態は記録末尾の値と変化回数を表示します。ACC_19 の設定値・表示距離は CRC 検査対象外です。
- Golf 8.5 実車の信号配置と係数は未確認です。他車の信号でも一致します。受信結果は車名の自動判定、ライブ校正、外部表示の停車判定、車両制御には使用しません。Panda も OBD も不要な試験には `VehicleDiagnosticsTest` と `PandaBenchTest` を使います。合成例をファイルと分割した Panda 受信パケットの両方で読み、集計の一致を検査します。追加の記録照合はローカルデータを用意した場合に限ります。短いフレームの FD 情報が失われている記録から、黒Panda で実際に届く件数は推定できません。

[opendbc MIT](android/src/main/assets/opendbc-LICENSE.txt) · [MQB Evo 参照元の追加ライセンス](android/src/main/assets/mqbevo-LICENSE.txt)

> This software is licensed under a custom license requiring permission for use.
>
> This project uses software from Haibin Wen and SUNNYPILOT LLC and is licensed under a custom license requiring permission for use.

### ビルドとテスト

JDK 21、[Rust](https://rustup.rs/)（rustc 1.90 で検証）、Android SDK Platform 35、Build Tools 35、NDK 27.2.12479018、CMake 3.22.1、[uv](https://docs.astral.sh/uv/) を用意し、`ANDROID_HOME` を設定します。初回ビルドで Gradle、依存ライブラリ、モデルを取得します。上流のサブモジュールの展開は不要です。

```sh
cd android
rustup target add aarch64-linux-android
./gradlew assembleDebug testDebugUnitTest lintDebug
adb -s "$SERIAL" install -r build/outputs/apk/debug/DroidOpenpilot-debug.apk
adb -s "$SERIAL" shell am start -n dev.droidopenpilot.vision/.VisionActivity
```

`SERIAL` は `adb devices -l` に表示されたテスト対象の端末です。実機テストには画面ロックを解除した対象端末とカメラ権限が必要です。

```sh
./gradlew assembleDebugAndroidTest
adb -s "$SERIAL" install -r -t build/outputs/apk/androidTest/debug/DroidOpenpilot-debug-androidTest.apk
pkg=dev.droidopenpilot.vision
adb -s "$SERIAL" shell am instrument -w "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
```

[モデル準備処理](android/prepare_model.py) は 1.0.1 と各 fork のファイルを固定した SHA-256 で検証します。[encoder.py](android/encoder.py) はこの版に固有のノード順と重みを使って画像部分を LiteRT に変換し、後段を ONNX に分離します。CPU 用のモデルでは元の精度で重みを保存し、計算時に FP32 へ変換します。モデルを更新する場合は分割点、出力スライス、状態、画像レイアウトと参照値を再確認してください。

[Rust の画像処理](android/src/main/rust/pixels.rs) は 画角と歪み補正の参照表を再利用し、arm64 の NEON で画素を並べ替え、2 時点の入力を正規化し、プレビューを生成します。CMake が rustc で直接ビルドします。JNI 側でバッファの長さを検査し、カメラ画像は再利用するフレームに直接書き込みます。モデル切り替え時は旧セッションの処理と解放を待ちます。公式と Smoked Cheddar では変換後の画像エンコーダがバイト単位で一致することを確認し、そのファイルだけを共有します。

実機テストの `PipelineTest` は 720p 相当の合成入力を使い、準備 80 回の後に 400 回の前処理と表示画像生成を測ります。カメラ、推論、画面描画の時間は含みません。`RecoveryTest` は不正なバッファ、空の動画からの復帰、連続した再起動を検査します。実際のメモリ枯渇や Android によるプロセス終了を再現する試験ではありません。

`PandaBenchTest` は USB ホスト機能と合成パケットの分割、復号、誤り検出、信号の失効を確認します。USB 機器は開きません。`CanTraceTest` は任意の記録照合用です。車速と操舵角の行だけを抽出した `candump -L` の記録と、DBC などで独立に求めた正解値を行順に用意します。正解値は車速なら `v 36.0`（km/h）、操舵角なら `a -2.8`（度）のように 1 行 1 件です。

```sh
adb -s "$SERIAL" shell -T run-as "$pkg" dd of=cache/sample.log bs=65536 < sample.log
adb -s "$SERIAL" shell -T run-as "$pkg" dd of=cache/sample.values bs=65536 < sample.values
adb -s "$SERIAL" shell am instrument -w -e class "$pkg.CanTraceTest" \
  -e canTrace sample -e canProfile MQB "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
```

同じ記録を使って [Panda の受信処理を模擬する](android/replay_panda_rx.py) 場合は、上のテスト APK を入れてから次を実行します。入力は VW の車速・操舵角だけを抜き出した Classic CAN の `sample.log` と同名の `sample.values` です。形式は `MQB`、`EVO`、`PQ`、`MEB`、`MEB24` から選びます。

```sh
python3 replay_panda_rx.py MQB sample.log "$SERIAL_A" "$SERIAL_B"
```

PC で Panda v4 の受信パケットを組み立て、記録の時刻に合わせて ADB で各テストへ送ります。`--fast` で待ち時間を省略できます。端末側は分割した入力を `PandaCan` に渡し、`Signals` の各値を正解値と比較します。USB 機器や車両への出力はありません。ADB やファイルのバッファリングがあるため、実機の CAN 通信遅延は測れません。

arm64 の開発機では Android 端末を使わずに Rust の処理を確認できます。上と同じく `android/` で実行します。

```sh
mkdir -p ../.tmp
rustc --edition=2021 -O --test src/test/rust/pixels_test.rs -o ../.tmp/pixel_tests
../.tmp/pixel_tests
```

ローカルテストは YUV のストライド、画素順、投影、表示色、自動補正、Panda の診断表示と CAN 受信処理を検査します。実機では CPU 参照値、画像履歴を含むバックエンド間の誤差、ネイティブ描画を照合し、カメラの表示切替、停止、再開、画面再生成を検査します。

### 同じ録画を端末と PC で照合する

上のビルドとインストール後、`android/` で実行します。PC 側は FFmpeg と ffprobe が必要です。デバッグ版のテスト用キャッシュに動画を転送します。

```sh
clip=/path/to/landscape.mp4
mkdir -p ../.tmp/replay-result
adb -s "$SERIAL" shell -T run-as "$pkg" dd of=cache/sample.mp4 bs=65536 < "$clip"
adb -s "$SERIAL" shell am instrument -w -e class "$pkg.ReplayTest,$pkg.ReplayUiTest" \
  -e clip sample -e network RELEASE -e videoLens AUTO "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb -s "$SERIAL" exec-out run-as "$pkg" cat cache/sample.csv > ../.tmp/replay-result/device.csv
uv run --no-project --script replay.py --out ../.tmp/replay-result \
  --android-csv ../.tmp/replay-result/device.csv --use-device-angles "$clip"
```

[replay.py](android/replay.py) は動画全体で左右の確率が同時に 50% 以上だった割合を表示し、全モデル出力を NPZ に保存します。`--android-csv` を付けると、左右の判定とその元の値、推定進路の 10 点目の X/Y を照合します。CPU は数値の一致も検査します。校正の微小な差で画素選択が分かれるため、数値の切り分けには `--use-device-angles` で端末の各フレームと同一の投影を使います。GPU は混合精度のため平均・最大誤差を表示し、`--strict` 指定時に CPU と同じ許容誤差を適用します。端末 CSV を使わない場合は PC 側で消失点を推定せず、`--focal-ratio`、`--center`、`--horizon` による指定を使います。既定は 0.66、0.50、0.60 です。PC だけで複数動画を処理することもできます。`--fixed` は自動補正を無効にし、`--fixed --focal-ratio 0.46` で旧版の投影条件を再現します。実装間の一致や録画内での車線検出から、実車が操舵して車線内にとどまれるかは判断できません。

`ReplayTest` で `-e network RELEASE`（または `CHEDDAR`、`SMOKED`、`ICHIRO`、`DRAGON`、`STAR`、`ARNE`、`SATO`、`SUNNY`、`ZOOM`、`ERICH`、`CRUMBLY`）と `-e export <未使用の名前>` を指定すると、キャッシュに同名の CSV とビッグエンディアン float32 の DAT（1 フレーム 2580 個）を保存します。PC 側は `--network` に同じ名前を小文字で指定します。各モデルの結果は別の出力先に保存してください。手動で記録した横断線上の左右位置を `seconds,left_x,right_x` の CSV にし、[evaluate_route.py](android/evaluate_route.py) に `--labels`、`--width`、`--height`、`--scan` と DAT ファイルを渡すと、左右の同時表示率と位置誤差を分けて集計できます。予測進路が同じ横断線で左右の印の内側を通る地点数と、中心からの平均絶対偏差を車線幅の割合で出します。

`--spans` には動画を見て事前に決めた `start,end,direction` の CSV を指定します。開始・終了は秒単位で 0.05 秒刻み、終了点を除外し、方向は `left` / `right` / `straight` です。`clip` 列で動画名を追加した場合は `--clip` で選べます。模擬前輪角が左 −0.1° 未満、右 +0.1° 超、直進は絶対値 0.5° 未満のフレームを数えます。欠測は不一致に含めます。録画は一方向の評価で、操舵結果を次の映像に反映できません。

### 純正の校正処理と照合する

[evaluate_calibration.py](android/evaluate_calibration.py) は、このリポジトリの `calibrationd.py` の SHA-256 を確認してから、mici 用の計算と出力メッセージ生成を実行します。端末識別、設定ストア、メッセージの入れ物と回転の変換関数だけをホスト用に置き換えます。Android のセンサー入力や保存先の実装は別途テストします。

```sh
uv run --no-project --script evaluate_calibration.py --exercise
uv run --no-project --script evaluate_calibration.py ../.tmp/replay-result/device.dat
```

最初の例は JDK で APK と同じ `Alignment.java` を実行し、学習中・成立・範囲外・取付ずれの状態と、50 ブロックを超えた更新について、8,000 サンプルを 1 点ずつ照合します。2 番目は `ReplayTest` で `-e export` を付けて取得した同名の DAT と CSV を使い、各フレームを投影する直前の取付角・高さ・進捗を照合します。絶対許容誤差は 10⁻⁸ です。

### 二眼の描画・入力遅延を測る

給電・放熱できる台に端末を固定し、背面二眼で推論と表示を比較します。カメラ権限を許可し、画面ロックを解除して `android/` で実行します。テストは計測用 CSV を端末のキャッシュに作り、終了時にモデル設定を戻します。画像は保存しません。

```sh
mkdir -p ../.tmp
run="display-$(date +%s)"
adb -s "$SERIAL" shell am instrument -w -e class "$pkg.DisplayRateTest" \
  -e network RELEASE -e displayRun "$run" -e seconds 40 "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb -s "$SERIAL" exec-out run-as "$pkg" cat "cache/display-$run.csv" > "../.tmp/$run.csv"
python3 evaluate_display.py "../.tmp/$run.csv"
```

- 推論 50 回目以降の一意な描画フレームを記録します。[evaluate_display.py](android/evaluate_display.py) は推論回数・描画回数、表示抜け、二眼時差、入力・推論・描画提出までの累積遅延と各処理段階の時間を集計します。全体と 10 秒の各区間の最低速度、連続する提出の最大間隔を確認できます。
- 既定の合格基準は 30 秒以上、全体と各区間で推論・描画とも 19.5 Hz 以上、最大描画間隔 150 ms 以下、表示抜けなしです。二眼・実時間の露光情報・IMU・GPU 推論を必要とします。計測時間は 5〜120 秒で指定できます。短い試験は集計時に `--seconds` と `--window` を合わせてください。
- [集計コードのテスト](android/src/test/python/) は Python 3.11 以上と NumPy を用意し、`PYTHONPATH=. python3 -m unittest discover -s src/test/python` で実行できます。

### 二眼の連続試験

給電、冷却、空き容量を確認したベンチ上で実行します。試験中のカメラ画像は保存しません。画面ロックや切断で停止することがあります。権限を許可済みの端末で、ライブの確認後に次を実行すると 60 秒間の動作を確認できます。送風の有無、給電、画面の更新頻度をそろえて比較してください。短時間の測定や送風下の結果から、車内での持続性能は判断できません。

```sh
run="test-$(date +%s)"
duration=60
adb -s "$SERIAL" shell am instrument -w -e class "$pkg.SoakTest" \
  -e seconds "$duration" -e run "$run" "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb -s "$SERIAL" exec-out run-as "$pkg" cat "cache/soak-$run.csv" > "../.tmp/$run.csv"
python3 evaluate_soak.py --seconds "$duration" "../.tmp/$run.csv"
```

`mono=false` は二眼、`physical=true` は露光時刻を取得できた組です。実効 Hz は完了数の差を経過秒数で割ります。CSV の表示間隔は約 1 秒です。遅延の中央値は行ごとに `input_ms + app_ms` を計算した値から求めます。

[evaluate_soak.py](android/evaluate_soak.py)（Python 3.10 以上）は全体と各サンプルを起点とする約 30 秒間の実効 Hz を調べ、最も遅い区間と開始時刻を出します。既定の判定条件は二眼で 7,200 秒以上、全体と全区間で 19.5 Hz 以上、記録間隔は最大 2 秒、熱状態は SEVERE 未満です。判定条件は `--seconds` と `--floor` で変更できます。条件未達は終了コード 1、入力不備は 2 です。瞬間的なフレーム落ちや 50 ms ごとの完了を保証する試験ではありません。

---

## Upstream openpilot

<div align="center" style="text-align: center;">

<h1>openpilot</h1>

<p>
  <b>openpilot is an operating system for robotics.</b>
  <br>
  Currently, it upgrades the driver assistance system in 325+ supported cars.
</p>

<h3>
  <a href="https://docs.comma.ai">Docs</a>
  <span> · </span>
  <a href="https://docs.comma.ai/contributing/roadmap/">Roadmap</a>
  <span> · </span>
  <a href="https://github.com/commaai/openpilot/blob/master/docs/CONTRIBUTING.md">Contribute</a>
  <span> · </span>
  <a href="https://discord.comma.ai">Community</a>
  <span> · </span>
  <a href="https://comma.ai/shop">Try it on a comma four</a>
</h3>

Quick start: `bash <(curl -fsSL openpilot.comma.ai)`

[![openpilot tests](https://github.com/commaai/openpilot/actions/workflows/tests.yaml/badge.svg)](https://github.com/commaai/openpilot/actions/workflows/tests.yaml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![X Follow](https://img.shields.io/twitter/follow/comma_ai)](https://x.com/comma_ai)
[![Discord](https://img.shields.io/discord/469524606043160576)](https://discord.comma.ai)

</div>

<table>
  <tr>
    <td><a href="https://youtu.be/NmBfgOanCyk" title="Video By Greer Viau"><img src="https://github.com/commaai/openpilot/assets/8762862/2f7112ae-f748-4f39-b617-fabd689c3772"></a></td>
    <td><a href="https://youtu.be/VHKyqZ7t8Gw" title="Video By Logan LeGrand"><img src="https://github.com/commaai/openpilot/assets/8762862/92351544-2833-40d7-9e0b-7ef7ae37ec4c"></a></td>
    <td><a href="https://youtu.be/SUIZYzxtMQs" title="A drive to Taco Bell"><img src="https://github.com/commaai/openpilot/assets/8762862/05ceefc5-2628-439c-a9b2-89ce77dc6f63"></a></td>
  </tr>
</table>


## Using openpilot in a car

To use openpilot in a car, you need four things:
1. **Supported Device:** a comma four, available at [comma.ai/shop/comma-four](https://comma.ai/shop/comma-four).
2. **Software:** The setup procedure for the comma four allows users to enter a URL for custom software. Use the URL `openpilot.comma.ai` to install the release version.
3. **Supported Car:** Ensure that you have one of [the 325+ supported cars](docs/CARS.md).
4. **Car Harness:** You will also need a [car harness](https://comma.ai/shop/car-harness) to connect your comma four to your car.

We have detailed instructions for [how to install the harness and device in a car](https://comma.ai/setup). Note that it's possible to run openpilot on [other hardware](https://blog.comma.ai/self-driving-car-for-free/), although it's not plug-and-play.


### Branches

Running `master` and other branches directly is supported, but it's recommended to run one of the following prebuilt branches:

| comma four branch      | comma 3X branch        | URL                                    | description                                                                         |
|------------------------|------------------------|----------------------------------------|-------------------------------------------------------------------------------------|
| `release-mici`         | `release-tizi`         | openpilot.comma.ai                     | This is openpilot's release branch.                                                 |
| `release-mici-staging` | `release-tizi-staging` | openpilot-test.comma.ai                | This is the staging branch for releases. Use it to get new releases slightly early. |
| `nightly`              | `nightly`              | openpilot-nightly.comma.ai             | This is the bleeding edge development branch. Do not expect this to be stable.      |
| `nightly-dev`          | `nightly-dev`          | installer.comma.ai/commaai/nightly-dev | Same as nightly, but includes experimental development features for some cars.      |

For [chestnut](https://comma.ai/shop/chestnut), use the following installer URLs:

| branch                       | URL                                                        | description                                                                         |
|------------------------------|------------------------------------------------------------|-------------------------------------------------------------------------------------|
| `nightly-chestnut`           | installer.comma.ai/commaai/nightly-chestnut                | This is the bleeding edge development branch. Do not expect this to be stable.      |
| `nightly-chestnut-dev`       | installer.comma.ai/commaai/nightly-chestnut-dev            | Same as nightly, but includes experimental development features for some cars.      |

## To start developing openpilot

openpilot is developed by [comma](https://comma.ai/) and by users like you. We welcome both pull requests and issues on [GitHub](https://github.com/commaai/openpilot).

* Join the [community Discord](https://discord.comma.ai)
* Check out [the contributing docs](docs/CONTRIBUTING.md)
* Check out the [openpilot tools](tools/)
* Code documentation lives at [docs.comma.ai](https://docs.comma.ai)
* Information about running openpilot lives on the [community wiki](https://github.com/commaai/openpilot/wiki)

Want to get paid to work on openpilot? [comma is hiring](https://comma.ai/jobs#open-positions) and offers lots of [bounties](https://comma.ai/bounties) for external contributors.

## Safety and Testing

* openpilot observes [ISO26262](https://en.wikipedia.org/wiki/ISO_26262) guidelines, see [SAFETY.md](docs/SAFETY.md) for more details.
* openpilot has software-in-the-loop [tests](.github/workflows/tests.yaml) that run on every commit.
* The code enforcing the safety model is written in C, see [opendbc](https://github.com/commaai/opendbc#code-rigor) and [panda](https://github.com/commaai/panda#code-rigor) code rigor for more details.
* opendbc has software-in-the-loop [safety tests](https://github.com/commaai/opendbc/tree/master/opendbc/safety/tests) for every supported car.
* Internally, we have a hardware-in-the-loop [test suite](alfred.toml) that builds and tests openpilot on device.
* panda has additional hardware-in-the-loop [tests](https://github.com/commaai/panda/tree/master/tests/hitl).
* We run the latest openpilot in a testing closet containing 10 comma devices continuously replaying routes.

<details>
<summary>MIT Licensed</summary>

openpilot is released under the MIT license. Some parts of the software are released under other licenses as specified.

Any user of this software shall indemnify and hold harmless Comma.ai, Inc. and its directors, officers, employees, agents, stockholders, affiliates, subcontractors and customers from and against all allegations, claims, actions, suits, demands, damages, liabilities, obligations, losses, settlements, judgments, costs and expenses (including without limitation attorneys’ fees and costs) which arise out of, relate to or result from any use of this software by user.

**THIS IS ALPHA QUALITY SOFTWARE FOR RESEARCH PURPOSES ONLY. THIS IS NOT A PRODUCT.
YOU ARE RESPONSIBLE FOR COMPLYING WITH LOCAL LAWS AND REGULATIONS.
NO WARRANTY EXPRESSED OR IMPLIED.**
</details>

<details>
<summary>User Data and comma Account</summary>

By default, openpilot uploads driving data to our servers. You can also access your data through [comma connect](https://connect.comma.ai/). We use your data to train better models and improve openpilot for everyone.

openpilot is open source software, and users can disable data collection if they wish.

openpilot logs the road-facing cameras, CAN, GPS, IMU, magnetometer, thermal sensors, crashes, and operating system logs.
The driver-facing camera and microphone are only logged if you explicitly opt-in in settings.

By using openpilot, you agree to [our Privacy Policy](https://comma.ai/privacy). You understand that use of this software or its related services will generate certain types of user data, which may be logged and stored at the sole discretion of comma. By accepting this agreement, you grant an irrevocable, perpetual, worldwide right to comma for the use of this data.
</details>
