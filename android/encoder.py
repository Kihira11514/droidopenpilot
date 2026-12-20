"""Translate the fixed v1.0 convolutional encoder to LiteRT, leaving the recurrent head in ONNX."""
import flatbuffers
import numpy as np
import onnx
from onnx import numpy_helper
import tflite as t


class Encoder:
  def __init__(self):
    self.builder = flatbuffers.Builder(1 << 20)
    self.codes, self.tensors, self.ops = [], [], []
    self.buffers = [self.table('Buffer')]

  def table(self, name, **kwargs):
    b = self.builder
    getattr(t, name + 'Start')(b)
    for key, value in kwargs.items():
      getattr(t, name + 'Add' + key)(b, value)
    return getattr(t, name + 'End')(b)

  def vector(self, offsets):
    b = self.builder
    b.StartVector(4, len(offsets), 4)
    for offset in reversed(offsets):
      b.PrependUOffsetTRelative(offset)
    return b.EndVector()

  def ints(self, values):
    return self.builder.CreateNumpyVector(np.array(values, dtype=np.int32))

  def tensor(self, name, shape, data=None, dtype=t.TensorType.FLOAT32):
    buf = 0
    if data is not None:
      buf = len(self.buffers)
      self.buffers.append(self.table('Buffer', Data=self.builder.CreateByteVector(data.tobytes())))
    self.tensors.append(self.table('Tensor', Name=self.builder.CreateString(name),
                                   Shape=self.ints(shape), Type=dtype, Buffer=buf))
    return len(self.tensors) - 1

  def operation(self, op, inputs, name, shape, options=None, **kwargs):
    code = getattr(t.BuiltinOperator, op)
    self.codes.append(self.table('OperatorCode', BuiltinCode=code, DeprecatedBuiltinCode=min(code, 127), Version=1))
    opts = {}
    if options:
      opts = {'BuiltinOptionsType': getattr(t.BuiltinOptions, options), 'BuiltinOptions': self.table(options, **kwargs)}
    output = self.tensor(name, shape)
    self.ops.append(self.table('Operator', OpcodeIndex=len(self.codes)-1,
                               Inputs=self.ints(inputs), Outputs=self.ints([output]), **opts))
    return output

  def finish(self, output):
    sub = self.table('SubGraph', Tensors=self.vector(self.tensors), Inputs=self.ints([0]),
                     Outputs=self.ints([output]), Operators=self.vector(self.ops), Name=self.builder.CreateString('encoder'))
    model = self.table('Model', Version=3, OperatorCodes=self.vector(self.codes),
                       Subgraphs=self.vector([sub]), Buffers=self.vector(self.buffers))
    self.builder.Finish(model, file_identifier=b'TFL3')
    return self.builder.Output()


def star_layers(graph):
  # The pinned StarPilot export expands tanh-GELU into 13 ONNX operators.
  # Fold these for the mobile GPU only. The CPU reference retains the original nodes.
  result = []
  i = 5
  while i < 341:
    node = graph.node[i]
    if node.op_type == 'Mul' and node.input[0] == node.input[1]:
      part = graph.node[i:i+13]
      assert [n.op_type for n in part] == 'Mul Mul Constant Mul Add Constant Mul Tanh Constant Add Mul Constant Mul'.split()
      np.testing.assert_allclose([float(numpy_helper.to_array(n.attribute[0].t).item()) for n in part if n.op_type == 'Constant'],
                                 [.044715, .79788456, 1., .5], rtol=.001)
      result.append(onnx.helper.make_node('Gelu', [node.input[0]], list(part[-1].output)))
      i += 13
    else:
      result.append(node)
      i += 1
  assert len(result) == 108 and result[-1].op_type == 'GlobalAveragePool'
  return result


