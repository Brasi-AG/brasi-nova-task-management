#!/usr/bin/env python3
"""Waehlt je Shard das Failsafe-Artefakt des hoechsten Versuchs aus.

Nach einem Rerun liegen im Quellverzeichnis mehrere Artefakte desselben Shards, benannt
failsafe-reports-shard-<n>-attempt-<m>. Ausgewertet wird je Shard nur der hoechste Versuch
(numerisch verglichen, 10 ist groesser als 9). Shards, die im juengsten Versuch nicht neu
liefen, behalten ihr letztes vorhandenes Artefakt. Das gewaehlte Artefakt wird nach
<ziel>/failsafe-reports-shard-<n> verschoben; aeltere Versuche bleiben im Quellverzeichnis
liegen und werden nicht ausgewertet.

Ein Verzeichnis mit dem Praefix failsafe-reports-shard-, das nicht dem Namensschema
entspricht, ist ein Fehler (::error:: und Exit 1), ohne dass etwas verschoben wird. Fehlt das
Quellverzeichnis oder enthaelt es keine Artefakte, entsteht ein leeres Zielverzeichnis; das
spaetere Ergebnis-Gate scheitert dann an den fehlenden Berichten.

Aufruf:
  select-latest-shard-attempts.py --source <artefaktverzeichnis> --target <zielverzeichnis>
"""

import argparse
import re
import shutil
import sys
from pathlib import Path

_PREFIX = "failsafe-reports-shard-"
_NAME = re.compile(r"failsafe-reports-shard-([0-9]+)-attempt-([0-9]+)")


def select_latest_attempts(source: Path) -> dict[str, tuple[int, str]]:
    """Ermittelt je Shard den hoechsten Versuch als (Versuch, Verzeichnisname).

    Wirft ValueError mit dem Verzeichnisnamen, wenn ein Name nicht dem Schema entspricht.
    """
    latest: dict[str, tuple[int, str]] = {}
    if not source.is_dir():
        return latest
    for directory in sorted(source.iterdir()):
        if not directory.is_dir() or not directory.name.startswith(_PREFIX):
            continue
        match = _NAME.fullmatch(directory.name)
        if match is None:
            raise ValueError(directory.name)
        shard, attempt = match.group(1), int(match.group(2))
        if shard not in latest or attempt > latest[shard][0]:
            latest[shard] = (attempt, directory.name)
    return latest


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    parser.add_argument("--source", required=True, type=Path, help="heruntergeladene Artefakte")
    parser.add_argument("--target", required=True, type=Path, help="Zielverzeichnis")
    args = parser.parse_args()

    try:
        latest = select_latest_attempts(args.source)
    except ValueError as error:
        print(f"::error::Unerwarteter Artefaktname '{error}'.")
        return 1

    args.target.mkdir(parents=True, exist_ok=True)
    for shard in sorted(latest, key=int):
        attempt, name = latest[shard]
        print(f"Shard {shard}: Versuch {attempt}")
        shutil.move(str(args.source / name), str(args.target / f"{_PREFIX}{shard}"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
