"""Regenerate the offline reference list. Run manually with Python 3.11+. No fork code is executed."""
from pathlib import Path
from urllib.request import urlopen
import ast
import html
import re

HERE = Path(__file__).resolve().parent
CACHE = HERE.parent / '.tmp' / 'vehicle_sources'
SOURCES = {
  'FrogPilot': ('FrogAi/FrogPilot', '2f6c13c6a4b94cedbb153bbb3ac57ab84c50fb4d'),
  'sunny': ('sunnypilot/sunnypilot', '5e47de5df2bbd8496a3307b6b43061a626716208'),
  'dragon': ('dragonpilot/dragonpilot', '94ad85cfda64773a960d048dc11cac02d4aa86a5'),
  'IchiroPilot': ('oremaxis/ichiropilot', '1ad7628e2949fd3f2c4aac379b04746683e46f57'),
  'StarPilot': ('StarPilotHQ/StarPilot', 'ca8a590ed6604506f637db6b032aae300d2e7d1f'),
  'ZoomPilot': ('zoompilot/zoompilot', '2169d9bd223b4c89693e80eeb4ba8818230d658b'),
  'ErichMoraga': ('ErichMoraga/openpilot', '4783f0fd5e21a78d9373775fff3bb644b42b9d8b'),
  'ArnePilot': ('arne182/ArnePilot', '82c71c6f5af1ba504b748940f22cc0ac98692662'),
}


def source(name, path):
  repo, rev = SOURCES[name]
  dst = CACHE / rev / path
  if not dst.exists():
    dst.parent.mkdir(parents=True, exist_ok=True)
    with urlopen(f'https://raw.githubusercontent.com/{repo}/{rev}/{path}', timeout=60) as src:
      data = src.read()
    dst.write_bytes(data)
  return dst.read_text()


def clean(s):
  s = re.sub(r'\[?<sup>.*?</sup>\]?(?:\([^)]*\))?', '', s, flags=re.I)
  s = re.sub(r'\[([^]]*)\]\([^)]*\)', r'\1', s)
  return ' '.join(html.unescape(re.sub('<[^>]+>', '', s)).replace('**', '').split())


def vehicles(text):
  started = False
  for line in text.splitlines():
    if not line.lstrip().startswith('|'):
      if started:
        break
      continue
    cells = [clean(s) for s in line.strip().strip('|').split('|')[:3]]
    if len(cells) != 3 or cells[0] == 'Make' or cells[0].startswith(('-', ':')):
      continue
    started = True
    yield (cells[0] + ' ' + cells[1], cells[2])


def main():
  rows = {}
  def add(key, tag):
    rows.setdefault(key, set()).add(tag)

  for row in vehicles((HERE.parent / 'docs/CARS.md').read_text()):
    add(row, 'openpilot')
  if len(rows) != 335:
    raise ValueError(f'Review upstream vehicle list ({len(rows)})')
  for tag in SOURCES:
    if tag == 'ArnePilot':
      for brand in 'honda toyota volkswagen gm subaru hyundai mazda ford nissan chrysler'.split():
        module = ast.parse(source(tag, f'selfdrive/car/{brand}/values.py'))
        for cls in module.body:
          if isinstance(cls, ast.ClassDef) and cls.name == 'CAR':
            for field in cls.body:
              if isinstance(field, ast.Assign) and isinstance(field.value, ast.Constant) and isinstance(field.value.value, str):
                add((field.value.value, '旧版の車種識別名'), tag)
    else:
      for row in vehicles(source(tag, 'docs/CARS.md')):
        add(row, tag)
  add(('BMW E9x / E8x', '受信定義のみ'), 'opendbc')
  for platform in ('MQB', 'MQB Evo', 'MEB', 'MEB 2024', 'PQ', 'MLB'):
    add(('Volkswagen ' + platform, '受信定義のみ'), 'opendbc')
  path = HERE / 'src/main/assets/vehicles.tsv'
  with path.open('w') as f:
    for (car, package), tags in sorted(rows.items(), key=lambda item: item[0][0].casefold()):
      print(car, package, ', '.join(sorted(tags)), sep='\t', file=f)
  print(len(rows), 'distinct model/package records')


if __name__ == '__main__':
  main()
