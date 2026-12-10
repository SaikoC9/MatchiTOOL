#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
L="${1:-$(dirname "$(dirname "$(readlink -f "$(command -v gradle)")")")/lib}"
J() { find "$L" -maxdepth 2 -name "$1" 2>/dev/null | sort | head -1; }
KC="$(J 'kotlin-compiler-embeddable-*.jar')"; STD="$(J 'kotlin-stdlib-[0-9]*.jar')"; JU="$(J 'junit-4*.jar')"; HC="$(J 'hamcrest-core-*.jar')"
CP="$KC:$STD:$(J 'kotlin-script-runtime-*.jar'):$(J 'kotlin-reflect-*.jar'):$(J 'trove4j-*.jar'):$(J 'kotlinx-coroutines-core*.jar'):$(J 'annotations-*.jar'):$(J 'kotlin-daemon-embeddable-*.jar')"
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
K() { java -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -nowarn "$@" 2>&1 | grep -v '^Picked up' | grep -A3 -E 'error:|exception|Exception' || true; }
printf 'package com.matchi.tool\ndata class ShellResult(val success: Boolean, val content: String)\n' > "$W/Stub.kt"
MAIN="$W/Stub.kt"
for f in "$ROOT"/app/src/main/java/com/matchi/tool/*.kt; do grep -qE '^import (android|org\.json|fi\.iki)|io\.ktor|^import dadb\.|org\.json\.[A-Z]|[^./A-Za-z]android\.(content|util|os|net|app|text|view|widget)\.' "$f" || MAIN="$MAIN $f"; done
# a file with no Android import can still use one that has; drop such files until the rest compile
for _ in 1 2 3 4 5 6 7 8; do
  OUT="$(K -cp "$STD" -d "$W/main" $MAIN)"; [ -z "$OUT" ] && break
  BAD="$(echo "$OUT" | grep -oE '[A-Za-z0-9_]+\.kt:[0-9]+:[0-9]+: error' | sed 's/\.kt:.*//' | sort -u)"
  [ -n "$BAD" ] || { echo "$OUT"; echo "main sources do not compile"; exit 1; }
  for b in $BAD; do MAIN="$(echo $MAIN | tr ' ' '\n' | grep -v "/$b\.kt$" | tr '\n' ' ')"; done
done
[ -z "$OUT" ] || { echo "$OUT"; echo "main sources do not compile"; exit 1; }
TESTS=""; SKIPPED=""
for f in "$ROOT"/app/src/test/java/com/matchi/tool/*.kt; do
  if [ -z "$(K -Xfriend-paths="$W/main" -cp "$STD:$JU:$W/main" -d "$W/t1" "$f")" ]; then TESTS="$TESTS $f"; else SKIPPED="$SKIPPED $(basename "$f")"; fi
done
OUT="$(K -Xfriend-paths="$W/main" -cp "$STD:$JU:$W/main" -d "$W/test" $TESTS)"; [ -z "$OUT" ] || { echo "$OUT"; exit 1; }
CLS="$(cd "$W/test" && find . -name '*Test.class' | sed 's#^\./##; s#\.class$##; s#/#.#g' | tr '\n' ' ')"
echo "not compiled here (need Android classes):${SKIPPED:- none}"
java -cp "$W/test:$W/main:$STD:$JU:$HC" org.junit.runner.JUnitCore $CLS 2>&1 | grep -v '^Picked up' | tail -15
