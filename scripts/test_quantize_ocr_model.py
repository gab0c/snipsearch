"""Dependency-free regression checks for the bundled ONNX OCR graphs."""
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("quantize", Path(__file__).with_name("quantize-ocr-model.py"))
q = importlib.util.module_from_spec(spec)
spec.loader.exec_module(q)

OCR_ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/ocr"
RECOGNIZERS = ("PP-OCRv6_tiny_rec_infer.onnx", "cyrillic_PP-OCRv5_mobile_rec_infer.onnx")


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
        self.assertEqual(2, len(outputs))
        types = []
        for output in outputs:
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
        for recognizer in RECOGNIZERS:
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


if __name__ == "__main__":
    unittest.main()
