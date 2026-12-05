#!/usr/bin/env bash
# Signs the Mach-O libraries inside the app jar (Skiko, JNA) with a Developer ID identity.
#
# Usage: sign-jar-natives.sh <input.jar> <output.jar> <identity> <entitlements.plist>
#
# Apple's notary service scans jars and rejects unsigned Mach-O files inside them. The jar must be
# final before the AOT cache is trained, because the cache records the jar it was trained with.
# That is why the build signs the jar here, before Roast and the training run, and not in the
# release workflow after packaging.
set -euo pipefail

if [[ $# -ne 4 ]]; then
  echo "usage: $0 <input.jar> <output.jar> <identity> <entitlements.plist>" >&2
  exit 64
fi

input="$1"
output="$2"
identity="$3"
entitlements="$4"

work="$(mktemp -d "${TMPDIR:-/tmp}/ciacola-jar.XXXXXX")"
trap 'rm -rf "$work"' EXIT

ditto -x -k "$input" "$work/jar"
signed=0
while IFS= read -r -d '' file; do
  if file -b "$file" | grep -q 'Mach-O'; then
    codesign --force --options runtime --timestamp \
      --entitlements "$entitlements" \
      --sign "$identity" "$file"
    signed=$((signed + 1))
  fi
done < <(find "$work/jar" -type f \( -name '*.dylib' -o -name '*.jnilib' \) -print0)

if (( signed == 0 )); then
  echo "No Mach-O files found in $input; expected Skiko and JNA libraries" >&2
  exit 1
fi

mkdir -p "$(dirname "$output")"
output_abs="$(cd "$(dirname "$output")" && pwd)/$(basename "$output")"
rm -f "$output_abs"
(cd "$work/jar" && zip -qrX "$output_abs" .)
echo "Signed $signed Mach-O files in $(basename "$output")"
