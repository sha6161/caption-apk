# Store Whisper's token embedding as fp16 (it is fp32 in the int8 export) to halve the decoder size.
import sys, onnx, numpy as np
from onnx import numpy_helper, helper, TensorProto
src, dst = sys.argv[1], sys.argv[2]
m = onnx.load(src)
name = "textDecoder.token_embedding.weight"
init = next(i for i in m.graph.initializer if i.name == name)
w = numpy_helper.to_array(init).astype(np.float16)
m.graph.initializer.remove(init)
m.graph.initializer.append(numpy_helper.from_array(w, name + "_fp16"))
m.graph.node.insert(0, helper.make_node("Cast", [name + "_fp16"], [name], to=TensorProto.FLOAT, name="emb_cast"))
onnx.save(m, dst)
