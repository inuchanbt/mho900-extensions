# MHO984 本体向け USB PD デコーダー

MHO984 の `Decode → Bus Type → USB PD` 向けのバス登録、CC 入力、復号イベントのインターフェースです。`build/mho984-usb-pd.jar` にメニューの拡張側と復号部、`build/arm64-v8a/libmho984_pd_input.a` に本体の C++ から Java にロジック波形を渡す JNI アダプターが入っています。2026-11-28、取り外し時のクラッシュを避ける構成に修正し、実機で一時ロード・メニュー選択・純正項目への復帰・解除を3サイクル確認しました。全サイクルで Sparrow は再起動せず、元 APK と起動関連ファイルも不変でした。その後、D0/CC1・D1/CC2 の実波形を本体内で復号し、Decode の USB PD パネルへ表示する試験も通過しました。単発取得に続き、RUN 中の連続更新も確認しました。約204秒で275件の新しい記録を処理し、CC2の64件がCRC一致。Stop Live、再開、動作中の解除まで再起動なしで確認済みです。

## Decode メニューの通常操作への接続（2026-11-29）

現在の一時拡張は、純正の **Bus Type → USB PD → Bus Status ON/OFF** から操作します。専用の Start Live ボタンは不要です。元 APK と起動設定を置き換えず、実行中の Sparrow に自作 DEX を一時ロードします。

| 操作 | USB PD の動作 |
| --- | --- |
| CC Input | 純正と同じ選択リストで D0〜D15 を選択。実機確認した入力は D0/CC1 と D1/CC2 |
| Bus Status | 現在の取得記録の復号を ON/OFF。本体の取得条件、RUN/STOP を書き換えない |
| Format | Hex / Dec / Bin / ASCII。Event Table のパケットバイト列（ヘッダーと CRC を含む）の表示形式 |
| Label | 現在の波形に合わせたパケット区間・メッセージ名・トリガー基準の時刻注釈を ON/OFF |
| Event Table | メニューを閉じても結果を表示。最後にパケットを含んだ記録を保持し、現在の記録と異なる場合は `(held)` と明示 |
| Jump | Event Tableの行を選び、表またはDecodeメニューのJumpでパケット中央へ移動。停止中の同じ記録だけが対象 |
| Export | 一時ロード中に蓄積した複数記録のパケットをCSVにし、純正Save画面で保存 |
| Decode1〜4 | 入力・ON/OFF・表示設定を各スロットで管理。純正バスに戻したスロットは復号対象から外す |

通信のない最新記録に替わったときも、保持中の結果を併記します。例えば `Waiting for traffic | Last 16 packets retained; 16 CRC OK` は、現在は通信待ちで、以前の16件を表に保持している状態です。Decodeメニュー内も同じ内容を2行で表示します。まだ一度も取得していない場合は `No packets captured yet`、停止中は `Stopped: no PD packets in view` と区別します。入力不足・低サンプルレート・復号エラーは従来どおり明示し、通信待ちの表示で隠しません。

[状態表示の実機確認記録](integration/sparrow26/status-display-result.json)には、未取得・通信あり・前回4件保持・停止中の各画面を保存しています。確認後は取得条件を元へ戻し、修正版をDecode2/D1に一時ロードした状態にしています。

これは現在の取得を読む方式です。しきい値は Logic の POD 設定を使います。実機試験では、別途取得条件を 0.8 V、20 ms/div、200 ms 記録、D1 の負パルストリガーへ設定しました。実効キャッシュは 5 MSa/s でした。USB PD の Bus Status を ON にするだけでこれらの値を変更する処理はありません。

実機で4種類の Format、Label/Event Table、D1 と D0 の2スロット動作、純正 Parallel への復帰、ON/OFF、メニューを閉じた状態の表示、動作中の解除を確認しました。CC2 の33フレームを Event Table に表示し、保存ビット列のホスト再復号・独立 CRC32 検算も全33件一致しました。全セッションの本体観測数は37件（全件CRC一致）であり、独立検算の対象33件とは区別します。解除前後の PID=1193 / start ticks=3544、元APKと起動関連3ファイルのハッシュが一致し、新規tombstone・残存Fridaマッピングはありません。試験で変更した取得設定も保存値へ復元しました。

![純正のBus Statusから使うUSB PD](integration/sparrow26/evidence/decode-menu/menu.png)

![メニューを閉じた状態のUSB PD Event Table](integration/sparrow26/evidence/decode-menu/packets.png)

結果は [通常操作の検証記録](integration/sparrow26/decode-menu-result.json) に保存しています。この初回試験のLabelは入力と復号状況だけでしたが、後述の更新で波形へ時刻を合わせた注釈になりました。Event Tableは自作の表示領域で、純正のEvent Table内部データ構造には書き込みません。Copy Trigger、物理ノブによる入力・Format選択は未対応です。JumpとExportは後述の更新で接続しました。無欠落取得、4スロット同時の実通信、D2〜D15の実配線は未検証です。

純正スイッチは checked 値とトラックの選択色を別々に保持するため、両方を同期し、解除時にも元へ戻します。この表示修正後に操作・動作中の解除を再検証しました。33フレームの検算時と最終版で `RuntimeDecode.java` は同一です。再ロード時には、STOP中の100万点記録を読んでも取得を開始しないこと、本体をRUNへ戻すと新規記録の処理を再開することも確認しています。

