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
  'BMW-E8x-E9x': ('BMW-E8x-E9x/openpilot', '51113899d1fbe5803b2836552c55dd318a220b1c'),
  'opendbc': ('commaai/opendbc', '66b4002800e30b0ca28f91f73e7dd872da147c76'),
  'AlexandreSato': ('AlexandreSato/openpilot-mine', '4a53d6dafeba406883ecb69cbe41a9a18a05fd2e'),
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


def specs(node, known):
  # Read literals and simple platform inheritance. Never evaluate downloaded Python.
  if isinstance(node, ast.Attribute) and isinstance(node.value, ast.Name) and node.attr == 'specs':
    return known.get(node.value.id)
  if not isinstance(node, ast.Call):
    return None
  for item in node.keywords:
    if item.arg == 'wheelbase':
      if isinstance(item.value, ast.Constant) and isinstance(item.value.value, (float,int)) and 1.5 <= item.value.value <= 5:
        return item.value.value
      return None
  if isinstance(node.func, ast.Attribute) and node.func.attr == 'override':
    return specs(node.func.value, known)
  return None


def platforms(make):
  text = source('BMW-E8x-E9x', 'selfdrive/car/bmw/values.py') if make == 'bmw' else source('opendbc', f'opendbc/car/{make}/values.py')
  known = {}
  for cls in ast.parse(text).body:
    if not isinstance(cls, ast.ClassDef) or cls.name != 'CAR':
      continue
    for field in cls.body:
      if not isinstance(field, ast.Assign) or not isinstance(field.value, ast.Call) or len(field.value.args)<2:
        continue
      identifier = field.targets[0].id
      cfg = field.value
      docs, dimensions = cfg.args[:2]
      wheelbase = known[identifier] = specs(dimensions, known)
      if not isinstance(docs, (ast.List,ast.Tuple)) or not isinstance(cfg.func, ast.Name):
        continue
      # A suggestion is shown only for known signal layouts. A name alone cannot
      # enable CAN, and we never map CAN FD variants to the classic signal parser.
      profile = {
        'VolkswagenMLBPlatformConfig':'MLB', 'VolkswagenMQBPlatformConfig':'MQB',
        'VolkswagenMEBPlatformConfig':'MEB', 'VolkswagenPQPlatformConfig':'PQ',
        'BmwPlatformConfig':'BMW_FORK', 'HyundaiPlatformConfig':'HYUNDAI',
        'HondaNidecPlatformConfig':'HONDA', 'HondaBoschPlatformConfig':'HONDA',
        'ToyotaTSS2PlatformConfig':'TOYOTA', 'SubaruPlatformConfig':'SUBARU',
      }.get(cfg.func.id, 'NONE')
      if identifier == 'VOLKSWAGEN_ID4_MK2':
        profile='MEB24'
      for doc in docs.elts:
        if isinstance(doc, ast.Call) and doc.args and isinstance(doc.args[0], ast.Constant) and isinstance(doc.args[0].value,str):
          name = doc.args[0].value
          yield name, identifier, wheelbase, profile
          if make == 'ford':
            for flag, label in [('hybrid','Hybrid'), ('plug_in_hybrid','Plug-in Hybrid')]:
              if any(k.arg==flag and isinstance(k.value,ast.Constant) and k.value.value is True for k in doc.keywords):
                model, years = name.rsplit(' ', 1)
                yield f'{model} {label} {years}', identifier, wheelbase, profile


def write_platforms(rows):
  eligible = {name for (name,_),tags in rows.items() if tags & {'openpilot', 'BMW-E8x-E9x'}}
  # The pinned opendbc revision extends these three year ranges beyond
  # openpilot v1.0.1. Restrict the suggestions to the published v1.0.1 subset.
  subsets = {'Honda Ridgeline 2017-26':'Honda Ridgeline 2017-25',
             'Honda Civic Hatchback 2022-26':'Honda Civic Hatchback 2022-24',
             'Honda CR-V Hybrid 2023-27':'Honda CR-V Hybrid 2023-26'}
  found = {}
  for make in 'bmw body byd chrysler ford gm honda hyundai mazda mg nissan psa rivian subaru tesla toyota volkswagen'.split():
    for name, identifier, base, profile in platforms(make):
      name = subsets.get(name,name)
      if name in eligible:
        found.setdefault(name,set()).add((identifier,base,profile))
  if set(found) != eligible or any(len(v) != 1 for v in found.values()):
    raise ValueError(f'Check platform coverage or ambiguous records: {eligible-set(found)}')
  # VW Japan VPR25-002: hatchback only. This local profile never supplies live signals.
  found['Volkswagen Golf 8.5 日本仕様 2025'] = {('Golf 8.5 診断専用', 2.62, 'GOLF85')}
  count=0
  with (HERE / 'src/main/assets/platforms.tsv').open('w') as f:
    for name, choices in sorted(found.items()):
      if len(choices)!=1:
        continue
      ident, base, profile=next(iter(choices))
      print(name,ident,base or '',profile,sep='\t',file=f)
      count+=1
  print(count,'unique platform matches')


def main():
  rows = {}
  def add(key, tag):
    rows.setdefault(key, set()).add(tag)

  for row in vehicles((HERE.parent / 'docs/CARS.md').read_text()):
    add(row, 'openpilot')
  if len(rows) != 335:
    raise ValueError(f'Review upstream vehicle list ({len(rows)})')
  for tag in SOURCES:
    if tag == 'opendbc':
      continue
    if tag == 'BMW-E8x-E9x':
      for row in vehicles(source(tag, 'docs/CARS.md')):
        if row[0].startswith('BMW '):
          add(row,tag)
    elif tag in ('ArnePilot', 'AlexandreSato'):
      brands = 'honda toyota volkswagen gm subaru hyundai mazda ford nissan chrysler'.split()
      if tag == 'AlexandreSato':
        brands.append('tesla')
      for brand in brands:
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
  add(('Volkswagen Golf 8.5 日本仕様 2025', 'ゴルフ8.5 ハッチバック / MIB4 / 実車未確認'), 'Droidpilot')
  for platform in ('MQB', 'MQB Evo', 'MEB', 'MEB 2024', 'PQ', 'MLB'):
    add(('Volkswagen ' + platform, '受信定義のみ'), 'opendbc')
  path = HERE / 'src/main/assets/vehicles.tsv'
  with path.open('w') as f:
    for (car, package), tags in sorted(rows.items(), key=lambda item: item[0][0].casefold()):
      print(car, package, ', '.join(sorted(tags)), sep='\t', file=f)
  print(len(rows), 'distinct model/package records')
  write_platforms(rows)


if __name__ == '__main__':
  main()
