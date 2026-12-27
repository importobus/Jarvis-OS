#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
J=$(mktemp -d); trap 'rm -rf "$J"' EXIT
S=app/src/main/java/com/jarvis/os
# Extract the actual clock implementation; stub only Android SystemClock for host execution.
python3 - "$J" <<'PY'
import sys,pathlib
p=pathlib.Path(sys.argv[1]);s=pathlib.Path('app/src/main/java/com/jarvis/os/V234CoreFoundations.kt').read_text()
(p/'Clock.kt').write_text('package com.jarvis.os\nimport android.os.SystemClock\n'+s[s.index('interface MonotonicClock'):s.index('class FakeMonotonicClock')])
(p/'AndroidClock.kt').write_text('package android.os\nobject SystemClock { fun elapsedRealtime():Long = System.nanoTime()/1000000L }\n')
PY
kotlinc "$S/BatteryStagePolicy.kt" "$S/AutomationSupervisor.kt" "$J/Clock.kt" "$J/AndroidClock.kt" master/R14/Checks.kt -include-runtime -d "$J/checks.jar"
java -jar "$J/checks.jar"
