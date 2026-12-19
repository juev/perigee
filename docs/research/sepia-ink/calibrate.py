"""Calibrate fixed Sepia inks. Pass a scratch directory for verified font files and results."""
import csv
import hashlib
import sys
from pathlib import Path
from urllib.request import urlopen

import numpy as np
from fontTools.ttLib import TTFont
from PIL import ImageFont

root = Path(__file__).resolve().parents[3]
out = Path(sys.argv[1])
out.mkdir(exist_ok=True, parents=True)
assets = root / 'engine/src/main/assets/crengine/fonts'
fonts = {'Literata': assets/'Literata-Variable.ttf', 'PT Serif': assets/'PTSerif-Regular.ttf',
         'Roboto': root/'engine/tools/desktop/fonts/Roboto-Variable.ttf'}


def cached(size, digest, url):
    path = out / (digest + '.ttf')
    data = path.read_bytes() if path.exists() else urlopen(url, timeout=30).read(size + 1)
    if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(url)
    if not path.exists():
        path.write_bytes(data)
    return path


fonts['Noto Serif'] = cached(
    1887192, '4d8e6761424656867019081a1a01336f3cb086982682698714054fc33f782713',
    'https://raw.githubusercontent.com/google/fonts/ea38d571f5afd617cab890d5e86377c75ced3e99/'
    'ofl/notoserif/NotoSerif%5Bwdth,wght%5D.ttf')
for row in (root/'app/src/main/assets/font-catalog.tsv').read_text().splitlines():
    name, size, digest, url = row.split('\t')
    if name not in fonts:
        fonts[name] = cached(int(size), digest, url)

paper = np.array([240,222,199])
current = np.array([100,77,50])
fixed = np.array([43,31,19])
probe = 'По тропинке вдоль озера шёл ёж. Солнце скрылось за лесом.'
samples = {
    'Noto Sans Mongolian': 'ᠮᠣᠩᠭᠣᠯ ᠪᠢᠴᠢᠭ ᠤᠨ ᠨᠣᠮ',
    'Noto Sans JP': '朝の川には薄い霧が立ち、小さな舟が見えた。',
    'Noto Sans KR': '아침 강에 안개가 엷게 깔리고 작은 배가 보였다.',
    'Noto Sans SC': '清晨河面上飘着薄雾，远处有一条小船。',
    'Noto Sans TC': '清晨河面上飄著薄霧，遠處有一條小船。',
}

def density(face, line):
    mask = np.asarray(face.getmask(line, mode='L'), dtype=float)
    return mask.sum() / (255 * face.getlength(line) * face.size)

def luminance(rgb):
    c = rgb / 255
    return np.where(c <= .04045, c / 12.92, ((c + .055) / 1.055)**2.4) @ [.2126,.7152,.0722]

def measure(name, path):
    line = samples.get(name, probe)
    with TTFont(path) as font:
        assert set(map(ord, line)) <= font.getBestCmap().keys(), name
        axes = font['fvar'].axes if 'fvar' in font else []
        values = [400 if a.axisTag == 'wght' else a.defaultValue for a in axes]
        assert font['OS/2'].usWeightClass == 400 or any(a.axisTag == 'wght' for a in axes)
    for px in (49, 63, 84):
        face = ImageFont.truetype(path, px)
        if values:
            face.set_variation_by_axes(values)
        yield density(face, line)


measurements = {n: list(measure(n, p)) for n, p in sorted(fonts.items())}
pilot = ['Alegreya', 'Literata', 'OpenDyslexic', 'PT Serif', 'Roboto', 'Source Serif 4']
ref = np.median([measurements[n][1] for n in pilot])
with (out/'inks.csv').open('w', newline='') as f:
    writer = csv.writer(f, lineterminator='\n')
    writer.writerow(['face', 'density49', 'density63', 'density84', 'rgb', 'contrast'])
    for name, densities in measurements.items():
        gain = np.clip(ref / densities[1], .85, 1.23)
        ink = np.rint(paper - gain * (paper - (current + fixed) / 2)).astype(int)
        if luminance(ink) > luminance(current):
            ink = current
        contrast = (luminance(paper) + .05) / (luminance(ink) + .05)
        assert contrast >= 6 and min(densities) > 0
        writer.writerow([name, *(round(x, 5) for x in densities), '%02X%02X%02X' % tuple(ink), round(contrast, 2)])
