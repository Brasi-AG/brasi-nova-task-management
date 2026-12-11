#!/usr/bin/env python3
"""Baut den Spotless-Regex fuer geaenderte Runtime-Java-Dateien im PR."""

import os
import re
import subprocess
import sys

SOURCE_DIRS = (
    "brasi-nova-task-management-rt/src/main/java",
    "brasi-nova-task-management-rt/src/test/java",
)
SEPARATOR = r"[\\/]"
REGEX_META = frozenset(r"\.^$|?*+()[]{}")


def literal(value: str) -> str:
    """Maskiert ein Pfadsegment fuer Java Pattern und Python re ohne rohe Trenn-Kommas."""
    pieces = []
    for char in value:
        code = ord(char)
        if char in ",%" or code < 0x20 or code == 0x7F:
            pieces.append(f"\\x{code:02X}")
        elif char in REGEX_META:
            pieces.append("\\" + char)
        elif code <= 0x7E:
            pieces.append(char)
        elif code <= 0xFF:
            pieces.append(f"\\x{code:02X}")
        elif code <= 0xFFFF:
            pieces.append(f"\\u{code:04X}")
        else:
            pieces.append(char)
    return "".join(pieces)


def path_pattern(path: str) -> str:
    """Verbindet wörtliche Pfadsegmente mit einem Trenner fuer Linux und Windows."""
    return SEPARATOR.join(literal(part) for part in re.split(r"[\\/]", path))


def format_pattern(root: str, paths: list[str]) -> str:
    """Trifft nur die angegebenen Dateien innerhalb genau dieses Checkouts."""
    names = sorted(set(paths))
    if not names:
        return ""
    return "^(?i:" + path_pattern(os.path.abspath(root).rstrip("/\\")) + ")" + SEPARATOR + "(?:" + (
        "|".join(path_pattern(name) for name in names)
    ) + ")$"


def changed_java_paths(base: str, root: str) -> list[str]:
    """Liest PR-Pfade NUL-getrennt, damit Sonderzeichen nicht durch Git-Quoting verschwinden."""
    output = subprocess.check_output(
        ["git", "diff", "--name-only", "-z", "--diff-filter=ACMR", base, "HEAD", "--", *SOURCE_DIRS],
        cwd=root,
    )
    return [path for path in output.decode("utf-8").split("\0") if path.endswith(".java")]


def main() -> int:
    if len(sys.argv) != 2 or not sys.argv[1]:
        print("Basis-SHA fehlt", file=sys.stderr)
        return 2
    root = os.getcwd()
    print(format_pattern(root, changed_java_paths(sys.argv[1], root)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
