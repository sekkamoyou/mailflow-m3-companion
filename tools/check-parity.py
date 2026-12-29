"""Validate the traceability table against this checkout and the Material source."""
import argparse
from collections import Counter
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("web", type=Path, nargs="?", default=ROOT.parent / "mailflow-m3" / "frontend-material")
args = parser.parse_args()
files = (args.web, ROOT / "app/src/main/java/dev/mailflow/m3")
if not (files[0] / 'src/material/MailboxToolbar.jsx').is_file():
    parser.error('Pass the path to the MailFlow M3 frontend-material directory')
counts = dict(AU=58, AC=86, IN=77, MA=97, RD=75, CO=150, SC=55, NT=41,
              GT=98, RU=113, AI=68, UI=55, AD=134)
required = {f'{prefix}-{n:03}' for prefix, count in counts.items() for n in range(1, count + 1)}
states = {'소스 대조', '일치', '부분 구현', '동작 불일치', '누락', '플랫폼 차이', '미검증'}
seen = set()
summary = Counter()
lines = {}
traces = 0
for number, row in enumerate((ROOT / 'docs/parity/features.tsv').read_text(encoding='utf8').splitlines()[1:], 2):
    fields = row.split('\t')
    if len(fields) != 11 or any(not field.strip() for field in fields):
        raise SystemExit(f'Incomplete record on line {number}')
    key, area, title, behavior, web, app, prior, notes, state, proof, ranges = fields
    if key in seen or not re.fullmatch(r'[A-Z]{2}-\d{3}', key):
        raise SystemExit(f'Invalid or duplicate feature ID {key}')
    if state not in states or (state == '일치' and proof == '—'):
        raise SystemExit(f'Review evidence for {key}')
    seen.add(key)
    for base, paths in zip(files, (web, app)):
        for path in paths.split():
            if not (base / path).is_file() or '..' in Path(path).parts or Path(path).is_absolute():
                raise SystemExit(f'{key}: invalid file {path}')
    if key in required:
        for item in ranges.split():
            match = re.fullmatch(r'((?:frontend-material|backend)/[^:]+):(\d+)-(\d+)', item)
            if not match or '..' in Path(match[1]).parts:
                raise SystemExit(f'{key}: invalid source range {item}')
            source = args.web.parent / match[1]
            if match[1].startswith('frontend-material/'):
                source = args.web / match[1].split('/', 1)[1]
            if source not in lines:
                lines[source] = len(source.read_text(encoding='utf8').splitlines())
            if not 1 <= int(match[2]) <= int(match[3]) <= lines[source]:
                raise SystemExit(f'{key}: range outside source {item}')
            traces += 1
    elif ranges != web:
        raise SystemExit(f'{key}: check new reference {ranges}')
    summary[state] += 1
if required - seen:
    raise SystemExit(f'Missing original features: {sorted(required - seen)}')
print(f'{traces} valid reference ranges')
print(f'{len(seen)} records ({len(required)} original, {len(seen - required)} new)')
for status, count in sorted(summary.items()):
    print(status, count)
