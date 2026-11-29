## ダウンロード

お使いの OS と CPU に合うファイルを 1 つ選んでください。

| OS | CPU | ファイル |
|---|---|---|
| Windows | x64（Intel / AMD） | `DroidHub-Setup-{{VERSION}}-windows-x86_64.exe`（おすすめ）、または `.msi` |
| Windows | ARM64 | `DroidHub-Setup-{{VERSION}}-windows-arm64.exe`、または `.msi` |
| macOS | Apple シリコン（M1 以降） | `DroidHub-{{VERSION}}-macos-arm64.dmg` |
| macOS | Intel | `DroidHub-{{VERSION}}-macos-x86_64.dmg` |
| Linux | x64 | `.deb`（Ubuntu / Debian）、`.rpm`（Fedora など）、`.AppImage`（インストール不要、そのまま実行） |
| Linux | ARM64 | 同上の `-linux-arm64` |

## インストールのしかた

- **Windows**: セットアップを実行します。管理者権限は要りません。古い DroidHub が入っていれば「DroidHub を更新」で置き換えます。署名していないため、SmartScreen が出たら「詳細情報」→「実行」を選んでください。
- **macOS**: DMG を開き、DroidHub を「アプリケーション」へドラッグします。署名・公証をしていないため、初回は Finder で DroidHub を右クリック →「開く」を選んでください。
- **Linux**: `sudo apt install ./DroidHub-{{VERSION}}-linux-x86_64.deb` または `sudo dnf install ./DroidHub-{{VERSION}}-linux-x86_64.rpm`。AppImage は `chmod +x DroidHub-{{VERSION}}-linux-x86_64.AppImage` のあと、そのまま実行します（FUSE がない環境では `--appimage-extract-and-run` を付けます）。画面のミラーリングには VA-API のライブラリーが要ります（多くのデスクトップには入っています。ない場合は `sudo apt install libva2 libva-drm2` / `sudo dnf install libva`）。

Android Emulator、Platform-Tools、QEMU、Android のイメージは同梱していません。DroidHub の中から各配布元のものを導入します。

## 動作確認の範囲

Windows x64 では Android Emulator での作成から起動まで確認しています。macOS、Linux、Windows ARM64 は、このビルドでテストを通していますが、実機での動作は未確認です。詳しくは [検証結果](https://github.com/{{REPOSITORY}}/blob/main/docs/VERIFICATION.md) を参照してください。
