"""Dependency-free contract checks for the on-device translation graphs (scripts/build-marian-graphs.py)."""
import importlib.util
import json
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("quantize", Path(__file__).with_name("quantize-ocr-model.py"))
q = importlib.util.module_from_spec(spec)
spec.loader.exec_module(q)

GRAPHS = Path(__file__).resolve().parents[1] / "app/src/translation/assets/translation/graphs"
EXTERNAL = 1  # TensorProto.DataLocation.EXTERNAL


def _graph(path: Path):
    graph = next(v for f, w, v, _ in q.parse_fields(path.read_bytes()) if f == 7)
    fields = q.parse_fields(graph)
    external, inline = {}, []
    for f, w, v, _ in fields:
        if f != 5:
            continue
        name, dims, location, has_data = "", [], 0, False
        for tf, tw, tv, _ in q.parse_fields(v):
            if tf == 8:
                name = tv.decode()
            elif tf == 1 and tw == 0:
                dims.append(tv)
            elif tf == 1 and tw == 2:  # packed dims
                pos = 0
                while pos < len(tv):
                    d, pos = q.read_varint(tv, pos)
                    dims.append(d)
            elif tf == 14:
                location = tv
            elif tf in (4, 5, 6, 7, 9, 10, 11):
                has_data = True
        if location == EXTERNAL:
            external[name] = (dims, has_data)
        else:
            inline.append(name)
    names = lambda field: [next(tv.decode() for tf, _, tv, _ in q.parse_fields(v) if tf == 1) for f, _, v, _ in fields if f == field]
    return external, inline, names(11), names(12)


class MarianGraphContractTest(unittest.TestCase):
    def test_every_app_supplied_initializer_is_listed_with_its_shape_and_holds_no_weights(self):
        for arch in ("base-memory", "tiny"):
            manifest = json.loads((GRAPHS / arch / "initializers.json").read_text())
            for graph in ("encoder", "decoder"):
                external, inline, _, _ = _graph(GRAPHS / arch / f"{graph}.onnx")
                listed = {e["name"]: e for e in manifest["graphs"][graph]}
                self.assertEqual(set(listed), set(external), f"{arch}/{graph}")
                for name, (dims, has_data) in external.items():
                    self.assertEqual(listed[name]["shape"], dims, name)
                    self.assertFalse(has_data, f"{name} carries bytes")
                self.assertLess((GRAPHS / arch / f"{graph}.onnx").stat().st_size, 64 * 1024)
                kinds = {e["kind"] for e in listed.values()}
                self.assertLessEqual(kinds, {"positions", "int8_weight", "activation_scale", "weight_scale", "float"})

    def test_graph_interfaces_match_what_the_app_feeds(self):
        for arch, depth in (("base-memory", 4), ("tiny", 2)):
            _, _, inputs, outputs = _graph(GRAPHS / arch / "encoder.onnx")
            self.assertEqual(["emb", "mask"], inputs)
            self.assertEqual([f"enc_{n}{l}" for l in range(1, depth + 1) for n in "kv"], outputs)
            _, _, inputs, outputs = _graph(GRAPHS / arch / "decoder.onnx")
            self.assertEqual(["emb", "pos", "state", "mask"] + [f"enc_{n}{l}" for l in range(1, depth + 1) for n in "kv"] + ["wsel", "bsel", "sel"], inputs)
            self.assertEqual(["next", "state_out"], outputs)


if __name__ == "__main__":
    unittest.main()
