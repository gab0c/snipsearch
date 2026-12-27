"""Dependency-free regression checks for the bundled ONNX OCR graphs."""
import importlib.util
import json
from pathlib import Path
import re
import unittest

spec = importlib.util.spec_from_file_location("quantize", Path(__file__).with_name("quantize-ocr-model.py"))
q = importlib.util.module_from_spec(spec)
spec.loader.exec_module(q)

OCR_ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/ocr"
TINY = "PP-OCRv6_tiny_rec_infer.onnx"
SCRIPT_READERS = re.findall(
    r'"([\w.-]+\.onnx)", "([\w.-]+\.txt)"',
    (OCR_ASSETS.parents[1] / "kotlin/com/snipsearch/extraction/ocr/ScriptReader.kt").read_text(encoding="utf-8"),
)
RECOGNIZERS = (TINY, *(model for model, _ in SCRIPT_READERS))


def _parse_graph(model_path: Path):
    graph = next(v for f, w, v, _ in q.parse_fields(model_path.read_bytes()) if f == 7)
    fields = q.parse_fields(graph)
    nodes = [q.decode_node(v) for f, w, v, _ in fields if f == 1]
    outputs = [v for f, w, v, _ in fields if f == 12]
    value_infos = [v for f, w, v, _ in fields if f == 13]
    return nodes, outputs, value_infos


class BundledOcrModelContractTest(unittest.TestCase):
    def test_bundled_graph_exports_only_compact_float_confidence_and_int64_tokens(self):
        for recognizer in RECOGNIZERS:
            with self.subTest(recognizer):
                self._check_compact_outputs(recognizer)

    def _check_compact_outputs(self, recognizer):
        nodes, outputs, _ = _parse_graph(OCR_ASSETS / recognizer)
        # Tiny also reports each step's writing system.
        self.assertEqual(3 if recognizer == TINY else 2, len(outputs))
        types = []
        for output in outputs[:2]:
            typ = next(v for f, w, v, _ in q.parse_fields(output) if f == 2)
            tensor = next(v for f, w, v, _ in q.parse_fields(typ) if f == 1)
            fields = q.parse_fields(tensor)
            types.append(next(v for f, w, v, _ in fields if f == 1))
            shape = next(v for f, w, v, _ in fields if f == 2)
            self.assertEqual(2, sum(f == 1 for f, w, v, _ in q.parse_fields(shape)))
        self.assertEqual([q.TENSOR_FLOAT, q.TENSOR_INT64], types)
        ops = {n[1] for n in nodes}
        self.assertIn("Softmax", ops)
        self.assertIn("ArgMax", ops)
        self.assertIn("DynamicQuantizeLinear", ops)
        self.assertIn("MatMulInteger", ops)
        reducer = next(n for n in nodes if n[1] == "ReduceMax")
        # ReduceMax uses an axes attribute before opset 18 (the bundled graph is 13).
        self.assertEqual(1, len(reducer[2]))
        self.assertTrue(any(q.attr_name_and_info(a)[0] == "axes" for a in reducer[4]))

    def test_bundled_models_have_clean_optimized_topology(self):
        det_nodes, _, det_vis = _parse_graph(OCR_ASSETS / "PP-OCRv6_tiny_det_infer.onnx")
        self.assertEqual(0, len(det_vis))
        graphs = [det_nodes]
        # The PP-OCRv6 Small graphs keep a BatchNormalization after each residual Add, which no Conv can absorb.
        for recognizer in (name for name in RECOGNIZERS if "v6_small" not in name):
            rec_nodes, _, rec_vis = _parse_graph(OCR_ASSETS / recognizer)
            self.assertEqual(0, len(rec_vis))
            graphs.append(rec_nodes)

        for nodes in graphs:
            ops = [n[1] for n in nodes]
            self.assertNotIn("Identity", ops)
            self.assertNotIn("Constant", ops)
            self.assertNotIn("BatchNormalization", ops)
            for _, op, ins, _, attrs in nodes:
                # Opset 13 signatures: ranges and axes are inputs, BatchNormalization has no `spatial`.
                if op in ("Slice", "Squeeze", "Unsqueeze"):
                    self.assertFalse({"starts", "ends", "axes"} & {q.attr_name_and_info(a)[0] for a in attrs}, op)
            # No adjacent inverse Transpose pairs remain.
            producers = {out: n for n in nodes for out in n[3]}
            for _, op, ins, _, attrs in nodes:
                if op != "Transpose" or len(ins) != 1:
                    continue
                prev = producers.get(ins[0])
                if prev is None or prev[1] != "Transpose":
                    continue
                p2 = next((q.attr_name_and_info(a)[2] for a in attrs if q.attr_name_and_info(a)[0] == "perm"), [])
                p1 = next((q.attr_name_and_info(a)[2] for a in prev[4] if q.attr_name_and_info(a)[0] == "perm"), [])
                self.assertFalse(p1 and len(p1) == len(p2) and [p1[k] for k in p2] == list(range(len(p1))))

        conv_transposes = [n for n in det_nodes if n[1] == "ConvTranspose"]
        self.assertTrue(conv_transposes)
        self.assertTrue(all(len(n[2]) == 3 for n in conv_transposes))


