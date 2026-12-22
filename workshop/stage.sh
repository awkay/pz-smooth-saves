#!/bin/sh
# Stages the Workshop upload from build/mod/SmoothSaves and writes the steamcmd item file.
# Run ./gradlew assembleMod first.
#
#   workshop/stage.sh "change note"
#   steamcmd +login <steam user> +workshop_build_item <repo>/build/workshop/item.vdf +quit
#
# The first upload creates a private item. Put the id steamcmd prints into workshop/publishedfileid
# and commit it; later runs then update that item and leave its visibility alone.
set -eu
# With CDPATH exported, cd prints the path and corrupts the substitutions below.
unset CDPATH
here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
mod="$root/build/mod/SmoothSaves"
out="$root/build/workshop"
preview="$here/preview.png"
note=${1:-}

if [ -z "$note" ]; then
    echo "usage: workshop/stage.sh \"change note\"" >&2
    exit 1
fi
if [ ! -f "$mod/42/media/java/SmoothSaves.jar" ]; then
    echo "missing $mod/42/media/java/SmoothSaves.jar; run ./gradlew assembleMod first" >&2
    exit 1
fi
if [ ! -f "$preview" ]; then
    echo "missing $preview (Steam preview image, under 1 MB)" >&2
    exit 1
fi
if [ "$(wc -c < "$preview")" -ge 1048576 ]; then
    echo "$preview is 1 MB or larger; Steam rejects it" >&2
    exit 1
fi

id=0
if [ -f "$here/publishedfileid" ]; then
    id=$(tr -d ' \n' < "$here/publishedfileid")
fi

rm -rf "$out"
mkdir -p "$out/content/mods"
cp -R "$mod" "$out/content/mods/SmoothSaves"

# steamcmd does not read \" inside a VDF value: the text after the first double quote is lost.
if grep -q '"' "$here/description.bbcode"; then
    echo "$here/description.bbcode contains a double quote; steamcmd truncates the description there" >&2
    exit 1
fi
desc=$(cat "$here/description.bbcode")
case "$note" in *\"*) echo "change note contains a double quote" >&2; exit 1;; esac

{
    echo '"workshopitem"'
    echo '{'
    echo '    "appid" "108600"'
    echo "    \"publishedfileid\" \"$id\""
    echo "    \"contentfolder\" \"$out/content\""
    echo "    \"previewfile\" \"$preview\""
    echo '    "title" "Smooth Saves"'
    echo "    \"description\" \"$desc\""
    echo "    \"changenote\" \"$note\""
    # 2 = private. Only for a new item, so a later update keeps whatever is set on the Workshop page.
    if [ "$id" = "0" ]; then
        echo '    "visibility" "2"'
    fi
    echo '}'
} > "$out/item.vdf"

echo "staged $out/content"
find "$out/content" -type f | sed "s|$out/content/|  |"
echo "wrote $out/item.vdf (publishedfileid $id)"
echo "upload: steamcmd +login <steam user> +workshop_build_item $out/item.vdf +quit"
