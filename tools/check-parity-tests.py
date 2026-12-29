"""Validate feature-to-test references and, optionally, full Gradle and Android test runs."""
import argparse
from collections import Counter
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
TABLE = ROOT / 'docs/parity'
PACKAGE = 'dev.mailflow.m3.'


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def declarations(source_set):
    names = set()
    for file in (ROOT / 'app/src' / source_set / 'java').rglob('*.kt'):
        text = file.read_text(encoding='utf8')
        for method in re.findall(r'@Test(?:\([^)]*\))?\s+(?:public )?fun (\w+)\(', text):
            key = file.stem + '.' + method
            require(key not in names, f'Duplicate {key}')
            names.add(key)
    require(names, f'No tests in {source_set}')
    return names


def references(known):
    features = [s.split('\t')[0] for s in (TABLE / 'features.tsv').read_text(encoding='utf8').splitlines()[1:]]
    mapped = {}
    for row in (TABLE / 'tests.tsv').read_text(encoding='utf8').splitlines()[1:]:
        columns = row.split('\t')
        require(len(columns) == 2 and columns[1].strip(), f'Malformed row {row}')
        key, field = columns
        require(key not in mapped, f'Duplicate feature {key}')
        tests = [] if field == '-' else field.split()
        require(len(set(tests)) == len(tests), f'Repeated test for {key}')
        require(set(tests) <= known, f'{key} unknown tests {set(tests) - known}')
        mapped[key] = set(tests)
    require(list(mapped) == features, 'Feature IDs or order differ between tests.tsv and features.tsv')
    return mapped


def junit(folder):
    for file in folder.glob('TEST-*.xml'):
        suite = ET.parse(file).getroot()
        for case in suite.iter('testcase'):
            key = case.attrib['classname'].removeprefix(PACKAGE) + '.' + case.attrib['name']
            require(not any(case.find(tag) is not None for tag in ('skipped', 'failure', 'error')), f'{key} did not pass')
            yield key


def instrument(file):
    # am instrument -r -w provides one start (1) and terminal status (0 on success) per test.
    data = file.read_text(encoding='utf8')
    info = {}
    started = set()
    count = 0
    for line in data.splitlines():
        if line.startswith('INSTRUMENTATION_STATUS: '):
            key, _, value = line[24:].partition('=')
            info[key] = value
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            status = int(line.split()[-1])
            name = info.get('class', '').removeprefix(PACKAGE) + '.' + info.get('test', '')
            require(info.get('test') and info.get('class'), f'{file}: missing test name')
            if status == 1:
                require(name not in started, f'{file}: duplicate start for {name}')
                started.add(name)
            else:
                require(status == 0 and name in started, f'{file}: {name} did not pass ({status})')
                started.remove(name)
                count += 1
                yield name
            info.clear()
    require(not started and count and f'OK ({count} test' in data and
            data.rstrip().endswith('INSTRUMENTATION_CODE: -1'), f'Incomplete instrumentation run in {file}')


def verify(label, results, declared):
    counts = Counter(results)
    require(counts == Counter(declared), f'{label} missing {declared - counts.keys()}, '
            f'unexpected {counts.keys() - declared}, duplicates {[n for n in counts if counts[n] > 1]}')
    print(f'{label} passed {len(counts)} tests')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--junit', type=Path, help='Gradle testDebugUnitTest XML directory')
    parser.add_argument('--android', type=Path, action='append', default=[], help='Complete am instrument -r -w log')
    args = parser.parse_args()
    unit, ui = declarations('test'), declarations('androidTest')
    refs = references(unit | ui)
    print(f'{len(refs)} features, {sum(bool(t) for t in refs.values())} with direct test references, '
          f'{sum(bool(t & ui) for t in refs.values())} with Android test references')
    if args.junit:
        verify('JVM', junit(args.junit), unit)
    for log in args.android:
        verify(log.name, instrument(log), ui)


if __name__ == '__main__':
    main()