```powershell
.\integration\sparrow26\build-runtime.ps1
python integration/sparrow26/run-menu-session.py --experimental
# 別シェル。取得条件を整え、DECODE_UI_READY の後に実通信を発生させる。
python integration/sparrow26/check-decode-menu.py --wait-packets 300
python integration/sparrow26/verify-decode-menu.py build/menu-probe/session-<token>
```

操作を続ける場合はコントローラーに `--keep-loaded` を指定します。別シェルの `menu-control.py install` の後、本体の Decode メニューから USB PD を選びます。`menu-control.py stop` で解除できます。PC側コントローラーと本体への接続が必要です。起動登録は行わないため、電源OFFで一時拡張は消えます。以下の Start Live / Capture CC に関する記録は、前日の独立パネル方式の試験履歴です。

## 波形上の時刻付き注釈（2026-11-29）

`Decode → USB PD → Bus Status ON → Label ON` で、現在の入力記録に含まれるパケットを波形上へ表示します。メッセージ名、SOP開始のトリガー相対時刻、SOPからEOPまでの区間を描きます。時刻はプリアンブルの開始ではありません。Event TableをOFFにすると下部の表も消え、D0/D1の波形を確認できます。

![実機の6パケットと時刻注釈](integration/sparrow26/evidence/annotations/zoom.png)

純正MainWaveformViewの表示位置・幅、水平スケールとオフセットを読み、10目盛りの時間軸へ投影します。主時間軸の拡大・横移動に追従し、画面外の注釈は除きます。文字は最大3段に配置し、混雑時は区間マーカーを残して一部の文字を省略します。拡大すると省略された文字を確認できます。

![200µs/divへ拡大したRequestとGoodCRC](integration/sparrow26/evidence/annotations/detail.png)

Event Tableが保持する過去記録と、波形注釈に使う現在記録を分けています。現在のネイティブ記録IDとの一致を確認し、RUN中に観測が500ms以上更新されない場合は注釈を隠します。取得・描画はポーリングのため、更新遅延や取りこぼしがないことを保証する方式ではありません。元の波形バッファを自作オブジェクトへコピーしてから復号し、ビット詰め処理もそのコピーだけを使います。

実機ではD1/CC2のRequest、GoodCRC、Accept、GoodCRC、PS_RDY、GoodCRCの6件を表示しました。1ms/div、200µs/div、横移動、純正LabelとBus StatusのOFF/ON、RUNの通常トリガー待機を確認しています。AUTOで新しい平坦な記録に替わると注釈は消え、Event Tableには以前の通信が `(held)` として残りました。保存した4つの表示範囲のビット列をホストで再復号し、内容・時刻・独立CRC32がすべて一致しました。この4範囲は同じ通信の拡大表示を含み、独立した4回の通信を意味しません。

最終版の動作中に解除し、注釈View・リスナー・ワーカーの終了を確認しました。解除後10秒の観察を含め、SparrowのPID=1193、start ticks=3544が継続。元APKと起動関連3ファイルのSHA-256が一致し、新規tombstone・残存Fridaマッピングはありません。試験用の測定設定も保存値に戻しました。その後、ユーザーの希望に合わせ同じ版を再ロードしています。起動登録はありません。

[検証結果と使用ソースのハッシュ](integration/sparrow26/annotations-result.json)、[解除記録](integration/sparrow26/evidence/annotations/result.json)、[表示・再復号の検証](integration/sparrow26/evidence/annotations/annotations-verification.json)を保存しています。証拠内の`.bin.gz`はMSB-firstのCC入力です。リポジトリ内の証拠だけで再検算できます。

```powershell
.\build.ps1
python integration/sparrow26/verify-annotations.py integration/sparrow26/evidence/annotations
```

現在は主YT画面が対象です。分割Zoom、XY、ROLLでは注釈を表示しません。主時間軸の拡大とは異なる制限です。また、ネイティブの表示用キャッシュでパケットの先頭などが切れるほど拡大すると、その範囲からは復号できない場合があります。4スロット同時の注釈と長時間の負荷試験は未検証です。

## Event Tableから波形位置へJump（2026-11-29）

取得をSTOPにして、`Event Table ON`で表を表示します。パケット行をタップして選択し、表の **Jump** または純正Decodeメニューの **Jump** を押すと、選択パケットの中央へ移動します。行と波形注釈を黄色で示します。変更するのは主時間軸のオフセットだけで、時間スケールやRUN/STOPは維持します。ジャンプ後に時間軸を拡大して詳細を確認できます。

![Event Tableで選択したPS_RDYを中央へ移動](integration/sparrow26/evidence/packet-jump/PS_RDY.png)

同じ停止記録を移動したときは、狭い表示範囲から復号した少数のパケットで元の広いEvent Tableを置き換えません。選択と表を保ったまま、別のパケットへ移動できます。表はD0/D1の下部波形を隠さない位置に移しています。RUN中は `Stop acquisition to jump`、選択した記録が現在の波形と異なる場合は `Waveform replaced; select a current packet` と表示し、Jumpを無効にします。保持済みの過去パケットから、上書きされた波形を復元する機能ではありません。

実機でPS_RDYへは表のJump、Requestへは純正DecodeのJumpを使用しました。本体へのSCPI読み取りでオフセットがそれぞれ **+5.271080ms**、**+423.520µs** に一致し、選択区間の中央が画面のx=512へ移ることを確認しています。主時間スケールは1ms/div、取得はSTOPのままです。RUN中と記録更新後のSTOPではJumpが無効となり、オフセットも変化しませんでした。