class OpsetUpgradeTest(unittest.TestCase):
    def test_opset_7_slice_and_batch_normalization_become_opset_13(self):
        nodes = [
            q.make_node("Slice", ["x"], ["y"], [q.make_ints_attr("axes", [0]), q.make_ints_attr("starts", [2]), q.make_ints_attr("ends", [3])], name="s"),
            q.make_node("BatchNormalization", ["y", "g", "b", "m", "v"], ["z"], [q.make_int_attr("spatial", 1), q.make_float_attr("epsilon", 1e-5)], name="bn"),
            q.make_node("Squeeze", ["z"], ["w"], [q.make_ints_attr("axes", [2])], name="sq"),
        ]
        upgraded, inits = q.upgrade_to_opset_13(nodes, [])
        decoded = [q.decode_node(n) for n in upgraded]
        values = {q.decode_tensor_raw(t)[0]: q.decode_int64_list(q.decode_tensor_raw(t)[3]) for t in inits}
        _, op, ins, _, attrs = decoded[0]
        self.assertEqual("Slice", op)
        self.assertEqual([[2], [3], [0]], [values[n] for n in ins[1:]])
        self.assertEqual([], attrs)
        self.assertEqual(["epsilon"], [q.attr_name_and_info(a)[0] for a in decoded[1][4]])
        self.assertEqual([2], values[decoded[2][2][1]])

    def test_batch_normalization_with_per_activation_statistics_is_refused(self):
        node = q.make_node("BatchNormalization", ["y", "g", "b", "m", "v"], ["z"], [q.make_int_attr("spatial", 0)], name="bn")
        with self.assertRaises(ValueError):
            q.upgrade_to_opset_13([node], [])


class FoldAffineTest(unittest.TestCase):
    def setUp(self):
        self.inits = {
            "w1": ([2, 1, 1, 1], q.TENSOR_FLOAT, q.pack_float32_le([1.0, 2.0])),
            "b1": ([2], q.TENSOR_FLOAT, q.pack_float32_le([0.5, -0.5])),
            "w2": ([1, 2, 1, 1], q.TENSOR_FLOAT, q.pack_float32_le([3.0, 4.0])),
            "s1": ([1], q.TENSOR_FLOAT, q.pack_float32_le([2.0])), "o1": ([1], q.TENSOR_FLOAT, q.pack_float32_le([0.25])),
            "s2": ([1], q.TENSOR_FLOAT, q.pack_float32_le([4.0])), "o2": ([1], q.TENSOR_FLOAT, q.pack_float32_le([2.0])),
        }
        # Conv, scale and offset; HardSigmoid; scale and offset; Conv, as in a PP-LCNetV3 block.
        self.nodes = [
            ["", "Conv", ["x", "w1", "b1"], ["c1"], []], ["", "Mul", ["s1", "c1"], ["m1"], []], ["", "Add", ["m1", "o1"], ["a1"], []],
            ["", "HardSigmoid", ["a1"], ["h"], []],
            ["", "Mul", ["s2", "h"], ["m2"], []], ["", "Add", ["m2", "o2"], ["a2"], []], ["", "Conv", ["a2", "w2"], ["y"], []],
        ]

    def values(self, name):
        return q.decode_float_list(self.inits[name][2])

    def test_scales_and_offsets_move_into_the_convolutions(self):
        folded = q.fold_scalar_affine(self.nodes, self.inits, ["y"])
        self.assertEqual(["Conv", "HardSigmoid", "Add", "Conv"], [n[1] for n in folded])
        self.assertEqual(["x", "h", "h"], [folded[0][2][0], folded[1][3][0], folded[2][2][0]])
        self.assertEqual([2.0, 4.0], self.values("w1"))
        self.assertEqual([1.25, -0.75], self.values("b1"))  # 2 * bias + 0.25
        self.assertEqual([12.0, 16.0], self.values("w2"))
        self.assertEqual([0.5], self.values(folded[2][2][1]))  # The offset stays before the padded Conv, unscaled.

    def test_a_result_used_twice_is_left_alone(self):
        self.nodes.append(["", "Relu", ["c1"], ["z"], []])
        folded = q.fold_scalar_affine(self.nodes, self.inits, ["y", "z"])
        self.assertIn("m1", [n[3][0] for n in folded])
        self.assertEqual([1.0, 2.0], self.values("w1"))


class BundledRecognizerTest(unittest.TestCase):
    def test_every_dictionary_matches_its_model(self):
        """One class per dictionary line, plus the CTC blank and a space."""
        self.assertEqual(7, len(SCRIPT_READERS))
        for model, keys in [(TINY, "ppocrv6_tiny_keys.txt"), *SCRIPT_READERS]:
            graph = next(v for f, _, v, _ in q.parse_fields((OCR_ASSETS / model).read_bytes()) if f == 7)
            nodes = [q.decode_node(v) for f, _, v, _ in q.parse_fields(graph) if f == 1]
            shapes = dict(q.decode_tensor_raw(v)[:2] for f, _, v, _ in q.parse_fields(graph) if f == 5)
            classifier = [ins[1] for _, op, ins, _, _ in nodes if op == "MatMulInteger"][-1]
            classes = shapes[classifier][1]
            characters = (OCR_ASSETS / keys).read_text(encoding="utf-8").split("\n")[:-1]
            self.assertEqual(classes, len(characters) + 2, model)

    def test_tiny_reports_scripts_in_the_order_the_app_expects(self):
        probe = json.loads(Path(__file__).with_name("ocr-script-probe.json").read_text(encoding="utf-8"))
        self.assertEqual(
            ["common", "latin", "greek", "cyrillic", "han", "kana", "hangul", "arabic", "hebrew", "devanagari", "thai", "other"],
            probe["scripts"],
        )
        _, outputs, _ = _parse_graph(OCR_ASSETS / TINY)
        self.assertEqual(b"script_probabilities", next(v for f, _, v, _ in q.parse_fields(outputs[2]) if f == 1))


if __name__ == "__main__":
    unittest.main()
