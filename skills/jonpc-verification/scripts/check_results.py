"""Fail closed on missing, skipped or unsuccessful evidence from an isolated run."""
import json
import sys
from pathlib import Path
from xml.etree import ElementTree


def junit(directory, selected):
    reports = {}
    for path in directory.glob("TEST-*.xml"):
        suite = ElementTree.parse(path).getroot()
        reports[suite.attrib["name"].rsplit(".", 1)[-1]] = suite
    total = 0
    for name in selected.split(","):
        suite = reports.get(name)
        if suite is None:
            raise ValueError(f"Missing JUnit report for {name}")
        count = len(suite.findall("testcase"))
        if count == 0 or count != int(suite.attrib["tests"]):
            raise ValueError(f"No complete test results for {name}")
        if any(int(suite.attrib[key]) for key in ("errors", "failures", "skipped")):
            raise ValueError(f"Failed or skipped tests in {name}")
        total += count
    return total


def playwright(path):
    report = json.loads(path.read_text())
    stats = report["stats"]
    if report.get("errors") or any(stats[key] for key in ("skipped", "flaky", "unexpected")):
        raise ValueError("Browser run has errors, skipped, flaky or unexpected outcomes")
    if stats["expected"] <= 0:
        raise ValueError("No browser tests completed")
    return stats["expected"]


if __name__ == "__main__":
    mode, path, *args = sys.argv[1:]
    if mode == "junit":
        total = junit(Path(path), args[0])
    elif mode == "playwright":
        total = playwright(Path(path))
        if total < 42:
            raise SystemExit("Expected at least 42 storefront checks")
    else:
        raise SystemExit("Unknown report format")
    print(f"{mode}: {total} tests completed, no skips or failures")
