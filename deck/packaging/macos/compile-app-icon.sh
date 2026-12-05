#!/usr/bin/env bash
# Compiles the Icon Composer bundle (Ciacola.icon) into the Assets.car that the app bundle ships.
#
# Usage: compile-app-icon.sh <Ciacola.icon> <output-dir>
#
# macOS 26 and later read the app icon from Assets.car (CFBundleIconName), with its light, dark,
# tinted and clear variants. Older macOS versions use Ciacola.icns (CFBundleIconFile), which the
# build keeps. Compiling a .icon bundle needs actool from Xcode 26 or later. Select one with
# xcode-select or DEVELOPER_DIR. The script fails if the result has no Ciacola app icon, so a
# build never ships without it.
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "usage: $0 <Ciacola.icon> <output-dir>" >&2
  exit 64
fi

icon="$1"
output="$2"

if ! xcrun --find actool >/dev/null 2>&1; then
  echo "actool was not found. Install Xcode 26 or later and select it with xcode-select or DEVELOPER_DIR." >&2
  exit 69
fi
# awk reads all of the output. If it stopped after the first line, xcodebuild could get SIGPIPE
# while it writes the second line, and pipefail would then fail the script.
xcode_version="$(xcodebuild -version 2>/dev/null | awk '/^Xcode/ && !found { print $2; found = 1 }')"
xcode_major="${xcode_version%%.*}"
if [[ -z "$xcode_major" || "$xcode_major" -lt 26 ]]; then
  echo "Compiling $icon needs Xcode 26 or later, but the selected Xcode is '${xcode_version:-unknown}'." >&2
  echo "Select a newer Xcode with xcode-select or DEVELOPER_DIR." >&2
  exit 69
fi

work="$(mktemp -d "${TMPDIR:-/tmp}/ciacola-icon.XXXXXX")"
trap 'rm -rf "$work"' EXIT

xcrun actool "$icon" \
  --compile "$work" \
  --output-format human-readable-text \
  --warnings --errors \
  --output-partial-info-plist "$work/partial.plist" \
  --app-icon Ciacola \
  --include-all-app-icons \
  --enable-on-demand-resources NO \
  --development-region en \
  --target-device mac \
  --minimum-deployment-target 11.0 \
  --platform macosx

test -s "$work/Assets.car" || { echo "actool did not write Assets.car" >&2; exit 1; }
icon_name="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIconName' "$work/partial.plist" 2>/dev/null || true)"
if [[ "$icon_name" != "Ciacola" ]]; then
  echo "actool did not compile an app icon named Ciacola (CFBundleIconName='$icon_name')" >&2
  exit 1
fi

mkdir -p "$output"
cp "$work/Assets.car" "$output/Assets.car"
echo "Compiled $(basename "$icon") with Xcode $xcode_version into $output/Assets.car"
