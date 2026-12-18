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
                                         "dec-depth": "4", "transformer-dim-ffn": "1536", "tied-embeddings-all": "true"})


class ArchitectureTest(unittest.TestCase):
    def test_accepts_only_models_the_bundled_graphs_run(self):
        self.assertEqual("base-memory", catalog.architecture(BASE_MEMORY)[0])
        tiny = dict(BASE_MEMORY, **{"dim-emb": "256", "dec-depth": "2"})
        self.assertEqual("tiny", catalog.architecture(tiny)[0])
        self.assertIsNone(catalog.architecture(dict(BASE_MEMORY, **{"dim-emb": "512"}))[0])
        self.assertIsNone(catalog.architecture(dict(BASE_MEMORY, **{"transformer-decoder-ffn-depth": "2"}))[0])

    def test_a_setting_an_older_marian_left_out_counts_as_its_default(self):
        # tr-en was trained with Marian 1.9, whose model.yml has no transformer-decoder-ffn-depth.
        older = {k: v for k, v in BASE_MEMORY.items() if k != "transformer-decoder-ffn-depth"}
        self.assertEqual("base-memory", catalog.architecture(older)[0])

    def test_accepts_one_embedding_per_language_when_the_output_layer_shares_the_targets(self):
        split = dict(BASE_MEMORY, **{"tied-embeddings-all": "false", "tied-embeddings": "true"})
        self.assertEqual("base-memory", catalog.architecture(split)[0])
        untied = dict(BASE_MEMORY, **{"tied-embeddings-all": "false", "tied-embeddings": "false"})
        self.assertIsNone(catalog.architecture(untied)[0])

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
        blocks = re.findall(r'CatalogDirection\("([a-z_]+)", "([a-z_]+)", "(?:base-memory|tiny)", "[\d.]+", listOf\((.*?)\)\),', text, re.S)
        self.assertGreaterEqual(len(blocks), 70)
        self.assertEqual(text.count("CatalogDirection("), len(blocks))
        digests = {}
        for source, target, body in blocks:
            self.assertTrue((source == "en") != (target == "en"), f"{source}-{target}")
            files = re.findall(r'CatalogFile\("([a-z.]+)", (\d+), "([0-9a-f]{64})", "(main-workspace/translations-models/[^"]+)", "([^"]+)"\)', body)
            self.assertIn({name for name, *_ in files}, (set(catalog.SHARED_FILES.values()), set(catalog.SPLIT_FILES.values())), f"{source}-{target}")
            for _, _, digest, location, mirror in files:
                self.assertFalse(location.endswith(".zst"))
                self.assertEqual(digest, digests.setdefault(mirror, digest), f"two files are mirrored as {mirror}")

    def test_a_mirror_name_taken_by_another_file_gets_the_direction(self):
        taken = {}
        self.assertEqual("model.enzh.bin", catalog.mirror_name("en-zh-Hans", "model.enzh.bin", "a" * 64, taken))
        self.assertEqual("en-zh-Hant.model.enzh.bin", catalog.mirror_name("en-zh-Hant", "model.enzh.bin", "b" * 64, taken))
        self.assertEqual("model.enzh.bin", catalog.mirror_name("en-zh-Hant", "model.enzh.bin", "a" * 64, taken))


if __name__ == "__main__":
    unittest.main()
