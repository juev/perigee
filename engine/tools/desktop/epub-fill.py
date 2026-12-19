"""Run with the path to gaps. Compare page boundaries on identical EPUB prose (#328)."""
import runpy
import subprocess
import sys
import tempfile
from pathlib import Path

here = Path(__file__).resolve().parent
write = runpy.run_path(str(here / 'owner-css-books.py'))['write']
prose = ''.join(f'<p>{i} ' + 'On the way home we heard the birds singing in the trees. ' * (i % 6 + 1) + '</p>'
                for i in range(36))


def pages(width, height, rule='', owner=''):
    book = root / 'prose.epub'
    write(book, 'prose', [prose, '<p>Next chapter</p>'], css=f'p {{ margin: 0 0 0.2em; {rule} }}')
    css = root / 'owner.css'
    css.write_text(owner)
    text = root / 'pages.txt'
    subprocess.run([sys.argv[1], '--book', book, '--css', 'epub.css', '--user-css', css,
                    '--font', f'Roboto={here}/fonts/Roboto-Variable.ttf', '--face', 'Roboto', '--size-px', '36',
                    '--width-px', str(width), '--height-px', str(height), '--hyphenation', 'on', '--repair', 'on',
                    '--out', root / 'lines.csv', '--text', text], check=True, stdout=subprocess.DEVNULL)
    leaves = text.read_text().split('#page,')[1:]
    assert leaves[-1].split('\n', 1)[1].strip() == 'Next chapter'
    return leaves


with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    keep = 'page-break-inside: avoid;'
    assert pages(512, 1200, keep) != pages(512, 1200), 'portrait should honor the book'
    for width in (1200, 600):
        plain = pages(width, 512)
        assert pages(width, 512, owner='p { page-break-inside: avoid; }') != plain
        for rule in (keep, 'widows: 2; orphans: 2;'):
            actual = pages(width, 512, rule)
            assert actual == plain, (width, rule, len(actual), len(plain))
