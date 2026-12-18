#!/usr/bin/env python3
"""Generate the weightless ONNX graphs that run Firefox Translations models on the device.

Firefox Translations ships Marian transformer models with an SSRU decoder, stored as int8 matrices with one
scale per tensor and fixed activation scales (Marian's "intgemm.alphas" format). The app reads that file as
it is and passes every tensor to ONNX Runtime as an external initializer. These graphs hold only the
computation, so one pair of graphs serves every language pair with the same architecture, whatever its
vocabulary size:

  encoder  emb (B,S,D) float, mask (B,S) float  ->  enc_k{l}, enc_v{l} (B,H,S,D/H) for each decoder layer
  decoder  emb (B,1,D), pos (1,) int64, state (L,B,D), mask (B,S), enc_k*/enc_v*,
           wsel (D,K) int8, bsel (K,), sel (K,) int64  ->  next (B,1) int64, state_out (L,B,D)

The caller looks up and scales the token embeddings (the vocabulary-sized matrix stays out of the graphs),
supplies the positional table, and selects the shortlisted output columns `wsel`/`bsel` once per screen;
the decoder returns the greedy choice mapped back to vocabulary ids through `sel`. Each int8 matmul runs as
QuantizeLinear with Marian's activation scale followed by com.microsoft MatMulIntegerToFloat, with
activations shifted to uint8 as intgemm does.

`initializers.json` lists, for each graph, the external initializers the app must supply and where each
comes from, so the app can refuse a model file whose tensors don't match.

usage: build-marian-graphs.py OUT_DIR    (needs the `onnx` and `numpy` packages)
"""
import json
import math
import sys
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto as TP, helper as H, numpy_helper as NH

# Firefox Translations architectures (model.yml): dim-emb, transformer-heads, enc-depth, dec-depth,
# transformer-dim-ffn. "base-memory" covers most pairs, "tiny" the rest.
ARCHITECTURES = {
    "base-memory": dict(dim=384, heads=8, enc_depth=6, dec_depth=4, ffn=1536),
    "tiny": dict(dim=256, heads=8, enc_depth=6, dec_depth=2, ffn=1536),
}
MAX_POSITIONS = 512
OPSET = 17


