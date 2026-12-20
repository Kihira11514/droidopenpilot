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
# The v1.0.1 source at 1b90e806774cb4e1e00b6621da6e5e890a5c3748 uses the same
# checkpoint as v1.0 with a different release object. Never deserialize metadata pickles.
SHA = '586696c9557db8523c1bf47d21e6dcb6bfd7a6076eab39e550dbaa21cf80840c'
FROG = 'https://raw.githubusercontent.com/FrogAi/FrogPilot-Resources/42d31374196bc78d0410afafb76f463dc6aef3a8/uncompiled/'
DRAGON = 'https://raw.githubusercontent.com/dragonpilot/dragonpilot/94ad85cfda64773a960d048dc11cac02d4aa86a5/selfdrive/modeld/models/'
STAR = 'https://media.githubusercontent.com/media/StarPilotHQ/StarPilot/c0a249d3c63159e73c719a41bed1d1e803667961/selfdrive/modeld/models/'
# Same graphs as SHA. The first two point at the identical LFS object. The last
# two are the 1.0 serialization with identical GraphProto including all weights.
SHARED = {
  'sunnypilot@5e47de5df2bbd8496a3307b6b43061a626716208': SHA,
  'zoompilot@2169d9bd223b4c89693e80eeb4ba8818230d658b': SHA,
  'ErichMoraga@4783f0fd5e21a78d9373775fff3bb644b42b9d8b': '962396e7909556af6a9c7bfb7ad6db01a8d2c8da0760379eb71efda004cb3548',
  'FrogPilot-Resources/crumbly-cheddar@42d31374196bc78d0410afafb76f463dc6aef3a8': '962396e7909556af6a9c7bfb7ad6db01a8d2c8da0760379eb71efda004cb3548',
}
SOURCES = {
  'star-vision': ('star-vision', 'befac016a247b7ad5dc5b55d339d127774ed7bd2b848f1583f72aa4caee37781', STAR + 'driving_vision.onnx'),
  'star-policy': ('star-policy', 'ebb38a934d6472c061cc6010f46d9720ca132d631a47e585a893bdd41ade2419', STAR + 'driving_policy.onnx'),
  'arne': ('arne', 'f3c6f00e1e847a285fc0b834f610f4064d682d3e9f0878ba11fccb4e43692b4c',
           'https://media.githubusercontent.com/media/arne182/ArnePilot/06c67819af44ba8268eafb0113518f56e2f6d445/models/supercombo.onnx'),
  'sato': ('sato', '69c1f8f71fd815c9d30361b99b1dfd39df5460176c628c038d3f7d91e4801704',
           'https://raw.githubusercontent.com/AlexandreSato/openpilot-mine/4a53d6dafeba406883ecb69cbe41a9a18a05fd2e/models/supercombo.onnx'),
  'dragon-vision': ('dragon-vision', 'ee29ee5bce84d1ce23e9ff381280de9b4e4d96d2934cd751740354884e112c66', DRAGON + 'driving_vision.onnx'),
  'dragon-policy': ('dragon-policy', '78477124cbf3ffe30fa951ebada8410b43c4242c6054584d656f1d329b067e15', DRAGON + 'driving_policy.onnx'),
  'ichiro': ('ichiro', '2365bae967cce21ce68707c30bf2981bb7081ee5c3e6a3dff793e660f23ff622',
             'https://media.githubusercontent.com/media/oremaxis/ichiropilot/1ad7628e2949fd3f2c4aac379b04746683e46f57/models/supercombo.onnx'),
  '': ('driving_supercombo', SHA, f'https://huggingface.co/buckets/commaai/openpilot-lfs/resolve/sha256/{SHA}'),
  'cheddar': ('cheddar', '350a47ea36e554fb71634c7361b2c2a2a3da07ecb211a4c6cff3d2c3013d1d82', FROG + 'cheddar-model_driving.onnx'),
  'smoked': ('smoked', '1fde7dcba06458495ceefed58cc62757ffa236972eb38446540208704d4c3716', FROG + 'smoked-cheddar-model_driving.onnx'),
}


def verified(path, digest):
  if not path.is_file():
    return False
  with path.open('rb') as f:
    h = sha256()
    for chunk in iter(lambda: f.read(1 << 20), b''):
      h.update(chunk)
    return h.hexdigest() == digest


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
    if node.op_type == 'Constant':
      for attr in node.attribute:
        if attr.name == 'value' and attr.t.data_type == T.FLOAT16:
          data = onnx.numpy_helper.to_array(attr.t).astype('float32')
          attr.t.CopyFrom(onnx.numpy_helper.from_array(data, name=attr.t.name))
    if node.op_type == 'Cast':
      for attr in node.attribute:
        if attr.name == 'to' and attr.i == T.FLOAT16:
          attr.i = T.FLOAT
  for v in [*graph.value_info, *graph.input, *graph.output]:
    if v.type.tensor_type.elem_type == T.FLOAT16:
      v.type.tensor_type.elem_type = T.FLOAT
  nodes = list(graph.node)
  del graph.node[:]
  graph.node.extend(casts + nodes)
  onnx.checker.check_model(model, full_check=True)
  return model


def main():
  for folder, (slug, digest, url) in SOURCES.items():
    source = HERE / 'build/upstream' / (slug + '.onnx')
    if not verified(source, digest):
      source.parent.mkdir(exist_ok=True, parents=True)
      tmp = source.with_suffix('.partial')
      with urlopen(url, timeout=120) as src, tmp.open('wb') as out:
        copyfileobj(src, out)
      if not verified(tmp, digest):
        raise SystemExit(f'{slug} SHA-256 mismatch')
      tmp.replace(source)
    if folder.startswith(('dragon-', 'star-')):
      continue
    target = HERE / 'build/model' / folder
    target.mkdir(exist_ok=True, parents=True)
    if folder in ('ichiro', 'sato', 'arne'):
      onnx.checker.check_model(str(source))
      with source.open('rb') as src, (target / NAME).open('wb') as dst:
        copyfileobj(src, dst)
      continue
    model = promote(onnx.load(source))
    onnx.save(model, target / NAME)
    shared = target.parent / 'encoder.tflite' if folder == 'smoked' else None
    split(onnx.load(source), model, target, shared)

  import dragon
  for flavor in ('dragon', 'star'):
    target = HERE / 'build/model' / flavor
    target.mkdir(exist_ok=True, parents=True)
    dragon.build(onnx.load(HERE / f'build/upstream/{flavor}-vision.onnx'),
                 onnx.load(HERE / f'build/upstream/{flavor}-policy.onnx'),
                 onnx.load(HERE / 'build/upstream/driving_supercombo.onnx'), target, promote, star=flavor=='star')


if __name__ == '__main__':
  main()
