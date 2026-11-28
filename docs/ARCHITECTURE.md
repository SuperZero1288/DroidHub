# アーキテクチャ

## モジュール構成

依存は常に上から下へ流れます。UI より下はすべて UI なしでテストできます。

```
app              Compose UI（7画面、テーマ、i18n）
 └ services      合成ルート DroidHub / ImageService / DeviceService / AdbService
    ├ engine:emulator   Google Android Emulator（AVD ファイル、コンソール制御）
    ├ engine:qemu       QEMU（引数生成、QMP、qemu-img、形式判定）
    │  └ engine:api     VirtualizationEngine 契約、起動失敗の診断
    ├ adb               adb クライアント、Logcat 解析
    ├ core:catalog      SDK Repository、SourceForge、GitHub の取得と解析
    ├ core:download     再開可能なダウンロードマネージャー
    └ core:platform     HostBackend（OS 分離）、プロセス実行、永続化、圧縮
       └ core:model     ドメインモデル（依存なし）
```

## 守っている設計ルール

### OS 依存処理は `HostBackend` だけに置く

`WindowsBackend`、`MacBackend`、`LinuxBackend` が以下を担当します。共通コードは OS を判定しません。

- 標準の保存先（AppData / Application Support / XDG）
- 実行ファイル名（`.exe` の有無）と QEMU の探索先
- QEMU の入手方法（`QemuProvisioner`。Windows のインストーラー、Homebrew、Linux のパッケージ管理）
- 仮想化支援の確認と QEMU 引数（WHPX / HVF / KVM、使えなければ TCG）
- OS 固有の注意事項とパスのリスク判定
- ファイルマネージャーの起動

### Android のバージョンとイメージは別物

`AndroidRelease` は「そのバージョンが存在した」という事実だけを持ち、`SystemImage` は「配布物が存在する」という事実だけを持ちます。カタログはこの2つを結合して表示するため、配布物のないバージョンは「配布物なし」と明確に表示できます。

### 状態は証拠から導く

`ImageStatusResolver` が `baseStatus`（配布元の事実）、インストールの有無、起動記録から状態を決めます。**`TESTED` は DroidHub がこの PC で `sys.boot_completed` を確認したときだけ**記録され、最新の起動が失敗なら `INSTALLED` に戻ります。

### 不明は不明のまま

GMS / Play の有無は `TriState`、Android バージョンは nullable です。推測で値を埋めません。

### Emulator と QEMU は別エンジン

`VirtualizationEngine` という共通の契約を持ちますが、実装は別です。起動後の制御は `RunningDevice` で統一し、Emulator はコンソール、QEMU は QMP を使います。

システムイメージは、必要な Emulator の最小バージョンを配布元の XML（`<dependency path="emulator"><min-revision>`）で宣言しています。`DeviceService.start` は、インストール済みの Emulator がそれより古いと分かっている組み合わせを起動しません。バージョンが読めない場合は推測で止めず、そのまま起動します。

