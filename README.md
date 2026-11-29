# PuiModBridge（仮称）

Java Edition の MOD を、Bedrock Edition のプレイヤーが改造なしのクライアントで遊べるようにする OSS 互換エンジンです。サーバーでの利用を必須要件にしています。設計方針は [Epic #1](https://github.com/Pui-core/pui-core_java-to-bedrock-mods_engine/issues/1) にあります。

> **v0.4.0 開発版**
> Fabric/Geyser と Bedrock のローカルワールドで、自作 fixture と Compressed Blocks の加工を確認しました。公式 BDS ではサーバー側の読込・更新・復旧を確認済みです。BDS 経由での複数人参加と加工操作の受け入れ試験が残っています。

## 対応モード

| モード | 実行主体 | 状態 |
|---|---|---|
| A: Java MOD サーバー接続 | Fabric サーバー + Geyser + Hydraulic | Bedrock 2人の同時入場と試験用ブロックの設置・破壊の同期を確認（[試験結果](docs/adr/0005-mode-a-connection-gate.md#v010-の認証実機検証)） |
| B: Bedrock ネイティブ変換 | BDS / ローカルワールド | Windows のローカルワールドで基本素材、レシピ、フォーム加工を確認。公式 BDS 1.26.66.1 の Windows と WSL Ubuntu で配置・更新・復旧を確認（[ADR-0006](docs/adr/0006-mode-b-behavior-pack.md)） |
| C: プロキシ・複数サーバー | 各 Java バックエンド | 未着手（v0.6.0） |

## 必要なもの

- JDK 25 以上（Hydraulic の要件。CI は JDK 25、手元の実測は JDK 26.0.1）
- Git Bash または Linux のシェル（スパイク用スクリプトの実行に使う）
- Gradle の個別インストールは不要（Wrapper 同梱）

## ビルドとテスト

```sh
./gradlew build                 # core / cli のビルドと単体テスト
./gradlew :cli:run --args=doctor
./gradlew :cli:installDist      # cli/build/install/modbridge/bin/modbridge を生成
```

### MOD の解析と診断

```sh
modbridge validate mods/                       # フォルダー直下の *.jar（大文字の .JAR も含む）をまとめて診断
modbridge scan mods/ --out build/ir.json       # Bridge IR（JSON）を書き出す
modbridge scan mods/ --runtime registry-dump.json --out build/ir.json  # 実行時レジストリと突き合わせる
modbridge report build/ir.json                 # 方式と検証状態の一覧を表示
```

JAR は展開せず、コードも実行しません（静的解析）。コードでだけ登録される定義は、`--runtime` に実行時レジストリ（下の「実行時レジストリの取得」）を渡すと見つけられます。IR の形式と診断コードの一覧は [ADR-0003](docs/adr/0003-bridge-ir-and-static-scan.md) にあります。計画上の状態は、実機で検証されるまですべて `UNTESTED` です。

`modbridge` の終了コードは `0`=成功、`1`=ERROR 診断あり（読めない JAR、JAR が 1 つも無い場合を含む）または不正な IR、`2`=使い方の誤り、`3`=IR の書き出しと IR ファイルの読込の失敗です。

## アドオンの生成（Mode B 向け、試作）

```sh
modbridge compile mods/ --out build/pack --cache .modbridge-cache
# build/pack/ に modbridge-rp.mcpack（見た目）、modbridge-bp.mcpack（定義）、modbridge.mcaddon（両方）、mapping.json（対応表）
```

平面アイテムと立方体のブロックに加え、作業台、かまど、溶鉱炉、燻製器、焚き火の単純なレシピを変換します。加熱レシピは材料1種と結果1個に対応し、時間と経験値には Bedrock 側の仕様を使います。非対応の定義と Java のコードで決まる性質は、対応表（`mapping.json`）と診断に理由を出します。解析に ERROR がある場合や ID が衝突した場合は、出力フォルダーを変更しません。Windows 版 26.65 のローカルワールドで、立方体ブロックの面の向き・透過・日本語名を確認済みです。詳しくは [ADR-0004](docs/adr/0004-asset-compiler-and-mapping.md) と [ADR-0006](docs/adr/0006-mode-b-behavior-pack.md) にあります。

### BDS への配置

```sh
modbridge bds-install build/pack --bds /path/to/bedrock-server                            # 計画を表示するだけ（既定）
modbridge bds-install build/pack --bds /path/to/bedrock-server --apply --confirm-stopped   # BDS を止めてから配置する
modbridge bds-rollback --bds /path/to/bedrock-server --backup <ID> --confirm-stopped        # 配置の前に戻す
```

配置の前に、ワールドと共有パックを `modbridge-backups/` に保存します。稼働中の BDS への配置・復旧は拒否します。公式 BDS 1.26.66.1 で接続するには `transport=nethernet` を使います。隔離試験では `server-ip` に Tailscale の IPv4 を指定しました。詳しくは [ADR-0007](docs/adr/0007-bds-install-and-rollback.md) を参照してください。

## fixture MOD

`fixtures/fabric-fixture` は検証用の自作 MOD です。独自アイテム `pmb_fixture:test_ingot`、独自ブロック `pmb_fixture:test_block`、素材を持たないコード専用のアイテム `pmb_fixture:code_only_marker` を登録します。作業台ではインゴット9個とブロック1個を相互に変換し、かまど・溶鉱炉・燻製器・焚き火ではブロック1個をインゴット1個に変換できます。Minecraft 本体を取得するので、ルートとは別のビルドにしています。

```sh
cd fixtures/fabric-fixture && ./gradlew build   # build/libs/pmb-fabric-fixture-0.0.4.jar
```

## Fabric サーバー用 MOD（Mode A）

`platform-fabric` は、Fabric 専用サーバー（Geyser と一緒に使う）に入れる MOD です（MOD ID `modbridge`）。

- **起動時の互換性検査**では、`mods/` の解析で Bedrock 版に重大な非対応が見つかると、既定の `strict` でサーバーの起動を中断します。方針は JVM 引数 `-Dmodbridge.gate=strict|permissive|off` で設定します。判定の根拠は `config/modbridge/gate-report.json` とサーバーログに出ます。 [ADR-0005](docs/adr/0005-mode-a-connection-gate.md)
- **実行時レジストリの取得**: JVM 引数 `-Dmodbridge.registryDump=<file>` を付けると、MOD が実際に登録したアイテム・ブロック・レシピを JSON に書き出します（`-Dmodbridge.registryDump.stop=true` を足すと、書き出した後にサーバーを止めます）。

```sh
cd platform-fabric && ./gradlew build          # build/libs/modbridge-fabric-0.4.0-SNAPSHOT.jar（初回は Geyser の API を取得）
```

ビルド済みなら、接続スパイクのスクリプトが自動で組み込み、`local/spike-server/registry-dump.json` に書き出します。

### Mode A の加工アダプター

Fabric の `fabric.mod.json` に `modbridge-adapter` エントリーポイントを登録し、`Adapter` を実装します。運用者が JVM 引数 `-Dmodbridge.adapters.trusted=<提供元MODのID>` で許可した提供元から、対象 MOD の版とモードが一致するものを読み込みます。複数の提供元はカンマで区切ります。

アダプターのビルドでは PuiModBridge のチェックアウトを Gradle の `includeBuild` で参照し、`dev.puicore.modbridge:core:0.4.0-SNAPSHOT` を `compileOnly` にします。実行時の `core` は `modbridge-fabric` が供給します。 [fixture の設定](fixtures/fabric-fixture/settings.gradle) · [fixture の依存指定](fixtures/fabric-fixture/build.gradle) · [エントリーポイント](fixtures/fabric-fixture/src/main/resources/fabric.mod.json)

`descriptor()` で API 版、対象 MOD ID、対応する版の文字列、`Mode.A`、`MACHINE_MENU` を宣言し、起動時の `register()` でメニューを登録します。終了処理が必要な場合は `shutdown()` を実装します。メニューとレシピには名前空間付き ID を付け、加工台・材料・結果は Java の登録 ID で指定します。 [Adapter API](core/src/main/java/dev/puicore/modbridge/core/adapter/Adapter.java) · [動作するサンプル](fixtures/fabric-fixture/src/main/java/dev/puicore/modbridge/fixture/FixtureMachineAdapter.java)

`descriptor()` は対象 MOD や版の照合に使われます。リソースの確保は `register()` で行い、途中で失敗した場合も `shutdown()` で確保済みの分を解放してください。エンジンは登録を開始したアダプターを逆順に終了し、停止処理で発生したエラーも記録します。

加工を複数のメニューで使う場合は `MACHINE_ACTION` も宣言します。`registrar.action(recipe)` で材料・個数・結果を登録し、`ActionMenu` に同じアダプターの加工 ID を表示順に指定します。この登録方法を使うアダプターには PuiModBridge v0.4.0 以降が必要です。加工を直接指定する `Menu` も使用できます。

fixture の `pmb_fixture` を許可すると、`pmb_fixture:test_block` が加工台になり、銅インゴット2個を試験用インゴット1個に交換できます。応答は30秒以内に1回使えます。加工時に距離、権限、ブロック、材料、出力先の空きを確認し、結果をアクションバーで知らせます。スニーク中は通常どおりブロックを操作できます。

在庫の書き込みが途中で失敗した場合は、変更したスロットを加工前の内容に戻します。書き込みが確定した後に差分通知だけ失敗した場合は、確定済みの在庫全体を再送します。

`-Dmodbridge.adapters.rules=<JSONファイル>` では、対象の MOD・版・モードと加工内容を宣言できます。[Compressed Blocks 1.0.3 用の例](fixtures/adapter-rules/compressed-blocks.json)を指定すると、Bedrock から鍛冶台を操作して丸石9個を圧縮できます。ルールはサーバーの運用者が指定します。

起動時に、有効な加工メニューの加工台・材料・結果の ID を実際の Java レジストリで確認します。未登録の ID または空気を参照している場合は、メニューと該当 ID をログに出し、最初のワールド保存と待ち受けの前に起動を中断します。

Minecraft for Windows 26.65 で、認証付きの隔離 Fabric/Geyser に参加し、両方の加工画面と所持品・アクションバーへの反映を確認済みです。フォームを開いてから加工台の操作範囲を離れると、加工は行われず所持品が維持されました。

### JourneyMap を統合版から使う（Mode A）

サーバーの `mods/` に Fabric 用の JourneyMap 26.3-6.0.11 と、この対応を含む `modbridge-fabric` を置きます。地図表示に使う Geyser の設定は `gameplay.force-resource-packs: true` です。Geyser が参加時に配る地図表示用のリソースパックを受け入れてワールドに入ると、サーバーの設定が許可する場所で以下の操作ができます。

- **常時表示のミニマップ**。JourneyMap と同じく右上に円形で表示します。41×42 マスで周辺の地表を高低の陰影つきで描き、自分の向き、個人・共有の地点を重ねます。上に時刻、下に座標とバイオーム名を表示します。開いたときは 1 マス 2 ブロック（直径約 82 ブロック）で、`/jmbe` から 1・2・4・8 ブロックに切り替えられます。移動や向きの変化は通常のサーバー速度で最大毎秒4回反映し、読み込み済みの周辺地形は毎秒再取得します。`/jmbe` から表示を切り替えられます。
- **レーダー**。ミニマップと全画面地図に、上下 16 ブロック以内のモブと他のプレイヤーを表示します。クリーパー・ゾンビ・スケルトン・クモ・エンダーマン・ウィッチ・スライム、ウシ・ブタ・ヒツジ・ニワトリ・オオカミ・ウマ・ネコ、村人は顔のアイコンで、それ以外は敵対（赤）・動物（黄緑）・村人（紫）の色で出します。他のプレイヤーは白です。しゃがんでいるプレイヤーと透明な相手は表示しません。
- **全画面地図**。`/jmbe map` で開き、53×39 マスの地図を方向ボタンで移動し、拡大・縮小できます。通った場所の地表は 1 ブロック単位でプレイヤー別に保存します。
- **ウェイポイント**。`/jmbe` から現在地を名前付きで保存できます。個人・共有地点は JourneyMap のサーバー側データから取得し、自分の地点は名前・座標・地図への表示を編集でき、削除もできます。個人の地点は JourneyMap のウェイポイントの色に近い 8 色で地図に出ます。JourneyMap のテレポートの設定が許す場合は、地点へテレポートできます。JourneyMap が登録する死亡地点は、赤いバツ印で地図に出ます。

**Webミニマップ**を使う場合は、Java の起動引数に `-Dmodbridge.journeymap.web=http://<サーバーのTailscale IP>:19159` を追加します。統合版で `/jmbe web` を実行して自分用のリンクを開くと、ブラウザーの左上に地形・向き・ウェイポイントが表示され、最大毎秒4回更新されます。リンクは発行した接続に有効で、再発行・切断すると失効します。リンクを開ける端末は、設定したアドレスに接続できる範囲に限られます。

JourneyMap のワールド・ディメンション設定に応じて、使用できる機能と座標表示が変わります。レーダーは `radarEnabled` が `ALL` のときに、種類ごとの設定に従って表示します。他のプレイヤーは、`worldPlayerRadar` と `seeUndergroundPlayers` が `ALL` で、`hideOps` が無効のときだけ表示します。表示する相手は、自分から `radarLateralDistance` 以内に限ります。ミニマップはボスバー15本で地図と情報欄を送るため、表示中はエンダードラゴンなどの本来のボスバーが下にずれます。地形表示は全員に地表マッピングを許可する、天井のないディメンションに対応します。Java クライアントに保存した過去の地図タイルの同期、地点へのテレポート、ディメンション ID のパスに `/` がある構成は未対応です。

### Mode B の加工ルール

```sh
modbridge compile pmb-fabric-fixture.jar fabric-api.jar --out build/machine-pack --adapter-rules fixtures/adapter-rules/fixture-mode-b.json
```

運用者が指定した JSON のうち、入力 JAR の MOD ID・版と Mode B に一致するルールを使います。加工台と材料・結果は Java 側の ID で指定します。任意の `mappings` で、カスタムアイテム・ブロック・レシピの生成先 ID を変更できます。対応するパック定義・レシピ・加工メニューにも変更が反映されます。Bedrock で未変換のカスタム ID を加工で参照すると、コンパイルを中止します。

[Compressed Blocks 1.0.3 用の例](fixtures/adapter-rules/compressed-blocks.json)は Mode B でも使えます。複数の MOD のルールを使う場合は、1ファイルの `adapters` 配列にまとめます。

宣言ルールでは、アダプターの `actions` に名前付きの加工を定義し、各 `menus[].actions` に同じアダプター内の加工 ID を表示順に並べます。従来の `menus[].recipes` も使用できます。メニューごとにどちらか一方を指定します。

Bedrock 側の識別子を指定する `mappings` は `modes: ["B"]` のルールで使います。入力に `kind` と `source` が一致する定義が必要です。変換元が見つからない場合、CLI は該当 ID を診断に出して出力を保ちます。Mode A で有効なアダプターが識別子を変更しようとした場合は、起動時に設定エラーとして報告します。

サバイバルのメンバーとオペレーターが加工台を操作できます。スクリプトは画面を開くときと選択を受け付けるときにこの権限を確認します。スニーク中は通常のブロック操作ができます。選択の有効期間は600サーバーティックで、処理結果はアクションバーに出ます。既定のスタックと結合できる材料を使います。必要な個数または出力先が足りなければ、所持品を変更しません。

加工メニューを含むパックは Bedrock 1.21.100 以上と安定版の `@minecraft/server` 2.1.0、`@minecraft/server-ui` 2.0.0 を要求します。加工台には Bedrock 標準のプレイヤー権限が適用されます。他のアドオンが領域ごとに設ける操作制限との連携は未対応です。Minecraft for Windows 26.65 のローカルワールドで、両方の加工画面、在庫の更新、ワールド再読込後の保存を確認しました。公式 Windows BDS では PC とスマートフォンの同時入場、丸石圧縮、再起動後の所持品の保持を確認しました。Linux BDS では検証用クライアントでパック配信・フォーム応答・所持品を確認し、純正クライアントからのブロック操作と画面表示は実機確認待ちです。[Bedrock 1.21.100 の変更履歴](https://feedback.minecraft.net/hc/en-us/articles/38581287884557-Minecraft-1-21-100-Bedrock) · [検証記録](docs/adr/0006-mode-b-behavior-pack.md)

## 接続スパイク（Mode A）

Fabric 専用サーバー、Geyser-Fabric、Hydraulic、fixture MOD を `local/spike-server` に組んで起動します。取得物はすべて固定版で、SHA-256 照合が通ったものだけを使います。

```sh
# Minecraft EULA（https://aka.ms/MinecraftEULA）に同意する場合だけ環境変数を付ける
MODBRIDGE_ACCEPT_EULA=true scripts/spike-server.sh                 # 起動を確認したら自動で停止
MODBRIDGE_ACCEPT_EULA=true scripts/spike-server.sh --keep-running  # Bedrock 実機から接続するとき
```

- ログは `evidence/raw/`（Git 管理外）に保存します。保存時に IP アドレスを伏せ字にしますが、念のためコミットしないでください。作業フォルダー内のサーバー自身のログ（`local/spike-server/logs/`）は伏せ字にしていません。
- 成否は Geyser の起動完了行で判定します。起動に失敗したり時間切れになったりした場合は、その回のサーバープロセスだけを強制終了して、終了コード 1 を返します。
- 作業フォルダーには、空のフォルダーか、このスクリプトが作ったフォルダー（印 `.modbridge-spike` があるもの）だけを使います。
- 2 回目以降の起動では、Geyser の設定を次のように変えます。
  - 外部への STUN 問い合わせを止める。
  - RakNet（UDP 19132）と NetherNet（UDP 19133、シグナリングは TCP 19132）の両方を受ける。
  - 自動停止モードでは待受を `127.0.0.1` に限定する。

  初回起動は Geyser の設定を生成する回なので、既定設定のまま動きます。
- 実機から接続するときは `--keep-running` を使います。同じ LAN の Bedrock クライアントで「サーバーを追加」を選び、この PC の LAN アドレスとポート 19132 を入力してください。
- **`--keep-running` は LAN 全体に公開されます**。従来のスパイクでは Java 側が `online-mode=false` です。信頼できる LAN でだけ使い、確認が終わったら停止してください。

### v0.1.0 の認証・実機検証

fixture MOD と `platform-fabric` の両方をビルドしてから、認証付きの検証環境を起動します。

```sh
# Minecraft EULA に同意する場合だけ環境変数を付ける
MODBRIDGE_ACCEPT_EULA=true scripts/spike-server.sh --floodgate
MODBRIDGE_ACCEPT_EULA=true scripts/spike-server.sh --floodgate --keep-running
```

`--floodgate` は `local/mode-a-server` に専用ワールドを作ります。Java 版は認証付きでこの PC の `127.0.0.1:25565`、Bedrock 版は Floodgate 認証付きで `--keep-running` 時に LAN のポート `19132` から接続できます。操作・再接続・ワールドの再起動を確認する手順は [ADR-0005](docs/adr/0005-mode-a-connection-gate.md#v010-の認証実機検証) にあります。

## 構成

```text
core/        Bridge IR・静的解析・診断などの Minecraft 非依存部分
cli/         modbridge コマンド
fixtures/    検証用 fixture MOD（独立ビルド）
scripts/     スパイク・検証用スクリプト
docs/adr/    設計判断の記録
```

## ライセンス

未決定です。候補は MIT で、上流のライセンス確認結果は [ADR-0001](docs/adr/0001-architecture-and-toolchain.md) にまとめています。決定するまでは、このリポジトリのコードを再配布しないでください。

Minecraft は Mojang Studios の商標です。このプロジェクトは Mojang Studios および Microsoft の公式製品ではなく、承認も受けていません。
