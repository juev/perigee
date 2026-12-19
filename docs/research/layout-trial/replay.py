"""Check the page measurements and print the table in README.md."""

import csv
from itertools import groupby
from pathlib import Path
from statistics import median

here = Path(__file__).resolve().parent
with (here / "pages.csv").open() as source:
    rows = list(csv.DictReader(source))

for (case, engine), pages in groupby(rows, lambda r: (r["case"], r["engine"])):
    pages = list(pages)
    assert [int(p["page"]) for p in pages] == list(range(1, len(pages) + 1))
    bottom = [int(p["blank_bottom"]) for p in pages]
    assert all(0 <= b < 640 for b in bottom)
    gaps = [int(g) for p in pages for g in p["full_line_gaps"].split()]
    bands = sum(int(p["bands"]) for p in pages)
    print(
        f"| {case} | {engine} | {len(pages)} | {bands} | {median(gaps):g} | {max(gaps)} | {median(bottom[:-1]):g} |"
    )
