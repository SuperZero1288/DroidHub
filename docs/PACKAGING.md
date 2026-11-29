# ビルドと配布

## 開発時

```bash
./gradlew :app:run
```

```bash
./gradlew test
```

JDK を別途用意する必要はありません。Gradle の実行に JDK 17 以上があれば、ビルド用の JDK 21 は自動で取得されます。

## OS ごとのパッケージ

`jpackage` はクロスコンパイルできないため、**各形式はその OS 上でビルドする必要があります**。

| OS | コマンド | 成果物 | 制約 |
|---|---|---|---|
| Windows | `gradlew :app:packageSetup` | `DroidHub-Setup-<版>.exe`（1ファイル） | 配布用。Windows に付属の C# コンパイラー（.NET Framework 4）でビルド（下記） |
| Windows | `gradlew packageMsi packageExe` | MSI / EXE | 旧形式。WiX は Compose プラグインが自動取得 |
| macOS | `./gradlew packageDmg` | DMG / APP | **macOS 上でのみビルド可能**。CPU ごとに個別のビルドが必要。配布には Apple Developer ID での署名と公証が必要 |
| Linux | `./gradlew packageDeb packageRpm packageAppImage` のあと `scripts/build-appimage.sh` | DEB / RPM / AppImage | `rpm` と `fakeroot` が必要。AppImage は appimagetool をダウンロードして作る |

成果物は `app/build/installers/<バージョン>/main/` に出力されます。古いインストーラーを開いたままでもビルドできるよう、バージョンごとにフォルダーを分けています。

## リリース（GitHub）

`v0.2.26` のようなタグを push すると、[build.yml](../.github/workflows/build.yml) が 6 つの環境（Windows x64 / ARM64、macOS Apple シリコン / Intel、Linux x64 / ARM64）でテストとパッケージを行い、全部そろったらリリースを作ってインストーラーを添付します。リリースの説明は [release-notes.md](../.github/release-notes.md) から作ります。

- 版の最後の数字はタグから取ります。タグの `0.2` が `gradle.properties` の `droidhub.version` と違うと失敗します。
- Windows の更新は新しい版だけを受け付けるので、タグの番号は手元でビルドした最後の版より大きくします。タグを付けるときは `gradle/build-number.txt` も同じ番号にそろえます。
- タグのない push でも全環境のビルドとテストを行い、成果物はワークフローの Artifacts に残ります。

## アプリに入れるライブラリーの削減

大きな 2 つのライブラリーは、使う部分だけをアプリに入れます（`app/build.gradle.kts` の `slimIcons` と `slimFfmpeg`）。テストも同じ削減後の jar で実行するので、必要なものを削っていればテストが失敗します。`gradlew :app:run` は元の jar のままです。

| ライブラリー | 元 | 削減後 | 方法 |
|---|---|---|---|
| material-icons-extended | 約 36 MB | 約 0.2 MB | コンパイル済みクラスが参照するアイコン（`androidx/compose/material/icons/.../*Kt`）だけを残す |
| FFmpeg（Windows x86_64 のネイティブ部分） | 約 29 MB（展開 76 MB） | 約 21 MB（展開 52 MB） | ミラーリングが読み込む avcodec・avutil・swresample・swscale 以外（avformat、avfilter、avdevice、postproc、ffmpeg.exe、ffprobe.exe）を除く |

アイコンを追加したときは何もしなくても反映されます。FFmpeg で別のライブラリーを使うようにしたときは、`unusedFfmpeg` から外してください。

## アプリのアイコン

[gen-icons.ps1](../app/packaging/gen-icons.ps1) がコードから `icon.png`・`icon.ico`・`icon.icns` を作ります（Windows で実行）。淡いミントの地に、濃い緑の歯車と、その中のドロイドを描いています。

## 名称（DroidHub、旧称 DroidLab）

名称は仮称の DroidHub です。名前は [AppIdentity.kt](../core/platform/src/main/kotlin/dev/droidhub/platform/AppIdentity.kt) と `app/build.gradle.kts` の `appDisplayName` の 2 か所で決めています。コード内の名前（パッケージ `dev.droidhub`、Gradle のプロジェクト名、`-Pdroidhub.*` / `-Ddroidhub.*` のプロパティ）も DroidHub にそろえています。

