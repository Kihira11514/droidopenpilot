"""Simulate Black Panda USB reads from VW fixtures, on Android test APKs only.

The only output is a private test file over ADB. No CAN interface is opened.
"""
import argparse
from contextlib import ExitStack
from functools import reduce
import math
import operator
from pathlib import Path
import re
import secrets
import subprocess
import time

PKG = 'dev.droidopenpilot.vision'
MQB = {178: ('v', 8), 134: ('a', 8)}
MEB = {253: ('v', 8), 134: ('a', 8)}
FORMATS = {'MQB': MQB, 'EVO': MQB, 'MEB': MEB, 'MEB24': MEB, 'PQ': {416: ('v', 8), 208: ('a', 6)}}


def fixture(profile, log, reference):
  """Select only standard, bus-zero speed and steering measurements."""
  packets = []
  size = 0
  first = None
  for line, target in zip(log, reference, strict=True):
    match = re.fullmatch(r'\(([0-9]{1,10})\.([0-9]{6})\) can0 ([0-7][0-9a-fA-F]{2})#([0-9a-fA-F]{12,16})', line)
    if not match:
      raise ValueError(f'Invalid Classic CAN record at line {len(packets)+1}')
    seconds, us, address, data = match.groups()
    stamp = int(seconds)*1_000_000 + int(us)
    if first is None:
      first = stamp
    stamp -= first
    if packets and not 0 <= stamp - packets[-1][0] <= 10_000_000:
      raise ValueError('Out-of-order timestamps or gap over 10 seconds')
    addr = int(address, 16)
    payload = bytes.fromhex(data)
    kind, number = target.split()
    if not math.isfinite(float(number)) or FORMATS[profile].get(addr) != (kind, len(payload)):
      raise ValueError(f'Unexpected signal at line {len(packets)+1}')
    header = bytes([len(payload) << 4]) + (addr << 3).to_bytes(4, 'little')
    packet = header + bytes([reduce(operator.xor, header + payload)]) + payload
    size += len(packet)
    if size > 8 * 1024 * 1024:
      raise ValueError('Fixture exceeds test limit')
    packets.append((stamp, packet))
  if not packets:
    raise ValueError('No reference records')
  return packets, size


def run(devices, profile, trace, fast):
  reference = trace.with_suffix('.values').read_bytes()
  packets, size = fixture(profile, trace.read_text(encoding='ascii').splitlines(), reference.decode('ascii').splitlines())
  name = 'rx-' + secrets.token_hex(8)
  base = 'cache/' + name
  tests, pipes = [], []
  with ExitStack() as stack:
    for device in devices:
      adb = ['adb', '-s', device, 'shell', '-T']
      private = [*adb, 'run-as', PKG]
      # Unique names prevent an interrupted test from consuming stale data.
      stack.callback(subprocess.run, [*private, 'rm', '-f', base+'.values', base+'.rx', base+'.ready'], timeout=10)
      for suffix, data in [('.values', reference), ('.rx', b'')]:
        subprocess.run([*private, 'dd', 'of='+base+suffix, 'bs=65536'], input=data,
                       check=True, capture_output=True, timeout=20)
      test = stack.enter_context(subprocess.Popen(
        [*adb, 'am', 'instrument', '-w', '-e', 'class', PKG+'.PandaStreamTest', '-e', 'canProfile', profile,
         '-e', 'rxFixture', name, '-e', 'rxBytes', str(size), PKG+'.test/androidx.test.runner.AndroidJUnitRunner'],
        stdout=subprocess.PIPE, text=True))
      tests.append((private, test))
    for private, test in tests:
      deadline = time.monotonic()+12
      while subprocess.run([*private, 'test', '-f', base+'.ready'], timeout=5).returncode:
        if test.poll() is not None:
          raise RuntimeError(test.stdout.read())
        if time.monotonic() >= deadline:
          raise TimeoutError('Android test did not start')
        time.sleep(.1)
      # Older Android dd buffers a full output block. All allowed v4 records
      # are an even number of bytes, so a two-byte block avoids waiting for a batch.
      block = 4096 if fast else 2
      pipes.append(stack.enter_context(subprocess.Popen(
        [*private, 'dd', 'of='+base+'.rx', f'bs={block}'], stdin=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0)))
    print(f'{profile} / {len(packets)} simulated records / {len(devices)} Android receiver(s)', flush=True)
    start = time.monotonic()
    for stamp, packet in packets:
      if not fast:
        delay = start + stamp/1e6 - time.monotonic()
        if delay > 0:
          time.sleep(delay)
      for pipe in pipes:
        if pipe.stdin.write(packet) != len(packet):
          raise IOError('Short ADB write')
    for pipe in pipes:
      pipe.stdin.close()
      if pipe.wait(timeout=10):
        raise IOError(pipe.stderr.read())
    for index, (_, test) in enumerate(tests, 1):
      text = test.communicate(timeout=20)[0]
      print(f'#{index}', text, flush=True)
      if test.returncode or 'OK (1 test)' not in text or 'Simulated Panda v4' not in text:
        raise RuntimeError(f'Android receiver #{index} failed')


if __name__ == '__main__':
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument('profile', choices=FORMATS)
  parser.add_argument('trace', type=Path, help='candump -L .log with a matching .values file')
  parser.add_argument('devices', nargs='+', help='adb serial(s)')
  parser.add_argument('--fast', action='store_true', help='Ignore recording intervals')
  args = parser.parse_args()
  if len(set(args.devices)) != len(args.devices):
    parser.error('Use each device only once')
  run(args.devices, args.profile, args.trace, args.fast)