純正 `saveMainOffset` はドライバーへ非同期で反映されます。直後に `readMainOffset` を呼ぶと古い値をモデルへ戻してしまうため、受付値はモデルのgetterで確認し、実機検証では反映後のSCPI値を別に照合しています。復号元の6パケットも保存ビット列から再復号し、時刻・内容・独立CRC32を照合しました。

動作中に解除し、表・注釈・ワーカーの終了、解除後10秒間を含むPID=1193 / start ticks=3544の継続、元APK・起動関連3ファイルのハッシュ一致、新規tombstoneと残存Fridaマッピングなしを確認しました。試験前の測定設定へ復元後、同じ版を一時ロード状態へ戻しています。

[実機検証結果](integration/sparrow26/packet-jump-result.json)、[解除記録](integration/sparrow26/evidence/packet-jump/result.json)、[Jumpと再復号の照合結果](integration/sparrow26/evidence/packet-jump/jump-verification.json)を保存しています。保存した証拠だけの再検証は次のとおりです。

```powershell
.\build.ps1
python integration/sparrow26/verify-packet-jump.py integration/sparrow26/evidence/packet-jump
```

実機操作の検証用には `check-packet-jump.py` を用意しています。既存の一時コントローラーに対する `setup`、`jump`、`run-reject`、`stale-reject`、`detach` の各段階を実行します。各段階の前提は同スクリプトの `--help` を参照してください。Jumpの対象は主YT画面の現在の停止記録です。4スロット同時の移動、分割Zoom・XY・ROLLは未検証または未対応です。

## 純正ExportからCSV保存（2026-11-29）

`Decode → USB PD → Bus Status ON → Event Table ON`でパケットを取得し、純正の **Export** を押します。純正Save画面でFile NameとFile Pathを選び、**Save** で保存します。今回の実機保存先は **Local Disk**（`/data/UserData`）です。対象入力でまだパケットを取得していない場合はExportを無効にします。

![純正Save画面でUSB PDのCSVを保存](integration/sparrow26/evidence/packet-export/save-dialog.png)

Exportを押した時点の蓄積データとFormatを固定し、保存画面を開いた後にRUNで記録が更新されても出力は変わりません。`record_state_at_export`には`accumulated`を記録します。以下の元の単一記録版の検証記録では`held`、`current`、`unconfirmed`を使用しています。

CSVはUTF-8 BOM付き・CRLF改行です。表示の60行制限を適用せず、一時ロード中に蓄積したパケットを出力します。Event TableとJumpは引き続き1取得分の表示で、CSVの蓄積全体とは異なります。

| 列 | 内容 |
| --- | --- |
| `decode_slot`, `channel`, `record_id`, `record_state_at_export` | Decode番号、D入力、取得記録ID、`accumulated` |
| `packet_index` | 記録内の0始まりの番号 |
| `start_s`, `end_s`, `duration_s`, `sample_interval_s` | トリガー基準の開始・終了時刻、区間長、復号サンプル周期。単位は秒。開始はSOPで、プリアンブルを含まない |
| `address`, `message`, `status` | SOP種別、メッセージ名、CRC等の復号状態 |
| `header_hex`, `wire_hex` | ヘッダー値と受信バイト列。通常パケットはヘッダー・ペイロード・CRCを含む |
| `format`, `display_data` | Hex / Dec / Bin / ASCIIと、その形式の表示文字列 |

Hex以外でも`wire_hex`を残すため、元のバイト列を復元できます。ASCIIの制御文字は表と同じく`.`表示です。記録IDはCSV内では十進文字列をそのまま保持します。表計算ソフトへ取り込む場合は`record_id`列を文字列にすると、桁数の大きいIDも丸めずに扱えます。

実機D1/CC2のRequest、GoodCRC、Accept、GoodCRC、PS_RDY、GoodCRCの6件で、Hex・Dec・Bin・ASCIIの保存を確認しました。さらに保持記録をHexで保存しています。5ファイルは同じ6パケットの形式・状態を変えた検証で、30件の独立した通信ではありません。本体からCSVを読み戻し、全行のバイト列・時刻・記録ID・Formatと、独立CRC32検算の一致を確認しました。ASCIIではSave画面を開いた後に取得記録を更新し、保存結果が変わらないことも確認しています。

Save画面は元の`SavePopupView`とSaveボタンを使います。拡張が一時ディレクトリへ作ったCSVを`StorageSaveParam.decodeDataPath`へ渡し、純正のファイルコピーで保存します。純正Saveのリスナーやネイティブ復号器を差し替える処理はありません。準備時に変更するのは保存画面のメモリー上のモデル値です。

未保存のSave画面を開いたまま解除し、ダイアログ・作業ファイル・ワーカー・リスナーの後片付けを確認しました。保存済み5ファイルは解除後も同じSHA-256で残り、未保存の6個目はユーザー領域に作られていません。PID=1193 / start ticks=3544は解除後10秒間を含めて継続し、元APKと起動関連3ファイルは不変、新規tombstone・残存Fridaマッピングはありません。測定条件も検証前へ戻しました。その後同じソースとDEXを一時ロードし、再ロード時に空いていたDecode2をD1/CC2・Bus Status ON・Event Table ONに設定しました。

