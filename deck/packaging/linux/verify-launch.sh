#!/usr/bin/env bash
# Unpacks a Linux Ciacola zip and launches the app through its real Roast launcher, to check that
# it starts with the bundled AOT cache.
#
# Usage: verify-launch.sh <Ciacola-linux.zip> <unpack-dir>
#
# The JVM gets -XX:AOTMode=on through JAVA_TOOL_OPTIONS (the JNI launcher reads it), so the run
# fails if the cache is missing or does not match the runtime and jar. The app opens a deck in
# Present mode, steps through it quickly and quits. All files it writes go to a scratch folder.
# The run needs a display; on a machine without one, run it under xvfb-run.
#
# Environment:
#   CIACOLA_VERIFY_DECK      deck id to open (default: foundation)
#   CIACOLA_VERIFY_TIMEOUT_S hard limit for the run, in seconds (default: 180)
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "usage: $0 <Ciacola-linux.zip> <unpack-dir>" >&2
  exit 64
fi

archive="$1"
app="$2"
deck="${CIACOLA_VERIFY_DECK:-foundation}"
timeout_s="${CIACOLA_VERIFY_TIMEOUT_S:-180}"

# Unpack the way a user does. unzip restores the executable bits and the modification times that
# the zip records.
rm -rf "$app"
mkdir -p "$app"
unzip -q "$archive" -d "$app"

launcher="$app/ciacola"
test -x "$launcher" || { echo "Launcher is missing or not executable: $launcher" >&2; exit 66; }
test -s "$app/ciacola.aot" || { echo "AOT cache is missing from $app" >&2; exit 66; }
for size in 16 32 48 64 128 256 512; do
  icon="$app/icons/hicolor/${size}x${size}/apps/ciacola.png"
  test -s "$icon" || { echo "Icon is missing: $icon" >&2; exit 66; }
done
test -s "$app/ciacola.desktop" || { echo "Desktop entry is missing from $app" >&2; exit 66; }
grep -qx "StartupWMClass=dev-sebastiano-ciacola-MainKt" "$app/ciacola.desktop" || { echo "Desktop entry has no StartupWMClass for the AWT window class" >&2; exit 66; }
test -s "$app/ciacola-mime.xml" || { echo "File type definition is missing from $app" >&2; exit 66; }
grep -qx "MimeType=application/vnd.ciacola.deck+zip;" "$app/ciacola.desktop" || { echo "Desktop entry does not open .ciacola documents" >&2; exit 66; }

work="$(mktemp -d "${TMPDIR:-/tmp}/ciacola-verify.XXXXXX")"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/home"

export JAVA_TOOL_OPTIONS="-XX:AOTMode=on -Dciacola.home.dir=\"$work/home\" -Dciacola.deck=$deck \
-Dciacola.debug.autoAdvanceMs=50 -Dciacola.debug.exitAfterAutoAdvance=true"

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
