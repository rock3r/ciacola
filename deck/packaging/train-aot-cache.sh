#!/usr/bin/env bash
# Trains the JDK AOT cache (JEP 483/514) that the packaged Ciacola app loads at startup.
# It runs on macOS and Linux. Windows uses windows/train-aot-cache.ps1, which does the same steps.
#
# Usage: train-aot-cache.sh <roast-dir> <target-jdk-dir> <output.aot> <decks-dir>
#
# <roast-dir> is the Roast payload (the `ciacola` launcher, `app/ciacola.json`, the app jar and
# the jlinked `runtime/`). <target-jdk-dir> is the extracted target JDK; only its `java` launcher
# is used, because Construo strips launchers from the runtime image. The cache must be created
# by the exact runtime that ships, so the script copies the payload to a scratch directory, adds
# the launcher there, and runs the app with the same class path and VM options as the launcher.
# <decks-dir> holds the training deck, normally the AOT coverage deck that Gradle stages from
# docs/decks. The run opens a scratch copy of it, so the folder is never written.
#
# On Linux the run needs a display; on a machine without one, run the build under xvfb-run.
#
# The run opens the deck in Present mode, steps through every beat and quits. It fails loudly:
# a non-zero exit, a timeout, a missing cache file or a run that did not load the deck stops the
# build instead of shipping a stale, empty or wrongly trained cache.
#
# Environment:
#   CIACOLA_AOT_DECK      deck id to step through (default: aot-coverage)
#   CIACOLA_AOT_DWELL_MS  rest time on each beat, in milliseconds (default: 150)
#   CIACOLA_AOT_TIMEOUT_S hard limit for the training run, in seconds (default: 600)
set -euo pipefail

