#!/usr/bin/env python3
"""Audit pinned Cyrillic text-font candidates and optionally draw a mixed-script page."""

import argparse
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import string
import subprocess
from urllib.parse import quote

from fontTools.ttLib import TTFont

ROOT = Path(__file__).resolve().parents[3]
GOOGLE = "https://raw.githubusercontent.com/google/fonts/ea38d571f5afd617cab890d5e86377c75ced3e99/ofl"
PIARO = "https://raw.githubusercontent.com/nikolaikushner/piaro-serif/df07a8975f02ea0f841ce32b1798571ea6927771"
VARIABLE = {
    "Atkinson Hyperlegible Next": ("atkinsonhyperlegiblenext", "AtkinsonHyperlegibleNext", "wght"),
    "Bitter": ("bitter", "Bitter", "wght"),
    "Lora": ("lora", "Lora", "wght"),
    "Source Sans 3": ("sourcesans3", "SourceSans3", "wght"),
    "Source Serif 4": ("sourceserif4", "SourceSerif4", "opsz,wght"),
}
TRIAL = {"Charis SIL", "Lora", "Piaro Serif", "Source Serif 4"}
RU = set(range(0x410, 0x450)) | {0x401, 0x451}
EN = set(map(ord, string.ascii_letters))
STYLES = ("Regular", "Italic", "Bold", "BoldItalic")
SAMPLE = '''<!doctype html><html lang="ru"><head><meta charset="utf-8"><title></title></head><body>
<p>Сумерки застали нас на обратной дороге. За поворотом показалась река: над водой ещё держался свет, а вдоль берега уже темнели кусты. Мы остановились у старого моста и прислушались. За рекой кто-то щёлкнул задвижкой, и всё снова стихло.</p>
<p>Ёж шуршал в сухой траве. <em>«Ещё немного — и пойдём»,</em> — сказала Лена. <strong>На мосту не было ни души.</strong> <strong><em>Ветер стих.</em></strong></p>
<p lang="en">The path narrowed as it reached the water. Across the river, a light came on in a small house and stayed there long after the last boat had gone.</p>
</body></html>'''


def sources():
    for family, (directory, stem, axes) in VARIABLE.items():
        base = f"{GOOGLE}/{directory}"
        yield family, base + "/OFL.txt", [f"{base}/{quote(stem + style + '[' + axes + '].ttf')}" for style in ("", "-Italic")]
    yield "Piaro Serif", PIARO + "/OFL.txt", [f"{PIARO}/fonts/variable/{quote('PiaroSerif' + style + '[wght].ttf')}" for style in ("", "-Italic")]
    for family, directory, stem in (("Charis SIL", "charissil", "CharisSIL"), ("Libertinus Serif", "libertinusserif", "LibertinusSerif")):
        base = f"{GOOGLE}/{directory}"
        yield family, base + "/OFL.txt", [f"{base}/{stem}-{style}.ttf" for style in STYLES]
    base = f"{GOOGLE}/golostext"
    yield "Golos Text", base + "/OFL.txt", [base + "/GolosText%5Bwght%5D.ttf"]


def fetch(url):
    # Match the app: no redirects and an explicit 200, not just curl's --fail.
    data = subprocess.check_output(["curl", "-fsS", "--max-time", "30", "-w", "%{http_code}", url])
    assert data[-3:] == b"200", (url, data[-3:])
    return data[:-3]


