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
LANES = [531, 533]  # Inner lane existence logits, in v1.0.1 output order.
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


def rotation(roll, pitch, yaw):
  c, s = np.cos(yaw), np.sin(yaw)
  a, b = np.cos(pitch), np.sin(pitch)
  u, v = np.cos(roll), np.sin(roll)
  return np.array([[c*a, c*b*v-s*u, c*b*u+s*v],
                   [s*a, s*b*v+c*u, s*b*u-c*v],
                   [-b, a*v, a*u]])


class Calibration:
  """Replay the mici calibrationd update. Recorded files lack an independent speed measurement."""
  def __init__(self):
    self.rpy = np.zeros(3)
    self.old = np.zeros(3)
    self.smooth = 0
    self.height = 1.22
    self.history = np.zeros((50, 7))
    self.seeded = False
    self.index = self.block = self.valid = 0

  @property
  def angles(self):
    return self.rpy + self.smooth*.1*(self.old-self.rpy)

  @property
  def progress(self):
    return min(100, ((self.seeded+self.valid)*100+self.index)//6)

  def observe(self, row):
    self.smooth = max(0, self.smooth-1)
    forward, right, down, _, _, turn = map(float, row[887:893])
    if forward <= 15*.44704 or abs(turn) >= np.radians(2) or not np.isfinite(row[887:917]).all():
      return
    if self.valid >= 5 and (np.arctan2(np.exp(float(row[894])), forward) >= np.radians(.25) or row[913] >= -3.5):
      return
    m = rotation(*self.angles) @ rotation(0., -np.arctan2(down, forward), np.arctan2(right, forward))
    rpy = np.array([np.arctan2(m[2,1], m[2,2]), np.arctan2(-m[2,0], np.hypot(m[0,0], m[1,0])),
                    np.arctan2(m[1,0], m[0,0])])
    limit = .06912048084718224
    rpy[1:] = np.clip(rpy[1:], [-.143101-.005, -limit-.005], [.22235988+.005, limit+.005])
    sample = np.r_[rpy, row[899:902], row[907]]
    self.history[self.block] = (self.index*self.history[self.block] + (100-self.index)*sample)/100
    self.index = (self.index+1)%100
    if self.index:
      return
    if not self.seeded:
      self.seeded = True
      self.rpy = self.history[0,:3].copy()
      return
    self.valid = max(self.valid, self.block+1)
    self.block = (self.block+1)%50
    h = self.history[:self.valid][np.arange(self.valid) != self.block]
    self.rpy = h[:,:3].mean(axis=0)
    self.height = h[:,6].mean()
    if self.valid >= 5 and -.143101 < self.rpy[1] < .22235988 and abs(self.rpy[2]) < limit:
      if np.any(np.ptp(h[:,1:3], axis=0) > np.radians([4, 2])):
        self.old, self.smooth = self.rpy, 10
        self.rpy = self.history[self.block-1,:3].copy()
        self.valid = self.block = 0
        self.height = 1.22


def gather_indices(width, height, focal_ratio, horizon, yaw=0., pitch=0., roll=0., center=.5):
  # Flattened I420 address map. Match Projection.java, including nearest-pixel sampling.
  area = width * height
  planes = []
  for focal, cy in [(910, 47.6), (455, 151.8)]:
    # Maintain the public replay convention of pitch positive down.
    m = rotation(roll, -pitch, yaw)
    for k in range(6):
      d = 1 if k < 4 else 2
      x = np.arange(256, dtype=np.float32) * (2 // d)
      y = np.arange(128, dtype=np.float32) * (2 // d)
      if k < 4:
        x += k // 2
        y += k % 2
      rx = (x.astype(float)[None, :] * d - 256) / focal
      ry = (y.astype(float)[:, None] * d - cy) / focal
      depth = m[0,0]+m[0,1]*rx+m[0,2]*ry
      u = np.rint((width*center + width*focal_ratio*((m[1,0]+m[1,1]*rx+m[1,2]*ry)/depth))/d).clip(0, width//d-1)
      v = np.rint((height*horizon + width*focal_ratio*((m[2,0]+m[2,1]*rx+m[2,2]*ry)/depth))/d).clip(0, height//d-1)
      offset = [0, 0, 0, 0, area, area + area // 4][k]
      planes.append(offset + u.astype(np.int32) + v.astype(np.int32) * (width // d))
  return np.array(planes).reshape(2, 6, 128, 256)


def legacy_output(raw):
  # ArnePilot 0.8.3 has 30 plan columns and one probability per line.
  # The other two models differ in the number of lead hypotheses and meta values.
  arne = len(raw) == 11327
  if len(raw) not in (11327, 6472, 6609):
    raise ValueError('Unknown legacy model layout')
  width = 30 if arne else 15
  group = 66*width+1
  plans = raw[:5*group].reshape(5, group)
  y = np.zeros(2580, dtype=np.float32)
  y[917:1907] = plans[plans[:, -1].argmax(), :-1].reshape(66, width)[:, :15].ravel()
  lines = 5*group
  y[:528] = raw[lines:lines+528]
  y[529:536:2] = raw[lines+528:lines+532] if arne else raw[lines+529:lines+536:2]
  edges = lines+528+(4 if arne else 8)
  y[536:800] = raw[edges:edges+264]
  y[887:899] = raw[-524:-512]
  y[907], y[913] = 1.22, -10
  n, vals = (2 if len(raw)==6472 else 5), (4 if arne else 24)
  start = edges+264
  end = start+n*(2*vals+3)
  leads = raw[start:end].reshape(n,-1)
  selected = leads[leads[:, -3:].argmax(axis=0)]
  y[1907:1979].reshape(3,24)[:, :vals] = selected[:, :vals]
  y[1979:2051].reshape(3,24)[:, :vals] = selected[:, vals:2*vals]
  y[2051:2054] = raw[end:end+3]
  return y


def replay(session, args, video):
  probe = subprocess.check_output(['ffprobe', '-loglevel', 'error', '-select_streams', 'v:0',
                                   '-show_entries', 'stream=width,height', '-of', 'json', str(video)])
  info = json.loads(probe)['streams'][0]
  w, h = info['width'], info['height']
  if w < h or w % 2 or h % 2:
    raise ValueError('Expected an even-sized landscape video')
  optics = np.array([args.focal_ratio, args.center, args.horizon])
  feeds = {x.name: np.zeros(x.shape, dtype=np.uint8 if x.type == 'tensor(uint8)' else np.float32) for x in session.get_inputs()}
  feeds['traffic_convention'][0, 1] = 1
  legacy = 'initial_state' in feeds
  if not legacy:
    feeds['action_t'][0] = [.2, .4]
  names = [o.name for o in session.get_outputs()]
  rows, angles, rolls, heights, progress = [], [], [], [], []
  calibration = Calibration()
  device_map = camera_map = None
  if args.use_device_angles:
    records = np.genfromtxt(args.android_csv, names=True, delimiter=',')
    device_map = np.column_stack([records['roll'],records['pitch'],records['yaw']])
    if 'focal_ratio' in records.dtype.names:
      camera_map = np.column_stack([records['focal_ratio'], records['center'], records['horizon']])
      if not np.isfinite(camera_map).all() or np.any(camera_map[:,0] <= 0) or np.any((camera_map[:,1:] < 0) | (camera_map[:,1:] > 1)):
        raise ValueError('Invalid device camera map')
    if not np.isfinite(device_map).all():
      raise ValueError('Non-finite device angles')
  used = last_optics = None
  maps = []
  max_angle_error = 0.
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
      # Keep the independent calibration running even in the optional common-pixel comparison.
      if device_map is not None and len(rows) >= len(device_map):
        raise ValueError('Missing device geometry')
      geometry = calibration.angles if device_map is None else device_map[len(rows)]
      max_angle_error = max(max_angle_error, float(np.max(np.abs(geometry-calibration.angles))))
      camera = optics if camera_map is None else camera_map[len(rows)]
      maps.append(camera)
      if not np.array_equal(used, geometry) or not np.array_equal(camera, last_optics):
        roll, pitch, yaw = used = geometry
        focal_ratio, center, horizon = last_optics = camera
        index = gather_indices(w, h, focal_ratio, horizon, yaw, -pitch, roll, center)
      images = np.frombuffer(raw, dtype=np.uint8)[index]
      if legacy:
        buf = feeds['input_imgs'][0]
        buf[:6] = buf[6:]
        buf[6:] = images[0]
        value = session.run(None, feeds)[0][0]
        feeds['initial_state'][0] = value[-512:]
        row = legacy_output(value)
      else:
        feeds['new_img'] = images
        results = dict(zip(names, session.run(None, feeds), strict=True))
        for key in ('state_img_q', 'state_desire_q', 'state_feat_q'):
          feeds[key] = results['next_' + key]
        row = results['outputs'][0]
      if not np.isfinite(row).all():
        raise ValueError('Non-finite model output')
      rows.append(row.copy())
      roll, pitch, yaw = geometry
      angles.append((yaw, -pitch))
      rolls.append(roll)
      heights.append(calibration.height)
      progress.append(calibration.progress)
      if not args.fixed:
        calibration.observe(row)
    if proc.wait() or not rows:
      raise ValueError(f'Decode failed for {video}')
  if device_map is not None:
    print(f'Shared projection. Independent max angle difference {max_angle_error:.3g} radians')
  outputs = np.stack(rows)
  np.savez(args.out / (video.stem + '.npz'), outputs=outputs, angles=angles, roll=rolls, camera_height=heights,
           progress=progress, hz=20,
           width=w, height=h, focal_ratio=args.focal_ratio, horizon=args.horizon, center=args.center, optics=maps)
  both = (outputs[:, LANES] >= 0).all(axis=1)
  print(f'{video.name}  {len(rows)} samples in {time.monotonic() - start:.1f}s, '
        + f'both lane scores >= 50%: {both.sum()}/{both.size} ({both.mean():.1%})', flush=True)
  if args.android_csv:
    compare_device(args.android_csv, outputs, args.strict)


if __name__ == '__main__':
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument('files', nargs='+', type=Path)
  parser.add_argument('--network', choices=['release', 'ichiro', 'cheddar', 'smoked', 'dragon', 'star', 'arne', 'sato',
                                            'sunny', 'zoom', 'erich', 'crumbly'], default='release')
  parser.add_argument('--out', type=Path, required=True)
  parser.add_argument('--android-csv', type=Path, help='Compare a single video with ReplayTest output')
  parser.add_argument('--use-device-angles', action='store_true', help='Replay the exact per-frame projection from the device CSV')
  parser.add_argument('--strict', action='store_true', help='Also enforce CPU tolerances on GPU output')
  parser.add_argument('--fixed', action='store_true', help='Disable automatic pitch/yaw correction')
  parser.add_argument('--focal-ratio', type=float, default=.66)
  parser.add_argument('--center', type=float, default=.5, help='Horizontal projection center relative to frame width')
  parser.add_argument('--horizon', type=float, default=.60)
  args = parser.parse_args()
  if args.android_csv and len(args.files) != 1:
    parser.error('--android-csv requires one input video')
  if args.use_device_angles and (args.fixed or not args.android_csv):
    parser.error('--use-device-angles requires --android-csv and is incompatible with --fixed')
  if args.strict and not args.android_csv:
    parser.error('--strict requires --android-csv')
  if not (0 < args.focal_ratio < float('inf') and 0 <= args.horizon <= 1 and 0 <= args.center <= 1):
    parser.error('Expected positive focal ratio and center and horizon in [0, 1]')
  args.out.mkdir(exist_ok=True, parents=True)
  options = ort.SessionOptions()
  options.intra_op_num_threads = 3
  model = MODEL if args.network in ('release','sunny','zoom','erich','crumbly') else MODEL.parent / args.network / MODEL.name
  session = ort.InferenceSession(str(model), sess_options=options, providers=['CPUExecutionProvider'])
  for path in args.files:
    replay(session, args, path)
