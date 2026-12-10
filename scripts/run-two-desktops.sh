#!/usr/bin/env bash
# Builds the desktop app from this checkout and runs it, using the normal dev data folder.
# Pass --no-build to reuse the last build, and --two for a second copy signed in as its own identity, which keeps its
# data, lock and key in ~/hb-second (override with SECOND_DIR).
set -euo pipefail

repo="$(cd "$(dirname "$0")/.." && pwd)"
second="${SECOND_DIR:-$HOME/hb-second}"
app="$repo/desktopApp/build/compose/binaries/main/app/homebase-chat.app/Contents/MacOS/homebase-chat"

build=true
two=false
for arg in "$@"; do
  case "$arg" in
    --no-build) build=false ;;
    --two) two=true ;;
  esac
done

if $build; then
  (cd "$repo" && nice ./gradlew desktopApp:createDistributable)
fi
[[ -x "$app" ]] || { echo "No build at $app" >&2; exit 1; }

"$app" > "$repo/desktop-a.log" 2>&1 &
pids=($!)
echo "A: pid $!, log desktop-a.log"

if $two; then
  mkdir -p "$second/tmp"
  # Its own data folder, its own single-instance lock, and its key in a file rather than the shared Keychain entry.
  JAVA_TOOL_OPTIONS="-Dhomebase.data.dir=$second -Djava.io.tmpdir=$second/tmp -Dhomebase.secureStorage=file" \
    "$app" > "$repo/desktop-b.log" 2>&1 &
  pids+=($!)
  echo "B: pid $!, data $second, log desktop-b.log"
fi

trap 'kill "${pids[@]}" 2>/dev/null' INT TERM
wait
