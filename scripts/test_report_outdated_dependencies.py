"""Offline checks for scripts/report-outdated-dependencies.py."""
import importlib.util
import tomllib
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "report-outdated-dependencies.py"
spec = importlib.util.spec_from_file_location("report_outdated_dependencies", SCRIPT)
outdated = importlib.util.module_from_spec(spec)
spec.loader.exec_module(outdated)


def metadata(*versions):
    return "<versions>" + "".join(f"<version>{v}</version>" for v in versions) + "</versions>"


class VersionTest(unittest.TestCase):
    def test_picks_the_newest_stable_version_numerically(self):
        self.assertEqual("9.10.0", outdated.newest_stable(
            metadata("9.10.0", "9.9.1", "9.11.0-alpha01", "10.0.0-RC2", "9.11-SNAPSHOT")))

    def test_fails_instead_of_guessing(self):
        with self.assertRaises(ValueError):
            outdated.newest_stable(metadata("1.0-beta1"))
        with self.assertRaises(ValueError):
            outdated.newest_stable("<html>rate limited</html>")

    def test_looks_in_central_when_google_does_not_have_it(self):
        asked = []

        def get(url):
            asked.append(url)
            return None if url.startswith(outdated.GOOGLE) else metadata("3.5.4")

        self.assertEqual("3.5.4", outdated.latest("com.google.zxing:core", get))
        self.assertEqual(f"{outdated.CENTRAL}/com/google/zxing/core/maven-metadata.xml", asked[-1])
        with self.assertRaises(RuntimeError):
            outdated.latest("com.google.zxing:core", lambda url: None)


class CatalogTest(unittest.TestCase):
    def test_reads_every_pin_in_the_real_catalog(self):
        catalog = tomllib.loads((outdated.ROOT / "gradle/libs.versions.toml").read_text())
        pins = outdated.pinned(catalog)
        self.assertEqual(sorted(catalog["versions"].values()), sorted(pins.values()))
        self.assertIn("com.android.application:com.android.application.gradle.plugin", pins)
        self.assertLessEqual(outdated.FOLLOWS.keys(), pins.keys())
        for name in pins.keys() - outdated.FOLLOWS.keys():
            outdated.key(pins[name])

    def test_reads_the_real_wrapper(self):
        outdated.key(outdated.wrapper_version((outdated.ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text()))


class ReportTest(unittest.TestCase):
    def test_lists_only_what_is_behind(self):
        text = outdated.report([("a:b", "1.9.0", "1.10.0"), ("c:d", "2.0", "2.0"), ("e:f", "3.1", "3.0")])
        self.assertIn("| `a:b` | 1.9.0 | 1.10.0 |", text)
        self.assertNotIn("c:d", text)
        self.assertNotIn("e:f", text)

    def test_is_empty_when_everything_is_current(self):
        self.assertEqual("", outdated.report([("a:b", "1.0", "1.0")]))


if __name__ == "__main__":
    unittest.main()
