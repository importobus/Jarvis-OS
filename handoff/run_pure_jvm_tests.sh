#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LAB="${JARVIS_LAB_ROOT:?Set JARVIS_LAB_ROOT to installed build lab}"
source "$LAB/env.sh"
P="$ROOT/app/src/main/java"
T="$ROOT/app/src/test/java/com/jarvis/os"
LIB="$LAB/tools/gradle-9.6.0/lib"; D="$LAB/downloads"
CP="$LIB/kotlin-stdlib-2.3.21.jar:$D/junit-4.13.2.jar:$D/hamcrest-core-1.3.jar"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
java -Xmx1g -cp "$LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$CP" -d "$OUT" \
 "$P/com/jarvis/os/LocalRecipePolicy.kt" "$P/com/jarvis/os/FunctionalSafetyPolicy.kt" \
 "$P/jarvis/core/JarvisCore.kt" "$P/com/jarvis/os/ui/cp07/Cp07OrganismState.kt" "$P/com/jarvis/os/ui/cp07/Cp07SpringPhysics.kt" "$P/com/jarvis/os/ui/cp07/Cp07OrganismBridge.kt" "$P/com/jarvis/os/ui/cp07/Cp07FramePacer.kt" \
 "$T/FunctionalR1PolicyTest.kt" "$T/JarvisCoreTest.kt" "$T/ui/cp07/V240Cp07IntegrationTest.kt" "$T/ui/cp07/Cp01FramePacerTest.kt" 
java -cp "$OUT:$CP" org.junit.runner.JUnitCore com.jarvis.os.FunctionalR1PolicyTest com.jarvis.os.JarvisCoreTest com.jarvis.os.ui.cp07.V240Cp07IntegrationTest com.jarvis.os.ui.cp07.Cp01FramePacerTest
