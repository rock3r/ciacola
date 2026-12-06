#!/usr/bin/env bash
# Checks that scripts/ciacola-cli and the `:deck:` Gradle tasks give the same result for lint and
# for the canonical-format check, on every tracked deck in deck/src/desktopMain/resources/decks.
#
#   scripts/check-ciacola-cli-parity.sh
#
# For each deck it runs `./gradlew -q :deck:lintDeck -Pciacola.deck=<id>`, then the same task name
# through scripts/ciacola-cli, then `scripts/ciacola-cli lint --deck=<id>`. It compares the exit
# status (zero or not) and stdout. Lint prints how long it took ("in 123.4 ms"), so that number is
# masked before the comparison. It does the same for :deck:verifyDecksCanonical. The script prints
# no deck content: on a difference it prints only which check differs and the diff line count.
set -uo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"
work="$(mktemp -d "${TMPDIR:-/tmp}/ciacola-cli-parity.XXXXXX")"
trap 'rm -rf "$work"' EXIT
failures=0

mask() {
  sed -E 's/in [0-9]+(\.[0-9]+)? ms/in <time> ms/g' "$1"
}

# run <name> <command...>: stdout to $work/<name>.out, exit status to $work/<name>.code
run() {
  local name="$1"
  shift
  "$@" >"$work/$name.out" 2>"$work/$name.err"
  echo $? >"$work/$name.code"
}

compare() {
  local label="$1" expected="$2" actual="$3"
  local expected_ok actual_ok
  expected_ok=$([[ "$(<"$work/$expected.code")" == 0 ]] && echo pass || echo fail)
  actual_ok=$([[ "$(<"$work/$actual.code")" == 0 ]] && echo pass || echo fail)
  if [[ "$expected_ok" != "$actual_ok" ]]; then
    echo "DIFFERENT $label: Gradle $expected_ok, direct runner $actual_ok"
    failures=$((failures + 1))
    return
  fi
  if ! diff -q <(mask "$work/$expected.out") <(mask "$work/$actual.out") >/dev/null; then
    local lines
    lines=$(diff <(mask "$work/$expected.out") <(mask "$work/$actual.out") | grep -c '^[<>]')
    echo "DIFFERENT $label: stdout differs in $lines line(s)"
    failures=$((failures + 1))
    return
  fi
  echo "same      $label ($expected_ok, exit $(<"$work/$expected.code") vs $(<"$work/$actual.code"), $(wc -l <"$work/$expected.out" | tr -d ' ') stdout line(s))"
}

# Stage first, so the timing of the first direct run does not include a build.
scripts/ciacola-cli help >/dev/null 2>&1 || true

for file in deck/src/desktopMain/resources/decks/*.deck.json; do
  id="$(basename "$file" .deck.json)"
  # Lint keeps a trend file and says what changed since the last run, so run it once first:
  # every compared run then sees the same previous state.
  scripts/ciacola-cli lint --deck="$id" >/dev/null 2>&1
  run "gradle-lint-$id" ./gradlew -q :deck:lintDeck -Pciacola.deck="$id"
  run "task-lint-$id" scripts/ciacola-cli lintDeck -Pciacola.deck="$id"
  run "native-lint-$id" scripts/ciacola-cli lint --deck="$id"
  compare "lintDeck $id (Gradle task name)" "gradle-lint-$id" "task-lint-$id"
  compare "lint $id (short name)" "gradle-lint-$id" "native-lint-$id"
done

run gradle-verify ./gradlew -q :deck:verifyDecksCanonical
run task-verify scripts/ciacola-cli verifyDecksCanonical
run native-verify scripts/ciacola-cli verify-canonical
compare "verifyDecksCanonical (Gradle task name)" gradle-verify task-verify
compare "verify-canonical (short name)" gradle-verify native-verify

if ((failures > 0)); then
  echo "$failures check(s) differ."
  exit 1
fi
echo "All checks match."
