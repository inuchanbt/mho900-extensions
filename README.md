# MHO984 本体向け USB PD デコーダー

MHO984 の `Decode → Bus Type → USB PD` 向けのバス登録、CC 入力、復号イベントのインターフェースです。`build/mho984-usb-pd.jar` にメニューの拡張側と復号部、`build/arm64-v8a/libmho984_pd_input.a` に本体の C++ から Java にロジック波形を渡す JNI アダプターが入っています。純正 Sparrow への呼び出しの組み込みと実機表示は未完了です。

## 提供ファームウェアで確認した箇所

対象はメーカー提供の `MHO900(ARM)Update v00.01.00.00.26` です。実機の SCPI 識別応答と RIGOL Web Control の Firmware Revision 表示はいずれも `00.01.00` です。これらの表示から末尾のビルド番号までは確定できません。

| 箇所 | 確認できた内容 |
| --- | --- |
| 純正のバス選択 | Programming Guide §3.4.1 の `:BUS<n>:MODE` は既定のバス種別を列挙。USB PD とユーザー定義デコーダーの登録操作は掲載されていない。 |
| 本体アプリ | GEL 内の `app/Sparrow.apk` に `DecodePopupView` と `DecodeParam` がある。既存の `Decode_USB` には D+ 入力・差動入力・信号速度の設定がある。CC 用 BMC デコーダーに該当する項目は特定できなかった。 |
| デコーダーの生成と表示 | ARM64 ライブラリ `libscope-auklet.so` に `CApiBus::ApiBus_CreateDecoder` と `CApiBus::getEvtTable` がある。既存のバス生成処理は選択した `Chan` で `CApiBus::getChanData` を呼び、結果を `CBusInput::SetChanData` に渡す。 |
| 復号直前のデジタル入力 | `CApiBus::getStream` のデジタル分岐は1チャンネル分のレベルを1バイトに8サンプル、最初が bit 7 になるように格納する。UART 側も `GetChanData` で取得し、bit 7 → bit 0 のマスクで処理する。`getChanData` はサンプル周期の逆数とサンプル数を `CBusInput` に設定する。この形式の確認対象はデコーダーに渡すストリームで、プローブの生 DMA メモリーとは区別する。 |
| Android 側の選択 | `DecodeRecyclerView.selectTypeValue` と `DecodeCommonAdapter` の選択処理は、選択値を `ServiceEnum.getDecodeBusTypeFromValue1` で純正 enum に変換し、`DecodeParam.saveType` に渡す。USB PD を選ぶ分岐を本体側に追加する必要がある。 |
| 取り込み通知と復号 | `CApiBus::ApiBus_OnTraceReady` は条件付きでセマフォを通知する。引数に波形を持たず、既に通知が待機中なら追加しない。`CDecoderThread::run()` は各バスの状態に応じて `ApiBus_StartDecode` または `startDecode` を呼び、`finishDecode` を呼ぶ。`finishDecode` は画面クリア経路からも呼ばれる。新規取得と再描画を区別する記録 ID、波形バッファを保持できる期間、実機から拡張を呼ぶ箇所は未確定。 |
| 描画 | `BaseWaveformView.subDecodeInfo` が `DecodeInfoView.setData(String[][])` に波形ラベルを渡す。各ラベルは左端と幅（表示幅を1000とした座標）、色、文字列の4要素。`DecodeTableWindowHolder.updateContent` が `TableAdapter.setData(ArrayList)` と `notifyDataSetChanged()` を呼ぶ。先頭行は列見出し。 |
| 配布物 | 提供フォルダーで確認できたのはビルド済みの本体アプリとライブラリ。APK のパッケージ名は `com.rigol.scope`、共有 UID は `android.uid.system`、min / target SDK はともに 25。本体アプリのビルド用ソース、拡張 SDK、変更版の導入経路は確認できなかった。 |

上記は提供版の静的確認です。今回の登録キー `mho984.usb-pd` は拡張側で所有します。純正の enum 値との対応を仮定していません。対象版の本体アプリをビルドできる環境では、バス選択リストの構築、取り込み完了、描画の3か所から下記の API を呼びます。JAR と静的ライブラリはアプリのビルド入力です。

