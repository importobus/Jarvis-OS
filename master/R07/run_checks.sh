#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
kotlinc app/src/main/java/com/jarvis/os/{AmbientDeviceRules,LocalStopwatch}.kt master/R07/Checks.kt -include-runtime -d "$tmp/checks.jar"
java -jar "$tmp/checks.jar"
