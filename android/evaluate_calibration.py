# /// script
# requires-python = ">=3.11,<3.14"
# dependencies = ["numpy==2.2.6"]
# ///
"""Compare the Java alignment state and optional Android ReplayTest traces with v1.0.1 calibrationd."""
import argparse
import hashlib
import math
import os
from pathlib import Path
import subprocess
import tempfile
from types import SimpleNamespace

import numpy as np

from evaluate_route import load_record

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parent / 'openpilot/selfdrive/locationd/calibrationd.py'
SHA256 = '3890444ebbf769d43eaf14bb7f75f410c466bd9d33325ac3e77e7ab299e4e3be'
ATOL = 1e-8


def rot_from_euler(angles):
  roll, pitch, yaw = angles
  cr, cp, cy = np.cos([roll, pitch, yaw])
  sr, sp, sy = np.sin([roll, pitch, yaw])
  x = np.array([[1, 0, 0], [0, cr, -sr], [0, sr, cr]])
  y = np.array([[cp, 0, sp], [0, 1, 0], [-sp, 0, cp]])
  z = np.array([[cy, -sy, 0], [sy, cy, 0], [0, 0, 1]])
  return z @ y @ x


def euler_from_rot(r):
  return np.array([math.atan2(r[2, 1], r[2, 2]), -math.asin(r[2, 0]), math.atan2(r[1, 0], r[0, 0])])


def reference():
  # Use the pinned checkout. Keep the thresholds, state machine, and get_msg()
  # intact. Supply only the host substitutes for the device, params, orientation
  # bindings and cereal transport. No downloaded code or model metadata is run.
  source = SOURCE.read_text(encoding='utf-8')
  if hashlib.sha256(source.encode()).hexdigest() != SHA256:
    raise ValueError('Review the changed calibrationd.py before updating the v1.0.1 reference')
  section = source[source.index('MIN_SPEED_FILTER ='):source.index('  def send_data(')]
  ns = SimpleNamespace
  status = ns(uncalibrated=0, calibrated=1, invalid=2, recalibrating=3)
  env = {
    'os': os, 'np': np, 'CV': ns(MPH_TO_MS=.44704), 'HARDWARE': ns(get_device_type=lambda: 'mici'),
    'Params': lambda: ns(get=lambda _: None), 'log': ns(ExtrinsicsCalibration=ns(Status=status)),
    'messaging': ns(new_message=lambda _: ns(extrinsicsCalibration=ns())),
    'rot_from_euler': rot_from_euler, 'euler_from_rot': euler_from_rot,
  }
  exec(compile('from __future__ import annotations\n'+section, str(SOURCE), 'exec'), env)
  return env['Calibrator']()


def states(observations):
  cal = reference()

  def snapshot():
    msg = cal.get_msg(True).extrinsicsCalibration
    return [*msg.rpyCalib, *msg.wideFromDeviceEuler, *msg.height, *msg.rpyCalibSpread[1:],
            msg.validBlocks, msg.calPerc, msg.calStatus]

  result = [snapshot()]
  for row in observations:
    ego, v = float(row[0]), row[1:].astype(float)
    cal.handle_v_ego(ego)
    cal.handle_cam_odom(v[:3].tolist(), v[3:6].tolist(), v[12:15].tolist(), np.exp(v[6:9]).tolist(),
                        v[18:21].tolist(), np.exp(v[24:27]).tolist())
    result.append(snapshot())
  return np.array(result)


def check(name, actual, expected):
  np.testing.assert_allclose(actual, expected, rtol=0, atol=ATOL, equal_nan=False, err_msg=name)
  print(f'{name}  frames={len(expected)}  max absolute error={np.max(np.abs(actual-expected)):.3g}')


def exercise():
  # Straight driving, low speeds and turns, uncertain odometry, history wrap,
  # then two abrupt changes of mount with a return to the valid range.
  n = 8000
  rng = np.random.default_rng(1215)
  rows = np.zeros((n, 31), dtype=np.float32)
  v = rows[:, 1:]
  rows[:, 0] = 17
  v[:, 0] = 17
  v[:, 1:3] = rng.normal(0, .002, (n, 2))
  v[:, 6:12] = -6
  v[:, 12:15] = rng.normal(0, .01, (n, 3))
  v[:, 20] = rng.normal(1.27, .03, n)
  v[:, 26] = -5
  rows[6:26, 0] = 2
  v[150:175, 0] = 0
  v[812:1027, 5] = .05
  v[1600:1700, 26] = -3
  v[2400:2450, 7] = 0
  v[6010:6120, 1] = .9
  v[6900:7110, 1] = -3
  v[7110:7190, 2] = 1.7
  package = Path('dev/droidopenpilot/vision')
  host = HERE / 'src/test/java' / package / 'CalibrationTrace.java'
  alignment = HERE / 'src/main/java' / package / 'Alignment.java'
  jdk = Path(os.environ['JAVA_HOME']) / 'bin' if 'JAVA_HOME' in os.environ else Path()
  temp = HERE.parent / '.tmp'
  temp.mkdir(exist_ok=True)
  with tempfile.TemporaryDirectory(dir=temp) as classes:
    subprocess.run([jdk/'javac', '-d', classes, alignment, host], check=True)
    trace = subprocess.check_output([jdk/'java', '-cp', classes, 'dev.droidopenpilot.vision.CalibrationTrace'],
                                    input=n.to_bytes(4, 'big')+rows.astype('>f4').tobytes())
  expected = states(rows)[1:]
  if set(expected[:, -1]) != {0, 1, 2, 3} or expected[:, 9].max() != 50:
    raise AssertionError('Insufficient state coverage')
  check('Alignment', np.frombuffer(trace, dtype='>f8').reshape(n, 12), expected)


def replay(path):
  rows, y = load_record(path)
  if not all(k in rows.dtype.names for k in ('roll', 'pitch', 'yaw', 'height', 'progress')):
    raise ValueError('ReplayTest CSV with per-frame calibration required')
  # Recorded files have no independent speed. The CSV reports the projection
  # used to pack each frame, before observing the current network output.
  values = states(np.column_stack([y[:, 887], y[:, 887:917]]))
  actual = np.column_stack([rows[k] for k in ('roll', 'pitch', 'yaw', 'height', 'progress')])
  check(path.name, actual, values[:-1, [0, 1, 2, 6, 10]])
  print(f'  final blocks={int(values[-1, 9])}  status={int(values[-1, -1])}')


if __name__ == '__main__':
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument('files', nargs='*', type=Path, help='ReplayTest .dat files with corresponding .csv files')
  parser.add_argument('--exercise', action='store_true', help='Run deterministic JVM vs Python comparison (requires JDK)')
  args = parser.parse_args()
  if args.exercise or not args.files:
    exercise()
  for f in args.files:
    replay(f)
