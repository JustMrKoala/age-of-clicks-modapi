#!/usr/bin/env bash
# Plays a whole multiplayer match without a window and prints PASS or FAIL (under a minute).
# Uses the jars in build/, so run ./build.sh first. Options are explained in aoc.server.MatchTest:
#   --unpatched            without our repairs of the game's multiplayer; this must FAIL
#   --server https://...   on a running central server instead of one on this machine
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${AOC_GAME:-}" ]]; then GAME="$AOC_GAME"
elif ls ../../app/desktop-*.jar >/dev/null 2>&1; then GAME="$(cd ../.. && pwd)"
else GAME="/c/Program Files (x86)/Steam/steamapps/common/Age of Clicks"; fi
[[ -f build/aoc-server.jar && -f build/aoc-loader.jar ]] || { echo "Run ./build.sh first"; exit 2; }
WORK=build/mptest
[[ " $* " == *" --unpatched "* ]] && WORK=build/mptest-unpatched
rm -rf "$WORK" && mkdir -p "$WORK/app" "$WORK/logs"
# The loader takes the folder above its own as the game folder: no installed mods, no real settings.
cp build/aoc-loader.jar "$WORK/app/"
cp build/aoc-server.jar "$WORK/"
JAR="$(ls "$GAME"/app/desktop-*.jar | head -1)"
ln "$JAR" "$WORK/" 2>/dev/null || cp "$JAR" "$WORK/"
cd "$WORK"
SEP=":"; command -v cygpath >/dev/null && SEP=";"
exec java -cp "aoc-server.jar${SEP}$(basename "$JAR")" aoc.server.MatchTest "$@"
