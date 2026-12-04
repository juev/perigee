#!/usr/bin/env python3
"""Compare local justification-repair thresholds on pinned public Russian prose."""
import argparse
from collections import defaultdict
import csv
from hashlib import sha256
from itertools import product
import os
from pathlib import Path
import re
import runpy
from statistics import median
import subprocess

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
TOOLS = runpy.run_path(str(HERE / 'word-space-sweep.py'))
TRIGGERS = ('0.75', '0.65', '0.60')


def gap(row):
    return (int(row['space_px']) + int(row['extra_px']) / int(row['gaps'])) / int(row['size_px'])


def maxima(rows):
    out = defaultdict(float)
    for row in rows:
        node = row['node']
        out[node] = max(out[node], gap(row))
    return dict(out)


def shifted(before, after):
    assert before.keys() == after.keys(), 'eligible paragraph set changed'
    return (sum(after[n] < before[n] - 0.05 for n in before),
            sum(after[n] > before[n] + 0.05 for n in before),
            sum(before[n] <= 0.75 < after[n] for n in before))


def main():
    assert shifted({'a': .8, 'b': .6, 'c': .5}, {'a': .7, 'b': .8, 'c': .52}) == (1, 1, 1)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('gaps', 'andika', 'chekhov-html', 'austen-text', 'out'):
        parser.add_argument('--' + name, required=True, type=Path)
    args = parser.parse_args()
    for path in (args.gaps, args.andika, args.chekhov_html, args.austen_text):
        if not path.is_file():
            parser.error(f'not a file: {path}')
    args.out.mkdir()
    digest = lambda path: sha256(path.read_bytes()).hexdigest()
    assert digest(args.andika) == '694d12d0f3fb2be696dbbde93eee3ccbdee766751d836eb1fbe8aab2d439d38a'
    book, source = TOOLS['make_books'](args.chekhov_html, args.austen_text, args.out)['ru-US']
    assert digest(book) == '095f952550303d4e8ffae780449e53e987d14d551f666b6b2c02cadd28f13d4a'
    css = args.out / 'reader.css'
    css.write_text('p { margin-top: 0; margin-bottom: 0.2em; text-indent: 1.2em; }\n')
    fonts = {'Andika': args.andika.resolve(),
             'PT Serif': ROOT / 'engine/src/main/assets/crengine/fonts/PTSerif-Regular.ttf'}
    for name, path in [('gaps', args.gaps), ('Russian FB2', book), *fonts.items()]:
        print(f'{name} SHA-256: {digest(path)}', flush=True)

    # Only the local-repair trigger changes; exclude any ambient desktop experiment flags.
    env = {k: v for k, v in os.environ.items() if not k.startswith('PERIGEE_GAPS_')}
    with (args.out / 'summary.csv').open('w', newline='') as stream:
        writer = csv.writer(stream, lineterminator='\n')
        writer.writerow('face width trigger space_px lines single p50 p90 p99 max over_075 over_1 hyphen pages paragraphs improved worsened new_over_075 layout_ms_1 layout_ms_2 layout_ms_3'.split())
        for (face, font), width in product(fonts.items(), (900, 1300)):
            results = defaultdict(list)
            base_space = None
            for repeat, order in enumerate((TRIGGERS, TRIGGERS[::-1], TRIGGERS[1:] + TRIGGERS[:1])):
                for trigger in order:
                    out = args.out / f'{face.replace(" ", "-")}-{width}-{trigger}-{repeat + 1}'
                    out.mkdir()
                    argv = [str(args.gaps.resolve()), '--book', str(book.resolve()), '--font', f'{face}={font}',
                            '--face', face, '--size-px', '43', '--width-px', str(width), '--height-px', '1900',
                            '--render-dpi', '336', '--weight', '0', '--hyphenation', 'on', '--lang', 'ru-US',
                            '--repair', 'on', '--user-css', str(css.resolve()), '--space-width-scale', '100',
                            '--out', str(out / 'gaps.csv'), '--text', str(out / 'text.txt')]
                    if face == 'Andika' and width == 900 and repeat == 0:
                        argv += ['--png', str(out)]
                    log = subprocess.check_output(argv, env=dict(env, PERIGEE_GAPS_REPAIR_TRIGGER=trigger),
                                                  stderr=subprocess.STDOUT, text=True, timeout=60)
                    (out / 'render.log').write_text(log)
                    rows = TOOLS['read_gaps'](out / 'gaps.csv')
                    assert rows and all(r['face'] == face and r['size_px'] == '43' for r in rows), log
                    if base_space is None:
                        base_space = rows[0]['space_px']
                    assert all(r['space_px'] == base_space and r['capped'] == '0' for r in rows), log
                    pages = int(re.search(r': (\d+) pages$', log, re.M)[1])
                    ms = int(re.search(r'Render\(\) (\d+) ms', log)[1])
                    text = iter(re.sub(r'^#page,\d+\n', '', (out / 'text.txt').read_text(), flags=re.M))
                    assert all(c in text for c in source), out.name
                    results[trigger].append((TOOLS['summary'](rows), maxima(rows), pages, ms, digest(out / 'gaps.csv')))
            before = results[TRIGGERS[0]][0][1]
            for trigger, values in results.items():
                stats, after, pages, _, check = values[0]
                assert all((s, a, p, h) == (stats, after, pages, check) for s, a, p, _, h in values)
                writer.writerow([face, width, trigger, base_space, *stats, pages, len(before),
                                 *shifted(before, after), *(v[3] for v in values)])
                print(face, width, trigger, stats, pages, shifted(before, after),
                      'median_ms', median(v[3] for v in values), flush=True)


if __name__ == '__main__':
    main()
