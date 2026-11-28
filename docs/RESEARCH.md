# 調査結果（2026-11-08 時点）

配布状況は変わるため、DroidHub は固定リストではなくメタデータを動的に取得します。ここには設計判断の根拠を記録します。

## 技術選定

| 項目 | 採用 | 根拠 |
|---|---|---|
| UI | Compose Multiplatform 1.12.2 + Material 3 (1.12.0-alpha03) | Windows / macOS / Linux で共通の Skia 描画。Material 3 Expressive の API は安定版（1.9.0）では公開されておらず、Compose 1.12 に対応するプレリリース版を選択 |
| 言語 | Kotlin 2.4.21 | 最新安定版。Compose Compiler プラグインと同バージョン |
| ビルド | Gradle 9.9.0 | 公式の互換性表で JDK 27 と Kotlin 2.4.21 に対応 |
| ランタイム | JDK 21 ツールチェーン（Foojay で自動取得） | LTS。`jpackage` が必要とする JDK 17 以上を満たす。JDK 24 以降で出るネイティブアクセス警告も避けられる |
| HTTP | JDK `HttpClient` | 追加依存なしで HTTP/2、Range、リダイレクト制御が可能 |
| ZIP | Apache Commons Compress | `java.util.zip` では Unix パーミッションとシンボリックリンクを復元できず、macOS / Linux の Emulator バイナリが壊れるため |

Compose Multiplatform は「デスクトップ JVM ターゲット」として使っています。単一の `jvm` ターゲットで3つの OS を扱えるため、`expect/actual` は使わず、OS 依存処理は `HostBackend` 実装に分離しました。

## Google 公式 Android Emulator

### メタデータ

- 入口は `https://dl.google.com/android/repository/addons_list-6.xml`。ここから `sys-img2-4.xml` 系のサイトを動的に辿ります。
  - 固定 URL にしなかった理由: 古い `sys-img2-3.xml` も残っていますが、調査中に `addons_list` が新しい版を指していることを確認したためです。
- ツール類は `repository2-4.xml`（`emulator`、`platform-tools`、`platforms;android-N`）。
- 各パッケージの `<archive>` に SHA-1、サイズ、`host-os`、`host-arch` が含まれます。

### 実データで確認した事実

| 事実 | 影響 |
|---|---|
| システムイメージの最低 API は **10**（Android 2.3.3） | Android 1.6〜2.3 は Google 版では「配布なし」と表示 |
| API 2〜9 は `platforms;android-N`（SDK Platform）だけ存在 | 「SDK Platform のみ」と区別して表示 |
| Emulator 配布は `windows/x64`、`linux/x64`、`macosx/x64`、`macosx/aarch64` のみ | **Windows ARM64 / Linux ARM64 では Google Emulator を使えない** と UI に明示 |
| `system-images;android-36-ext18` や `android-37.2-beta3`、`android-canary-…` が存在 | API 文字列はそのまま保持し、`beta`・`canary` はプレビュー扱い |
| 同じ `path` がチャンネル違いで重複する | 安定チャンネルを優先し、同チャンネル内は最大リビジョンを採用 |
| `google_apis_ps16k` など 16 KB ページ版のタグが存在 | 種類に加えて「16 KB page」を表示 |

### 端末の種類とタグ（2026-11-09 の実データ）

カタログの6分類は、サイトではなくパッケージのタグで決めています。同じサイトに別の種類が混ざっているためです（`google-tv` のサイトには `google-xr` も載っています）。

| カタログ | タグ |
|---|---|
| Phone | `default`、`google_apis`、`google_apis_playstore`、`*_ps16k`、`aosp_atd`、`google_atd` |
| Tablet | `aosp_tablet`、`google_apis_tablet`、`google_playstore_tablet`、`google_apis_playstore_tablet` |
| TV | `android-tv`、`google-tv`、`google-tv-ps16k` |
| Wear | `android-wear`、`android-wear-signed`、`android-wear-cn` |
| Car | `android-automotive`、`android-automotive-playstore`、`android-automotive-distant-display`、`android-automotive-distant-display-playstore` |
| PC | `android-desktop`、および Android-x86 / Bliss OS / LineageOS 系 |
| どれにも入れない | `google-xr`、`android-xr-*`、`ai-glasses` |

