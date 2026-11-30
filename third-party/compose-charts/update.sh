#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CORE_DIR="$(cd "$SCRIPT_DIR/../compose-charts-core" && pwd)"
REPO_DIR="${1:-/Users/sebp/src/compose-charts}"
REF="${2:-main}"

if [[ ! -d "$REPO_DIR/.git" && ! -f "$REPO_DIR/.git" ]]; then
    echo "Error: compose-charts git repository not found at $REPO_DIR" >&2
    exit 1
fi

COMMIT_SHA="$(git -C "$REPO_DIR" rev-parse "${REF}^{commit}")"
COMMIT_DATE="$(git -C "$REPO_DIR" show -s --format=%cs "$COMMIT_SHA")"

# Only src/ is replaced: ciacola/ holds Ciacola's own additions and is never touched.
copy() { # <upstream dir> <destination dir>
    rm -rf "$2"
    mkdir -p "$2"
    git -C "$REPO_DIR" archive "$COMMIT_SHA" "$1" | tar -x -C "$2" --strip-components=4
}
copy charts-core/src/main/kotlin "$CORE_DIR/src/main/kotlin"
copy charts-compose/src/commonMain/kotlin "$SCRIPT_DIR/src/commonMain/kotlin"
copy charts-compose/src/jvmMain/kotlin "$SCRIPT_DIR/src/jvmMain/kotlin"

for dir in "$SCRIPT_DIR" "$CORE_DIR"; do
    git -C "$REPO_DIR" show "$COMMIT_SHA:LICENSE" > "$dir/LICENSE"
    git -C "$REPO_DIR" show "$COMMIT_SHA:NOTICE" > "$dir/NOTICE"
done

perl -pi -e "s/^- Upstream commit: \`[0-9a-f]+\` \([0-9-]+\)\./- Upstream commit: \`$COMMIT_SHA\` ($COMMIT_DATE)./" \
    "$SCRIPT_DIR/README.md"

echo "Updated third-party/compose-charts to $COMMIT_SHA ($COMMIT_DATE)"
