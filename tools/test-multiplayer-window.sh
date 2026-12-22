#!/usr/bin/env bash
# The real game, in a small window, through one online lobby: creates it in the MULTIPLAYER window,
# starts early, picks a country, presses Ready and checks days and gold (aoc.api.internal.MultiplayerSelfTest).
# An English game in a German match, on a lobby service on this machine. Prints PASS or FAIL in about
# a minute. It runs in build/mpwindow with its own settings and saves and without Steam, so an
# installed game, its saves and its achievements are not touched. Run ./build.sh first.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${AOC_GAME:-}" ]]; then GAME="$AOC_GAME"
elif ls ../../app/desktop-*.jar >/dev/null 2>&1; then GAME="$(cd ../.. && pwd)"
else GAME="/c/Program Files (x86)/Steam/steamapps/common/Age of Clicks"; fi
WORK=build/mpwindow
rm -rf "$WORK" && mkdir -p "$WORK/app" "$WORK/mods/aoc-loader"
cp build/aoc-loader.jar "$WORK/app/"
cp build/aoc-server.jar "$WORK/"
JAR="$(ls "$GAME"/app/desktop-*.jar | head -1)"
ln "$JAR" "$WORK/" 2>/dev/null || cp "$JAR" "$WORK/"
JAR="$(basename "$JAR")"
cd "$WORK"
SEP=":"; command -v cygpath >/dev/null && SEP=";"
printf 'experimental_multiplayer=true\nmp_player_name=WindowTest\ncentral_server=127.0.0.1:54720\n' > mods/aoc-loader/config.properties
printf 'scenario=scenarios/Napoleonic Wars 1812/\nneeded=2\nlanguage=%s\nseconds=20\n' "${1:-DE}" > mods/aoc-loader/mptest.properties
cat > CGS_Settings <<X
<?xml version="1.0" encoding="UTF-8" standalone="no"?>
<!DOCTYPE properties SYSTEM "http://java.sun.com/dtd/properties.dtd">
<properties>
<entry key="languageSet">true</entry>
<entry key="language">EN</entry>
<entry key="windowMode">0</entry>
<entry key="resolutionIndex">4</entry>
<entry key="soundVolume">0.0</entry>
<entry key="musicVolume">0.0</entry>
<entry key="worldVolume">0.0</entry>
</properties>
X
printf 'server_name=window test\nport=54720\npool_first_port=54721\npool_size=1\nscenarios=all\ncreate_cooldown_seconds=0\nmemory_per_match=900m\n' > lobby-service.properties
java -cp "aoc-server.jar${SEP}$JAR" aoc.server.LobbyService > service.log 2>&1 &
SERVICE=$!
trap 'kill $SERVICE 2>/dev/null || true' EXIT
# An app id that does not exist keeps Steam out of it.
timeout 170 java -Dcgs.steam.appid=999999999 -javaagent:app/aoc-loader.jar -cp "$JAR" ru.ius.david.cgs.DesktopLauncher > game.log 2>&1 || true
grep "MPTEST" mods/aoc-loader.log || { echo "The game never reached the test; see $WORK/cgs_log.txt"; exit 1; }
grep -q "MPTEST RESULT: PASS" mods/aoc-loader.log