def inspect(family, data, style, require_complete):
    with TTFont(BytesIO(data)) as font:
        cmap = {code: glyph for code, glyph in font.getBestCmap().items() if glyph != ".notdef"}
        em = font["head"].unitsPerEm
        os2 = font["OS/2"]
        axes = {axis.axisTag: axis for axis in font["fvar"].axes} if "fvar" in font else {}
        weight = axes.get("wght")
        italic = bool(font["head"].macStyle & 2)
        assert italic == ("Italic" in style), (family, style)
        if require_complete:
            assert RU | EN <= cmap.keys(), (family, style)
            target = 700 if "Bold" in style else 400
            if weight:
                assert weight.defaultValue == 400 and weight.minValue <= 400 < 700 <= weight.maxValue, (family, style)
            else:
                assert os2.usWeightClass == target and bool(font["head"].macStyle & 1) == (target == 700), (family, style)
            assert font["name"].getBestFamilyName() == family, family
        version = font["name"].getDebugName(5).split(";")[0]
        space = font["hmtx"][cmap[32]][0] / em
        weight_range = f"{weight.minValue:g}-{weight.maxValue:g}" if weight else str(os2.usWeightClass)
        return [version, len(RU & cmap.keys()), len(EN & cmap.keys()), f"{space:.3f}", f"{os2.sxHeight / em:.3f}", os2.usWeightClass, weight_range, ",".join(axes)]


def draw(gaps, out, family, files):
    case = out / family
    case.mkdir(exist_ok=True)
    book = out / "sample.html"
    book.write_text(SAMPLE, encoding="utf-8")
    rasters = []
    for weight in (0, 400, 700):
        png = case / str(weight)
        png.mkdir()
        result = subprocess.check_output([
            gaps, "--book", book, "--css", "htm.css", "--face", family,
            "--size-px", "36", "--width-px", "680", "--height-px", "1600",
            "--render-dpi", "320", "--line-spacing", "120", "--weight", str(weight),
            "--hyphenation", "on", "--repair", "on", "--lang", "ru",
            "--out", png / "gaps.csv", "--png", png, "--pages", "1",
            *[arg for file in files for arg in ("--font", f"{family}={file}")],
        ], text=True)
        assert f"text drawn in {family}," in result and ": 1 pages\n" in result, result
        rasters.append(next(png.glob("*.pgm")).read_bytes())
        (png / "render.log").write_text(result, encoding="utf-8")
    assert rasters[0] == rasters[1] and rasters[0] != rasters[2], family


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path, help="new output directory")
    parser.add_argument("--gaps", type=Path, help="optional patched desktop renderer")
    args = parser.parse_args()
    args.out.mkdir()
    metrics, proposed = [], []
    for family, ofl_url, urls in sources():
        license_bytes = fetch(ofl_url)
        assert b"SIL OPEN FONT LICENSE" in license_bytes and b"Version 1.1" in license_bytes, family
        (args.out / f"{family}.OFL.txt").write_bytes(license_bytes)
        cuts = []
        for style, url in zip(STYLES, urls):
            data = fetch(url)
            digest = sha256(data).hexdigest()
            metrics.append([family, style, *inspect(family, data, style, family in TRIAL), len(data), digest, url])
            if family in TRIAL:
                file = args.out / f"{digest}.ttf"
                file.write_bytes(data)
                cuts.append(file)
                proposed.append(f"{family}\t{len(data)}\t{digest}\t{url}")
        if args.gaps and family in TRIAL:
            draw(args.gaps.resolve(), args.out, family, cuts)
    if args.gaps:
        fonts = ROOT / "engine/src/main/assets/crengine/fonts"
        draw(args.gaps.resolve(), args.out, "PT Serif", sorted(fonts.glob("PTSerif-*.ttf")))
        draw(args.gaps.resolve(), args.out, "Literata", sorted(fonts.glob("Literata-*.ttf")))
    (args.out / "proposed.tsv").write_text("\n".join(sorted(proposed, key=lambda row: row.split("\t")[0])) + "\n", encoding="utf-8")
    header = "family\tstyle\tversion\trussian\tenglish\tspace_em\tx_height_em\tdefault_weight\tweight_range\taxes\tbytes\tsha256\turl"
    (args.out / "metrics.tsv").write_text(header + "\n" + "\n".join("\t".join(map(str, row)) for row in metrics) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
