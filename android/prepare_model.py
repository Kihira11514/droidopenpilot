# /// script
# requires-python = ">=3.11,<3.14"
# dependencies = ["onnx==1.19.1", "numpy==2.2.6", "protobuf==6.33.5", "tflite==2.18.0", "flatbuffers==25.12.19"]
# ///
"""Stage the exact upstream neural network supported by the Android decoder."""
from hashlib import sha256
from pathlib import Path
from shutil import copyfileobj
from urllib.request import urlopen

import onnx
from onnx import TensorProto as T
from encoder import split

HERE = Path(__file__).resolve().parent
NAME = 'driving_supercombo.onnx'
# commaai/openpilot v1.0, commit 8773a6b3f7a92479638e2e97829a10d067f61e27.
# The working tree is newer. Pin the release object independently of its LFS pointer.
SHA = '962396e7909556af6a9c7bfb7ad6db01a8d2c8da0760379eb71efda004cb3548'
URL = f'https://huggingface.co/buckets/commaai/openpilot-lfs/resolve/sha256/{SHA}'
ORIGINAL = HERE / 'build/upstream/driving_v1.0.onnx'
TARGET = HERE / 'build/model' / NAME


def verified(path):
  if not path.is_file() or path.stat().st_size != 69_699_272:
    return False
  with path.open('rb') as f:
    h = sha256()
    for chunk in iter(lambda: f.read(1 << 20), b''):
      h.update(chunk)
    return h.hexdigest() == SHA


def promote(model):
  # Keep all trained weights in their original, lossless storage format. ORT
  # can fold constant casts at session creation without doubling the APK size.
  graph = model.graph
  casts = []
  for tensor in graph.initializer:
    if tensor.data_type == T.FLOAT16:
      name = tensor.name
      tensor.name += '_fp16'
      casts.append(onnx.helper.make_node('Cast', [tensor.name], [name], to=T.FLOAT))
  for node in graph.node:
    if node.op_type == 'Cast':
      for attr in node.attribute:
        if attr.name == 'to' and attr.i == T.FLOAT16:
          attr.i = T.FLOAT
  for v in graph.value_info:
    if v.type.tensor_type.elem_type == T.FLOAT16:
      v.type.tensor_type.elem_type = T.FLOAT
  nodes = list(graph.node)
  del graph.node[:]
  graph.node.extend(casts + nodes)
  onnx.checker.check_model(model, full_check=True)
  return model


def main():
  if not verified(ORIGINAL):
    ORIGINAL.parent.mkdir(parents=True, exist_ok=True)
    tmp = ORIGINAL.with_suffix('.partial')
    with urlopen(URL, timeout=120) as src, tmp.open('wb') as out:
      copyfileobj(src, out)
    if not verified(tmp):
      raise SystemExit('Model size or SHA-256 mismatch')
    tmp.replace(ORIGINAL)
  model = promote(onnx.load(ORIGINAL))
  TARGET.parent.mkdir(parents=True, exist_ok=True)
  onnx.save(model, TARGET)
  split(onnx.load(ORIGINAL), model, TARGET.parent)


if __name__ == '__main__':
  main()
