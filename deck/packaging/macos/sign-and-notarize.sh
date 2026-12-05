#!/usr/bin/env bash
# Signs, notarizes and staples the Ciacola.app inside a Construo zip, then writes the release zip.
#
# Usage: sign-and-notarize.sh <construo.zip> <output.zip>
#
# Environment (all required):
#   APPLE_DEVELOPER_IDENTITY  codesign identity, for example "Developer ID Application: ..."
#   APPLE_NOTARY_API_KEY_PATH path to the App Store Connect API key (.p8)
#   APPLE_NOTARY_API_KEY_ID   API key ID
#   APPLE_NOTARY_API_ISSUER   API issuer ID
#
# The app jar must already be signed (build with -Pciacola.macos.signingIdentity), because the
# AOT cache was trained against that exact jar. This script never changes the jar or the cache.
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "usage: $0 <construo.zip> <output.zip>" >&2
  exit 64
fi

archive="$1"
output="$2"
: "${APPLE_DEVELOPER_IDENTITY:?}" "${APPLE_NOTARY_API_KEY_PATH:?}"
: "${APPLE_NOTARY_API_KEY_ID:?}" "${APPLE_NOTARY_API_ISSUER:?}"

script_dir="$(cd "$(dirname "$0")" && pwd)"
entitlements="$script_dir/jvm-entitlements.plist"

work="$(mktemp -d "${TMPDIR:-/tmp}/ciacola-sign.XXXXXX")"
trap 'rm -rf "$work"' EXIT
ditto -x -k "$archive" "$work/unsigned"
app="$work/unsigned/Ciacola.app"
macos="$app/Contents/MacOS"
test -x "$macos/ciacola"
test -s "$macos/ciacola.aot"

# Roast keeps the JVM, its config, the jar and the AOT cache next to the launcher in
# Contents/MacOS. codesign treats every file there as code, so move the payload to
# Contents/Resources and leave symlinks behind. Roast still finds everything through the same
# relative paths, and the outer signature seals the payload as resources.
resources="$app/Contents/Resources"
mkdir -p "$resources"
for payload in "$macos"/*; do
  name="$(basename "$payload")"
  [[ "$name" == "ciacola" ]] && continue
  mv "$payload" "$resources/$name"
  ln -s "../Resources/$name" "$macos/$name"
done

# The jlinked runtime has its own dylibs and helpers. The JVM needs the hardened runtime
# entitlements for JIT code and for loading Skiko and JNA. Sign the nested code first, then the
# launcher, then seal the bundle.
while IFS= read -r -d '' file; do
  if file -b "$file" | grep -q 'Mach-O'; then
    codesign --force --options runtime --timestamp \
      --entitlements "$entitlements" \
      --sign "$APPLE_DEVELOPER_IDENTITY" "$file"
  fi
done < <(find "$resources" -type f ! -name '*.jar' -print0)
codesign --force --options runtime --timestamp \
  --entitlements "$entitlements" \
  --sign "$APPLE_DEVELOPER_IDENTITY" "$app"
codesign --verify --deep --strict --verbose=2 "$app"

notarization_archive="$work/Ciacola-notarize.zip"
ditto -c -k --sequesterRsrc --keepParent "$app" "$notarization_archive"
notarization_output=$(xcrun notarytool submit "$notarization_archive" \
  --key "$APPLE_NOTARY_API_KEY_PATH" \
  --key-id "$APPLE_NOTARY_API_KEY_ID" \
  --issuer "$APPLE_NOTARY_API_ISSUER" \
  --timeout 30m \
  --wait 2>&1)
printf '%s\n' "$notarization_output"
if ! printf '%s\n' "$notarization_output" | grep -q 'status: Accepted'; then
  submission_id=$(printf '%s\n' "$notarization_output" | awk '/^[[:space:]]*id:/ { print $2; exit }')
  if [[ -n "$submission_id" ]]; then
    echo "Apple notarization log for $submission_id:"
    xcrun notarytool log "$submission_id" \
      --key "$APPLE_NOTARY_API_KEY_PATH" \
      --key-id "$APPLE_NOTARY_API_KEY_ID" \
      --issuer "$APPLE_NOTARY_API_ISSUER" || true
  fi
  exit 1
fi

xcrun stapler staple "$app"
xcrun stapler validate "$app"
codesign --verify --deep --strict --verbose=2 "$app"

mkdir -p "$(dirname "$output")"
rm -f "$output"
ditto -c -k --sequesterRsrc --keepParent "$app" "$output"

# Check the exact tree a user gets after unpacking the release zip.
ditto -x -k "$output" "$work/published"
published="$work/published/Ciacola.app"
codesign --verify --deep --strict --verbose=2 "$published"
xcrun stapler validate "$published"
spctl --assess --type execute --verbose=4 "$published"
"$script_dir/verify-app-launch.sh" "$published"
echo "Signed and notarized: $output"