Windows で関係するパスに非 ASCII 文字があるときは、`HostBackend.emulatorLaunchPaths` が返す ASCII のパスと環境変数で Emulator を起動します。理由は [RESEARCH.md](RESEARCH.md#非-ascii-パス日本語ユーザー名) を参照してください。

## 安全性

| 脅威・故障 | 対策 |
|---|---|
| コマンドインジェクション | 外部コマンドは常に引数リストで実行し、シェルを介さない。追加の起動引数も `splitArguments` で分割するだけで評価しない |
| 端末側シェルへの注入 | パッケージ名、host:port、スナップショット名を正規表現で検証 |
| XXE | XML パーサーで DOCTYPE と外部エンティティを無効化 |
| Zip Slip | 展開先の外へ出るエントリとシンボリックリンクを拒否 |
| 破損ダウンロード | `.part` に書き込み、チェックサム検証に通ってから最終名へ原子的に移動 |
| HTTPS ダウングレード | `Redirect.NORMAL` により HTTPS → HTTP のリダイレクトを追わない |
| 設定ファイルの破損 | 一時ファイル + fsync + 原子的移動。`.bak` を保持し、破損時は自動で復帰し `.corrupt` を残す |
| インストール途中の失敗 | 同じドライブの一時フォルダーへ展開してから入れ替え。失敗時は旧版へ戻す |
| ADB の外部公開 | QEMU のポート転送と QMP はループバックのみ |
| 既存環境の破壊 | 既存 AVD と既存 SDK のイメージは「外部」として読み取り専用。削除を拒否 |

## ダウンロード

- 状態: `QUEUED → RUNNING ⇄ PAUSED → VERIFYING → COMPLETED / FAILED / CANCELLED`
- `Range` + `If-Range`（ETag）で再開し、サーバーが範囲を無視した場合はゼロからやり直します。
- 一時的な失敗は指数バックオフで最大5回再試行し、4xx は再試行しません。
- 読み取りが60秒止まると監視コルーチンがストリームを閉じ、再試行に回します。
- 実行中に終了した場合は、次回起動時に `PAUSED` として復元します。
- イメージの保存先は、ダウンロード開始時に決めて記録します（`installTo`）。既定の保存先（`StoragePaths.imageDownloads`）をあとで変えても、進行中のものの行き先は変わりません。

## 端末の保存場所

作成時に選んだ場所（`DeviceProfile.location`）には、その中に端末専用のフォルダーを作ります。削除するときは、そのフォルダーだけを消します。

- Emulator: `<場所>\<AVD 名>.avd` に置き、`.ini`（ポインター）は AVD フォルダーに残します。Emulator はポインターの絶対パスをたどります。非 ASCII パスのときは、ポインターが指すフォルダーの親へのジャンクションを作ります。
- QEMU: `<場所>\<端末名>-<ID 先頭 8 文字>` に置きます。
- 複製は元の端末と同じ場所に、バックアップからの復元は既定の場所に作ります。

## 不要なファイルの削除

`Housekeeping` が、起動時と設定のボタンで DroidHub 自身の残りだけを削除します。名前で判断し、最近 1 時間以内に変更されたものは触りません（同時に動くセットアップを壊さないため）。

| 対象 | 条件 |
|---|---|
| 展開途中のフォルダー `.droidhub-tmp`（旧 `.droidlab-tmp`）、置き換え前の `<名前>.old-<8 桁>` | SDK、イメージ、ツールの各フォルダー |
| どのダウンロードも参照していないファイル | DroidHub 既定のダウンロードフォルダーだけ。ユーザーが選んだフォルダーにはブラウザーの `.part` などがありうるため対象外 |
| ログ（`droidhub.*.log`、`emulator-*.log`、`qemu-*.log`） | 14 日より前。使用中の `droidhub.log` は除く |
| JavaCPP が展開したネイティブライブラリー | 今のクラスパスにない jar の分（以前のバージョン） |
| 古いバージョンの scrcpy サーバー、中断したセットアップの一時フォルダー | 今のバージョン以外、1 日より前 |

## 起動失敗の診断

`Diagnostics.rules` がログの行とパターンを照合し、原因、対処方法、証拠の行を返します。該当なしでも、終了コードと最後のログ行を表示します。

## テスト

| 種類 | 実行 | 内容 |
|---|---|---|
| 単体テスト | `./gradlew test` | 解析、引数生成、形式判定、ストア、ダウンロード（ローカル HTTP サーバーで再開・破損・再試行） |
| UI テスト | `./gradlew :app:test` | 全ページの描画と、ライセンス同意、削除確認、端末作成の操作 |
| 実機 E2E | `./gradlew :services:test --tests "*LiveE2ETest*" -Ddroidhub.e2e=true` | 実際の Emulator と配布元に対するライフサイクル全体 |
| 画面確認 | `./gradlew :app:test -Ddroidhub.render.dir=<dir>` | 全ページの PNG を出力 |