2026-11-27 の実機照会では、トリガー状態は `AUTO`、LA の有効状態は `0`（OFF）でした。`:LA:ACT?` は応答せず、個別の有効チャンネルは確認できませんでした。ユーザー確認では CC は未配線です。実機で行ったのは照会のみで、本体へのインストールと CC の実機復号は未実施です。

## 配布版 .26 の Sparrow の更新と起動

2026-11-28 に、メーカー配布の GEL 内のシェルスクリプト、`Launcher.apk` と `Sparrow.apk` のマニフェストおよび DEX を照合しました。行番号は GEL 内の原本に対応します。

| 段階 | 配布物で確認した動作 |
| --- | --- |
| GEL の展開 | `shell/do_update.sh` は 20 行目で後続の `do_extract.sh` を指定し、41 行目で更新ファイルを展開、50 行目で後続スクリプトを呼びます。 |
| APK の更新 | `shell/do_extract.sh` の 62 行目で `app/Sparrow.apk` を測定アプリに割り当てます。各 APK がある場合は Webcontrol（193 行目）、Launcher（201 行目）、Sparrow（221 行目）の順に Android のパッケージマネージャーへ渡します。Sparrow は `pm install -r` を使い、224–230 行目でインストール失敗を扱います。 |
| 起動スクリプト | `shell/bootApp.sh` の 10 行目から `start_rigol_app.sh` が動きます。後者の 230 行目にある `MainActivity` の直接起動はコメントです。`shell/restartScope.sh` の 4 行目には、再起動用に `com.rigol.scope/.MainActivity` を直接開く処理があります。 |
| Android 起動完了 | `Launcher.apk` は `GuardServiceReceiver` を `BOOT_COMPLETED` に登録しています。受信すると `Watchdog` サービスを起動します。このサービスはタイマーと状態確認を開始し、起動が必要な場合は `reStartAPP` からパッケージの起動用 Intent を取得します。`PackageUtil.getLaunchAppPackageName()` の既定値は `com.rigol.scope` です。 |
| Sparrow の画面 | 上記の Intent は対象パッケージの `MAIN` と `LAUNCHER` を持つ Activity を解決します。`Sparrow.apk` で該当するのは `SplashActivity` です。`SplashActivity.gotoMainActivity()` が `MainActivity` を開き、スプラッシュ画面を閉じます。 |

