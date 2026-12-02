"""INT8 dynamic-quantized graph -> FP32 graph with the dequantized weights (timing/parity stand-in)."""
import sys, collections, numpy as np, onnx
from onnx import numpy_helper, helper
src, dst = sys.argv[1], sys.argv[2]
m = onnx.load(src)
g = m.graph
inits = {i.name: i for i in g.initializer}
arr = lambda n: numpy_helper.to_array(inits[n])
prod = {o: n for n in g.node for o in n.output}
cons = collections.defaultdict(list)
for n in g.node:
    for i in n.input: cons[i].append(n)
remove, add, new_inits = set(), [], {}
for M in [n for n in g.node if n.op_type == "MatMulInteger"]:
    D = prod[M.input[0]]; assert D.op_type == "DynamicQuantizeLinear"
    x = D.input[0]
    (C,) = cons[M.output[0]]; assert C.op_type == "Cast"
    (P,) = cons[C.output[0]]; assert P.op_type == "Mul"
    S = [i for i in P.input if i != C.output[0]][0]
    SM = prod[S]; assert SM.op_type == "Mul"
    b_scale = [i for i in SM.input if i != D.output[1]][0]
    W = (arr(M.input[1]).astype(np.float32) - arr(M.input[3]).astype(np.float32)) * arr(b_scale).astype(np.float32)
    wname = M.input[1] + "_dequantized"
    new_inits[wname] = numpy_helper.from_array(W.astype(np.float32), wname)
    add.append((M, helper.make_node("MatMul", [x, wname], [P.output[0]], name=M.name + "_fp32")))
    remove.update(id(n) for n in (M, C, P, SM))
for G in [n for n in g.node if n.op_type == "Gather" and n.input[0] in inits and arr(n.input[0]).dtype.kind in "iu"]:
    (DQ,) = cons[G.output[0]]; assert DQ.op_type == "DequantizeLinear"
    W = (arr(G.input[0]).astype(np.float32) - arr(DQ.input[2]).astype(np.float32)) * arr(DQ.input[1]).astype(np.float32)
    wname = G.input[0] + "_dequantized"
    new_inits[wname] = numpy_helper.from_array(W.astype(np.float32), wname)
    add.append((G, helper.make_node("Gather", [wname, G.input[1]], [DQ.output[0]], name=G.name + "_fp32", **{a.name: helper.get_attribute_value(a) for a in G.attribute})))
    remove.update(id(n) for n in (G, DQ))
anchor = {id(a): b for a, b in add}
nodes = []
for n in g.node:
    if id(n) in anchor: nodes.append(anchor[id(n)])
    elif id(n) not in remove: nodes.append(n)
# drop DynamicQuantizeLinear nodes nobody reads any more
used = {i for n in nodes for i in n.input} | {o.name for o in g.output}
nodes = [n for n in nodes if not (n.op_type == "DynamicQuantizeLinear" and not any(o in used for o in n.output))]
del g.node[:]; g.node.extend(nodes)
used = {i for n in g.node for i in n.input} | {o.name for o in g.output}
keep = [i for i in g.initializer if i.name in used] + [v for k, v in new_inits.items() if k in used]
del g.initializer[:]; g.initializer.extend(keep)
onnx.checker.check_model(m, full_check=False)
onnx.save(m, dst)
print(dst, "nodes", len(g.node), "MMI left", sum(n.op_type == "MatMulInteger" for n in g.node), "DQL left", sum(n.op_type == "DynamicQuantizeLinear" for n in g.node))