実データから分かった、設計に影響する事実です。

- **1つのパッケージに複数の `<tag>` があります。** 例: `android-33;android-automotive` は「Automotive」と「Google APIs」の2つ。先頭だけを読むと Google サービスの情報を失います。
- **API レベルが数字だけとは限りません。** `35x`、`34x` のような値があり、以前の処理では API 不明になっていました。先頭の数字を読むように修正しました。
- **タブレット専用イメージは API 34〜36 だけです。** 古い Android のタブレットは Phone のイメージで解像度を変えて確認します。Tablet タブに Phone 用イメージは載せません。
- **Android 10 以前の TV は `android-tv` のみです。** Google サービスの有無は配布情報に書かれていないので「記載なし」と表示し、おすすめにしません。
- **Wear OS 6 以降の `android-wear-signed` は Google Play services と Play ストアを含みます**（[公式の手順](https://developer.android.com/training/wearables/versions/6/setup)に記載）。root は取得できません。Wear OS 5 以前は記載を確認できなかったので不明のままです。
- **`android-17;default;x86` は、タグが `default` なのに表示名が「Google APIs」です。** 矛盾するので不明として扱います。

### おすすめの選び方

`ImageRecommender` は次の条件で絞り込み、残ったものから選びます。

1. その端末の種類のイメージである（タブごとに分かれているので必ず満たす）
2. このPCの OS と CPU でハードウェア支援が使える
3. Google 公式である。例外として「Google サービスなし」では、Google に該当がない場合に限り Android-x86 の安定版（API 19 以上、特定のカーネル・端末向けを除く）を選ぶ
4. 自動テスト用（ATD）、16 KB ページ、車載のリモートディスプレイ、中国向けではない
5. 次の順で優先する: 起動確認済み → インストール済み → 安定版 → Play ストアあり → 64 ビット

Bliss OS、LineageOS、第三者ビルド、Custom Image はおすすめにしません。一覧からは選べます。

### ライセンス

SDK パッケージには `android-sdk-license` などのライセンスが紐づきます。DroidHub は本文を表示して同意を得てから、`sdkmanager` と同じ形式（`<sdk>/licenses/<id>` にテキストの SHA-1）で記録します。自動同意はしません。

この形式は実データで確認しました。インストール済みイメージの `package.xml` にある本文の SHA-1 が、`licenses/android-sdk-license` の記録と一致します。また、**Google が配布するライセンスの本文は変わることがあります。** 調査時点の本文の SHA-1 は、過去に同意した版と異なりました。この場合、DroidHub は改めて同意を求めます。

### AVD 作成方式

`avdmanager` は cmdline-tools と Java の別途セットアップを要求するため使いません。`<avdHome>/<name>.ini` と `<name>.avd/config.ini` を直接生成します。実際の Emulator で起動を確認済みです（[VERIFICATION.md](VERIFICATION.md)）。

### 起動と制御

| 操作 | 方法 |
|---|---|
| 起動 | `emulator -avd <name> -port <p> -gpu <mode> -netspeed <speed>`（`ANDROID_AVD_HOME` を指定） |
| 起動完了の判定 | `adb -s emulator-<p> shell getprop sys.boot_completed` |
| 停止 | `adb emu kill`、応答がなければプロセス終了 |
| スナップショット | `adb emu avd snapshot save / load / delete` |
| GPU モード | `auto` / `host` / `software` / `swiftshader` / `lavapipe`（公式ドキュメントで非推奨の `swiftshader_indirect` などは提供しない） |

注意: 公式ドキュメントには `emulator` コマンドが deprecated で `android emulator` CLI へ移行するとの記載があります。現時点では SDK 付属の `emulator` バイナリが従来どおり動作するため採用していますが、将来の移行候補です。

### 仮想化支援

| OS | 方式 | 備考 |
|---|---|---|
| Windows | WHPX | AEHD ドライバーは 2026-12-31 で提供終了予定。HAXM は Emulator 36.2 以降で非対応 |
| macOS | Hypervisor.framework | |
| Linux | KVM | `/dev/kvm` の権限が必要 |

判定は `emulator -accel-check` の結果を使います。

## QEMU

- DroidHub は QEMU を同梱しません（GPL で配布物が大きく、OS ごとに入手方法が確立されているため）。GUI から各 OS の配布元を使って導入します（次節）。
- 実行ファイルは設定 → 既知のフォルダー → PATH の順で検出します。
- 利用可能な支援機能は `qemu-system-* -accel help` で実際のビルドごとに確認します。
- Windows の WHPX では `kernel-irqchip=off` を指定します。
- ADB は `hostfwd=tcp:127.0.0.1:<port>-:5555` で **ループバックのみ** に転送します。
- 停止は QMP（ループバック）の `system_powerdown` → `quit` → プロセス終了の順です。

## QEMU の導入

[qemu.org のダウンロードページ](https://www.qemu.org/download/)が案内する入手方法に合わせ、OS ごとに `QemuProvisioner` の実装を分けています。

| 環境 | 方法 | 権限の確認 | 更新の判定 |
|---|---|---|---|
| Windows x86_64 | [qemu.weilnetz.de/w64](https://qemu.weilnetz.de/w64/) の最新のインストーラーを `/S` で実行。同じ場所の `.sha512` で検証 | UAC | 名前の日付と、DroidHub の記録または実行ファイルの日付を比較 |
| Windows ARM64 | ネイティブ版が配布されていないので x86_64 版を案内。互換実行でハードウェア支援が使えないことを明示 | UAC | 同上 |
| macOS + Homebrew | `brew install` / `upgrade` / `reinstall qemu`。CPU に合うビルドは Homebrew が選ぶ | 不要 | `brew info --json=v2` |
| macOS Apple Silicon、Homebrew なし | Homebrew 公式の .pkg を導入してから QEMU を導入 | macOS の管理者確認 | 同上 |
| macOS Intel、Homebrew なし | .pkg は Apple Silicon 専用のため、公式スクリプトをターミナルで開始。完了後にもう一度押すと QEMU を導入 | ターミナルでのパスワード入力 | 同上 |
| Linux | apt / dnf / pacman / zypper を自動判定し、`pkexec` で実行 | polkit | パッケージ管理の候補バージョンと比較 |

QEMU 本体のほかに、DroidHub が使う部品を導入後に実際に動かして確認します（`QemuVerifier`）。

| 部品 | 確認方法 | 問題があるとき |
|---|---|---|
| `qemu-system-*` | `--version` を実行 | 失敗扱い |
| `qemu-img` | 16 MB の QCOW2 を作成して読み戻す | 失敗扱い |
| ハードウェア支援 | `-accel help` に含まれるか確認し、空の VM を実際に起動 | 警告（低速で動作するため） |
| UEFI ファームウェア | edk2 / OVMF の場所を探す | 警告（Bliss OS と ARM64 で必要） |
| 画面表示 | `-display help` に GTK / SDL / Cocoa などがあるか | 警告 |

Linux で `/dev/kvm` に権限がないときは、同じ権限確認の中でユーザーを `kvm` グループへ追加し、その旨を事前に表示します。

インストーラーのパスは PowerShell のコードに埋め込まず、環境変数で渡します。同意を拒否されたときは終了コードから判定して、原因と対処を表示します。署名やチェックサムを確認できない場合は実行しません（`.sha512` を読めないと導入を中止します）。

**未確認:** 私の開発環境では外部からダウンロードした実行ファイルを実行できなかったため、インストーラーの実行と `QemuVerifier` の実機での動作は未確認です（[VERIFICATION.md](VERIFICATION.md)）。

## Android-x86

- 公式の配布先は SourceForge（`android-x86.org/download.html` より）。OSDN は掲載されていません。
- RSS フィード（`rss?path=/Release%209.0`）から URL、サイズ、MD5 を取得します。
- 実在を確認した ISO の Android バージョン: 1.6 / 2.2 / 4.4 / 5.1 / 7.1 / 8.1 / 9.0（Testing フォルダーに 6.0 のスナップショット）。
- **2.3、3.x、4.0 の Release フォルダーに ISO はありません。**
- フィードの一部に誤りがあります（`android-x86-9.0-r2.i686.rpm` の MD5 とサイズが別ファイルと同じ）。DroidHub は ISO のみを対象にし、ダウンロード後にチェックサムで検証します。
- ライセンス: Apache-2.0 / GPL-2.0。
- Google Play は含まれません（GMS: なし）。

## Bliss OS

- 公式サイトの状況（2026-08 付）: 「Public images are paused」。SourceForge のビルドは更新も公式サポートもない凍結アーカイブです。→ **すべて Experimental として表示します。**
- ライセンス: GPLv3 と商用のデュアル。**Gapps ビルドは個人利用のみ。** FOSS ビルドにも一部プロプライエタリな要素が含まれます。→ 詳細画面に注記します。
- QEMU では公式ガイドが q35 + UEFI（OVMF）+ virtio を推奨し、「Bliss 14 は現在動作しない」と記載しています。→ プロファイルと注記に反映しました。
- Bliss のバージョンと Android のバージョンの対応は、確認できた公式資料に記載がないため **推測で表示していません**（「Android バージョン非公表」の枠に分類）。

## LineageOS

- 公式の Wiki は `virtio_x86_64` などのターゲットを **ソースからビルドする** 手順のみを提供し、事前ビルドイメージはありません。→ **Source Only** として掲載します。
- `virtio_*` ターゲットは公式サポート外と Wiki に明記されています。
- 第三者プロジェクト `jqssun/android-lineage-qemu`（GPL-3.0）が GitHub Releases で QEMU / UTM 用のビルドを公開しています。ZIP は EFI 変数と2つのディスク（`vda.qcow2`、`vdb.qcow2`）を含む構成で、ワンクリック導入には適しません。→ 非公式であることを明示して **Experimental** で掲載し、プロジェクトページへ誘導します。必要なら展開した `vda.qcow2` を Custom Image として追加できます。

## 非 ASCII パス（日本語ユーザー名）

Windows のユーザー名に日本語が含まれると、既定の保存先のパスにも非 ASCII 文字が含まれます。

Android 7 は SDK と AVD がどちらも日本語を含むパスでも起動しました。一方、Android 17（API 37）は起動しません。原因は Wi-Fi シミュレーターの `netsimd` です。このパスでは Emulator が netsimd を動かせず、メインループが接続のリトライで止まります。やがて vCPU も止まり、Emulator のハング検出器が自分を強制終了する（`0xC0000005`）か、無限に待ち続けます。ログには何も出ません。イメージの `VirtioWifi = on` がこの動作の条件だと考えられますが、これは未検証です。

**対応:** Windows で関係するパスのどれかに非 ASCII 文字があると、`%ProgramData%\DroidHub\emulator`（旧版が作った `DroidLab\emulator` があればそちら）を経由して Emulator を起動します。ファイルは移動しません。

| 対象 | 方法 |
|---|---|
| SDK、`.android`、AVD フォルダー | ジャンクション（管理者権限は不要。消しても実体には影響しない） |
| AVD の `.ini` | このフォルダーに別途作成。元のファイルは Android Studio のためにそのまま残す |
| TEMP、ホーム、`LOCALAPPDATA`、`APPDATA` | このフォルダー内の専用フォルダー |

作成できない場合は通常どおり起動します。macOS と Linux は対象外で、QEMU は未確認のため設定画面の注意事項を残しています。切り分けの記録は [VERIFICATION.md](VERIFICATION.md) にあります。

## 参照先

- [SDK Platform release notes](https://developer.android.com/tools/releases/platforms)
- [Start the emulator from the command line](https://developer.android.com/studio/run/emulator-commandline)
- [Configure hardware acceleration](https://developer.android.com/studio/run/emulator-acceleration)
- [Compose Multiplatform compatibility](https://kotlinlang.org/docs/multiplatform/compose-compatibility-and-versioning.html)
- [Gradle compatibility matrix](https://docs.gradle.org/current/userguide/compatibility.html)
- [Android-x86 Download](https://www.android-x86.org/download.html)
- [Bliss OS Status](https://blissos.org/status.html) / [Licensing](https://blissos.org/licensing.html) / [QEMU guide](https://docs.blissos.org/installation/install-in-a-virtual-machine/install-in-qemu/)
- [LineageOS for libvirt QEMU](https://wiki.lineageos.org/libvirt-qemu)
- [jqssun/android-lineage-qemu](https://github.com/jqssun/android-lineage-qemu)
