#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
kotlinc app/src/main/java/com/jarvis/os/{BatteryStagePolicy,QuickReminderParser}.kt master/R06/Checks.kt -include-runtime -d "$tmp/checks.jar"
java -jar "$tmp/checks.jar"
