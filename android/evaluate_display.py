"""Score the two rendered camera views and actual model completions in a DisplayRateTest trace."""
import argparse
from itertools import pairwise
import csv
import json
import math
from pathlib import Path


def percentile(values, q):
  ordered = sorted(values)
  lo, frac = divmod((len(values)-1)*q, 1)
  i = int(lo)
  return ordered[i] if not frac else ordered[i] + frac*(ordered[i+1]-ordered[i])


def timing(values):
  return {key: round(percentile(values, q), 3) for key, q in [('median', .5), ('p95', .95), ('max', 1)]}


def rate(stamps, counts, seconds):
  # Include the first sample at or past the end of each window, using actual elapsed time.
  end = 1
  windows = []
  for i, start in enumerate(stamps):
    while end < len(stamps) and stamps[end]-start < seconds*1e9:
      end += 1
    if end == len(stamps):
      break
    windows.append((counts[end]-counts[i])*1e9/(stamps[end]-start))
  return {'hz': (counts[-1]-counts[0])*1e9/(stamps[-1]-stamps[0]), 'min_window_hz': min(windows, default=None)}


def score(rows, seconds=30, window=10, floor=19.5, gap=150):
  if len(rows)<2 or not (seconds >= window > 0 and floor > 0 and gap > 0):
    raise ValueError('Need at least two frames and valid thresholds')
  columns = {key: [int(row[key]) for row in rows] for key in ('frame', 'stamp_ns', 'done_ns', 'commit_ns')}
  for key, series in columns.items():
    if series[0] <= 0 or any(a>=b for a,b in pairwise(series)):
      raise ValueError(f'Nonpositive, repeated or reordered {key}')
  exposure = columns['stamp_ns']
  done = columns['done_ns']
  commit = columns['commit_ns']
  for row, start, finish, displayed in zip(rows, exposure, done, commit, strict=True):
    if not start < finish <= displayed:
      raise ValueError('Mismatched clock bases or invalid completion time')
    if not abs((finish-start)*1e-6-float(row['input_ms'])-float(row['app_ms'])) <= .01:
      raise ValueError('Latency inconsistent with timestamps')
  ok = {}
  for key, expected in [('mono','false'), ('gpu','true'), ('physical','true'), ('imu','true')]:
    if any(row[key] not in ('true','false') for row in rows):
      raise ValueError('Invalid flag '+key)
    ok[key] = sum(row[key]==expected for row in rows)
  stages = {}
  for key in ('input_ms', 'app_ms', 'pack_ms', 'image_ms', 'queue_ms', 'head_ms', 'skew_ms'):
    series = [float(r[key]) for r in rows]
    # CPU-only models have no separate GPU and head timers. Their total
    # latency is still useful, but they cannot pass the GPU acceptance test.
    if key in ('image_ms', 'queue_ms', 'head_ms') and not ok['gpu'] and all(math.isnan(v) for v in series):
      stages[key] = None
      continue
    if not all(math.isfinite(v) and v>=0 for v in series):
      raise ValueError('Invalid timing '+key)
    stages[key] = timing(series)
  inference = rate(done, columns['frame'], window)
  render = rate(commit, range(len(rows)), window)
  span = (commit[-1]-commit[0])*1e-9
  missing = columns['frame'][-1]-columns['frame'][0]+1-len(rows)
  intervals = [(b-a)*1e-6 for a,b in pairwise(commit)]
  def elapsed(stamps):
    return timing([(t-s)*1e-6 for s,t in zip(exposure,stamps, strict=True)])

  networks = {row.get('network') for row in rows}
  if not all(networks):
    raise ValueError('Missing network')
  if len(networks)!=1:
    raise ValueError('Network changed during run')
  failures = []
  if span < seconds:
    failures.append('short trace')
  for name, rates in [('model',inference), ('display',render)]:
    if any(v is None or v < floor for v in rates.values()):
      failures.append(f'{name} below {floor} Hz')
  for key,count in ok.items():
    if count!=len(rows):
      failures.append({'mono':'single camera', 'gpu':'CPU encoder', 'physical':'missing physical exposure', 'imu':'missing IMU'}[key])
  if missing:
    failures.append('model outputs skipped by display')
  if max(intervals)>gap:
    failures.append(f'display gap over {gap} ms')
  return {'network':networks.pop(), 'seconds':span, 'frames':len(rows), 'skipped':missing, 'window':window,
          'model':inference, 'display':render, 'interval_ms':timing(intervals),
          'capture_to_model_ms':elapsed(done), 'capture_to_submit_ms':elapsed(commit),
          'stages':stages, 'verified_exposure_pairs':ok['physical'], 'imu_frames':ok['imu'],
          'peak_thermal':max(int(r['thermal']) for r in rows), 'failures':failures}


def main():
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument('files', nargs='+', type=Path)
  parser.add_argument('--seconds', type=float, default=30)
  parser.add_argument('--window', type=float, default=10)
  parser.add_argument('--floor', type=float, default=19.5)
  parser.add_argument('--max-gap-ms', type=float, default=150)
  args = parser.parse_args()
  results = {}
  for file in args.files:
    try:
      with file.open(newline='') as stream:
        results[str(file)] = score(list(csv.DictReader(stream)), args.seconds, args.window, args.floor, args.max_gap_ms)
    except (OSError, ValueError, TypeError, KeyError, csv.Error) as exc:
      parser.error(f'{file}: {exc}')
  print(json.dumps(results, indent=2, allow_nan=False))
  return int(any(result['failures'] for result in results.values()))


if __name__ == '__main__':
  raise SystemExit(main())
