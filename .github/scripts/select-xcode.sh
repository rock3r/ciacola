#!/usr/bin/env bash
# Selects an Xcode that can compile Icon Composer (.icon) app icons, which needs Xcode 26 or later.
#
# GitHub's macOS images install several Xcode versions side by side, and the default one can be
# older. This script keeps the selected Xcode when it is new enough. Otherwise it selects the newest
# stable /Applications/Xcode_<version>.app with major version 26 or later. It fails when there is
# none, so the build never ships an app without its Assets.car.
set -euo pipefail

current="$(xcodebuild -version 2>/dev/null | awk '/^Xcode/ { print $2; exit }' || true)"
if [[ -n "$current" && "${current%%.*}" -ge 26 ]]; then
  echo "Using the selected Xcode $current"
  exit 0
fi

best=""
best_version=""
for app in /Applications/Xcode_*.app; do
  [[ -d "$app" ]] || continue
  version="${app#/Applications/Xcode_}"
  version="${version%.app}"
  # Skip betas and release candidates.
  [[ "$version" =~ ^[0-9]+(\.[0-9]+)*$ ]] || continue
  [[ "${version%%.*}" -ge 26 ]] || continue
  if [[ -z "$best_version" ]] || [[ "$(printf '%s\n%s\n' "$best_version" "$version" | sort -V | tail -n 1)" == "$version" ]]; then
    best="$app"
    best_version="$version"
  fi
done

if [[ -z "$best" ]]; then
  echo "No Xcode 26 or later is installed (selected: ${current:-none}). Ciacola.icon needs it." >&2
  ls -d /Applications/Xcode*.app >&2 || true
  exit 1
fi

sudo xcode-select --switch "$best/Contents/Developer"
echo "Selected $(xcodebuild -version | head -n 1) from $best"
