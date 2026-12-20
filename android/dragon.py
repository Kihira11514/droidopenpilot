"""Adapt the pinned dragonpilot and StarPilot vision/policy pairs to the Android state and display layout."""
import numpy as np
import onnx
from onnx import helper as h, numpy_helper as nh, TensorProto as T
from encoder import convert


def build(vision, policy, template, target, promote, *, star=False):
  # Vision gets two times per lens. Last depthwise layer emits even then odd channels on GPU.
  (target / 'encoder.tflite').write_bytes(convert(vision, dragon=True, star=star))
  pooled = 'v.view'
  if star:
    # These networks declare identical output_slices, tensor shapes and queue
    # lengths to the dragonpilot pair, but use opset 17 and a named Flatten.
    assert vision.graph.node[341].op_type == 'Flatten'
    pooled = 'v.' + vision.graph.node[341].output[0]
    vision = onnx.version_converter.convert_version(vision, 20)
    policy = onnx.version_converter.convert_version(policy, 20)
  vision = onnx.compose.add_prefix(promote(vision), 'v.')
  policy = onnx.compose.add_prefix(promote(policy), 'p.')
  t = template.graph
  # Reuse the pinned image and desire queue updates in driving_supercombo.
  nodes = list(t.node[:15])
  assert nodes[-1].output[0] == 'transpose'
  constants = [x for x in t.initializer if any(x.name in n.input for n in nodes)]

  def const(name, values, dtype=np.int64):
    constants.append(nh.from_array(np.array(values, dtype=dtype), name))
    return name

  def node(kind, inputs, out, **kwargs):
    nodes.append(h.make_node(kind, inputs, [out], **kwargs))
    return out

  def section(src, first, last, dst, axis=1, step=1):
    return node('Slice', [src, const(dst+'/first',[first]), const(dst+'/last',[last]),
                          const(dst+'/axis',[axis]), const(dst+'/step',[step])], dst)

  node('Identity', ['_unsafe_view'], 'v.img')
  node('Identity', ['_unsafe_view_1'], 'v.big_img')
  nodes.extend(vision.graph.node)
  constants.extend(vision.graph.initializer)
  # 97 features sampled every four frames, including the current image. The 128-entry
  # interface is common with 1.0.1 but only the most recent 97 values are used here.
  feat = section('v.outputs',1064,1576,'feat')
  new = node('Unsqueeze',[feat,const('batch',[0])],'new')
  prev = section('state_feat_q',1,128,'prev',axis=0)
  node('Concat',[prev,new],'next_state_feat_q',axis=0)
  window = section('next_state_feat_q',31,128,'window',axis=0,step=4)
  node('Reshape',[window,const('dims',[1,25,512])],'p.features_buffer')
  section('transpose',8,33,'p.desire_pulse')
  node('Identity',['traffic_convention'],'p.traffic_convention')
  nodes.extend(policy.graph.node)
  constants.extend(policy.graph.initializer)
  # No action head. As in dragonpilot, steering simulation derives curvature from the plan.
  node('Concat', [section('v.outputs',117,917,'lanes_and_edges'),
                  section('v.outputs',0,117,'meta_and_pose'),
                  section('p.outputs',0,990,'plan'),
                  section('v.outputs',917,1064,'leads'),
                  section('p.outputs',990,998,'desires'),
                  const('no_action',np.zeros((1,4)),np.float32),feat,
                  const('padding',np.zeros((1,2)),np.float32)],'outputs',axis=1)

  graph = h.make_graph(nodes, 'dragonpilot', list(t.input), list(t.output), initializer=constants)
  model = h.make_model(graph, opset_imports=template.opset_import, ir_version=template.ir_version)
  onnx.checker.check_model(model, full_check=True)
  onnx.save(model, target / 'driving_supercombo.onnx')
  head = onnx.utils.Extractor(onnx.shape_inference.infer_shapes(model, data_prop=True)).extract_model(
    [pooled, 'state_desire_q', 'state_feat_q', 'desire', 'traffic_convention', 'action_t'],
    ['outputs','next_state_desire_q','next_state_feat_q'])
  assert head.graph.input[0].name == pooled
  # Restore the order of the last 1024 pooled features before feeding the vision heads.
  indices = np.arange(1024,dtype=np.int64).reshape(2,512).T.ravel()
  head.graph.initializer.append(nh.from_array(indices,'reorder'))
  head.graph.input[0].CopyFrom(h.make_tensor_value_info('view_3',T.FLOAT,[1,1,1024]))
  head.graph.node.insert(0,h.make_node('Reshape',['view_3','pool_shape'],['pooled']))
  head.graph.initializer.append(nh.from_array(np.array([1,1024],dtype=np.int64),'pool_shape'))
  head.graph.node.insert(1,h.make_node('Gather',['pooled','reorder'],[pooled],axis=1))
  onnx.checker.check_model(head, full_check=True)
  onnx.save(head, target / 'head.onnx')
