"""Usage: python native.py CR_PROBE CR3GUI_DATA EPUB. Run from this directory."""
import csv
import statistics
import subprocess
import sys
import tempfile
from pathlib import Path

probe, data, book = map(Path, sys.argv[1:])
font = Path('../../../engine/src/main/assets/crengine/fonts/Literata-Variable.ttf')
markers = ('Автобус уходил', 'Пассажиров набралось', 'Вечер опустился')
for width in ('1094', '1216'):
    for indent, expected in [('', [0,70,0]), ('1.2em', [66,66,66]), ('0', [0,0,0])]:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/'hyph').symlink_to(data.resolve()/'hyph')
            css = (data/'epub.css').read_text()
            if indent:
                css += f'\np {{ text-indent: {indent} !important; }}\n'
            (root/'epub.css').write_text(css)
            subprocess.run([probe, '--book', book, '--css', 'epub.css', '--data', root,
                            '--font', f'Literata={font}', '--face', 'Literata', '--size-px', '56',
                            '--width-px', width, '--height-px', '2000', '--render-dpi', '336',
                            '--line-spacing', '100', '--hyphenation', 'on', '--out', root/'gaps.csv',
                            '--lines', root/'lines.txt', '--coords', root/'coords.tsv'], check=True)
            with (root/'coords.tsv').open() as stream:
                rows = list(csv.DictReader(stream, delimiter='\t'))
            left = statistics.mode(int(row['x0']) for row in rows)
            offsets = []
            for marker in markers:
                row, = (r for r in rows if r['text'].startswith(marker))
                offsets.append(int(row['x0'])-left)
            print(width, indent or 'book', offsets)
            assert offsets == expected
