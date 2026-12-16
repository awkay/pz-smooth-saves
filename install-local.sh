#!/bin/sh
# Copies the built mod to ~/Zomboid/mods/SmoothSaves. Run ./gradlew assembleMod first.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
src="$here/build/mod/SmoothSaves"
dst="$HOME/Zomboid/mods/SmoothSaves"
if [ ! -f "$src/42/media/java/SmoothSaves.jar" ]; then
    echo "missing $src/42/media/java/SmoothSaves.jar; run ./gradlew assembleMod first" >&2
    exit 1
fi
mkdir -p "$HOME/Zomboid/mods"
rm -rf "$dst"
cp -R "$src" "$dst"
echo "installed to $dst"
