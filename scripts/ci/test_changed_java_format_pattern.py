"""Regression: Gleichnamige Java-Dateien in anderen Verzeichnissen bleiben ausserhalb von Spotless."""

import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("changed-java-format-pattern.py")
SOURCE = "brasi-nova-task-management-rt/src/main/java"


class ChangedJavaFormatPatternTest(unittest.TestCase):
    def test_only_changed_path_matches_even_with_same_basename(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            paths = [root / SOURCE / package / "Same.java" for package in ("one", "two")]
            for path in paths:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("class Same {}\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], cwd=root, check=True)
            subprocess.run(["git", "-c", "user.name=Proof", "-c", "user.email=proof@example.invalid",
                            "commit", "-q", "-m", "Basis"], cwd=root, check=True)
            base = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
            paths[0].write_text("class Same { int changed; }\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], cwd=root, check=True)
            subprocess.run(["git", "-c", "user.name=Proof", "-c", "user.email=proof@example.invalid",
                            "commit", "-q", "-m", "Änderung"], cwd=root, check=True)

            result = subprocess.run([sys.executable, str(SCRIPT), base], cwd=root,
                                    capture_output=True, text=True, check=True)
            pattern = result.stdout.strip()
            self.assertTrue(re.fullmatch(pattern, str(paths[0])))
            self.assertFalse(re.fullmatch(pattern, str(paths[1])))
            self.assertFalse(re.fullmatch(pattern, str(root / SOURCE / "one" / "TestSame.java")))

    def test_no_java_change_prints_no_pattern(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / "README.md").write_text("Basis\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], cwd=root, check=True)
            subprocess.run(["git", "-c", "user.name=Proof", "-c", "user.email=proof@example.invalid",
                            "commit", "-q", "-m", "Basis"], cwd=root, check=True)
            base = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
            (root / "README.md").write_text("Änderung\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], cwd=root, check=True)
            subprocess.run(["git", "-c", "user.name=Proof", "-c", "user.email=proof@example.invalid",
                            "commit", "-q", "-m", "Änderung"], cwd=root, check=True)
            result = subprocess.run([sys.executable, str(SCRIPT), base], cwd=root,
                                    capture_output=True, text=True, check=True)
            self.assertEqual(result.stdout.strip(), "")


if __name__ == "__main__":
    unittest.main()
