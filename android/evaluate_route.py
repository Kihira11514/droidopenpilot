# /// script
# requires-python = ">=3.11,<3.14"
# dependencies = ["numpy==2.2.6"]
# ///
"""Evaluate ReplayTest output against independent lane markings on a chosen scan line."""
from pathlib import Path
import argparse
import csv
import numpy as np


def load_record(path):
  rows = np.genfromtxt(path.with_suffix('.csv'), names=True, delimiter=',', ndmin=1)
  output = np.fromfile(path, dtype='>f4').reshape(-1, 2580)
  if not len(output) or len(output) != len(rows) or not np.isfinite(output).all():
    raise ValueError('Truncated output or invalid model data')
  if rows['pts_us'][0] != 0 or np.any(np.diff((rows['pts_us'] + 1)//50000) <= 0):
    raise ValueError('Invalid or duplicate video time')
  np.testing.assert_allclose(output[:, [531, 533]], np.column_stack([rows['left_logit'], rows['right_logit']]), rtol=1e-6)
  return rows, output


def project(row, y, width, height):
  # FramePacker.video uses a 0.66w focal length and principal point at (0.5w, 0.6h).
  cr, cp, cy = np.cos([row['roll'],row['pitch'],row['yaw']])
  sr, sp, sy = np.sin([row['roll'],row['pitch'],row['yaw']])
  r = np.array([[cy*cp, cy*sp*sr-sy*cr, cy*sp*cr+sy*sr],
                [sy*cp, sy*sp*sr+cy*cr, sy*sp*cr-cy*sr],
                [-sp, cp*sr, cp*cr]])

  def trace(x, right, down):
    points = r @ np.array([x, right, down])
    mask = (x >= 3) & (x <= 85) & (points[0] > 0)
    return np.stack([width*.5+width*.66*points[1,mask]/points[0,mask],
                     height*.60+width*.66*points[2,mask]/points[0,mask]], axis=1)

  x = 192*(np.arange(33)/32)**2
  plan = y[917:1412].reshape(33,15)
  return [trace(x,*y[start:start+66].reshape(33,2).T) for start in [66,132,536,602]] + [
    trace(plan[:,0],plan[:,1],plan[:,2]+row['height'])]


def intersection(line, scan):
  for (x1,y1), (x2,y2) in zip(line, line[1:]):
    if y1 >= scan >= y2 and y1 > y2:
      return x1+(x2-x1)*(y1-scan)/(y1-y2)
  return np.nan


def measure(rows, output, labels, width, height, scan, tolerance=.15):
  both = (output[:, [531,533]] >= 0).all(axis=1)
  errors, samples, path_offsets = [], [], []
  for t,left,right in labels:
    i = np.argmin(abs(rows['pts_us'] - t*1e6))
    if abs(rows['pts_us'][i]-t*1e6)>50000 or not (0 <= left < right <= width):
      raise ValueError(f'Invalid label or no matching frame at {t}')
    lines = project(rows[i],output[i],width,height)
    l,r = [intersection(line,scan) for line in lines[:2]]
    # This is the image-plane prediction, with no simulated feedback into the recorded drive.
    center = intersection(lines[4], scan)
    if np.isfinite(center):
      path_offsets.append((center - (left + right) / 2) / (right - left))
    visible = bool(both[i])
    delta = np.abs([left-l,right-r])
    ok = visible and bool(np.max(delta) <= tolerance*(right-left))
    samples.append((t,int(i),left,right,l,r,visible,ok))
    if visible and np.isfinite(delta).all():
      errors.extend(delta)
  gaps = np.diff(np.flatnonzero(np.r_[True,both,True]))-1
  return {'count': len(rows), 'both': int(both.sum()), 'longest_gap_frames': int(gaps.max()),
          'labeled': len(samples), 'visible': sum(s[-2] for s in samples),
          'within': sum(s[-1] for s in samples), 'points': len(errors),
          'mae_px': float(np.mean(errors)) if errors else None,
          'path_visible': len(path_offsets), 'path_inside': sum(abs(float(v)) <= .5 for v in path_offsets),
          'path_mae_lane_width': float(np.mean(np.abs(path_offsets))) if path_offsets else None}, samples


if __name__ == '__main__':
  p = argparse.ArgumentParser(description=__doc__)
  p.add_argument('files', type=Path, nargs='+')
  p.add_argument('--labels', type=Path, required=True, help='CSV with header and columns seconds,left_x,right_x')
  p.add_argument('--width', type=int, required=True)
  p.add_argument('--height', type=int, required=True)
  p.add_argument('--scan', type=int, required=True, help='Labeled y coordinate')
  p.add_argument('--tolerance', type=float, default=.15, help='Fraction of marked lane width')
  args = p.parse_args()
  if not 0 < args.tolerance < 1 or args.width <= 0 or not 0 <= args.scan < args.height:
    p.error('Invalid label geometry or threshold')
  with args.labels.open(newline='') as f:
    reader = csv.reader(f)
    next(reader)
    labels = [tuple(map(float,row)) for row in reader]
  if not labels:
    p.error('No labels')
  for path in args.files:
    stats, samples = measure(*load_record(path), labels, args.width, args.height, args.scan, args.tolerance)
    print(path.name, stats)
