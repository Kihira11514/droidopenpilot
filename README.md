# Droidpilot for Android

Flowpilot の発想を引き継ぎ、スマートフォンのカメラや録画で [openpilot 1.0.1](https://github.com/commaai/openpilot/tree/1b90e806774cb4e1e00b6621da6e5e890a5c3748) の映像認識を評価する実験用アプリです。Android 版は [android/](android/) にあります。

**車両の制御は行いません。** 動画と停車中のベンチ試験に使用してください。画面の線や距離はモデルの推定値で、誤認識や遅延があります。運転判断には使用できません。下部の上流版の車種・運転支援・セットアップの説明は Android 版には適用されません。

### APK の使い方

Android 11 以上の arm64 端末に `DroidOpenpilot-debug.apk` をインストールします。0.4.1 では 5 モデルを同梱します。実行時の root、Termux、ネット接続は不要です。アプリはカメラ映像や位置情報を保存・送信しません。

1. 横向きでアプリを開き、ライブ撮影にはカメラの使用を許可します。小画面をタップすると表示が入れ替わります。「停止」やバックグラウンドへの移行で撮影と推論が止まります。
2. 「動画」から回転情報のない横長の動画を選びます。H.264 の MP4 で動作を確認しています。動画は単眼として扱い、音声は使いません。一時停止、再開、先頭からの再解析ができます。「カメラ」でライブに戻ります。
3. 「設定」でモデルを選び「適用」を押すと、推論履歴を初期化して読み込みます。動画は先頭から再開します。モデルの読み込み中はカメラが止まります。表示項目だけの変更では推論を継続します。
4. 白は車線、橙は道路端、緑は予測進路、黄は先行車候補です。車線と先行車はモデルの確率が 50% 以上で表示します。「不確かさ」で左右車線の横位置と先行車の距離にモデル推定の標準偏差を表示できます。確率や標準偏差から実車での安全性は判断できません。

### モデルと推論

| 選択肢 | 入力 | 実行方法 |
| --- | --- | --- |
| openpilot 1.0.1 | 標準・広角 | LiteRT GPU と ONNX Runtime CPU |
| FrogPilot Cheddar / Smoked Cheddar | 標準・広角 | 同上 |
| dragonpilot | 標準・広角 | 画像認識と進路予測を接続。4 更新ごとに 25 点の特徴量を抽出 |
| IchiroPilot | 標準側のみ | 旧モデル用の連続 2 画像と 512 要素の状態を CPU で処理。自動の高さ推定なし |

- [取得元と SHA-256](android/prepare_model.py) を固定します。確認した sunnypilot と ZoomPilot の標準モデルは公式の重みと同一です。StarPilot の実行形式、ArnePilot、ErichMoraga などの車名情報と、推論に使用できるモデルは区別しています。任意の外部コードや pickle は読み込みません。
- GPU の起動時に既知の入力で照合し、利用できない場合は CPU に切り替えます。M07 は CPU を使用します。NPU は使用しません。右ハンドルを想定し、対応モデルの遅延入力は 0.2 / 0.4 秒です。
- ライブでは撮影時刻を基準に 50 ms 間隔を目標にし、進路推論まで完了した回数を計測します。遅れた場合は入力を間引きます。「入力＋処理」は、センサーからアプリまでの時間とアプリ内の処理時間です。画面の描画は含みません。時刻の基準が異なるときは処理時間だけを表示します。
- Pixel 4a (5G) の既定では二眼を 640×480、24 fps で取得します。「連続測定を優先」がオンならライブの描画を推論 10 回ごと（20 Hz 時で毎秒 2 回）、オフなら通常は 2 回ごと、熱状態が MODERATE 以上で 4 回ごとに行います。画面の減光はアプリ内で解除できます。「低負荷の二眼入力」をオフにすると 1024×768 を優先します。
- Android の熱状態が SEVERE に達するとライブ推論目標を 15 Hz に制限し、3 秒続くと 10 Hz に下げます。対応カメラは 15 fps に下げます。CRITICAL では停止します。給電、日射、通風、他の発熱源で結果が変わります。連続試験では電池残量を確認し、背面に風を当てて放熱してください。

### 二眼とキャリブレーション

- Camera2 の論理カメラからセンサーの向きが 90° の背面レンズを選び、Pixel ではズーム比を下限にします。2 台の露光中央時刻でフレームを対応付け、時刻情報が届かないときは画像時刻を使います。「露光時刻差」と「時刻差」を区別します。同期許容幅は撮影周期の半分に約 0.85 ms を加えた値です。ハードウェア同期は保証できません。
- Pixel 4a (5G) と 6a は標準と超広角の同時入力を使用します。XREAL Beam Pro（X4100）は Camera2 の論理カメラ 3 が背面 0 と 2 を含む場合に、同じ画角の 2 台を同時使用します。各レンズの映像を中央と全景の入力に分けます。端末の基線が既知の約 9.5 mm の場合に限り、方向を保って [メーカー公称 50 mm](https://www.xreal.com/beampro/) に補正します。映像から実測した外部パラメータではありません。設定で単眼に戻せます。
- Nothing A015 は OS が背面広角をシステム専用にしています。arrows M07 は背面の同時オープンが拒否されるため標準と広角を選択します。単眼の「全景側」と「中央」は同じ画像の別々の切り出しです。前面カメラは起動しません。REDMAGIC Air は未検証です。
- センサーの工場校正値、中心点、クロップ、レンズの歪み係数と相対回転を使います。地面の視差は取付高さと基線から補正します。端末側の歪み補正を二重にかけません。工場値がなければ焦点距離とセンサー寸法から推定し、取得状況は設定に表示します。
- [公式のカメラ定義](openpilot/common/transformations/camera.py) では OS04C10 が 1344×760、焦点距離 1141.5 / 425.25 px、AR0231 と OX03C10 が 1928×1208、2648 / 567 px です。端末ごとの実際の内部パラメータから [MEDMODEL と SBIGMODEL](openpilot/common/transformations/model.py) の各 512×256 に投影します。仮想焦点距離は 910 / 455 px、中心は (256, 47.6) / (256, 151.8) です。画角を合わせても解像力・露出・夜間の感度は機種ごとに異なります。
- [校正処理](android/src/main/java/dev/droidopenpilot/vision/Alignment.java) は [calibrationd](openpilot/selfdrive/locationd/calibrationd.py) の mici 用角度制限と更新式を使用します。前進速度と独立した車速がともに 15 mph（約 24 km/h）を超え、ヨー角速度が毎秒 2° 未満のときに学習します。初期 100 点後、100 点のブロックを 5 個集め、最大 50 個まで保持します。ばらつきが取付ずれの条件に達すると再校正します。
- 「設定」に進捗・取付角・推定高さ・時刻同期した IMU と車速を表示します。地面から主レンズ中心までの実測値は 0.4〜3.5 m で指定でき、空欄で自動に戻ります。初期値は 1.22 m です。ライブ校正はモデルとレンズ選択ごとにブロック単位で保存します。取付変更後は全モデルの校正をリセットできます。
- ライブの車速源は受信 CAN または任意の GNSS です。GNSS を有効にする場合のみ正確な位置情報の許可が必要です。フレーム時刻より前の IMU 80 ms、CAN 250 ms、GNSS 1.5 秒までを採用します。双方の速度差が 3 m/s を超えたときは学習しません。
- 動画は車速がないため、モデルの前進推定を代用します。焦点距離を幅の 66%、地平線を高さの 60% として開始します。動画の校正はライブに保存しません。動画の 50 ms 区間ごとに最初のフレームを処理するため、再生速度と処理速度は異なります。

### 車両情報・VW・Black Panda

「設定」で車名、年式、パッケージ、fork 名を検索できます。[車種一覧の作成元](android/vehicle_catalog.py) は公式の `docs/CARS.md` と固定した各 fork の公開情報です。掲載は当該プロジェクトでの記載を示し、この APK での車両制御や個別車種の動作保証を意味しません。車種を選び直したら、車台と実際の信号に合わせて受信形式を別途指定します。

- VW MQB、MQB Evo、MEB、MLB、PQ、BMW E9x / E8x、Toyota、Honda、Hyundai、Subaru の一部の信号を [opendbc](https://github.com/commaai/opendbc/tree/66b4002800e30b0ca28f91f73e7dd872da147c76) に基づいて読み取ります。バス 0 の標準 ID、Classic CAN が対象です。車速・操舵角などの利用可能な項目は形式で異なります。車両のチェックサムやカウンターを全形式で検証する実装はありません。
- VW では [App-Connect](https://www.volkswagen.co.jp/ja/connectivity/app-connect.html) と車台の通信規格を分けて確認します。[CarConnection](https://developer.android.com/reference/androidx/car/app/connection/CarConnection) で Android Auto の投影接続と Android Automotive OS を区別します。認識画面はスマートフォン側に表示します。[Android Auto の対応カテゴリ](https://developer.android.com/training/cars) に車線認識画面は含まれず、純正ディスプレイへの直接表示は未対応です。外部画面オプションは Android が公開する保護されたプレゼンテーション用画面で、CAN による停車確認中のみ診断値を表示します。
- USB ホスト対応スマートフォンに Black Panda を OTG で接続し「Panda」から USB アクセスを許可します。機種・ファームウェア・パケット版・状態応答長を読み取ります。ハードウェア 3、CAN v4 で「CAN 受信開始」を選ぶと受信を続けます。「受信停止」や画面を離れる操作で停止します。USB パケットのチェックサムを検査し、送信のエコーや拒否フレームを除外します。送信、設定の書き換え、ファーム更新は行いません。
- Black Panda は旧型です。MEB の `ESP_21` が通常 CAN に届く場合に車速を表示できます。MEB 2024 の 64 バイトの `ESC_51` など CAN FD は受信できません。車両への OTG 接続と実車信号は未検証です。
- 操舵はアプリ内の単軌モデルでシミュレーションします。対応モデルの横加速度と車速から曲率を求め、旧モデルと dragonpilot は予測進路を使います。ホイールベースの初期値 2.7 m と仮の前輪角速度上限 25°/s は試験用です。模擬前輪角と CAN から受けるハンドル角は別の値です。制御指令を生成・送信する機能はありません。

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

[Rust の画像処理](android/src/main/rust/pixels.rs) は arm64 の NEON で画素を並べ替え、2 時点の入力を正規化し、プレビューを生成します。CMake が rustc で直接ビルドします。JNI 側でバッファの長さを検査し、カメラ画像は再利用するフレームに直接書き込みます。モデル切り替え時は旧セッションの処理と解放を待ちます。公式と Smoked Cheddar では変換後の画像エンコーダがバイト単位で一致することを確認し、そのファイルだけを共有します。

実機テストの `PipelineTest` は 720p 相当の合成入力を使い、準備 80 回の後に 400 回の前処理と表示画像生成を測ります。カメラ、推論、画面描画の時間は含みません。`RecoveryTest` は不正なバッファ、空の動画からの復帰、連続した再起動を検査します。実際のメモリ枯渇や Android によるプロセス終了を再現する試験ではありません。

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
  -e clip sample "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb -s "$SERIAL" exec-out run-as "$pkg" cat cache/sample.csv > ../.tmp/replay-result/device.csv
uv run --no-project --script replay.py --out ../.tmp/replay-result \
  --android-csv ../.tmp/replay-result/device.csv "$clip"
```

[replay.py](android/replay.py) は動画全体で左右の確率が同時に 50% 以上だった割合を表示し、全モデル出力を NPZ に保存します。`--android-csv` を付けると、左右の判定とその元の値、推定進路の 10 点目の X/Y を照合します。CPU は数値の一致も検査します。校正の微小な差で画素選択が分かれるため、数値の切り分けには `--use-device-angles` で端末の各フレームと同一の投影を使います。GPU は混合精度のため平均・最大誤差を表示し、`--strict` 指定時に CPU と同じ許容誤差を適用します。PC だけで複数動画を処理することもできます。`--fixed` は自動補正を無効にし、`--fixed --focal-ratio 0.46` で旧版の投影条件を再現します。実装間の一致や録画内での車線検出から、実車が操舵して車線内にとどまれるかは判断できません。

`ReplayTest` で `-e network RELEASE`（または `CHEDDAR`、`SMOKED`、`ICHIRO`、`DRAGON`）と `-e export <未使用の名前>` を指定すると、キャッシュに同名の CSV とビッグエンディアン float32 の DAT（1 フレーム 2580 個）を保存します。PC 側は `--network` に同じ名前を小文字で指定します。各モデルの結果は別の出力先に保存してください。手動で記録した横断線上の左右位置を `seconds,left_x,right_x` の CSV にし、[evaluate_route.py](android/evaluate_route.py) に `--labels`、`--width`、`--height`、`--scan` と DAT ファイルを渡すと、左右の同時表示率と位置誤差を分けて集計できます。予測進路が同じ横断線で左右の印の内側を通る地点数と、中心からの平均絶対偏差を車線幅の割合で出します。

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
