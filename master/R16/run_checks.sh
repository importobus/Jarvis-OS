#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")/../.."
S=app/src/main/java/com/jarvis/os
J=$(mktemp -d); trap 'rm -rf "$J"' EXIT
kotlinc app/src/main/java/jarvis/core/JarvisCore.kt "$S/V3TaskContract.kt" "$S/UnifiedLocalEngine.kt" "$S/WorkspacePolicy.kt" "$S/RegistryAtomicWrite.kt" master/R16/Checks.kt -include-runtime -d "$J/checks.jar"
java -jar "$J/checks.jar"
