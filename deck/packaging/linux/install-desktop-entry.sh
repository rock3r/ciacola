#!/bin/sh
# Adds Ciacola to the application menu of the current user, and makes .ciacola files open in it.
#
# Usage: sh install-desktop-entry.sh
#
# Run it from the unpacked Ciacola folder, or give its path. It copies the icons into the user's
# hicolor icon theme, installs the file type of .ciacola documents, and writes a desktop entry that
# starts the launcher in this folder. It changes nothing outside $XDG_DATA_HOME (by default
# ~/.local/share). Run it again after you move the folder.
set -eu

here="$(cd "$(dirname "$0")" && pwd)"
data="${XDG_DATA_HOME:-$HOME/.local/share}"

test -x "$here/ciacola" || { echo "The Ciacola launcher is missing from $here" >&2; exit 1; }

for icon in "$here"/icons/hicolor/*/apps/ciacola.png; do
  size="$(basename "$(dirname "$(dirname "$icon")")")"
  mkdir -p "$data/icons/hicolor/$size/apps"
  cp "$icon" "$data/icons/hicolor/$size/apps/ciacola.png"
done

mkdir -p "$data/mime/packages"
cp "$here/ciacola-mime.xml" "$data/mime/packages/dev.sebastiano.ciacola.xml"

mkdir -p "$data/applications"
entry="$data/applications/dev.sebastiano.ciacola.desktop"
# The desktop entry needs an absolute path, quoted in case it has spaces. Characters that the
# desktop entry format or sed would read as special are refused instead of escaped.
case "$here" in
  *[\\\"\`\$\|\&]*)
    echo "Move the Ciacola folder to a path without \\ \" \` \$ | or & and run this again." >&2
    exit 1
    ;;
esac
sed -e "s|^Exec=.*|Exec=\"$here/ciacola\" %f|" "$here/ciacola.desktop" > "$entry"

if command -v update-mime-database >/dev/null 2>&1; then
  update-mime-database "$data/mime" || true
fi
if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database -q "$data/applications" || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
  gtk-update-icon-cache -q -t "$data/icons/hicolor" || true
fi

echo "Installed $entry"
