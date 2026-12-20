"""Check a SoakTest trace using model completions, independently of screen refresh."""
import argparse
import csv
import json
import math
from bisect import bisect_left
from itertools import pairwise
from pathlib import Path
from statistics import median


def quantile(values, p):
  if not values:
    return None
  return sorted(values)[math.ceil(len(values) * p) - 1]


def evaluate(path, seconds=7200, floor=19.5):
  with path.open(encoding='utf-8', newline='') as file:
    rows = list(csv.DictReader(file))
  if len(rows) < 2 or any(None in row or None in row.values() for row in rows):
    raise ValueError('Incomplete trace')
  time = [int(row['ms']) for row in rows]
  frames = [int(row['frames']) for row in rows]
  if time[0] != 0 or frames[0] < 1 or any(a >= b for col in (time, frames) for a, b in pairwise(col)):
    raise ValueError('Missing start or non-monotonic counters')
  for row in rows:
    if any(row[field] not in ('true', 'false') for field in ('mono', 'physical', 'gpu', 'imu', 'charging')):
      raise ValueError('Invalid flags')
    if not 0 <= int(row['thermal']) <= 6:
      raise ValueError('Invalid thermal status')
  # Cover both endpoints. A slow tail shorter than a full window must also be counted.
  starts = [(i, bisect_left(time, t + 30000)) for i, t in enumerate(time) if t + 30000 <= time[-1]]
  if starts:
    starts.append((bisect_left(time, time[-1] - 30000 + 1) - 1, len(rows) - 1))
  def rate(i, j):
    return 1000 * (frames[j] - frames[i]) / (time[j] - time[i])
  windows = [(rate(i, j), time[i]) for i, j in set(starts)]
  worst, start = min(windows) if windows else (None, None)
  latency = [float(row['app_ms']) + float(row['input_ms']) for row in rows]
  valid = [ms for ms in latency if math.isfinite(ms) and ms >= 0]
  skew = [float(row['skew_ms']) for row in rows if row['physical'] == 'true']
  if any(not math.isfinite(ms) or ms < 0 for ms in skew):
    raise ValueError('Invalid exposure skew')
  thermal = max(int(row['thermal']) for row in rows)
  gap = max(b - a for a, b in pairwise(time))
  stereo = all(row['mono'] == 'false' for row in rows)
  avg = rate(0, -1)
  checks = {
    'duration': time[-1] >= seconds * 1000,
    'dual': stereo,
    'sample_gap_at_most_2s': gap <= 2000,
    'average_hz': avg >= floor,
    'rolling_30s_hz': worst is not None and worst >= floor,
    'below_severe': thermal < 3,
  }
  return {
    'duration_s': time[-1] / 1000, 'completions': frames[-1] - frames[0],
    'hz': avg, 'worst_30s_hz': worst, 'worst_start_ms': start, 'max_sample_gap_ms': gap,
    'samples': len(rows), 'physical_samples': len(skew), 'skew_p95_ms': quantile(skew, .95),
    'latency_samples': len(valid), 'latency_p50_ms': median(valid) if valid else None,
    'latency_p95_ms': quantile(valid, .95), 'max_thermal': thermal,
    'battery_percent': [int(rows[i]['battery']) for i in (0, -1)],
    'charging_samples': sum(r['charging'] == 'true' for r in rows),
    'gpu_samples': sum(r['gpu'] == 'true' for r in rows), 'imu_samples': sum(r['imu'] == 'true' for r in rows),
    'required_seconds': seconds, 'floor_hz': floor, 'checks': checks, 'passed': all(checks.values()),
  }


if __name__ == '__main__':
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument('trace', type=Path)
  parser.add_argument('--seconds', default=7200, type=int)
  parser.add_argument('--floor', default=19.5, type=float)
  args = parser.parse_args()
  if args.seconds < 30 or not math.isfinite(args.floor) or args.floor <= 0:
    parser.error('Expected at least 30 seconds and a positive finite rate')
  try:
    result = evaluate(args.trace, args.seconds, args.floor)
  except (OSError, ValueError, KeyError) as exc:
    parser.error(str(exc))
  print(json.dumps(result, indent=2, allow_nan=False))
  raise SystemExit(0 if result['passed'] else 1)
