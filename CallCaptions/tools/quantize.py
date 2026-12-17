# Store the Chinese voice model's weights as 8-bit (about half the size, same words, slightly different timbre).
import sys
from onnxruntime.quantization import quantize_dynamic, QuantType
quantize_dynamic(sys.argv[1], sys.argv[2], weight_type=QuantType.QUInt8)
