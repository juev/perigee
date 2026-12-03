#!/usr/bin/env python3
"""Measure nominal-space scaling on plain Russian and English FB2 prose."""
import argparse
import csv
from hashlib import sha256
from html import escape, unescape
from itertools import product
from pathlib import Path
import re
from statistics import median
import subprocess

ROOT = Path(__file__).resolve().parents[3]


def make_books(chekhov, austen, out):
    ru = chekhov.read_text(encoding='utf-8').split('<p>Говорили, что на набережной', 1)[1]
    ru = ('<p>Говорили, что на набережной' + ru).split('class="ws-noexport"', 1)[0]
    ru = [unescape(re.sub(r'<[^>]+>', '', p)).strip() for p in re.findall(r'<p>(.*?)</p>', ru, re.S)]
    ru = [p for p in ru if len(p) > 100 and not re.search(r'https?://|\[править\]', p)][:100]
    en = austen.read_text(encoding='utf-8-sig')
    en = en[en.index('It is a truth universally acknowledged'):]
    en = [re.sub(r'\s+', ' ', p).strip() for p in re.split(r'\n\s*\n', en) if len(p) > 100][:110]
    assert len(ru) == 77 and len(en) == 110, 'unexpected public-domain corpus'
    books = {}
    for lang, dictionary, paragraphs in (('ru', 'ru-US', ru), ('en', 'en', en)):
        path = out / f'{lang}.fb2'
        body = ''.join(f'<p>{escape(p)}</p>' for p in paragraphs)
        path.write_text('<?xml version="1.0" encoding="UTF-8"?>'
                        '<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info>'
                        f'<book-title>Corpus</book-title><lang>{lang}</lang></title-info></description>'
                        f'<body><section>{body}</section></body></FictionBook>', encoding='utf-8')
        books[dictionary] = path, re.sub(r'\s+', '', ''.join(paragraphs))
    return books


def read_gaps(path):
    with path.open() as stream:
        rows = {}
        for row in csv.DictReader(line for line in stream if not line.startswith('#')):
            if int(row['gaps']) > 0:
                rows[row['node'], row['y']] = row
    return list(rows.values())


def summary(rows):
    gaps = sorted((int(r['space_px']) + int(r['extra_px']) / int(r['gaps'])) /
                  int(r['size_px']) for r in rows)
    return [len(gaps), sum(int(r['gaps']) == 1 for r in rows), median(gaps),
            gaps[(90 * len(gaps) - 1) // 100], gaps[(99 * len(gaps) - 1) // 100],
            gaps[-1], sum(g > 0.75 for g in gaps), sum(g > 1 for g in gaps),
            sum(int(r['hyphen']) for r in rows)]


def self_check():
    base = dict(space_px='20', extra_px='10', gaps='2', size_px='40', hyphen='0')
    wide = dict(base, extra_px='30', gaps='1', hyphen='1')
    assert summary([base, wide]) == [2, 1, 0.9375, 1.25, 1.25, 1.25, 1, 1, 1]


def main():
    self_check()
    p = argparse.ArgumentParser(description=__doc__)
    for flag in ('gaps', 'opendyslexic', 'chekhov-html', 'austen-text', 'out'):
        p.add_argument(f'--{flag}', required=True, type=Path)
    args = p.parse_args()
    for path in (args.gaps, args.opendyslexic, args.chekhov_html, args.austen_text):
        if not path.is_file():
            p.error(f'not a file: {path}')
    args.out.mkdir()
    css = args.out / 'reader.css'
    css.write_text('p { margin-top: 0; margin-bottom: 0.2em; text-indent: 1.2em; }\n')
    fonts = {'OpenDyslexic': args.opendyslexic,
             'PT Serif': ROOT / 'engine/src/main/assets/crengine/fonts/PTSerif-Regular.ttf'}
    books = make_books(args.chekhov_html, args.austen_text, args.out)
    for name, path in (('gaps', args.gaps), *fonts.items(), *((lang, book) for lang, (book, _) in books.items())):
        print(f'{name} SHA-256: {sha256(path.read_bytes()).hexdigest()}', flush=True)
    with (args.out / 'summary.csv').open('w', newline='') as stream:
        w = csv.writer(stream, lineterminator='\n')
        w.writerow('face lang width scale space_px lines single p50 p90 p99 max over_075 over_1 hyphen pages layout_ms'.split())
        baseline_spaces = {}
        for (face, font), (lang, (book, source)), width, scale in product(fonts.items(), books.items(), (900, 1300), (100, 75, 60, 50)):
            name = '-'.join((face.replace(' ', '-'), lang, str(width), str(scale)))
            out = args.out / name
            out.mkdir()
            csv_path = out / 'gaps.csv'
            text_path = out / 'text.txt'
            cmd = [str(args.gaps.resolve()), '--book', str(book.resolve()), '--font', f'{face}={font.resolve()}',
                   '--face', face, '--size-px', '43', '--width-px', str(width), '--height-px', '1900',
                   '--render-dpi', '336', '--weight', '0', '--hyphenation', 'on', '--lang', lang,
                   '--repair', 'on', '--user-css', str(css.resolve()), '--space-width-scale', str(scale),
                   '--out', str(csv_path.resolve()), '--text', str(text_path.resolve())]
            log = subprocess.check_output(cmd, stderr=subprocess.STDOUT, text=True, timeout=60)
            (out / 'render.log').write_text(log)
            rows = read_gaps(csv_path)
            pages = re.search(r': (\d+) pages$', log, re.M)
            layout_ms = re.search(r'Render\(\) (\d+) ms', log)
            assert rows and pages and layout_ms and all(r['face'] == face for r in rows), log
            key = (face, lang, width)
            if scale == 100:
                baseline_spaces[key] = int(rows[0]['space_px'])
            base_space = baseline_spaces[key]
            assert all(int(r['space_px']) == base_space * scale // 100 for r in rows), name
            # Page text can repeat boundary fragments after reflow; require ordered source coverage.
            text = iter(re.sub(r'^#page,\d+\n', '', text_path.read_text(), flags=re.M))
            assert all(c in text for c in source), name
            w.writerow((face, lang, width, scale, rows[0]['space_px'], *summary(rows), pages[1], layout_ms[1]))
            stream.flush()


if __name__ == '__main__':
    main()