この経路は純正配布物の静的解析で特定しました。対象実機のコールドブート時のログ、変更版 APK の受理と起動は未確認です。`pm install -r` は既存アプリを更新する指定で、Android の通常の更新には既存パッケージと互換性のある署名が必要です。[Android のパッケージ管理](https://developer.android.com/tools/adb#pm)・[Android のアプリ署名](https://developer.android.com/studio/publish/app-signing)

### 配布版 .26 の署名者

2026-11-28 に、GEL 内の両 APK を Google の `apksig` 8.7.3 で検証しました。検証対象の Android API レベルを 25 に固定し、APK の署名と内容の整合性を検証した後に、各署名者の X.509 証明書を DER 形式で比較しました。

| APK | パッケージ | versionCode | sharedUserId | v2 署名 |
| --- | --- | ---: | --- | --- |
| Sparrow.apk | `com.rigol.scope` | 1008000 | `android.uid.system` | 有効、署名者 1 名 |
| Launcher.apk | `com.rigol.launcher` | 102 | `android.uid.system` | 有効、署名者 1 名 |

署名者証明書は全バイトが一致しました。共通の**証明書**の SHA-256 は `f48e7189aac174df7fd19acf58b6d15832760fcf25ac0a6d4bcd5fc1974d4c03` です。

この版の Sparrow を API 25 の通常のパッケージ更新で置き換えるには、パッケージ名と共有 UID を維持し、変更後の APK に同じ署名者の有効な署名が必要です。配布 APK から得られる公開証明書で署名を検証できます。新しい APK に署名を付ける処理には対応する秘密鍵が必要です。実機にインストール済みの APK の証明書と更新の成否は未確認です。[Android の共有 UID](https://developer.android.com/guide/topics/manifest/manifest-element#uid)・[APK 署名スキーム v2](https://source.android.com/docs/security/features/apksigning/v2)

### 純正の保守機能から確認できる情報

配布版 .26 の GEL、同梱英語ヘルプ、MHO900 の User Guide と Programming Guide を照合しました。確認した画面・SCPI 照会・ログ収集処理には、実機にインストールされた `com.rigol.scope` の署名者証明書と `versionCode` を一緒に読み出す経路は見つかりませんでした。

| 機能 | 確認した内容 |
| --- | --- |
| Utility → About | User Guide §24.3（PDF 301 ページ）。Sparrow の `UtilityAboutDeviceAdapter.loadAboutData()` は Firmware に `UtilityParam.getSoftVersion()` を使用します。Launcher と WebControl の値は、それぞれのパッケージ名を指定した `getAppVersionName()` で取得します。この画面に Sparrow の整数の版番号や証明書を表示する処理は確認できませんでした。 |
| Self Check・Web Control・SCPI | User Guide §24.8 と `UtilitySelfCheckAdapter` の対象はキー、液晶、タッチの検査です。Web Control の Welcome には機器の Firmware Revision があり、Programming Guide §3.24.13 の `:SYSTem:VERSion?` が返す値は SCPI の仕様版です。 |
| 保守ログ | Sparrow の `MainActivity.saveLog()` は Launcher の監視サービスに収集を依頼します。`LogUtils.saveLogs()` は既存のシステム・アプリ・クラッシュログをまとめます。別の `copy_logs_to_udisk.sh` も 21 行目で既存のログディレクトリをコピーします。どちらにも、収集時点の Sparrow の証明書や版番号を Android に問い合わせる処理は確認できませんでした。 |

ログ中の `versionCode` は記録元を識別する必要があります。Launcher の `CrashHandler.getDeviceInformation()` は自プロセスのパッケージ名で版番号を取得するため、この欄は Launcher の値です。

### Sparrow の `App VersionCode` が書かれる条件

.26 の `Sparrow.apk` の両 DEX を調べると、`UtilsBridge$FileHead.toString()` が `AppUtils.getAppVersionCode()` を呼んでヘッダーを作ります。後者は実行中のアプリのパッケージ名で `PackageInfo.versionCode` を読みます。ヘッダーを書き出す直接の呼び出し経路は次の2つです。表のパスはライブラリ既定の、Sparrow 専用 files ディレクトリからの相対パスです。外部ストレージが利用できる場合は `getExternalFilesDir(null)` 配下、それ以外は `getFilesDir()` 配下です。

| 種別 | ヘッダーをファイルに書くタイミング | 既定のファイル名 |
| --- | --- | --- |
| 通常ログ | `LogUtils.print2File → createOrExistsFile → printDeviceInfo`。ログファイルの新規作成時にヘッダーを書き込みます。 | `log/util_yyyy_MM_dd_<プロセス名>.txt` |
| クラッシュログ | `CrashUtils$1.uncaughtException → CrashInfo.toString → FileHead.toString`。登録済みハンドラーが未処理例外を受けた時に、例外とヘッダーを書き込みます。 | `crash/yyyy_MM_dd-HH_mm_ss.txt` |

`LogUtils` のファイル出力スイッチは初期値が OFF です。両 DEX でライブラリ外からの直接呼び出しを照合すると、26 メソッドから `LogUtils.e()` が31回、`dTag()` が2回ありました。これらの通常のログ呼び出しでは、初期設定のままファイルヘッダーは生成されません。ファイル出力を有効にする呼び出し、明示的な `LogUtils.file()`、Sparrow からの `CrashUtils.init()` も見つかりませんでした。

純正の `Watchdog → LogUtils.saveLogs()` が収集するのは `/data/logs` と Launcher 側の `filelogs`・`crashMyLogcat` で、USB 用の `copy_logs_to_udisk.sh`（21 行目）がコピーするのは `/data/logs/tools_log` です。どちらの処理にも上表の Sparrow 専用ディレクトリは指定されていません。配布版の通常動作でこのヘッダーを生成し、純正の保守ログで回収する経路は静的解析では確認できませんでした。ログに残る値は記録時点のもので、実機に現在インストールされている版を照合するには別途確認が必要です。

## 本体アプリからの接続

1. アプリの初期化時に `new DecodeMenu()` を1回呼びます。`entries()` の各要素の `label()` を既存の Bus Type 一覧に加え、選択値として `key()` を保持します。標準登録は `USB PD` の1件です。ホストが追加で定義した `DigitalBus` は `register()` で登録できます。
2. Decode1–4 ごとに、選択された項目と CC に接続した D0–D15 を `select(slot, key, channel)` に渡します。戻り値が true のときは拡張の入力選択に進みます。純正項目に戻すときは `select(slot, null, -1)` を呼んで純正の選択処理を続けます。選択チャンネルは 0–15、スロットは 1–4 です。
3. 取り込みごとに `begin` でセッションを開きます。D 番号に対応する本体の `Chan` で取得した **選択入力1本分** のパック済みデータを渡します。バッファが有効な間に同じワーカー上で JNI 呼び出しを完了します。選択、開始、ブロック投入、終了は同一の直列キューで処理します。

```java
DecodeMenu menu = new DecodeMenu();
menu.select(1, UsbPdBus.KEY, 3); // Decode1、CC は D3
DigitalBus.Capture record = menu.begin(1, recordId, rateHz, triggerIndex, 0.0, event -> {
    // ホストの描画キューに送る。同じイベントを波形ラベルとイベント表で使う。
    // 描画時に menu.isCurrent(event) を確認し、過去の取り込みの通知を除く。
    double left = event.input.secondsAt(event.startSample);
    double right = event.input.secondsAt(event.endSample);
    // ((UsbPdBus.Packet) event).frame にヘッダー、CRC 判定、受信バイト列がある。
});
record.acceptChannelBits(3, packedLaneBuffer, firstBit, validSampleCount, firstSample);
record.close();
```

同じ入力を本体の C++ から渡す場合は、`native/usb_pd_input.hpp` をインクルードして ARM64 ライブラリをリンクします。JNI と Java は同一ブロックに対する二通りの入口です。

```cpp
bool ok = mho984::submit_channel(env, record, digital_channel, packed_lane,
                                 available_bytes, first_bit, sample_count, first_sample);
```

`record` は上記の Java セッションです。別の JNI 呼び出しまで保持する場合はホストがグローバル参照の生成・解放を担当し、各ワーカーの `JNIEnv*` を使用します。`packed_lane` は最初の有効サンプルを含むバイトを指し、`first_bit` はそのバイトの MSB から数えた 0–7 です。`available_bytes` は読み取り可能な実バイト数です。アダプターは必要範囲だけを読み取り専用の direct buffer として同期的に渡します。戻り値 false の場合は例外の有無を確認し、その取り込みを中止します。本体固有のバッファ有効期間とチャンネルの対応付けは呼び出し側で確定する必要があります。

取り込みを完了するときは `close()` が末尾の不完全なフレームも通知します。入力変更や新しい取り込みで置き換えると、古いセッションは途中フレームを破棄します。同一取り込みのブロック間に欠落があればそこで復号を区切り、重複ブロックは拒否します。表示スロットをクリアするのは描画側の役割です。

表示部は `integration/sparrow26/SparrowDisplay.java` にあります。取り込み開始直後に `menu.currentInput(slot)` を保存し、その取り込みのパケット一覧を確定してから UI スレッドで次を呼びます。波形をズームしたときは同じ一覧と新しい表示範囲を渡します。

```java
SparrowDisplay.show(waveView, tableAdapter, menu, capturedInput, packets, leftSample, visibleSamples);
```

この呼び出しは表示範囲と交差するパケットだけを波形上に置き、イベント表には同じ取得の全パケットと基準時刻からの時間（µs）を載せます。パケットが0件なら前のラベルと表の明細を消し、取り込みや選択が既に切り替わっていれば古い通知を破棄します。純正ビューのメソッドを直接呼びます。配布 APK がこの表示部を呼ぶ処理は未組み込みです。

- 既存の16チャンネル正規化ワードは引き続き `LogicInput.accept(short[], ...)` で処理できます。
- ハードウェアが既にエッジ位置を返す場合は `UsbPdDecoder.edge(sampleIndex)` を直接使えます。サンプルレートは実取得値を指定します。処理対象は 3 MSa/s 以上で、公開実測波形では 4 および 6 MSa/s を検証しました。
- デコード範囲は BMC、4b5b、SOP 系 5 種、Hard Reset、Cable Reset、ヘッダー、データ、CRC-32、EOP です。CRC エラー、無効シンボル、長さの不整合、取り込み途中で切れたフレームを区別します。
- 時刻は整数サンプル位置で返します。UI は取り込みの時間原点と実サンプル周期を使って秒に変換できます。CRC が一致した通常データメッセージの PDO・RDO は `frame.dataObject(i)` で取得できます。添字は 0 始まりです。
- 拡張メッセージは各パケットのヘッダー・実長・CRC を扱います。複数チャンクの再構成、全 PDO / RDO の意味解析、ハードウェアトリガーは実装範囲外です。入力波形のしきい値は LA で設定します。デコーダーは既に 0/1 に判定された波形を受け取ります。

## ビルドと検証

Windows PowerShell と JDK 17 で次を実行すると、仕様例と異常系をテストし、Java 8 互換の `build/mho984-usb-pd.jar` を生成します。

```powershell
.\build.ps1
```

表示部をビルドしてホスト試験を実行するには `.\integration\sparrow26\build.ps1` を使います。生成物は `build/sparrow26/mho984-sparrow26-display.jar` です。通常のビルドには .26 のメソッド定義に合わせたテスト用ビューを使い、出力 JAR には表示部だけを含めます。純正クラスをビルド用に用意できる場合は `-VendorClasspath` で指定できます。下記の `-TraceDirectory` と `-NativeTestLibrary` は表示部のビルドでも使えます。指定すると記録を再生し、各パケットの表示ラベル、表のチャンネル・時刻・メッセージ名を照合します。

Windows 版 Android NDK を使う再ビルド用の入口は `.\build-android.ps1 -NdkRoot <NDKのパス>` です。同梱の ARM64 アーカイブは API 25 の AOSP JNI ヘッダーを使い、Clang の `aarch64-linux-android25` ターゲットで作成しました。JAR 内の `META-INF/proguard/mho984-usb-pd.pro` に JNI 呼び出し名を保持するルールを同梱しています。

公開キャプチャ2ファイルを置いたフォルダーを指定すると、同じビルドで実測波形を再生します。ファイル名はリンク先と同じものを使います。[sigrok の元波形と測定条件](https://github.com/sigrokproject/sigrok-dumps/tree/master/usb_power_delivery/zy12pds_sink_module)

```powershell
.\build.ps1 -TraceDirectory 'C:\captures\zy12pds_sink_module'
```

このテストは両 CC 入力を1本ずつ MSB 先頭形式に変換し、登録済みの USB PD を2つのスロットで動かします。全フレームのバイト列、SOP 種別、状態、開始・終了サンプルを16チャンネル入力経路と照合します。ホスト側 JNI を含めて再実行する場合は、JDK の `include` と `include/win32` を指定して `native/usb_pd_input.cpp` と `test/native_input.cpp` を Windows x64 の DLL にビルドし、`-NativeTestLibrary <DLLのパス>` を追加します。

2026-11-27 の確認では、Windows x64 の JNI ブリッジを通した2記録の全62フレームで照合が通りました。ARM64 版はアーカイブ内の ELF64/AArch64 オブジェクトと公開関数を検査しました。実機の CC 取り込みと本体画面の確認はこれからです。

| 測定記録 | 取得レート | CRC 一致 | Source_Capabilities と Request の対応から読んだ要求電圧 |
| --- | --- | --- | --- |
| ZY12PDS + 65 W 表記の電源 | 4 MSa/s | 10 フレーム | 9 V |
| ZY12PDS + Anker PowerCore+ | 6 MSa/s | 52 フレーム | 5 → 5 → 9 → 12 → 15 → 20 → 5 V |

ここでの電圧は広告された固定 PDO と要求されたオブジェクト位置の組み合わせから得ています。VBUS のアナログ実測値はこの表には含みません。物理符号とフレーム検証の基準には USB Power Delivery Specification R3.3 V1.0 の §5.3、§6.2、§6.5 と Figure 5.3 の GoodCRC 例を使用しました。
