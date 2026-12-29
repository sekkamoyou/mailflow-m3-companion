"""Check the Android interface catalogs and literal Kotlin tr() references."""
from collections import Counter
from pathlib import Path
import json
import re

MAIN = Path(__file__).resolve().parents[1] / 'app/src/main'
assets = MAIN / 'assets/i18n'
expected = {'cs', 'de', 'en', 'es', 'fr', 'it', 'pl', 'ptBR', 'ru', 'zhCN'}
if {p.stem for p in assets.glob('*.json')} != expected:
    raise SystemExit('Unexpected or missing locale in assets/i18n')
source = set()
for file in (MAIN / 'java/dev/mailflow/m3').glob('*.kt'):
    for match in re.finditer(r'\btr\(\s*("(?:[^"\\]|\\.)*")', file.read_text(encoding='utf8')):
        literal = match[1]
        if not re.search('[가-힣]', literal):
            continue
        source.add(json.loads(literal))

def placeholders(value):
    return Counter(re.findall(r'\{\d+\}', value))

keys = None
for locale in sorted(expected):
    pairs = json.loads((assets / f'{locale}.json').read_text(encoding='utf8'), object_pairs_hook=list)
    current = set(dict(pairs))
    if len(current) != len(pairs):
        raise SystemExit(f'{locale}: duplicate key')
    if keys is None:
        keys = current
    if current != keys or not source <= current:
        raise SystemExit(f'{locale}: mismatched keys {(current ^ keys) | (source - current)}')
    for key, text in pairs:
        if (not isinstance(text, str) or not text.strip() or re.search('[가-힣]', text)
                or placeholders(key) != placeholders(text)):
            raise SystemExit(f'{locale}: invalid translation for {key!r}')
print(f'{len(expected)} catalogs, {len(keys)} keys each, {len(source)} distinct Korean tr() literals')
