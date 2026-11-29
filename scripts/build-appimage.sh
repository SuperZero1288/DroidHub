#!/usr/bin/env bash
# Turns the app folder that `./gradlew packageAppImage` leaves (Compose's AppImage target stops at a folder) into one
# DroidHub-<version>-<platform>.AppImage file that runs on most Linux distributions without installing.
#
#   scripts/build-appimage.sh <app folder> <icon.png> <output file>
#
# Downloads appimagetool, whose AppImage runs here without FUSE because of APPIMAGE_EXTRACT_AND_RUN.
set -euo pipefail

app=${1:?app folder, such as app/build/installers/0.2.27/main/app/DroidHub}
icon=${2:?icon PNG}
out=${3:?output file}
tool_version=1.9.0

case "$(uname -m)" in
  x86_64) arch=x86_64 ;;
  aarch64 | arm64) arch=aarch64 ;;
  *) echo "Unsupported CPU: $(uname -m)" >&2; exit 1 ;;
esac

launcher=$(find "$app/bin" -maxdepth 1 -type f -perm -u+x | head -n 1)
[ -n "$launcher" ] || { echo "No launcher in $app/bin" >&2; exit 1; }

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
appdir="$work/DroidHub.AppDir"
mkdir -p "$appdir/usr"
cp -a "$app/." "$appdir/usr/"
cp "$icon" "$appdir/droidhub.png"
ln -s droidhub.png "$appdir/.DirIcon"

cat > "$appdir/droidhub.desktop" <<'EOF'
[Desktop Entry]
Type=Application
Name=DroidHub
Comment=Android virtual device manager
Exec=DroidHub
Icon=droidhub
Categories=Development;
Terminal=false
EOF

# The launcher finds its runtime and jars relative to itself, so AppRun only has to hand over the arguments.
cat > "$appdir/AppRun" <<EOF
#!/bin/sh
here=\$(dirname "\$(readlink -f "\$0")")
exec "\$here/usr/bin/$(basename "$launcher")" "\$@"
EOF
chmod +x "$appdir/AppRun"

tool="$work/appimagetool"
curl -fsSL --retry 4 -o "$tool" \
  "https://github.com/AppImage/appimagetool/releases/download/$tool_version/appimagetool-$arch.AppImage"
chmod +x "$tool"

mkdir -p "$(dirname "$out")"
APPIMAGE_EXTRACT_AND_RUN=1 ARCH=$arch "$tool" --no-appstream "$appdir" "$out"
ls -l "$out"
