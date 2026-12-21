#!/usr/bin/env python3
"""Merge JUnit XML reports from multiple test runners into one document.

Jest/Vitest (jest-junit / vitest's junit reporter) write a single file
rooted at <testsuites>, containing one or more <testsuite> children.
Gradle writes one file per test class, rooted directly at <testsuite>
with no wrapper (the traditional Ant/Surefire convention).

Neither tool has a config option to match the other's shape, so this
script normalises both into one <testsuites> document - that's what
lets a single dorny/test-reporter invocation (reporter: jest-junit)
produce one combined Check Run instead of one per job/module.

Usage: merge-junit-xml.py <output-file> <input-dir> [<input-dir> ...]
Recursively finds every *.xml file under the given input directories.
"""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def collect_testsuites(xml_path: Path) -> list[ET.Element]:
    try:
        root = ET.parse(xml_path).getroot()
    except ET.ParseError as e:
        print(f"WARNING: skipping unparsable file {xml_path}: {e}", file=sys.stderr)
        return []

    if root.tag == "testsuites":
        return list(root)
    if root.tag == "testsuite":
        return [root]

    print(f"WARNING: skipping {xml_path}, unexpected root <{root.tag}>", file=sys.stderr)
    return []


def main() -> None:
    if len(sys.argv) < 3:
        print(f"Usage: {sys.argv[0]} <output-file> <input-dir> [<input-dir> ...]", file=sys.stderr)
        sys.exit(1)

    output_path = Path(sys.argv[1])
    input_dirs = [Path(d) for d in sys.argv[2:]]

    merged = ET.Element("testsuites", {"name": "All Tests"})
    file_count = 0
    suite_count = 0

    for input_dir in input_dirs:
        if not input_dir.is_dir():
            print(f"WARNING: {input_dir} is not a directory, skipping", file=sys.stderr)
            continue
        for xml_path in sorted(input_dir.rglob("*.xml")):
            suites = collect_testsuites(xml_path)
            if not suites:
                continue
            file_count += 1
            suite_count += len(suites)
            for suite in suites:
                merged.append(suite)

    output_path.parent.mkdir(parents=True, exist_ok=True)
    ET.ElementTree(merged).write(output_path, encoding="UTF-8", xml_declaration=True)
    print(f"Merged {suite_count} testsuite(s) from {file_count} file(s) into {output_path}")


if __name__ == "__main__":
    main()
