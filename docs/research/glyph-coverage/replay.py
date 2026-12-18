"""Replay measured profiles on public phone rasters, without the original JPEGs."""
import csv
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parent
with (ROOT / "pairs.csv").open() as f:
    curves = {int(row["target"]): [float(row[f"delta_{i}0_pp"]) / 100 for i in range(1, 10)]
              for row in csv.DictReader(f)}
levels = np.arange(256) / 255
profiles = {"unchanged": levels}
for target in (4, 7):
    delta = np.interp(levels, np.linspace(0, 1, 11), [0, *curves[target], 0])
    profiles[f"sample-{target}"] = np.round(255 * (levels + delta)) / 255


ink, paper = np.array([100, 77, 50]), np.array([240, 222, 199])
files = sorted((ROOT.parent / "opendyslexic-webview/phone").glob("*.png"))
assert len(files) == 6
sheet = Image.new("RGB", (580 * len(profiles), 260 * len(files)))
for j, (label, lut) in enumerate(profiles.items()):
    assert lut[0] == 0 and lut[-1] == 1 and np.all(np.diff(lut) >= 0)
    gray = 255 - np.rint(255 * lut).astype(int)
    colors = (ink + gray[:, None] * (paper - ink) // 255).astype("uint8")
    assert np.array_equal(colors[[0, 255]], [paper, ink])
    for i, path in enumerate(files):
        with Image.open(path) as im:
            assert im.size == (800, 1210)
            alpha = 255 - np.asarray(im.convert("L").crop((0, 940, 580, 1200)))
        gain = lut[alpha].sum() / levels[alpha].sum() - 1
        print(label, path.stem, f"{gain:.2%}")
        sheet.paste(Image.fromarray(colors[alpha]), (580 * j, 260 * i))
sheet.save(ROOT / "sepia.png")