def convert(model, *, dragon=False, star=False):
  graph = onnx.shape_inference.infer_shapes(model, data_prop=True).graph
  dims = {v.name: [d.dim_value for d in v.type.tensor_type.shape.dim] for v in graph.value_info}
  weights = {v.name: numpy_helper.to_array(v).astype(np.float32) for v in graph.initializer}
  encoder = Encoder()
  op = encoder.operation
  def nhwc(name):
    n, c, h, w = dims[name]
    return [n, h, w, c]

  convolutions = star_layers(graph) if star else graph.node[5:113] if dragon else graph.node[26:135]
  source = convolutions[0].input[0]
  ids = {source: encoder.tensor('input', nhwc(source))}
  for index, node in enumerate(convolutions, 26):
    src, *rest = node.input
    dst = node.output[0]
    a = ids[src]
    shape = nhwc(dst)
    if node.op_type == 'Conv':
      attrs = {k.name: onnx.helper.get_attribute_value(k) for k in node.attribute}
      stride = attrs['strides'][0]
      depthwise = attrs['group'] > 1
      weight = weights[rest[0]].transpose((1, 2, 3, 0) if depthwise else (0, 2, 3, 1))
      bias = weights[rest[1]]
      # GPU delegate requires depth multiplier 1. Duplicate channels, group even
      # and odd filters and carry the permutation to the following pointwise layers.
      if depthwise and shape[-1] == 2 * attrs['group']:
        order_c = np.arange(shape[-1]).reshape(-1, 2).T.flatten()
        weight, bias = weight[..., order_c], bias[order_c]
        a = op('CONCATENATION', [a, a], dst + '_duplicate', [*nhwc(src)[:-1], shape[-1]],
               'ConcatenationOptions', Axis=3)
      if index in (47, 64, 109, 127, 133):
        weight = weight[..., order_c]
      if index == 129:
        weight, bias = weight[order_c], bias[order_c]
      kw = {'Padding': t.Padding.SAME, 'StrideW': stride, 'StrideH': stride}
      if stride == 2:
        # ONNX pads both sides equally. SAME would offset every stride-two output by one pixel.
        p = attrs['pads'][0]
        pad = np.array([[0, 0], [p, p], [p, p], [0, 0]], dtype=np.int32)
        order = encoder.tensor(dst + '_pads', pad.shape, pad, t.TensorType.INT32)
        _, h, w, c = nhwc(src)
        a = op('PAD', [a, order], dst + '_pad', [1, h+2*p, w+2*p, shape[-1] if depthwise else c], 'PadOptions')
        kw['Padding'] = t.Padding.VALID
      if depthwise:
        kw['DepthMultiplier'] = 1
      inputs = [a, encoder.tensor(rest[0], weight.shape, weight), encoder.tensor(rest[1], bias.shape, bias)]
      ids[dst] = op('DEPTHWISE_CONV_2D' if depthwise else 'CONV_2D', inputs, dst, shape,
                    'DepthwiseConv2DOptions' if depthwise else 'Conv2DOptions', **kw)
    elif node.op_type in ('Mul', 'Add'):
      key = rest[0]
      b = ids[key] if key in ids else encoder.tensor(key, [1, 1, 1, shape[-1]], weights[key])
      ids[dst] = op(node.op_type.upper(), [a, b], dst, shape, node.op_type+'Options')
    elif node.op_type == 'Gelu':
      ids[dst] = op('GELU', [a], dst, shape, 'GeluOptions', Approximate=star)
    elif node.op_type in ('ReduceMean', 'GlobalAveragePool'):
      _, h, w, _ = nhwc(src)
      ids[dst] = op('AVERAGE_POOL_2D', [a], dst, shape, 'Pool2DOptions',
                    FilterHeight=h, FilterWidth=w, Padding=t.Padding.VALID, StrideH=1, StrideW=1)
    else:
      ids[dst] = op({'Relu':'RELU', 'Sigmoid':'LOGISTIC'}[node.op_type], [a], dst, shape)
  pooled = convolutions[-1].output[0]
  assert nhwc(pooled) == [1, 1, 1, 1024 if dragon or star else 512]
  return encoder.finish(ids[pooled])


def split(model, promoted, folder, shared_encoder=None):
  encoded = convert(model)
  path = folder / 'encoder.tflite'
  if shared_encoder is None:
    path.write_bytes(encoded)
  else:
    if shared_encoder.read_bytes() != encoded:
      raise ValueError('Shared encoder changed. Review Android model assets and selection.')
    # Old builds may have a second copy in build/model/smoked.
    if path.is_file() and path.read_bytes() == encoded:
      path.unlink()
  head = onnx.utils.Extractor(onnx.shape_inference.infer_shapes(promoted, data_prop=True)).extract_model(
    ['view_3', 'state_desire_q', 'state_feat_q', 'desire', 'traffic_convention', 'action_t'],
    ['outputs', 'next_state_desire_q', 'next_state_feat_q'])
  onnx.checker.check_model(head, full_check=True)
  onnx.save(head, folder / 'head.onnx')
