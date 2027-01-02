#!/usr/bin/env python3
"""Expose Jarvis test metrics as CI annotations without storing evidence logs."""

from pathlib import Path
import xml.etree.ElementTree as ET


RESULTS = Path("app/build/test-results/testDebugUnitTest")


def annotation(value: str) -> str:
    return value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def main() -> None:
    for result in sorted(RESULTS.rglob("*.xml")):
        try:
            suite = ET.parse(result).getroot()
        except ET.ParseError:
            continue
        for node in suite.iter():
            if node.tag not in {"system-out", "system-err"} or not node.text:
                continue
            for line in node.text.splitlines():
                if "JARVIS_BASELINE" in line or "JARVIS_METRIC" in line:
                    print(f"::notice::{annotation(line.strip())}")


if __name__ == "__main__":
    main()
