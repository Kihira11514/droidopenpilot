"""Run with PYTHONPATH=android python -m unittest discover -s android/src/test/python."""
import unittest
import numpy as np
from evaluate_display import score
from evaluate_route import measure, turns


class DisplayTest(unittest.TestCase):
  def setUp(self):
    self.rows = []
    for i in range(601):
      t = 1_000_000_000 + 50_000_000*i
      self.rows.append({'frame': 50+i, 'stamp_ns': t, 'done_ns': t+120_000_000, 'commit_ns': t+150_000_000,
                            'mono': 'false', 'gpu': 'true', 'physical': 'true', 'imu': 'true', 'thermal': '0',
                            'input_ms': 60, 'app_ms': 60, 'pack_ms': 1, 'image_ms': 24, 'queue_ms': 0, 'head_ms': 35,
                            'skew_ms': 3, 'network': 'RELEASE'})

  def test_rate_and_latency_use_unique_commits(self):
    result = score(self.rows)
    self.assertEqual(result['display'], {'hz': 20., 'min_window_hz': 20.})
    self.assertEqual(result['failures'], [])
    self.assertEqual(result['capture_to_model_ms']['p95'], 120)
    self.assertEqual(result['capture_to_submit_ms']['median'], 150)
    result = score(self.rows[::10])
    self.assertEqual(result['model']['hz'], 20.)
    self.assertEqual(result['display']['hz'], 2.)
    self.assertEqual(result['skipped'], 540)
    self.assertIn('model outputs skipped by display', result['failures'])

  def test_never_hide_missing_pair_or_gaps(self):
    self.rows[100]['physical'] = 'false'
    self.rows[120]['mono'] = 'true'
    self.rows[200]['imu'] = 'false'
    del self.rows[300:310]
    result = score(self.rows)
    self.assertIn('missing physical exposure', result['failures'])
    self.assertIn('single camera', result['failures'])
    self.assertIn('missing IMU', result['failures'])
    self.assertEqual(result['skipped'], 10)
    self.assertLess(result['display']['min_window_hz'], 19.5)

  def test_cpu_reports_latency_but_fails_gpu_requirement(self):
    trace = [dict(r, gpu='false', image_ms='NaN', queue_ms='NaN', head_ms='NaN') for r in self.rows]
    result = score(trace)
    self.assertEqual(result['capture_to_model_ms']['median'], 120.)
    self.assertIsNone(result['stages']['head_ms'])
    self.assertIn('CPU encoder', result['failures'])
    trace[0]['gpu'] = 'true'
    with self.assertRaises(ValueError):
      score(trace)

  def test_isolated_stall_is_not_hidden_in_the_average(self):
    for row in self.rows[300:]:
      for name in ('stamp_ns', 'done_ns', 'commit_ns'):
        row[name] += 105_000_000
    result = score(self.rows)
    self.assertGreater(result['display']['min_window_hz'], 19.5)
    self.assertEqual(result['skipped'], 0)
    self.assertEqual(result['failures'], ['display gap over 150 ms'])

  def test_corrupt_clock_or_mixed_models(self):
    for key, value in [('frame', 50), ('done_ns', -1), ('commit_ns', 2), ('network','STAR'), ('network',''),
                       ('input_ms', 0), ('skew_ms','nan')]:
      with self.subTest(key=key), self.assertRaises(ValueError):
        score([self.rows[0], dict(self.rows[1], **{key:value})])


class RouteTest(unittest.TestCase):
  def test_turn_counts_missing_duplicate_wrong_and_deadband(self):
    rows = np.rec.fromarrays([[0, 50000, 100000, 200000, 250000, 300000, 350000],
                              [-1, .3, np.nan, .09, .11, -.05, -.7]], names='pts_us,wheel_deg')
    spans = [{'start': 0, 'end': .2, 'direction': 'left'}, {'start': .2, 'end': .3, 'direction': 'right'},
             {'start': .3, 'end': .4, 'direction': 'straight'}]
    left, right, straight = turns(rows, spans)
    self.assertEqual((left['total'], left['valid'], left['matched'], left['opposite']), (4, 2, 1, 1))
    self.assertEqual(right['matched'], 1)
    self.assertEqual(straight['matched'], 1)
    with self.assertRaises(ValueError):
      turns(rows, spans+spans)
    rows['pts_us'][1] = 0
    with self.assertRaises(ValueError):
      turns(rows, spans)

  def test_low_confidence_is_not_a_success(self):
    rows = np.rec.fromarrays([[0, 50000], [0., 0.], [0., 0.], [0., 0.], [1., 1.]],
                             names='pts_us,roll,pitch,yaw,height')
    y = np.zeros((2,2580))
    y[:,66:132:2] = -1
    y[:,132:198:2] = 1
    y[:,67:132:2] = y[:,133:198:2] = 1
    y[1,531] = -.01
    stats, _ = measure(rows, y, [(0, 400, 600), (.05, 400, 600)], 1000, 500, 400)
    self.assertEqual(stats['within'], 1)
    self.assertEqual(stats['longest_gap_frames'], 1)
    self.assertEqual(stats['labeled'], 2)
