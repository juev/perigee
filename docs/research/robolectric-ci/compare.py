#!/usr/bin/env python3
"""Compare identity and outcome of fresh app JVM reports from replay.py."""
from collections import Counter
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

TASKS = tuple(f"test{flavor}{build}UnitTest" for flavor in ("Fdroid", "Play") for build in ("Debug", "Release"))


def inventory(directory):
    result = {}
    for task in TASKS:
        cases = Counter()
        seconds = 0.0
        for path in sorted((directory / task).glob("TEST-*.xml")):
            suite = ET.parse(path).getroot()
            tests = suite.findall("testcase")
            if int(suite.attrib["tests"]) != len(tests) or any(
                int(suite.get(key, "0")) for key in ("failures", "errors", "skipped")
            ) or any(case.find(tag) is not None for case in tests for tag in ("failure", "error", "skipped")):
                raise ValueError(f"Incomplete or non-passing report: {path}")
            cases.update((case.attrib["classname"], case.attrib["name"]) for case in tests)
            seconds += float(suite.attrib["time"])
        if not cases:
            raise ValueError(f"No test cases in {directory / task}")
        print(f"{directory.name}: {task}: {sum(cases.values())} passed, {seconds:.2f}s summed suite time")
        result[task] = cases
    return result


if __name__ == "__main__":
    if len(sys.argv) < 3:
        sys.exit(f"usage: {sys.argv[0]} BASELINE REPORT [REPORT ...]")
    baseline = inventory(Path(sys.argv[1]))
    for name in sys.argv[2:]:
        for task, cases in inventory(Path(name)).items():
            if cases != baseline[task]:
                sys.exit(f"{name}/{task}: missing {baseline[task] - cases}; unexpected {cases - baseline[task]}")