[実機検証結果](integration/sparrow26/packet-export-result.json)、[解除記録](integration/sparrow26/evidence/packet-export/result.json)、[CSV照合結果](integration/sparrow26/evidence/packet-export/export-verification.json)、[保存したHex CSV](integration/sparrow26/evidence/packet-export/export-Hex.csv)を保存しています。

```powershell
.\build.ps1
python integration/sparrow26/verify-packet-export.py integration/sparrow26/evidence/packet-export
```

上のオフライン検証は旧単一記録版の保存済み証拠用です。`check-packet-export.py`も旧単一記録版用で、複数記録版には未対応です。

外付けUSBメモリへの保存、ファイル名・保存先の変更、ディスク満杯や取り外し時の異常系、4スロット同時のExportは実機未検証です。保存画面は純正ですが、今回検証した保存先はLocal Diskです。元APKや起動設定は変更せず、電源OFFで一時拡張は消えます。

### 複数取得の蓄積

最初の蓄積試作版は長時間使用でANRを発生させました。18:06のスタックでは、UIスレッドが`RuntimeDecode.history → JSONObject`で蓄積全体を繰り返しコピーしていました。初回のCSV照合成功は操作の安定性を示す検証として不十分でした。失敗した版の記録は[accumulation-result.json](integration/sparrow26/accumulation-result.json)に残しています。

修正版は`PacketHistory`に変更不能なパケットを蓄積し、UIは公開済みの参照と件数だけを読みます。参照の取得では行の走査、JSON化、ワーカーのロック待ちを行いません。Exportもボタンを押した時点の参照だけを渡し、行の取り出し・グループ化・CSV生成は`USB-PD-CSV`ワーカーで実行します。取得側の追加とExportの読み取りを同時に行っても、保存対象の内容は変わりません。重複した画面更新通知もキューに1件だけ残す構成です。

入力ごとにパケットを最大256記録・10000件までメモリーに蓄積し、Decode画面の `Log: 件数 / 記録数` に表示します。上限到達時は `FULL` と表示します。256記録に達すると新しい記録IDを追加せず、10000件に達するとパケット追加を止めます。記録数だけが上限の場合、既存記録を別範囲で読み取った追加パケットは10000件まで保持できます。蓄積は一時ロードの解除・電源OFFで消えます。必要なデータは先にExportしてください。別のDecodeスロットでも同じ入力を選ぶと、その入力の蓄積を共有します。

同じ記録IDの再読込では、SOP、復号状態、バイト列が一致し、開始時刻がサンプル周期2点以内の行を重複とみなします。異なる記録IDでも、同じ入力で直近に表示したパケット入り波形と、全サンプルのSHA-256・点数・サンプル周期・表示の時間原点が一致すれば、蓄積では最初のIDにまとめます。判定は直前の波形を観測した後の2秒間と、STOP→RUN直後の2秒間に限定し、復号ワーカーで行います。別の表示範囲を読み直して新しいパケットが見つかれば、同じ蓄積記録へ追加します。

パケットのバイト列が一致するだけなら別の波形として蓄積できます。全サンプルと時間軸が一致する独立した取得は、その2秒間には再表示と区別できません。記録間で波形の一部だけが重なる場合は重複が残り得ます。各`start_s`と`end_s`はその記録のトリガー基準であり、異なる記録間で直接比較できる共通時刻ではありません。`packet_index`も蓄積記録ごとに0から始まります。蓄積は取得順ですが、同一記録を異なる表示範囲で後から追加した行は時間順とは限りません。

PowerPi X240Cの固定5 V交渉をCY4500-EPRと同時記録し、STOP→RUNとRUN中に波形が再表示された4組で、計56行の二重追加がなくなることを確認しました。RUNで記録できた70件と未収録の98件を含む試行別の内訳、波形、パケット照合表は[実機再照合の記録](integration/sparrow26/evidence/waveform-replay/report-ja.md)にあります。

取得はポーリングで、見ていない取得記録や画面の範囲外のパケットは失われ得ます。無欠落・連続時間のロガーとしてCY4500-EPRと同等とは確認できていません。2026-11-29の実機試験ではSRCがPowerPi X240Cの接続状態で、10記録の86件を純正Saveから出力し、86件のCRCを独立に照合しました。実機CSVは`exports/`に保存しました。

蓄積クラスの負荷試験は次のコマンドで実行できます。96MBのヒープで4入力をそれぞれ上限まで埋め、追加要求、公開参照の読み取り、CSV保存を同時に続けます。通常の`build.ps1`には、上限・重複排除・保存対象の固定・中断・書込み側のロックが読取りを妨げないことの確認も含めています。

```powershell
.\build.ps1
java -Xmx96m -cp "build/classes;build/test-classes" PacketHistoryTest 120
```

実機検証用の`check-history-load.py`は、`setup`で純正OFFのスロットへ一時拡張を接続し、`watch --seconds 1200`でメニュー開閉・Format/Label操作・純正CSV保存・UI応答を監視します。取得条件は別途設定し、検証後に復元します。UI応答や画面更新が1秒以上遅れた場合は試験を失敗とし、一時拡張の解除を要求します。これらは本体のAPKや起動設定を変更しません。

