"""Offline checks for scripts/build-translation-catalog.py: model filtering and the generated Kotlin."""
import importlib.util
import re
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "build-translation-catalog.py"
spec = importlib.util.spec_from_file_location("build_translation_catalog", SCRIPT)
catalog = importlib.util.module_from_spec(spec)
spec.loader.exec_module(catalog)

BASE_MEMORY = dict(catalog.EXPECTED, **{"dim-emb": "384", "transformer-heads": "8", "enc-depth": "6",
                                         "dec-depth": "4", "transformer-dim-ffn": "1536"})


class ArchitectureTest(unittest.TestCase):
    def test_accepts_only_models_the_bundled_graphs_run(self):
        self.assertEqual("base-memory", catalog.architecture(BASE_MEMORY)[0])
        tiny = dict(BASE_MEMORY, **{"dim-emb": "256", "dec-depth": "2"})
        self.assertEqual("tiny", catalog.architecture(tiny)[0])
        self.assertIsNone(catalog.architecture(dict(BASE_MEMORY, **{"dim-emb": "512"}))[0])
        missing = {k: v for k, v in BASE_MEMORY.items() if k != "transformer-decoder-ffn-depth"}
        self.assertIsNone(catalog.architecture(missing)[0])

    def test_architectures_have_bundled_graphs(self):
        graphs = catalog.ROOT / "app/src/main/assets/translation/graphs"
        for name in catalog.ARCHITECTURES.values():
            self.assertTrue((graphs / name / "encoder.onnx").is_file(), name)

    def test_versions_compare_numerically(self):
        self.assertGreater(catalog.version_key("3.10"), catalog.version_key("3.9"))


class GeneratedKotlinTest(unittest.TestCase):
    def test_lists_each_file_with_its_pin_and_explains_what_is_missing(self):
        entries = [(name, 10, "a" * 64, f"main-workspace/translations-models/{name}", f"{name}.deen") for name in ("model.bin", "vocab.spm", "lex.bin")]
        text = catalog.kotlin([("de", "en", "base-memory", "3.0", entries)], ["ga-en: Mozilla has no model"])
        self.assertIn('CatalogDirection("de", "en", "base-memory", "3.0", listOf(', text)
        self.assertEqual(3, len(re.findall(r'CatalogFile\("[a-z.]+", 10, "a{64}"', text)))
        self.assertIn("//   ga-en: Mozilla has no model", text)

    def test_committed_catalog_is_well_formed(self):
        text = catalog.OUT.read_text()
        directions = re.findall(r'CatalogDirection\("([a-z]+)", "([a-z]+)", "(base-memory|tiny)", "([\d.]+)"', text)
        files = re.findall(r'CatalogFile\("(model\.bin|vocab\.spm|lex\.bin)", (\d+), "([0-9a-f]{64})", "(main-workspace/translations-models/[^"]+)", "([^"]+)"\)', text)
        self.assertGreaterEqual(len(directions), 60)
        self.assertEqual(3 * len(directions), len(files))
        for source, target, _, _ in directions:
            self.assertTrue((source == "en") != (target == "en"), f"{source}-{target}")
        self.assertTrue(all(not location.endswith(".zst") for _, _, _, location, _ in files))
        self.assertEqual(len(files), len({upstream for *_, upstream in files}))


if __name__ == "__main__":
    unittest.main()
