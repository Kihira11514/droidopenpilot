# Droidpilot for Android

スマートフォンで openpilot の映像認識を動かす、Flowpilot の発想を引き継いだ実験用プロジェクトです。[openpilot 1.0.1](https://github.com/commaai/openpilot/tree/1b90e806774cb4e1e00b6621da6e5e890a5c3748) をベースに、[Android アプリ](android/) では [公式 v1.0](https://github.com/commaai/openpilot/tree/8773a6b3f7a92479638e2e97829a10d067f61e27) の映像モデル `driving_supercombo` を使います。

**停車中の動作確認・研究用です。** 画面の車線と推定進路は未校正です。運転判断には使用しないでください。操舵、加減速、運転者監視は実装していません。下にある上流版の車種・機能・セットアップの説明は Android 版には適用されません。

### APK の使い方

Android 11 以上の arm64 端末に `DroidOpenpilot-debug.apk` をインストールします。モデルを同梱しており、実行時に root、Termux、PC、ネット接続は不要です。アプリは撮影した映像を保存・送信しません。

1. 横向きで Droidpilot を開き、ライブ撮影にはカメラの使用を許可します。「2眼ライブ」では大画面に超広角、小画面にメインの**モデル入力範囲**が表示されます。小画面をタップすると表示が入れ替わります。
2. 「動画を開く」で端末上の横向き動画を選びます。回転情報のない H.264 MP4、1280×720 で検証しています。YouTube の URL 入力には対応していません。動画は単眼として扱い、音声は使いません。「一時停止」「再開」「再解析」が使えます。「カメラ」でライブに戻ります。
3. 白はモデルの確率が 50% 以上の車線、緑は推定進路です。下部の数値は自車線の左右の境界に対するモデルの確率です。正解率や運転の安全度を表す値ではありません。
4. ライブの「停止」または画面を離れる操作で撮影と推論が止まります。動画解析中にアプリを離れると、復帰時に先頭から解析し直します。

### 実機と制約

| 実機 | OS | 背面カメラ | メインの取得速度 | 端末内推論 |
| --- | --- | --- | --- | --- |
| Pixel 4a (5G) | Android 11 | メイン 4.38 mm ＋ 超広角 2.22 mm | 29.7 Hz | 5.3 Hz |
| Pixel 6a | Android 16 | メイン 4.38 mm ＋ 超広角 2.35 mm | 29.2 Hz | 8.0 Hz |
| M07 | Android 15 | メイン 4.266 mm、単眼 | 16.7 Hz | 8.2 Hz |

3 台で同時に約 30 秒間動かした参考値です。各レンズの取得解像度は 1280×720 です。最初と最後の記録の累積枚数と経過時間から算出しました。端末の温度や照明で変動します。REDMAGIC Air 系は未検証です。

- Camera2 の論理カメラに属する物理レンズを、焦点距離とセンサー幅から選びます。ズーム比を下限に設定し、Pixel 4a (5G) で超広角の映像がメイン相当に切り取られるのを防ぎます。撮影時刻の差が 16 ms を超える組は破棄します。
- 対応する背面の組が公開されない場合は単眼で起動します。M07 と動画の「全景側」「中央」は同じ映像の異なる切り出しです。実際の超広角の視野は復元できません。ライブにはセンサー向き 90° と 1280×720、960×720、640×480 のいずれかの YUV 出力が必要です。
- [上流のカメラ変換](openpilot/common/transformations/model.py) と [modeld](openpilot/selfdrive/modeld/modeld.py) に合わせ、大小の画角を各 512×256 に変換し、ONNX Runtime の CPU で履歴を更新します。ライブでは処理中のフレームを捨てるため、想定の 20 Hz より履歴の間隔が長くなります。動画では映像の時間軸を 50 ms ごとに分け、各区間の最初のフレームを順に処理します。実際の再生には元の尺より時間がかかります。
- 取り付け高さ 1.22 m、右ハンドル、遅延入力 0.2 / 0.4 秒を仮定しています。録画は焦点距離を画面幅の 46%、地平線を上から 60% に固定しています。レンズ歪み、カメラ間の位置ずれ、車体姿勢の校正は未実装です。

### Panda の USB 診断

USB ホスト対応の端末に Panda を OTG 接続し、「Panda」をタップして USB アクセスを許可します。機種、ファームウェア、パケットバージョン、状態応答の長さを読み取ります。CAN の送受信、安全設定の変更、ファームウェア更新は行いません。Black Panda は v1.0 の上流サポート対象外です。旧型の USB 応答を PC で確認しました。Android からの OTG 実機接続は未検証です。

### ビルドとテスト

JDK 21、Android SDK Platform 35、Build Tools 35、[uv](https://docs.astral.sh/uv/) を用意し、`ANDROID_HOME` を設定します。初回ビルドで Gradle、依存ライブラリ、モデルを取得します。上流のサブモジュールの展開は不要です。

```sh
cd android
./gradlew assembleDebug testDebugUnitTest lintDebug
adb -s "$SERIAL" install -r -g build/outputs/apk/debug/DroidOpenpilot-debug.apk
adb -s "$SERIAL" shell am start -n dev.droidopenpilot.vision/.VisionActivity
```

`SERIAL` は `adb devices -l` に表示されたテスト対象の端末です。実機テストには画面ロックを解除した対象端末とカメラ権限が必要です。

```sh
./gradlew assembleDebugAndroidTest
adb -s "$SERIAL" install -r build/outputs/apk/androidTest/debug/DroidOpenpilot-debug-androidTest.apk
pkg=dev.droidopenpilot.vision
adb -s "$SERIAL" shell am instrument -w "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
```

[モデル準備処理](android/prepare_model.py) は v1.0 の LFS ポインターに記載されたサイズと SHA-256 に照らして取得ファイルを検証します。Pixel 上の半精度演算で参照出力からのずれを確認したため、重みは元の精度で格納して計算時に FP32 へ変換します。モデルを更新する場合は出力スライス、状態、画像レイアウト、テストの参照値を再確認してください。

ローカルテストは YUV のストライド、画素順、投影、表示色、Panda の診断表示を検査します。実機テストは合成画像 3 枚でデスクトップ版との 24 点の出力差を確認し、実カメラの表示切替、停止、再開、画面再生成を検査します。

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

[replay.py](android/replay.py) は動画全体で左右の確率が同時に 50% 以上だった割合を表示し、全モデル出力を NPZ に保存します。`--android-csv` を付けると、左右の判定とその元の値、推定進路の 10 点目の X/Y を照合します。PC 単独でも動画を複数指定して解析できます。実装間の一致や録画内での車線検出から、実車が操舵して車線内にとどまれるかは判断できません。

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
