#!/usr/bin/env python3
"""Check and render the optional reading fonts. Needs fontTools and a built gaps CLI."""

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import subprocess
from urllib.request import urlopen

from fontTools.ttLib import TTFont


ROOT = Path(__file__).resolve().parents[3]
CATALOG = ROOT / "app/src/main/assets/font-catalog.tsv"
ALTERNATIVES = {
    "Atkinson Hyperlegible Next": "https://raw.githubusercontent.com/google/fonts/afbb27a87bc4be2b0005e17c144831438e82ab37/ofl/atkinsonhyperlegiblenext/AtkinsonHyperlegibleNext%5Bwght%5D.ttf",
    "Lexend": "https://raw.githubusercontent.com/google/fonts/e2332cf862ac3145c0ee5f24f04f4c1819b2410b/ofl/lexend/Lexend%5Bwght%5D.ttf",
}
RUSSIAN = set(range(0x410, 0x450)) | {0x401, 0x451}
ADDITIONS = ("Alegreya", "Andika", "Inter", "OpenDyslexic", "Piazzolla", "Source Sans 3", "Tinos")


def fetch(url, limit):
    with urlopen(url, timeout=30) as response:
        return response.read(limit + 1)


def inspect(data, label):
    with TTFont(BytesIO(data)) as font:
        cmap = {cp: glyph for cp, glyph in font.getBestCmap().items() if glyph != ".notdef"}
        em = font["head"].unitsPerEm
        weight = next((axis.defaultValue for axis in font["fvar"].axes if axis.axisTag == "wght"), None) if "fvar" in font else font["OS/2"].usWeightClass
        real_name = font["name"].getBestFamilyName()
        style = font["name"].getBestSubFamilyName()
        version = font["name"].getDebugName(5).split(";")[0]
        coverage = len(RUSSIAN & cmap.keys())
        print(f"{label}: {real_name} {style}, {version}, weight {weight:g}, Russian {coverage}/66, "
              f"space {font['hmtx'][cmap[32]][0] / em:.3f} em, x-height {font['OS/2'].sxHeight / em:.3f} em")
        return real_name, style, weight, coverage


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("gaps", type=Path)
    parser.add_argument("out", type=Path, help="new output directory")
    args = parser.parse_args()
    args.out.mkdir()
    book = args.out / "styles.html"
    book.write_text('''<!doctype html><html lang="ru"><head><meta charset="utf-8"><title>Шрифты</title></head><body>
<p>АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ</p>
<p>абвгдеёжзийклмнопрстуфхцчшщъыьэюя</p>
<p><em>Ёж у ежа — съёмка.</em></p>
<p><strong>Ёж у ежа — съёмка.</strong></p>
<p><strong><em>Ёж у ежа — съёмка.</em></strong></p>
<p>The quick brown fox jumps over the lazy dog.</p>
</body></html>''', encoding="utf-8")
    catalog = {name: [] for name in ADDITIONS}
    for row in CATALOG.read_text().splitlines():
        family, size, digest, url = row.split("\t")
        if family not in catalog:
            continue
        size = int(size)
        data = fetch(url, size)
        assert len(data) == size and hashlib.sha256(data).hexdigest() == digest, url
        name, style, weight, coverage = inspect(data, url.rsplit("/", 1)[-1])
        assert name == family and coverage == len(RUSSIAN), url
        if not catalog[family]:
            assert (style, weight) == ("Regular", 400), url
        # Use the same hashed .ttf path as the app, even for OpenType CFF data.
        path = args.out / f"{digest}.ttf"
        path.write_bytes(data)
        catalog[family].append(path)
    for family, files in catalog.items():
        assert len(files) == (2 if family in ("Alegreya", "Inter") else 4), family
        pages = {}
        for weight in (0, 400, 700):
            output = args.out / f"{family}-{weight}"
            output.mkdir()
            result = subprocess.run([
                args.gaps.resolve(), "--book", book, "--css", "htm.css", "--face", family,
                "--size-px", "36", "--width-px", "680", "--height-px", "1100", "--render-dpi", "320",
                "--weight", str(weight), "--hyphenation", "on", "--repair", "on", "--lang", "ru",
                "--out", output / "gaps.csv", "--png", output, "--pages", "1",
                *[arg for path in files for arg in ("--font", f"{family}={path}")],
            ], text=True, stdout=subprocess.PIPE, check=True)
            for line in result.stdout.splitlines():
                if line.startswith("size:"):
                    print(f"{family} requested {weight}: {line}")
            assert f"text drawn in {family}," in result.stdout and ": 1 pages\n" in result.stdout, result.stdout
            pages[weight] = next(output.glob("*.pgm")).read_bytes()
        assert pages[0] == pages[400], f"{family} automatic weight differed from Regular"
        assert pages[0] != pages[700], f"{family} manual bold had no effect"
    for family, url in ALTERNATIVES.items():
        data = fetch(url, 2_000_000)
        assert len(data) <= 2_000_000
        inspect(data, family)


if __name__ == "__main__":
    main()
