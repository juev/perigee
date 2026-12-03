#!/usr/bin/env python3
"""Update the font-picker tables: uv run --with fonttools==4.59.0 engine/tools/font-coverage.py."""

import hashlib
import io
import json
from pathlib import Path
import tarfile
from urllib.request import urlopen

from fontTools.ttLib import TTFont


ASSETS = Path(__file__).resolve().parents[2] / "app/src/main/assets"
CLDR_URL = "https://registry.npmjs.org/cldr-misc-full/-/cldr-misc-full-48.0.0.tgz"
CLDR_SHA256 = "c72d7aef0022206f0c65bbad9fb3d5524078c89066febb397d94cca9e2983176"


def verified(url, sha256, size=None):
    with urlopen(url, timeout=30) as response:
        content = response.read() if size is None else response.read(size + 1)
    if hashlib.sha256(content).hexdigest() != sha256 or (size is not None and len(content) != size):
        raise ValueError(f"Unexpected download: {url}")
    return content


def exemplar_rows(archive):
    with tarfile.open(fileobj=io.BytesIO(archive)) as files:
        for member in files.getmembers():
            path = member.name.split("/")
            if len(path) != 4 or path[1] != "main" or path[3] != "characters.json":
                continue
            locale = path[2]
            pattern = json.load(files.extractfile(member))["main"][locale]["characters"].get("exemplarCharacters")
            if pattern and pattern != "[]":
                yield locale, pattern


def unicode_set(codepoints):
    ranges = []
    for point in sorted(codepoints):
        if ranges and point == ranges[-1][1] + 1:
            ranges[-1][1] = point
        else:
            ranges.append([point, point])
    return "[" + "".join(
        f"\\U{start:08X}" + (f"-\\U{end:08X}" if start != end else "")
        for start, end in ranges
    ) + "]"


def catalog_rows():
    for row in (ASSETS / "font-catalog.tsv").read_text().splitlines():
        _, size, sha256, url = row.split("\t")
        with TTFont(io.BytesIO(verified(url, sha256, int(size)))) as font:
            chars = {point for point, glyph in font.getBestCmap().items() if glyph != ".notdef"}
            yield f"{sha256}\t{unicode_set(chars)}"


sources = {}
rows = []
for locale, pattern in sorted(exemplar_rows(verified(CLDR_URL, CLDR_SHA256))):
    source = sources.setdefault(pattern, locale)
    rows.append(f"{locale}\t{pattern if source == locale else source}")
coverage = sorted(catalog_rows())
(ASSETS / "font-exemplars.tsv").write_text("\n".join(rows) + "\n", encoding="utf-8")
(ASSETS / "font-catalog-coverage.tsv").write_text("\n".join(coverage) + "\n", encoding="utf-8")