| 項目 | 新名称 | 旧名称からの扱い |
|---|---|---|
| 実行ファイル・セットアップ | `DroidHub.exe`、`DroidHub-Setup-<版>.exe` | — |
| インストール先と登録 | `%LOCALAPPDATA%\DroidHubApp`、`HKCU\...\Uninstall\DroidHub`、ショートカット `DroidHub` | セットアップは旧 DroidLab（MSI 版・セットアップ版）を「更新あり」と表示し、DroidHub を入れたあとに旧版の本体・登録・ショートカットを削除する |
| データ | `%LOCALAPPDATA%\DroidHub`、`%APPDATA%\DroidHub` | 旧 `DroidLab` フォルダーがあれば、移動せずにそのまま使う（端末やイメージを危険にさらさないため） |
| 内部 | ProgramData の中継フォルダー `DroidHub\emulator`、ログ `droidhub.log`、バックアップ内の `droidhub-profile.json` | 中継フォルダーは旧 `DroidLab\emulator` があればそれを使う。旧版のバックアップ（`droidlab-profile.json`）も復元できる。旧版の起動設定にある `-Ddroidlab.version` も読む。MSI の `upgradeUuid` は変えない |

## Windows のセットアップ（独自インストーラー）

セットアップは **DroidHub 本体を `--setup` で起動したもの**です。画面の部品とアニメーションをアプリと共有するので、見た目が揃い、容量も増えません。

```
DroidHub-Setup-<版>.exe = [起動用プログラム（約 25 KB）][アプリ一式の ZIP][ZIP の位置 8 バイト]["DLSETUP1"]
```

1. 起動用プログラム（[DroidHubSetup.cs](../app/packaging/setup/DroidHubSetup.cs)）が、アプリと同じ配色の小さな画面を出しながら ZIP を `%TEMP%` に展開します。
2. 展開した `DroidHub.exe --setup` を起動します。ここから先はアプリと同じ画面です。
3. 終わると一時フォルダーを削除します。

起動用プログラムには `asInvoker` のマニフェストを埋め込んでいます。これがないと、名前に「Setup」を含むため Windows が管理者権限を求めます。DroidHub はユーザー単位で入るので、管理者権限は要りません。

| 項目 | 動作 |
|---|---|
| インストール先 | `%LOCALAPPDATA%\DroidHubApp`（MSI 版と同じ）。データは `%LOCALAPPDATA%\DroidHub` と `%APPDATA%\DroidHub` |
| 登録 | `HKCU\Software\Microsoft\Windows\CurrentVersion\Uninstall\DroidHub`（「インストールされているアプリ」に表示） |
| ショートカット | スタートメニューに `DroidHub`。デスクトップは選択式 |
| 更新 | 新しい版を `DroidHubApp.new` にコピーし、旧版を退避してから入れ替え。失敗したら旧版に戻す。起動中は更新せず、起動中のプロセスを表示 |
| MSI 版からの移行 | 同じフォルダーにある MSI 版を `msiexec /x` で削除してから入れる。フォルダーが違うものと名前が違うものは対象外 |
| アンインストール | 自分自身を一時フォルダーにコピーし、そこから実行（実行中のフォルダーは削除できないため）。データは既定で残し、削除する場合は二度確認 |
| 同時に入れられるもの | Android Emulator、Platform-Tools、QEMU。各配布元から直接取得し、SDK のライセンスはユーザーのクリックで同意 |
| 無人実行 | `Setup.exe --quiet [--desktop-shortcut]` は本体のみ。`DroidHub.exe --uninstall --quiet [--remove-data]` |

macOS と Linux は各 OS の慣習どおりの形式で配布し、ツールの選択画面は初回起動時にアプリ内で表示します。

### セットアップの検証

別の名前（`DROIDHUB_INSTALL_ID`）で、本物の `Setup.exe` を使い、インストール・更新・アンインストール・MSI 版からの移行を行います。インストール済みの DroidHub には触れません。

```bash
powershell -ExecutionPolicy Bypass -File scripts/verify-windows-setup.ps1
```

## バージョンと更新（MSI）

Windows Installer は、**インストール済みより新しいバージョン**のときだけ既存のコピーを置き換えます。同じバージョンでは「別のバージョンがインストール済み」というエラーになります。比較するのは先頭の3つの数字だけです。