if [[ $# -ne 4 ]]; then
  echo "usage: $0 <roast-dir> <target-jdk-dir> <output.aot> <decks-dir>" >&2
  exit 64
fi

roast_dir="$1"
jdk_dir="$2"
output="$3"
decks_dir="$4"
deck="${CIACOLA_AOT_DECK:-aot-coverage}"
dwell_ms="${CIACOLA_AOT_DWELL_MS:-150}"
timeout_s="${CIACOLA_AOT_TIMEOUT_S:-600}"

config="$roast_dir/app/ciacola.json"
test -f "$config" || { echo "Roast config not found: $config" >&2; exit 66; }
test -d "$decks_dir" || { echo "Decks folder not found: $decks_dir" >&2; exit 66; }

# awk reads all of find's output instead of stopping early like head, so find never gets SIGPIPE
# and pipefail cannot fail the script.
java_launcher="$(find "$jdk_dir" -path '*/bin/java' -type f -perm -u+x | awk 'NR == 1')"
test -n "$java_launcher" || { echo "No java launcher found under $jdk_dir" >&2; exit 66; }

# Read the class path, main class and VM options from the Roast config so the training run
# matches what the launcher passes to the JVM. Drop the -XX:AOTCache option: this run creates it.
read_config() {
  python3 -I - "$config" "$1" <<'PY'
import json, sys
config = json.load(open(sys.argv[1]))
key = sys.argv[2]
if key == "classPath":
    print(":".join(config["classPath"]))
elif key == "mainClass":
    print(config["mainClass"])
elif key == "vmArgs":
    for arg in config.get("vmArgs", []):
        if not arg.startswith("-XX:AOTCache="):
            print(arg)
PY
}
class_path="$(read_config classPath)"
main_class="$(read_config mainClass)"
vm_args=()
while IFS= read -r line; do
  [[ -n "$line" ]] && vm_args+=("$line")
done < <(read_config vmArgs)

work="$(mktemp -d "${TMPDIR:-/tmp}/ciacola-aot.XXXXXX")"
trap 'rm -rf "$work"' EXIT
stage="$work/stage"
home="$work/home"
decks="$work/decks"
mkdir -p "$home"
cp -R "$decks_dir" "$decks"

# Keep modification times, so the jar the cache records matches the jar that ships. On macOS,
# ditto also keeps extended attributes; elsewhere, cp -p keeps the times.
if command -v ditto >/dev/null 2>&1; then
  ditto "$roast_dir" "$stage"
else
  cp -pR "$roast_dir" "$stage"
fi
mkdir -p "$stage/runtime/bin"
cp "$java_launcher" "$stage/runtime/bin/java"
chmod 755 "$stage/runtime/bin/java"

mkdir -p "$(dirname "$output")"
rm -f "$output"
output_abs="$(cd "$(dirname "$output")" && pwd)/$(basename "$output")"

echo "Training AOT cache with deck '$deck' (${dwell_ms} ms per beat)"
cd "$stage"
# The working folder is the scratch copy outside the repository, and ciacola.home.dir points at a
# scratch folder, so the run never reads or writes the workspace, preferences, logs or recovery
# files of the machine that builds the package.
#
# Adapter and stub code caching stay off: with JetBrains Runtime 25.0.3 the cached adapters do
# not match at startup, and the JVM prints a page of "Failed to link AdapterHandlerEntry"
# warnings on every launch. The class and heap parts of the cache give the startup gain.
"$stage/runtime/bin/java" \
  "-XX:AOTCacheOutput=$output_abs" \
  -XX:+UnlockDiagnosticVMOptions \
  -XX:-AOTAdapterCaching \
  -XX:-AOTStubCaching \
  -Xlog:aot=warning \
  "-Xlog:aot=info:file=aot-info-%p.log" \
  -cp "$class_path" \
  "${vm_args[@]}" \
  "-Dciacola.home.dir=$home" \
  "-Dciacola.log.dir=$home/logs" \
  -Dciacola.log.level=INFO \
  "-Dciacola.decks.dir=$decks" \
  "-Dciacola.deck=$deck" \
  "-Dciacola.debug.autoAdvanceMs=$dwell_ms" \
  -Dciacola.debug.exitAfterAutoAdvance=true \
  -Dapple.awt.UIElement=true \
  "$main_class" &
pid=$!

elapsed=0
while kill -0 "$pid" 2>/dev/null; do
  if (( elapsed >= timeout_s )); then
    echo "AOT training run did not finish within ${timeout_s} s" >&2
    kill "$pid" 2>/dev/null || true
    sleep 2
    kill -9 "$pid" 2>/dev/null || true
    exit 1
  fi
  sleep 1
  elapsed=$((elapsed + 1))
done

status=0
wait "$pid" || status=$?
if (( status != 0 )); then
  echo "AOT training run failed with exit code $status" >&2
  if [[ -d "$home/logs" ]]; then
    tail -n 50 "$home"/logs/*.log >&2 || true
  fi
  exit 1
fi

# The app opens another deck when it cannot find the requested one, so check that it loaded the
# training deck. Only the app's own "Loaded deck <id> (...)" line is read.
if ! grep -h -m 1 "Loaded deck $deck (" "$home"/logs/*.log 2>/dev/null | sed 's/.*\(Loaded deck \)/\1/'; then
  echo "AOT training run did not load deck '$deck'" >&2
  rm -f "$output_abs"
  exit 1
fi

if [[ ! -s "$output_abs" ]]; then
  echo "AOT training run finished but did not write $output_abs" >&2
  exit 1
fi

# The size of the cache, in classes and methods, shows whether a change to the training run
# changed what it covers. Only the JVM's own summary lines are printed.
grep -h -i -E "(classes|methods)" "$stage"/aot-info-*.log 2>/dev/null | sed 's/^\(\[[^]]*\]\)*//' | awk '!seen[$0]++' | awk 'NR <= 40' || true

echo "AOT cache written in ${elapsed} s: $output_abs ($(du -h "$output_abs" | cut -f1))"
