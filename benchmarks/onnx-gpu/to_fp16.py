import sys, onnx
from onnxruntime.transformers.float16 import convert_float_to_float16
m = onnx.load(sys.argv[1])
m16 = convert_float_to_float16(m, keep_io_types=True, op_block_list=["Cast", "Range", "CumSum", "Shape", "Gather", "Equal", "Where", "Expand", "ConstantOfShape", "Unsqueeze", "Concat", "Slice", "Reshape"])
del m16.graph.value_info[:]
onnx.save(m16, sys.argv[2])
print(sys.argv[2])