そのためバージョンは `<gradle.properties の droidhub.version>.<ビルド番号>` です。ビルド番号は [gradle/build-number.txt](../gradle/build-number.txt) に保存し、`package*` タスクを実行するたびに増やします。CI では `-Pdroidhub.build=<実行番号>` を渡します。macOS の DMG は先頭が 0 のバージョンを使えないので、`0.2.N` を `1.2.N` に読み替えます。

| 操作 | 動作 |
|---|---|
| 新しいインストーラーの実行 | 古いバージョンを削除して新しいバージョンを導入。Android イメージ、端末、設定は残る |
| 古いインストーラーの実行 | 古いバージョンに戻る（jpackage の既定の動作） |
| アンインストール | プログラムのみ削除。データは残る |

`upgradeUuid` は同じ製品だと認識するための値です。**変更すると更新できなくなります。**

### インストール先とデータの分離

jpackage のアンインストーラーは、**インストール先のフォルダーを中身ごと削除します**。更新も内部で古いバージョンをアンインストールします。そのため次のようにしています。

- プログラムは `%LOCALAPPDATA%\DroidHubApp`、データは `%LOCALAPPDATA%\DroidHub` に置く
- インストール先を選ばせない（`dirChooser = false`）。任意のフォルダーを選べると、その中身が消えるおそれがあるため

**0.1.0 からの更新時の注意:** 0.1.0 はプログラムとデータが同じ `%LOCALAPPDATA%\DroidLab` にあります。更新すると、このフォルダーの `images`、`devices`、`downloads`、`Cache`、`Logs` も一緒に削除されます。必要なものがある場合は先に別の場所へ移してください。`%APPDATA%\DroidLab` の設定は残ります。

### 更新の検証

別の製品名で実際にインストールと更新を行い、最後にアンインストールする検証スクリプトがあります。インストール済みの DroidHub には触れません。

```bash
powershell -ExecutionPolicy Bypass -File scripts/verify-windows-upgrade.ps1
```

## CI

[.github/workflows/build.yml](../.github/workflows/build.yml) が、Windows（x86_64 / ARM64）、macOS（Apple Silicon / Intel）、Linux（x86_64 / ARM64）の6つの構成でテストとパッケージングを行います。GitHub にリポジトリを作成すると動作します。

## 再配布の方針

画面ミラーリングのために、FFmpeg（JavaCPP Presets 版。既定の LGPL v3 ビルドで、GPL 版ではない）をビルドする OS 用のネイティブライブラリだけ同梱します（Windows x64 で約 29 MB）。Windows ARM64 用は配布されていないので、その環境ではミラーリングを使えない旨を表示します。端末側で動く scrcpy サーバー（Genymobile、Apache 2.0）は同梱せず、初回利用時に公式 GitHub リリースから取得し、リリースに記載された SHA-256 で照合します。エミュレーターの画面と操作には、エミュレーター自身の gRPC サービスを grpc-java（OkHttp トランスポート、Apache 2.0）で使います。API の定義は SDK に同梱の `emulator/lib/emulator_controller.proto` に従い、必要なメッセージだけを手で符号化しているので、protobuf のコード生成は使いません。

インストーラーに含まれるのは、これらを除けば DroidHub 本体と Java ランタイムだけです。Android システムイメージ、Android Emulator、Platform-Tools、QEMU は同梱せず、ユーザーの PC から各配布元へ直接取得します。セットアップで選べる Emulator、Platform-Tools、QEMU も同じで、セットアップ実行時に配布元から取得します。OpenJDK は DroidHub に不要なため、セットアップの項目にしていません。

## カタログのロゴ

`app/src/main/resources/platlogos/` の各 Android のロゴは AOSP（Apache-2.0）のものです。出典のタグは各ファイルに、加工内容は同じフォルダーの `NOTICE.txt` に記載しています。Android 2.3 以前など AOSP にロゴがないバージョンには、Google が CC BY 3.0 で公開している Android ロボットを表示します。どちらのクレジットも設定画面に表示しています。

Apache-2.0 は商標の使用を許諾しません。**一般に配布する前に、ロゴの商標上の扱いを確認してください。** Android-x86、Bliss OS、LineageOS のロゴは利用条件を確認できなかったので、文字のマークで表示しています。

## アイコン

[app/packaging/gen-icons.ps1](../app/packaging/gen-icons.ps1) で生成した PNG / ICO / ICNS をリポジトリに含めています。