class Graph:
    def __init__(self, arch):
        self.arch = arch
        self.nodes, self.consts, self.external, self.n = [], {}, {}, 0

    def op(self, op_type, inputs, outputs=None, **attrs):
        if outputs is None:
            self.n += 1
            outputs = [f"{op_type}_{self.n}"]
        self.nodes.append(H.make_node(op_type, inputs, outputs, **attrs))
        return outputs[0] if len(outputs) == 1 else outputs

    def const(self, name, value):
        if name not in self.consts:
            self.consts[name] = NH.from_array(np.asarray(value), name)
        return name

    def ints(self, *values):
        return self.const("i64_" + "_".join(str(v).replace("-", "m") for v in values), np.array(values, np.int64))

    def ext(self, name, dtype, shape, kind, source=None):
        """An initializer whose bytes the app supplies at load time."""
        if name not in self.external:
            t = TP(name=name, data_type=dtype, dims=shape)
            t.data_location = TP.EXTERNAL
            entry = t.external_data.add()
            entry.key, entry.value = "location", "supplied-by-app"
            self.external[name] = (t, {"name": name, "kind": kind, "source": source or name, "shape": list(shape)})
        return name

    def linear(self, x, weight, rows, cols, bias=None):
        w = self.ext(weight, TP.INT8, [rows, cols], "int8_weight")
        a_scale = self.ext(weight + ".a_scale", TP.FLOAT, [], "activation_scale", weight)
        w_scale = self.ext(weight + ".w_scale", TP.FLOAT, [], "weight_scale", weight)
        zp = self.const("zp_u8", np.uint8(128))
        xq = self.op("QuantizeLinear", [x, a_scale, zp])
        ins = [xq, w, a_scale, w_scale, zp, self.const("zp_s8", np.int8(0))]
        if bias:
            ins.append(self.ext(bias, TP.FLOAT, [cols], "float"))
        return self.op("MatMulIntegerToFloat", ins, domain="com.microsoft")

    def layer_norm(self, x, prefix):
        d = self.arch["dim"]
        scale = self.ext(prefix + "_ln_scale", TP.FLOAT, [d], "float")
        bias = self.ext(prefix + "_ln_bias", TP.FLOAT, [d], "float")
        return self.op("LayerNormalization", [x, scale, bias], axis=-1, epsilon=1e-6)

    def split_heads(self, x, batch):  # (B,T,D) -> (B,H,T,dk)
        h = self.arch["heads"]
        shape = self.op("Concat", [batch, self.ints(-1, h, self.arch["dim"] // h)], axis=0)
        return self.op("Transpose", [self.op("Reshape", [x, shape])], perm=[0, 2, 1, 3])

    def merge_heads(self, x, batch):  # (B,H,T,dk) -> (B,T,D)
        shape = self.op("Concat", [batch, self.ints(-1, self.arch["dim"])], axis=0)
        return self.op("Reshape", [self.op("Transpose", [x], perm=[0, 2, 1, 3]), shape])

    def attention(self, q, k, v, additive_mask):
        dk = self.arch["dim"] // self.arch["heads"]
        scores = self.op("MatMul", [q, self.op("Transpose", [k], perm=[0, 1, 3, 2])])
        scores = self.op("Mul", [scores, self.const("inv_sqrt_dk", np.float32(1 / math.sqrt(dk)))])
        scores = self.op("Add", [scores, additive_mask])
        return self.op("MatMul", [self.op("Softmax", [scores], axis=-1), v])

    def ffn(self, x, prefix):
        d, f = self.arch["dim"], self.arch["ffn"]
        h = self.op("Relu", [self.linear(x, prefix + "_W1", d, f, prefix + "_b1")])
        return self.layer_norm(self.op("Add", [x, self.linear(h, prefix + "_W2", f, d, prefix + "_b2")]), prefix + "_ffn")

    def additive_mask(self):  # (B,S) of 1/0 -> (B,1,1,S) of 0/-1e9
        one = self.const("one", np.float32(1))
        m = self.op("Mul", [self.op("Sub", [one, "mask"]), self.const("neg_big", np.float32(-1e9))])
        return self.op("Unsqueeze", [m, self.ints(1, 2)])

    def batch_dim(self, x):
        return self.op("Slice", [self.op("Shape", [x]), self.ints(0), self.ints(1)])

    def model(self, inputs, outputs):
        initializers = list(self.consts.values()) + [t for t, _ in self.external.values()]
        graph = H.make_graph(self.nodes, "marian", inputs, outputs, initializers)
        m = H.make_model(graph, opset_imports=[H.make_opsetid("", OPSET), H.make_opsetid("com.microsoft", 1)],
                         producer_name="snipsearch build-marian-graphs")
        m.ir_version = 8
        return m, [info for _, info in self.external.values()]


def encoder(arch):
    g = Graph(arch)
    d, h = arch["dim"], arch["heads"]
    batch = g.batch_dim("emb")
    length = g.op("Slice", [g.op("Shape", ["emb"]), g.ints(1), g.ints(2)])
    pe = g.ext("pe", TP.FLOAT, [MAX_POSITIONS, d], "positions")
    x = g.op("Add", ["emb", g.op("Slice", [pe, g.ints(0), length])])
    mask = g.additive_mask()
    for layer in range(1, arch["enc_depth"] + 1):
        p = f"encoder_l{layer}_self"
        q, k, v = (g.split_heads(g.linear(x, f"{p}_W{n}", d, d, f"{p}_b{n}"), batch) for n in "qkv")
        o = g.linear(g.merge_heads(g.attention(q, k, v, mask), batch), f"{p}_Wo", d, d, f"{p}_bo")
        x = g.layer_norm(g.op("Add", [x, o]), f"{p}_Wo")
        x = g.ffn(x, f"encoder_l{layer}_ffn")
    outputs = []
    for layer in range(1, arch["dec_depth"] + 1):
        p = f"decoder_l{layer}_context"
        for n in "kv":
            g.op("Identity", [g.split_heads(g.linear(x, f"{p}_W{n}", d, d, f"{p}_b{n}"), batch)], [f"enc_{n}{layer}"])
            outputs.append(H.make_tensor_value_info(f"enc_{n}{layer}", TP.FLOAT, ["B", h, "S", d // h]))
    inputs = [H.make_tensor_value_info("emb", TP.FLOAT, ["B", "S", d]), H.make_tensor_value_info("mask", TP.FLOAT, ["B", "S"])]
    return g.model(inputs, outputs)


def decoder(arch):
    g = Graph(arch)
    d, h, depth = arch["dim"], arch["heads"], arch["dec_depth"]
    batch = g.batch_dim("emb")
    pe = g.ext("pe", TP.FLOAT, [MAX_POSITIONS, d], "positions")
    x = g.op("Add", ["emb", g.op("Gather", [pe, "pos"])])  # (B,1,D)
    mask = g.additive_mask()
    one = g.const("one", np.float32(1))
    states = []
    for layer in range(1, depth + 1):
        p = f"decoder_l{layer}_rnn"  # SSRU: c = f * c_prev + (1 - f) * W x, f = sigmoid(Wf x + bf); out = relu(c)
        previous = g.op("Unsqueeze", [g.op("Gather", ["state", g.const(f"layer{layer}", np.int64(layer - 1))], axis=0), g.ints(1)])
        f = g.op("Sigmoid", [g.linear(x, f"{p}_Wf", d, d, f"{p}_bf")])
        c = g.op("Add", [g.op("Mul", [f, previous]), g.op("Mul", [g.op("Sub", [one, f]), g.linear(x, f"{p}_W", d, d)])])
        states.append(g.op("Squeeze", [c, g.ints(1)]))
        x = g.layer_norm(g.op("Add", [x, g.op("Relu", [c])]), f"{p}_ffn")
        p = f"decoder_l{layer}_context"
        q = g.split_heads(g.linear(x, f"{p}_Wq", d, d, f"{p}_bq"), batch)
        o = g.linear(g.merge_heads(g.attention(q, f"enc_k{layer}", f"enc_v{layer}", mask), batch), f"{p}_Wo", d, d, f"{p}_bo")
        x = g.layer_norm(g.op("Add", [x, o]), f"{p}_Wo")
        x = g.ffn(x, f"decoder_l{layer}_ffn")
    g.op("Concat", [g.op("Unsqueeze", [s, g.ints(0)]) for s in states], ["state_out"], axis=0)
    # Tied output layer, restricted to the shortlist: logits = x . Wemb[sel]^T + b[sel], then argmax.
    a_scale = g.ext("logit.a_scale", TP.FLOAT, [], "activation_scale", "Wemb")
    w_scale = g.ext("logit.w_scale", TP.FLOAT, [], "weight_scale", "Wemb")
    zp = g.const("zp_u8", np.uint8(128))
    xq = g.op("QuantizeLinear", [g.op("Reshape", [x, g.ints(-1, d)]), a_scale, zp])
    logits = g.op("MatMulIntegerToFloat", [xq, "wsel", a_scale, w_scale, zp, g.const("zp_s8", np.int8(0)), "bsel"], domain="com.microsoft")
    g.op("Gather", ["sel", g.op("ArgMax", [logits], axis=-1, keepdims=1)], ["next"])
    kv = ["B", h, "S", d // h]
    inputs = [
        H.make_tensor_value_info("emb", TP.FLOAT, ["B", 1, d]),
        H.make_tensor_value_info("pos", TP.INT64, [1]),
        H.make_tensor_value_info("state", TP.FLOAT, [depth, "B", d]),
        H.make_tensor_value_info("mask", TP.FLOAT, ["B", "S"]),
    ]
    inputs += [H.make_tensor_value_info(f"enc_{n}{layer}", TP.FLOAT, kv) for layer in range(1, depth + 1) for n in "kv"]
    inputs += [
        H.make_tensor_value_info("wsel", TP.INT8, [d, "K"]),
        H.make_tensor_value_info("bsel", TP.FLOAT, ["K"]),
        H.make_tensor_value_info("sel", TP.INT64, ["K"]),
    ]
    outputs = [H.make_tensor_value_info("next", TP.INT64, ["B", 1]), H.make_tensor_value_info("state_out", TP.FLOAT, [depth, "B", d])]
    return g.model(inputs, outputs)


def check(model):
    """Validate a copy with zero-filled weights; the checker can't follow the app-supplied placeholders."""
    filled = onnx.ModelProto()
    filled.CopyFrom(model)
    for t in filled.graph.initializer:
        if t.data_location == TP.EXTERNAL:
            del t.external_data[:]
            t.data_location = TP.DEFAULT
            t.raw_data = bytes(int(np.prod(t.dims, dtype=np.int64)) * (1 if t.data_type == TP.INT8 else 4))
    onnx.checker.check_model(filled, full_check=True)


def main(out_dir):
    for name, arch in ARCHITECTURES.items():
        target = Path(out_dir) / name
        target.mkdir(parents=True, exist_ok=True)
        manifest = {"format": 1, "architecture": name, **arch, "max_positions": MAX_POSITIONS, "graphs": {}}
        for graph_name, build in (("encoder", encoder), ("decoder", decoder)):
            model, external = build(arch)
            check(model)
            data = model.SerializeToString(deterministic=True)
            (target / f"{graph_name}.onnx").write_bytes(data)
            manifest["graphs"][graph_name] = external
        graphs = manifest.pop("graphs")
        lines = [json.dumps(manifest)[:-1] + ', "graphs": {']
        for i, (graph_name, entries) in enumerate(graphs.items()):
            lines.append(f' "{graph_name}": [')
            lines += ["  " + json.dumps(e) + ("," if j + 1 < len(entries) else "") for j, e in enumerate(entries)]
            lines.append(" ]" + ("," if i + 1 < len(graphs) else ""))
        lines.append("}}")
        (target / "initializers.json").write_text("\n".join(lines) + "\n")
        print(name, {p.name: p.stat().st_size for p in sorted(target.iterdir())})


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
