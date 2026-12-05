#!/usr/bin/env bash
# Startup sweep for the generated BenchApp. For each size N, regenerate from the
# README command, build a fresh jar, then start it 3 times with -Dbench.exit=true.
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(dirname "$SCRIPT_DIR")
APP=$ROOT/sample-app
OUT=/tmp/bench-startup
RESULTS=$ROOT/results/startup-times.tsv
mkdir -p "$OUT" "$(dirname "$RESULTS")"
if [ ! -s "$RESULTS" ]; then
  printf "n\trun\tstartup_ms\tspring_ms\tclasses\theap_used_mb\texit_code\n" > "$RESULTS"
fi

# Sizes passed as arguments; default to the full sweep.
if [ "$#" -gt 0 ]; then
  SIZES=("$@")
else
  SIZES=(2 10 20 50 100 200 500 1000 1500 2000)
fi

parse() { # $1=field $2=line
  printf '%s\n' "$2" | sed -n "s/.*[[:space:]]$1=\([0-9-]*\).*/\1/p"
}

for N in "${SIZES[@]}"; do
  echo "=== N=$N: clean/generate/build  $(date +%H:%M:%S) ==="
  ( cd "$APP" && mvn -q clean )
  ( cd "$ROOT" && java scripts/GenerateBenchApp.java \
      --out-java sample-app/target/generated-sources/bench \
      --out-resources sample-app/target/generated-resources \
      --entities 0 --rest "$N" --mvc "$N" --jms 0 --kafka 0 --scheduled 0 --services "$N" )
  ( cd "$APP" && mvn -q package -DskipTests -Dexec.skip=true )

  for R in 1 2 3; do
    LOG=$OUT/app-$N-run$R.log
    set +e
    ( cd "$APP" && java -Dbench.exit=true -jar target/startup-tests.jar ) > "$LOG" 2>&1
    CODE=$?
    set -e
    LINE=$(grep '^BENCH ' "$LOG" | tail -1 || true)
    if [ -z "$LINE" ]; then
      echo "N=$N run=$R: NO BENCH LINE (exit $CODE)"; tail -5 "$LOG"; exit 1
    fi
    STARTP=$(parse startup-ms "$LINE")
    SPRINGP=$(parse spring-ms "$LINE")
    CLASSES=$(parse classes "$LINE")
    HEAP=$(parse heap-used-mb "$LINE")
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$N" "$R" "$STARTP" "$SPRINGP" "$CLASSES" "$HEAP" "$CODE" >> "$RESULTS"
    echo "N=$N run=$R: BENCH startup-ms=$STARTP spring-ms=$SPRINGP classes=$CLASSES exit=$CODE"
  done
done
