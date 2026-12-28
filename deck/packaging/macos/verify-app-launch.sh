#!/usr/bin/env bash
# Launches a packaged Ciacola.app through its real Roast launcher and checks that it starts with
# the bundled AOT cache.
#
# Usage: verify-app-launch.sh <Ciacola.app>
#
# The JVM gets -XX:AOTMode=on through JAVA_TOOL_OPTIONS (the JNI launcher reads it), so the run
# fails if the cache is missing or does not match the runtime and jar. The app opens a deck in
# Present mode, steps through it quickly and quits. All files it writes go to a scratch folder.
#
# Environment:
#   CIACOLA_VERIFY_DECK      deck id to open (default: foundation)
#   CIACOLA_VERIFY_TIMEOUT_S hard limit for the run, in seconds (default: 180)
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: $0 <Ciacola.app>" >&2
  exit 64
fi

app="$1"
launcher="$app/Contents/MacOS/ciacola"
deck="${CIACOLA_VERIFY_DECK:-foundation}"
timeout_s="${CIACOLA_VERIFY_TIMEOUT_S:-180}"

test -x "$launcher" || { echo "Launcher is missing or not executable: $launcher" >&2; exit 66; }
test -s "$app/Contents/MacOS/ciacola.aot" || { echo "AOT cache is missing from $app" >&2; exit 66; }
test -s "$app/Contents/Resources/Assets.car" || { echo "Assets.car is missing from $app" >&2; exit 66; }
icon_name="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIconName' "$app/Contents/Info.plist" 2>/dev/null || true)"
[[ "$icon_name" == "Ciacola" ]] || { echo "CFBundleIconName is '$icon_name', expected Ciacola" >&2; exit 66; }
# The document type makes Finder open .ciacola files in this app.
document_type="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleDocumentTypes:0:LSItemContentTypes:0' "$app/Contents/Info.plist" 2>/dev/null || true)"
exported_type="$(/usr/libexec/PlistBuddy -c 'Print :UTExportedTypeDeclarations:0:UTTypeIdentifier' "$app/Contents/Info.plist" 2>/dev/null || true)"
[[ "$document_type" == "dev.sebastiano.ciacola.document" && "$exported_type" == "$document_type" ]] ||
  { echo "Info.plist does not declare the .ciacola document type" >&2; exit 66; }

work="$(mktemp -d "${TMPDIR:-/tmp}/ciacola-verify.XXXXXX")"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/home"

export JAVA_TOOL_OPTIONS="-XX:AOTMode=on -Dciacola.home.dir=\"$work/home\" -Dciacola.deck=$deck \
-Dciacola.debug.autoAdvanceMs=50 -Dciacola.debug.exitAfterAutoAdvance=true -Dapple.awt.UIElement=true"

cd "$work"
"$launcher" >"$work/stdout.log" 2>&1 &
pid=$!

elapsed=0
while kill -0 "$pid" 2>/dev/null; do
  if (( elapsed >= timeout_s )); then
    echo "Ciacola did not quit within ${timeout_s} s" >&2
    kill "$pid" 2>/dev/null || true
    sleep 2
    kill -9 "$pid" 2>/dev/null || true
    cat "$work/stdout.log" >&2
    exit 1
  fi
  sleep 1
  elapsed=$((elapsed + 1))
done

status=0
wait "$pid" || status=$?
if (( status != 0 )); then
  echo "Ciacola exited with code $status (an AOT cache mismatch also fails here)" >&2
  cat "$work/stdout.log" >&2
  exit 1
fi

echo "Ciacola started with the AOT cache, stepped through '$deck' and quit in ${elapsed} s"