修正版の実機試験では20分19秒、256記録・1036件を蓄積した状態でメニュー操作19周・純正CSV保存5回を確認しました。UIへの確認要求225回の待ち時間は最大88ms、更新処理は最大244ms、更新通知の待ちは最大328msでした。CSV生成は別ワーカーで最大1106msかかりましたが、生成中にもUI応答を確認しています。保存した1036件は独立CRC32検算に一致しました。繰り返し保存したファイルは同じ1036件を含み、毎回新たな通信を1036件捕捉した意味ではありません。

PCでは4入力×10000件・256記録を96MBで120秒、Androidの独立プロセスでは同条件で60秒、並行する読取り・追加・CSV生成を確認しています。Sparrow内に合成パケットを挿入した試験ではありません。本体の手動タッチもユーザーが確認し、解除後10秒を含めPID=2513 / start ticks=2790739が継続、新しいANR・tombstoneはなく、元APKと起動関連ファイルは不変でした。取得条件も保存値に戻しました。この20分間の確認は有限の検証であり、あらゆる負荷での無停止を保証するものではありません。

[修正と負荷検証の結果](integration/sparrow26/history-load-result.json)、[ANRの元スタック](integration/sparrow26/evidence/history-load/original-anr-main-stack.txt)、[保存CSVと操作応答の照合結果](integration/sparrow26/evidence/history-load/history-load-verification.json)を保存しています。

```powershell
python integration/sparrow26/verify-history-load.py integration/sparrow26/evidence/history-load
```

## 提供ファームウェアで確認した箇所

対象はメーカー提供の `MHO900(ARM)Update v00.01.00.00.26` です。実機の SCPI 識別応答と RIGOL Web Control の Firmware Revision 表示はいずれも `00.01.00` です。2026-11-28 に実機から使用中の Sparrow APK を読み取り、配布版 .26 の APK と全バイトが一致することを確認しました。比較対象は Sparrow APK です。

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

2026-11-27 の実機照会では、トリガー状態は `AUTO`、LA の有効状態は `0`（OFF）でした。`:LA:ACT?` は応答せず、個別の有効チャンネルは確認できませんでした。2026-11-28 のユーザー申告では、接続順は Framework → Sumitomo → CY4500-EPR → ASD-PD31。CY4500-EPR の breakout から PLA2216 の D0 に CC1、D1 に CC2、GND に GND を接続済みです。後続の実波形試験では CC2/D1 に通信を確認し、しきい値 0.8 V、復号用サンプル間隔 200 ns（5 MSa/s）で6フレームを本体表示しました。変更版 APK のインストールは行っていません。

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

