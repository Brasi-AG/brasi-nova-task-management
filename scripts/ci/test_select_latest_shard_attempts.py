#!/usr/bin/env python3
"""Tests fuer scripts/ci/select-latest-shard-attempts.py (nur Standardbibliothek).

Aufruf im Repository-Wurzelverzeichnis:
  python3 -m unittest discover -s scripts/ci -p 'test_*.py'

Das Skript wird per Subprozess gegen ein temporaeres Quellverzeichnis aufgerufen. Jedes
Artefakt enthaelt eine Markerdatei mit seinem eigenen Namen, damit nach dem Verschieben
erkennbar bleibt, welcher Versuch in welchem Shard-Verzeichnis gelandet ist.
"""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("select-latest-shard-attempts.py")
MARKER = "marker.txt"


class SelectLatestShardAttemptsTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.root = Path(self._tmp.name)
        self.source = self.root / "it-reports-all"
        self.target = self.root / "it-reports"

    def add_artifact(self, name: str) -> None:
        directory = self.source / name
        directory.mkdir(parents=True)
        (directory / MARKER).write_text(name, encoding="utf-8")

    def run_script(self) -> subprocess.CompletedProcess:
        return subprocess.run(
            [sys.executable, str(SCRIPT), "--source", str(self.source), "--target", str(self.target)],
            capture_output=True, text=True, check=False,
        )

    def selected(self) -> dict[str, str]:
        """Zielverzeichnis -> Name des Artefakts, aus dem es stammt."""
        return {
            directory.name: (directory / MARKER).read_text(encoding="utf-8")
            for directory in sorted(self.target.iterdir())
        }

    def test_partial_rerun_of_one_shard_like_pr_68(self) -> None:
        # Nachbau PR #68: nur Shard 2 lief neu (Versuch 2), die uebrigen haben nur Versuch 1.
        for shard in (1, 2, 3, 4):
            self.add_artifact(f"failsafe-reports-shard-{shard}-attempt-1")
        self.add_artifact("failsafe-reports-shard-2-attempt-2")

        result = self.run_script()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.selected(), {
            "failsafe-reports-shard-1": "failsafe-reports-shard-1-attempt-1",
            "failsafe-reports-shard-2": "failsafe-reports-shard-2-attempt-2",
            "failsafe-reports-shard-3": "failsafe-reports-shard-3-attempt-1",
            "failsafe-reports-shard-4": "failsafe-reports-shard-4-attempt-1",
        })
        self.assertIn("Shard 2: Versuch 2", result.stdout)
        self.assertIn("Shard 1: Versuch 1", result.stdout)

    def test_attempt_ten_beats_nine_numerically(self) -> None:
        for attempt in (2, 9, 10):
            self.add_artifact(f"failsafe-reports-shard-1-attempt-{attempt}")

        result = self.run_script()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.selected(), {
            "failsafe-reports-shard-1": "failsafe-reports-shard-1-attempt-10",
        })

    def test_all_shards_rerun(self) -> None:
        for shard in (1, 2, 3):
            self.add_artifact(f"failsafe-reports-shard-{shard}-attempt-1")
            self.add_artifact(f"failsafe-reports-shard-{shard}-attempt-2")

        result = self.run_script()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.selected(), {
            f"failsafe-reports-shard-{shard}": f"failsafe-reports-shard-{shard}-attempt-2"
            for shard in (1, 2, 3)
        })

    def test_mixed_with_shard_that_never_reran(self) -> None:
        # Shard 1: Versuch 1 bis 3, Shard 2: nur Versuch 1 (nie neu gelaufen), Shard 3: Versuch 1 und 2.
        for attempt in (1, 2, 3):
            self.add_artifact(f"failsafe-reports-shard-1-attempt-{attempt}")
        self.add_artifact("failsafe-reports-shard-2-attempt-1")
        for attempt in (1, 2):
            self.add_artifact(f"failsafe-reports-shard-3-attempt-{attempt}")

        result = self.run_script()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.selected(), {
            "failsafe-reports-shard-1": "failsafe-reports-shard-1-attempt-3",
            "failsafe-reports-shard-2": "failsafe-reports-shard-2-attempt-1",
            "failsafe-reports-shard-3": "failsafe-reports-shard-3-attempt-2",
        })

    def test_shard_numbers_with_several_digits_stay_separate(self) -> None:
        self.add_artifact("failsafe-reports-shard-1-attempt-2")
        self.add_artifact("failsafe-reports-shard-11-attempt-1")

        result = self.run_script()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.selected(), {
            "failsafe-reports-shard-1": "failsafe-reports-shard-1-attempt-2",
            "failsafe-reports-shard-11": "failsafe-reports-shard-11-attempt-1",
        })

    def test_unexpected_name_fails_without_moving_anything(self) -> None:
        self.add_artifact("failsafe-reports-shard-1-attempt-1")
        self.add_artifact("failsafe-reports-shard-2")

        result = self.run_script()

        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("::error::", result.stdout)
        self.assertIn("failsafe-reports-shard-2", result.stdout)
        self.assertTrue((self.source / "failsafe-reports-shard-1-attempt-1").is_dir())
        self.assertFalse(self.target.exists() and any(self.target.iterdir()))

    def test_name_with_non_numeric_attempt_fails(self) -> None:
        self.add_artifact("failsafe-reports-shard-1-attempt-x")

        result = self.run_script()

        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("::error::", result.stdout)

    def test_empty_source_gives_empty_target(self) -> None:
        self.source.mkdir()

        result = self.run_script()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertTrue(self.target.is_dir())
        self.assertEqual(list(self.target.iterdir()), [])

    def test_missing_source_gives_empty_target(self) -> None:
        result = self.run_script()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertTrue(self.target.is_dir())
        self.assertEqual(list(self.target.iterdir()), [])

    def test_unrelated_entries_are_ignored(self) -> None:
        self.add_artifact("failsafe-reports-shard-1-attempt-1")
        (self.source / "andere-datei.txt").write_text("x", encoding="utf-8")
        (self.source / "anderes-verzeichnis").mkdir()

        result = self.run_script()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(list(self.selected()), ["failsafe-reports-shard-1"])


if __name__ == "__main__":
    unittest.main()
