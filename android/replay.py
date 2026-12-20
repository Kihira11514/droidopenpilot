# /// script
# requires-python = ">=3.11,<3.14"
# dependencies = ["numpy==2.2.6", "onnxruntime==1.23.2"]
# ///
"""Replay a front-camera file with the APK's model at 20 Hz. Requires ffmpeg and ffprobe."""
import argparse
import csv
import json
from pathlib import Path
import subprocess
import time

import numpy as np
import onnxruntime as ort

MODEL = Path(__file__).resolve().parent / 'build/model/driving_supercombo.onnx'
LANES = [531, 533]  # Inner lane existence logits, in v1.0 output order.
PLAN_XY = [1052, 1053]  # Predicted X/Y at plan sample 9.


def compare_device(path, outputs, strict=False):
  with path.open(newline='') as f:
    rows = list(csv.DictReader(f))
  if len(rows) != len(outputs):
    raise ValueError(f'{path}: Android produced {len(rows)} samples, expected {len(outputs)}')
  times = np.array([int(row['pts_us']) for row in rows])
  if times[0] != 0 or np.any(np.diff((times + 1) // 50000) <= 0):
    raise ValueError(f'{path}: invalid Android timestamps')
  keys = ('left_logit', 'right_logit', 'plan_x9', 'plan_y9')
  phone = np.array([[float(row[k]) for k in keys] for row in rows])
  reference = outputs[:, LANES + PLAN_XY]
  if not np.isfinite(phone).all():
    raise ValueError(f'{path}: non-finite Android output')
  equal = (phone[:, :2] >= 0) == (reference[:, :2] >= 0)
  print(f'Android lane decisions matching at 50%: {equal.sum()}/{equal.size}')
  error = np.abs(phone - reference)
  print('Mean absolute differences:', dict(zip(keys, error.mean(axis=0).tolist(), strict=True)))
  print('Max absolute differences:', dict(zip(keys, error.max(axis=0).tolist(), strict=True)))
  # Mixed precision can also change a later calibration decision and hence the pixels sampled.
  if strict or all(row.get('gpu', '0') == '0' for row in rows):
    np.testing.assert_allclose(phone, reference, atol=1e-4, rtol=1e-5)


class Calibration:
  """Estimate optical-axis offset from straight motion. No external vehicle speed is available."""
  def __init__(self):
    self.yaw, self.pitch = 0., 0.
    self.skip = 10
    self.window = []
    self.accepted = 0

  def observe(self, row):
    if self.skip:
      self.skip -= 1
      return False
    forward, right, down, _, _, turn = row[887:893]
    if forward < 6.7 or abs(turn) > .035:
      return False
    self.window.append(np.arctan2([right, down], forward))
    if len(self.window) < 40:
      return False
    offset = np.median(self.window, axis=0)
    spread = np.median(np.abs(self.window - offset), axis=0)
    self.window.clear()
    if np.any(spread > [.012, .018]):
      return False
    adjusted = np.array([self.yaw, self.pitch]) + np.where(abs(offset) > [.005, .006], offset, 0.)
    if np.any(abs(adjusted) > [.10, .16]):
      return False
    self.skip = 10
    self.accepted += 1
    self.yaw, self.pitch = np.round(adjusted, 4)
    return True


def gather_indices(width, height, focal_ratio, horizon, yaw=0., pitch=0.):
  # Flattened I420 address map. Match Projection.java, including nearest-pixel sampling.
  area = width * height
  planes = []
  for focal, cy in [(910, 47.6), (455, 151.8)]:
    c, s, cp, sp = np.cos(yaw), np.sin(yaw), np.cos(pitch), np.sin(pitch)
    for k in range(6):
      d = 1 if k < 4 else 2
      x = np.arange(256, dtype=np.float32) * (2 // d)
      y = np.arange(128, dtype=np.float32) * (2 // d)
      if k < 4:
        x += k // 2
        y += k % 2
      rx = (x.astype(float)[None, :] * d - 256) / focal
      ry = (y.astype(float)[:, None] * d - cy) / focal
      z = cp - sp * ry
      depth = c*z - s*rx
      u = np.rint(width * (.5 + focal_ratio * (c*rx + s*z) / depth) / d).clip(0, width // d - 1)
      v = np.rint((height*horizon + width*focal_ratio * (cp*ry + sp) / depth) / d).clip(0, height // d - 1)
      offset = [0, 0, 0, 0, area, area + area // 4][k]
      planes.append(offset + u.astype(np.int32) + v.astype(np.int32) * (width // d))
  return np.array(planes).reshape(2, 6, 128, 256)


def replay(session, args, video):
  probe = subprocess.check_output(['ffprobe', '-loglevel', 'error', '-select_streams', 'v:0',
                                   '-show_entries', 'stream=width,height', '-of', 'json', str(video)])
  info = json.loads(probe)['streams'][0]
  w, h = info['width'], info['height']
  if w < h or w % 2 or h % 2:
    raise ValueError('Expected an even-sized landscape video')
  index = gather_indices(w, h, args.focal_ratio, args.horizon)
  feeds = {x.name: np.zeros(x.shape, dtype=np.uint8 if 'img' in x.name else np.float32) for x in session.get_inputs()}
  feeds['traffic_convention'][0, 1] = 1
  feeds['action_t'][0] = [.2, .4]
  names = [o.name for o in session.get_outputs()]
  rows, angles = [], []
  calibration = Calibration()
  # Match VideoFrames even across gaps. Consume only the first frame of each nonempty 50 ms interval.
  select = r'setpts=PTS-STARTPTS,select=isnan(prev_selected_t)+gt(floor((t+0.000001)*20)\,floor((prev_selected_t+0.000001)*20))'
  cmd = ['ffmpeg', '-nostdin', '-loglevel', 'error', '-threads', '2', '-noautorotate', '-i', str(video),
         '-map', '0:v:0', '-vf', select,
         '-fps_mode', 'passthrough', '-pix_fmt', 'yuv420p', '-f', 'rawvideo', '-']
  start = time.monotonic()
  with subprocess.Popen(cmd, stdout=subprocess.PIPE) as proc:
    while raw := proc.stdout.read(w * h * 3 // 2):
      if len(raw) != w * h * 3 // 2:
        raise ValueError('Truncated frame')
      feeds['new_img'] = np.frombuffer(raw, dtype=np.uint8)[index]
      results = dict(zip(names, session.run(None, feeds), strict=True))
      for key in ('state_img_q', 'state_desire_q', 'state_feat_q'):
        feeds[key] = results['next_' + key]
      row = results['outputs'][0]
      if not np.isfinite(row).all():
        raise ValueError('Non-finite model output')
      rows.append(row.copy())
      angles.append((calibration.yaw, calibration.pitch))
      if not args.fixed and calibration.observe(row) and angles[-1] != (calibration.yaw, calibration.pitch):
        index = gather_indices(w, h, args.focal_ratio, args.horizon, calibration.yaw, calibration.pitch)
    if proc.wait() or not rows:
      raise ValueError(f'Decode failed for {video}')
  outputs = np.stack(rows)
  np.savez(args.out / (video.stem + '.npz'), outputs=outputs, angles=angles, hz=20,
           width=w, height=h, focal_ratio=args.focal_ratio, horizon=args.horizon)
  both = (outputs[:, LANES] >= 0).all(axis=1)
  print(f'{video.name}  {len(rows)} samples in {time.monotonic() - start:.1f}s, '
        f'both lane scores >= 50%: {both.sum()}/{both.size} ({both.mean():.1%})', flush=True)
  if args.android_csv:
    compare_device(args.android_csv, outputs, args.strict)


if __name__ == '__main__':
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument('files', nargs='+', type=Path)
  parser.add_argument('--out', type=Path, required=True)
  parser.add_argument('--android-csv', type=Path, help='Compare a single video with ReplayTest output')
  parser.add_argument('--strict', action='store_true', help='Also enforce CPU tolerances on GPU output')
  parser.add_argument('--fixed', action='store_true', help='Disable automatic pitch/yaw correction')
  parser.add_argument('--focal-ratio', type=float, default=.66)
  parser.add_argument('--horizon', type=float, default=.60)
  args = parser.parse_args()
  if args.android_csv and len(args.files) != 1:
    parser.error('--android-csv requires one input video')
  if args.strict and not args.android_csv:
    parser.error('--strict requires --android-csv')
  if not (0 < args.focal_ratio < float('inf') and 0 <= args.horizon <= 1):
    parser.error('Expected positive focal ratio and horizon in [0, 1]')
  args.out.mkdir(exist_ok=True, parents=True)
  options = ort.SessionOptions()
  options.intra_op_num_threads = 3
  session = ort.InferenceSession(str(MODEL), sess_options=options, providers=['CPUExecutionProvider'])
  for path in args.files:
    replay(session, args, path)