この版の Sparrow を API 25 の通常のパッケージ更新で置き換えるには、パッケージ名と共有 UID を維持し、変更後の APK に同じ署名者の有効な署名が必要です。配布 APK から得られる公開証明書で署名を検証できます。新しい APK に署名を付ける処理には対応する秘密鍵が必要です。実機にインストール済みの Sparrow の署名者証明書は配布版と一致しました。変更版 APK の更新と起動は未検証です。[Android の共有 UID](https://developer.android.com/guide/topics/manifest/manifest-element#uid)・[APK 署名スキーム v2](https://source.android.com/docs/security/features/apksigning/v2)

### 実機の Sparrow との照合

2026-11-28 に USB 接続機器と LAN 上の SCPI 応答の機種名・シリアル番号を照合し、同一の MHO984 と確認しました。ユーザーの許可に基づき既存の LAN ADB でパッケージ情報を照会し、使用中の `/data/app/com.rigol.scope-2/base.apk` を PC に取得しました。実機の Android API は 25、パッケージは `com.rigol.scope`、共有 UID は `android.uid.system` でした。

| 項目 | 実機と GEL .26 の照合結果 |
| --- | --- |
| versionCode | `1008000`、一致 |
| 署名者証明書 SHA-256 | `f48e7189aac174df7fd19acf58b6d15832760fcf25ac0a6d4bcd5fc1974d4c03`、DER 全バイトも一致 |
| APK 全体の SHA-256 | `6a08d97ff903e97c1c99792b69eef9b0a3bec0b43fe348e4af93861673bbec6b`、APK 全バイトも一致 |
| apksig 8.7.3 による API 25 の検証 | 両 APK で検証成功、v2 有効、署名者 1 名 |

ADB の通常のシェルは UID 2000 です。既存の `su` で実行した `id` は UID 0 を返しました。この権限で Sparrow のマッピング情報を読み取れました。アプリ用の展開済みネイティブライブラリディレクトリは空で、使用中の APK がプロセスにマップされています。この APK 照合時に行った操作は情報の照会と APK の読み出しです。

最小プローブに続き、PD 復号部の DEX ロードとバス選択、実機 CC 波形の取得・復号・専用パネル表示を確認しました。汎用 JNI アダプターと純正波形上の注釈描画への接続は未検証です。既存の PD 復号・バス選択・描画部品は PC 上の試験を再実行し、すべて通過しました。APK と照合記録は Git 対象外の `build/inspection/` に保存しています。

### 最小拡張の一時ロード（実機確認）

2026-11-28、Android 7.1.2 / API 25 / arm64 の MHO984 で、実行中の `com.rigol.scope`（PID 1190）へ `integration/sparrow26/load-probe.js` を読み込みました。プローブは自身の PID とプロセス名を照合し、`liblog.so` の `__android_log_write` を呼びます。Android の logcat から次の行を回収しました。時刻は実機が付けた値です。

```text
11-28 16:58:00.060  1190 10043 I MHO984_PD_PROBE: LOAD_OK token=ef5e11d1949a4ca9bca176806dff8db8 pid=1190 process=com.rigol.scope arch=arm64
```

ロードには公式 Frida 16.5.9 の Android arm64 サーバーと同版の Python クライアントを使いました。既存の `su` でサーバーを実行し、本体の loopback のみで待ち受け、ADB のポート転送経由で接続しました。スクリプトは QuickJS で実行しています。新しい APK のインストール、起動スクリプトの変更、SELinux 設定の変更は行っていません。SELinux は試験前後とも既存の `Disabled` でした。

試験後はスクリプトを unload、セッションを detach、サーバーを終了し、作成した一時ディレクトリと ADB のポート転送を回収しました。Sparrow の PID と `/proc/<pid>/stat` の起動時刻が同じで、メモリーマップから Frida エージェントが消えたことを確認しました。使用中の APK、`/rigol/shell/bootApp.sh`、`/rigol/shell/start_rigol_app.sh`、`/init.rc` の SHA-256 は試験前後で一致し、回収後も SCPI の識別照会に応答しました。

Frida 17.28.1 はこの環境で `Unable to find libdl.so in the target process` を返しました。16.5.9 での初期プローブは NUL 区切りの `/proc/self/cmdline` をテキストとして読んで失敗したため、最終版ではバイト列として読みます。

この最小プローブ試験では、実行中の Sparrow 内で追加コードを一時実行し、ログを出して取り外す経路を確認しました。生ログ、前後のハッシュ、試験用コントローラーはローカルの `build/runtime-probe/` にあります。結果の写しは `integration/sparrow26/runtime-probe-result.json` に保存しています。Frida のバイナリーと純正 APK は Git に含めません。

### USB PD デコーダーとメニューの一時ロード試験

2026-11-28、既存 Java デコーダーを API 25 向け DEX に変換し、実機 Sparrow の専用 `DexClassLoader` で読み込みました。既知の**合成波形**で GoodCRC、ヘッダー `0x0241`、CRC 一致、1フレームを確認しています。現在の自己テストは CC の実波形を入力していません。

初回の方式は、メニュー選択後のスクリプト unload で PID 1190 が SIGSEGV を起こしました。記録は [初回結果](integration/sparrow26/menu-probe-result.json) と [障害ログ](integration/sparrow26/evidence/unload-crash.txt) に保存しています。純正の起動経路で PID 14077 に復帰した後、この解除処理を修正しました。

墓石ログの UI スレッドの生スタックには `frida-agent-64.so` 内のアドレスが残っていました。原因候補は、Java フック実行中の unload によるコールバック・ART 参照の寿命競合です。同種の問題は [Frida Java bridge の未マージ修正 PR #415](https://github.com/frida-packages/frida-java-bridge/pull/415) にも報告されています。ただし同 PR の試験対象は Android 13 / Frida 17.26.2 であり、本機の Android 7.1.2 / Frida 16.5.9 の障害と同一の命令に原因があると断定したものではありません。今回、Frida 自体へのパッチ適用は行っていません。

修正版の `RuntimeMenu.java` は、クリックと描画通知を自作 DEX 内の通常の Java リスナーで処理します。この時点の `menu-extension.js` はロードと操作要求を担当し、Java メソッドの差し替えと Frida から UI スレッドへ渡すコールバックを廃止しました。解除時は UI スレッドで選択を解除し、元のリスナー・表示・有効状態を復元し、描画通知を解除します。次の UI キュー処理まで待ってからスクリプトを unload し、Frida を detach します。DEX のメモリーを強制解放せず、不要になった Java オブジェクトの回収は ART に任せます。

併せて、ポップアップの再表示時に描画通知を登録し直し、画面から外れた古いビューを選択対象から除外しました。純正アダプターは行の生成時にクリック先を保持するため、USB PD を追加した際に全行の ViewHolder を作り直し、純正項目への復帰も同じ選択処理に通しています。

実機で同じ最終 DEX を使い、次の3サイクルを確認しました。各サイクルはロード → USB PD 選択 → 別タブ → 元タブ → Parallel へ復帰 → USB PD 再選択 → 解除です。選択は表示されたメニュー行の `performClick()` を通し、状態と実機スクリーンショットを照合しました。

| サイクル | 選択スロット / 移動先 | 解除時の状態 | 結果 |
| --- | --- | --- | --- |
| 1 | Decode1 / Decode2 | USB PD 選択中 | 成功 |
| 2 | Decode2 / Decode3 | USB PD 選択中 | 成功 |
| 3 | Decode4 / Decode1 | USB PD 選択中、バス一覧も表示中 | 成功 |

全操作と解除後で PID は `14077`、`/proc/PID/stat` の開始 tick は `1169171` のままでした。UI エラーと新規のネイティブクラッシュダンプは0件です。各解除後に10秒待ってから SCPI 応答、元 APK と起動関連3ファイルの SHA-256 を確認し、Frida マッピングが残っていないことと専用一時ディレクトリの削除も確認しました。純正のバス種別は `Decode_Parallel`、Bus Status は OFF のままです。未定義のバス値を純正設定の保存処理へ渡していません。

![修正版で USB PD を選択した実機画面](integration/sparrow26/evidence/usb-pd-selected-fixed.png)

![修正版を解除した後の実機画面](integration/sparrow26/evidence/usb-pd-removed-fixed.png)

[修正後の結果](integration/sparrow26/unload-fix-result.json) に、使用したソース / DEX のハッシュと各サイクルの証拠ファイルをまとめています。Frida 解除後にも通常のタップで Bus Type を開き、[純正9項目に戻った画面](integration/sparrow26/evidence/native-menu-after-detach.png) を確認しました。初回のクラッシュ記録は上書きしていません。今回の3サイクルはこの本体・APK に対する開発試験であり、長時間動作は未検証です。後続の実 CC 入力試験は次節に記録しています。試験終了時に一時メニューは解除しています。

再ビルドには JDK 17、公式 R8 8.7.18、Android API 25 の `android.jar` を用います。RIGOL / AndroidX のコンパイル専用インターフェース宣言は生成しますが、出力 DEX に含めません。自作コードだけを `build/menu-probe/runtime-dex/classes.dex` に出力します。使用した [AOSP API 25 android.jar](https://android.googlesource.com/platform/prebuilts/sdk/+/refs/heads/main/25/public/android.jar) の SHA-256 は `74edee3a14e30ceafae591bf1e45c22bec76ebe3b3e8c556203d4cbe0fa1863d` です。

```powershell
.\integration\sparrow26\build-runtime.ps1 -R8Jar <R8のJAR> -AndroidJar <API25のandroid.jar>
python integration/sparrow26/run-menu-session.py --experimental
# CONTROLLER_READY の後、別のシェルから実行
python integration/sparrow26/check-menu-cycle.py --slot 1
```

`check-menu-cycle.py` は全 Decode スロットが Parallel / OFF の試験前提を確認し、成功・失敗のどちらでもコントローラーへ終了処理を要求します。個別操作には `menu-control.py` の `install`、`open 1`、`choices`、`clickchoice`、`status`、`stop` を使えます。デコーダーだけの切り分け試験は `install true` です。`--experimental` は本機・照合済み APK で試験した一時拡張であり、純正の常設機能ではないことを示します。実機コントローラーには Frida 16.5.9 と同版の Python バインディング、既存 ADB ツールと照合済み APK が必要です。自動起動登録や APK のインストールは行いません。

### D0 / D1 の実波形・本体表示・解除（実機確認）

2026-11-28、[実機の結果](integration/sparrow26/live-capture-result.json) を確認しました。`Decode → Bus Type → USB PD → Capture CC` のクリックから、Sparrow 内のワーカーがローカル SCPI で取得を設定し、停止した LA 記録をコピーし、同じプロセスの Java デコーダーへ渡します。PC は一時ロード・試験操作・証拠保存・解除を担当します。表示データを PC で生成して送信する方式ではありません。

| 入力 | サンプル / 記録時間 | エッジ | 復号結果 |
| --- | --- | --- | --- |
| D0 / CC1 | 1,000,000 / 200 ms | 0 | 0フレーム |
| D1 / CC2 | 1,000,000 / 200 ms | 1,446 | Request、GoodCRC、Accept、GoodCRC、PS_RDY、GoodCRC。6件とも CRC OK |

![CC 実波形を Sparrow 内で復号した画面](integration/sparrow26/evidence/usb-pd-live-decoded.png)

- `DrvWaveform_GetTrace(Chan, CScopeWfm&, WaveView, traceType)` の D0=9 / D1=10、WaveView=0、traceType=5 を使用します。独立した `CScopeWfm` の構築・深いコピー・破棄を各呼び出しで行い、純正所有のポインターは保持・解放しません。範囲・バイト数・0/1値・両入力の記録時刻を検査します。Java メソッド置換、native hook、Frida から UI に入るコールバックはありません。
- 今回の native 属性の sample rate は 50 MSa/s ですが、復号用キャッシュの実間隔は 200 ns、実効値は 5 MSa/s です。`getlltInc × CMathReal.toDouble` を使用し、属性値だけから時間を計算しません。長い時間軸の100万点への間引きと Auto ROLL を確認したため、取得を200 msにし、Auto ROLLを一時無効にします。
- 取得設定は LA、D0/D1、POD1=0.8 V、10 Mpts、20 ms/div、offset=50 ms、負パルス幅 1〜4.5 µs。全変更値を保存し、成功・エラー・終了要求時に復元します。試験では最初の single-trigger 後のコピーが0点だったため、AUTO再取得で得た新しい記録を復号しました。取り込み完了とキャッシュ公開のタイミングにはこの再取得経路を使用しています。
- 表示は取得済み記録のスクロール可能な表です。測定設定を戻した後も、その記録を明示して保持します。純正の連続 Decode、主波形への注釈、純正 Event Table の接続は未実装です。Source_Capabilities は今回の記録に含まれず、VBUS電圧と実電流は測定していません。

[元波形と本体復号記録](integration/sparrow26/evidence/live-capture.json)、[解除の検証](integration/sparrow26/evidence/live-session.json)、[ホスト再復号と独立 CRC32 検算](integration/sparrow26/evidence/live-verification.json) を保存しています。入力ビット列は `evidence/cc1-live.bits.gz` / `cc2-live.bits.gz`（bit 7 が先頭サンプル）です。全6件の内容・時刻がホスト再復号と一致しました。Parallelへの復帰、USB PD再選択、解除後10秒の観察で PID=14077 / start ticks=1169171 が継続し、元APK・起動関連3ファイル、測定設定、tombstone一覧が一致しました。残存Fridaマッピングと一時ディレクトリはありません。

```powershell
python integration/sparrow26/run-menu-session.py --experimental
# CONTROLLER_READY後、別シェル。待機中に同じ向きで再接続して通信を発生させる。
python integration/sparrow26/check-live-cycle.py --wait-seconds 120 --first-channel 1
# コントローラーの解除完了後、出力されたsessionディレクトリを指定。
python integration/sparrow26/verify-live-capture.py build/menu-probe/session-<token>
```

通常は本体の Capture CC ボタンでD0、D1を順に待機します。個別試験には `menu-control.py capture 120 1`、結果取得には `capturereport` を使用できます。`check-live-cycle.py` はCRC一致フレームがなければ失敗し、成功・失敗のいずれでも解除を要求します（無通信を意図した試験のみ `--allow-idle`）。

### RUN 中の連続取得・画面更新（実機確認）

[連続モードの結果](integration/sparrow26/continuous-result.json)。本体の `Decode → USB PD → Start Live` で開始し、`Stop Live` で終了・測定設定を復元します。単発の Capture CC も残しています。ライブ中は本体の取得をRUNのまま維持し、取得処理の中にSTOPやSINGLEを挟みません。他の純正バスへ切り替える前に Stop Live で終了します。

![RUN中の複数記録を復号した画面](integration/sparrow26/evidence/continuous/live-packets-2.png)

2026-11-28の実機試験では、203.57秒で275件の新しい取得記録を処理しました。CC2/D1で64件を復号し、すべてCRC一致、CC1/D0はパケットなしでした。別々の記録 R136（4件）と R161（6件）が画面に追加されることを確認し、保存ビット列のホスト再復号と独立したCRC32検算でも全10件の内容・時刻が一致しました。全64件の別実装検算を行ったという意味ではありません。

- D0/D1はドライバーロック内で個別に深くコピーし、コピー後の記録ID、点数、時刻原点、間隔が一致する組だけを処理します。不一致の6組は破棄しました。RUN状態はコピー前後とも確認します。
- 記録IDを64ビット整数の文字列として扱い、275回の同一記録通知を再復号せずに除外しました。ホストテストには2^53を超える隣接ID、異なる記録の混在、低サンプルレートを含めています。
- 一定レベルの入力はコピー済みバッファをnative memcmpで全量照合します。無通信時の100万点のJavaScript走査と文字列転送を省き、最初の約4.24秒で7記録の更新を確認しました。通信を含む記録の処理時間は長くなります。
- 最近のパケット付き4記録、表示60行、最近の取得情報16件を上限として保持します。画面にはR番号とトリガー相対時刻を付け、無通信の新しい記録へ移っても直前のパケットを残します。
- 表示は完成した取得記録を順次読む方式です。オシロ本体の取得間隔やポーリング間に読めなかった記録を補完する機能はなく、全通信の無欠落収集は未検証です。各記録のフレーム観測数を合計しており、重なる記録間の同一通信を一意化した件数ではありません。純正主波形への注釈と純正Event Tableへの接続は未実装です。

`Stop Live`で元の設定へ復帰した後に再開し、3件以上の新しい記録を処理中に拡張を解除しました。ワーカー停止・設定復元・UIリスナー解除・UIキュー境界の通過を待ってからdetachします。PID=14077、start ticks=1169171が継続し、元APK・起動関連3ファイルのハッシュ、tombstone一覧が一致。解除後のFridaマッピングと専用一時ディレクトリは残っていません。[詳細な検証](integration/sparrow26/evidence/continuous/continuous-verification.json)と[解除記録](integration/sparrow26/evidence/continuous/result.json)を保存しています。

```powershell
python integration/sparrow26/run-menu-session.py --experimental
# CONTROLLER_READY後、別シェル。RUN中にPD通信を2回発生させる。
python integration/sparrow26/check-continuous-cycle.py
# 解除完了後に、そのsessionディレクトリを指定する。
python integration/sparrow26/verify-continuous.py build/menu-probe/session-<token>
```

個別操作には `menu-control.py live`、`stoplive`、`capturereport` を使用します。コントローラー自体の終了は `menu-control.py stop` です。連続モードのために起動スクリプトやAPKを更新する操作はありません。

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

2026-11-27 の確認では、Windows x64 の JNI ブリッジを通した2記録の全62フレームで照合が通りました。ARM64 版はアーカイブ内の ELF64/AArch64 オブジェクトと公開関数を検査しました。この JNI アダプターを使った実機取り込みは未検証です。2026-11-28 に確認した実機の取り込み・本体表示は、前述の一時ロードによる native 波形コピーと Java 復号の経路です。

| 測定記録 | 取得レート | CRC 一致 | Source_Capabilities と Request の対応から読んだ要求電圧 |
| --- | --- | --- | --- |
| ZY12PDS + 65 W 表記の電源 | 4 MSa/s | 10 フレーム | 9 V |
| ZY12PDS + Anker PowerCore+ | 6 MSa/s | 52 フレーム | 5 → 5 → 9 → 12 → 15 → 20 → 5 V |

ここでの電圧は広告された固定 PDO と要求されたオブジェクト位置の組み合わせから得ています。VBUS のアナログ実測値はこの表には含みません。物理符号とフレーム検証の基準には USB Power Delivery Specification R3.3 V1.0 の §5.3、§6.2、§6.5 と Figure 5.3 の GoodCRC 例を使用しました。
