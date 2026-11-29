# DroidHub

> DroidHub は仮称です（旧称 DroidLab）。

Android 仮想端末をダウンロードから起動、デバッグまで GUI だけで管理する、Windows / macOS / Linux 向けのデスクトップアプリです。

Android 1.6 から最新世代までを一つのカタログで扱います。配布物が存在しないバージョンや組み合わせは、存在しないとそのまま表示します。

> **開発中（0.2）**: Windows では Google Emulator（Android 7）で端末の作成、起動、デバッグ、バックアップ、削除まで確認済みです。公式イメージの実ダウンロード、QEMU の実インストールと起動、TV / Wear / Car の起動、macOS / Linux は未検証です。[検証結果](docs/VERIFICATION.md)を参照してください。

## ダウンロード

**[最新版のダウンロードページ](https://github.com/SuperZero1288/DroidHub/releases/latest)** から、お使いの OS と CPU に合うファイルを選んでください。

| OS | ファイル |
|---|---|
| Windows（x64 / ARM64） | `DroidHub-Setup-<版>-windows-<CPU>.exe`（セットアップ。管理者権限は不要）、または `.msi` |
| macOS（Apple シリコン / Intel） | `DroidHub-<版>-macos-<CPU>.dmg` |
| Linux（x64 / ARM64） | `.deb`（Ubuntu / Debian）、`.rpm`（Fedora など）、`.AppImage`（インストール不要、そのまま実行） |

インストーラーは署名していません。Windows では SmartScreen で「詳細情報」→「実行」、macOS では初回に右クリック →「開く」を選んでください。

## 主な機能

- **Android カタログ**: Phone / Tablet / TV / Wear / Car / PC に分かれた6つのカタログです。各カタログには、その端末の種類の配布物だけを表示します。
- **おすすめ**: バージョンを選ぶと、Google サービスあり・なしのおすすめを理由つきで示します。条件を指定して探すこともできます。
- **Google 公式イメージ**: SDK Repository を動的に取得します。AOSP / Google APIs / Google Play、Android TV / Google TV、Wear OS、Android Automotive OS、Android Desktop に対応します。
- **QEMU のワンタップ導入**: OS と CPU に合うパッケージを選び、ダウンロード、インストール、動作確認まで自動で行います。更新と再インストールにも対応します。
- **Android-x86、Bliss OS、LineageOS 系**: 配布状況とライセンスの注記付きで掲載します。
- **Custom Image**: ISO / QCOW2 / RAW / VHD / VHDX / VMDK / VDI を内容から判定し、直接起動、変換、起動不可を案内します。
- **マイデバイス**: USB や Wi-Fi でつないだ実機を一番上に、作成した仮想端末をその下に表示します。仮想端末は作成、起動、停止、再起動、設定変更、複製、削除、バックアップ、スナップショットができ、作成時に保存場所を選べます。
- **ADB とデバッグ**: 端末情報、APK 管理、シェル、Logcat、スクリーンショット。
- **ダウンロード管理**: 再開、再試行、チェックサム検証、複数同時実行。イメージの既定の保存先をカタログとダウンロードの画面で設定できます。
- **ストレージ**: 設定の保存先に各フォルダーの使用量を表示します。中断したインストールの残りや古いログなどの不要なファイルは、起動時と設定のボタンで削除します。
- **Material 3 Expressive**: ライト / ダーク / OS 追従、日本語 / 英語、レスポンシブレイアウト。初心者は基本設定だけで作成でき、詳細設定はいつでも開けます。

起動に失敗すると、ログから原因と対処方法を表示します。起動状態（Tested）は DroidHub がその PC で実際に確認した場合だけ表示します。

## はじめかた

JDK 17 以上が必要です。ビルドに使う JDK 21 は Gradle が自動で取得します。

```bash
./gradlew :app:run
```

Windows では `gradlew.bat :app:run` を実行してください。

Android Emulator と Platform-Tools は、端末を作成するときに一緒に導入できます。既存の Android SDK があれば自動で利用します。QEMU は **設定 → QEMU** の「QEMU をインストール」で導入できます。

## テスト

```bash
./gradlew test
```

実際の Emulator を使う E2E テストは任意で実行します。

```bash
./gradlew :services:test --tests "*LiveE2ETest*" -Ddroidhub.e2e=true
```

## 対応状況

| | Windows x86_64 | Windows ARM64 | macOS Intel | macOS Apple Silicon | Linux x86_64 | Linux ARM64 |
|---|---|---|---|---|---|---|
| Google Emulator の配布 | ✅ | ❌ | ✅ | ✅ | ✅ | ❌ |
| QEMU | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| 仮想化支援 | WHPX | WHPX | HVF | HVF | KVM | KVM |
| 実機での動作確認 | Emulator で確認済み。QEMU は未検証 | 未検証 | 未検証 | 未検証 | 未検証 | 未検証 |

❌ は Google が SDK Repository で配布していないことを意味します。検証の範囲は [docs/VERIFICATION.md](docs/VERIFICATION.md) を参照してください。

## ドキュメント

- [アーキテクチャ](docs/ARCHITECTURE.md)
- [UI 設計](docs/UI_DESIGN.md)
- [調査結果](docs/RESEARCH.md)
- [検証結果](docs/VERIFICATION.md)
- [ロードマップ](docs/ROADMAP.md)
- [ビルドと配布](docs/PACKAGING.md)

## ライセンス

DroidHub 本体は Apache License 2.0 です。Android システムイメージ、Android Emulator、Platform-Tools、QEMU は同梱せず、それぞれの配布元から各ライセンスに基づいて取得します。

カタログの Android のロゴは Android Open Source Project のものです（Apache License 2.0。[NOTICE](app/src/main/resources/platlogos/NOTICE.txt)）。Android is a trademark of Google LLC. DroidHub is not affiliated with or endorsed by Google.

The Android robot is reproduced or modified from work created and shared by Google and used according to terms described in the [Creative Commons 3.0 Attribution License](https://creativecommons.org/licenses/by/3.0/).
