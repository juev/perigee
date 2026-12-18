"""Measure registered JPEG triples. Pass nine files in capture order."""
import csv
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter


def coverage(path, top, bottom):
    with Image.open(path) as image:
        assert image.size == (1272, 2772)
        y = np.asarray(image.crop((0, top, 1272, bottom)).convert("L"), float)
    paper = y[0, 0]
    distance = abs(y - paper)
    # Sample ink inside solid strokes, away from JPEG edges.
    solid = Image.fromarray((distance > .8 * distance.max()).astype("uint8"))
    ink = np.median(y[np.asarray(solid.filter(ImageFilter.MinFilter(5))) > 0])
    assert abs(ink - paper) > 100
    return np.clip((y - paper) / (ink - paper), 0, 1)


def measure(target, reference, split):
    rows = lambda m: (m > .5).sum(axis=1) > 4
    assert np.array_equal(rows(reference), rows(target))
    diff = target - reference
    mid = abs(reference - .5) < .05
    area = lambda m: m[m > .05].sum()
    overlap = ((target > .5) & (reference > .5)).sum() / ((target > .5) | (reference > .5)).sum()
    # Fit only on upright text. Hold out the last two lines (italic and bold).
    x = np.linspace(0, 1, 11)
    delta = [np.median(diff[:split][abs(reference[:split] - t) < .018]) for t in x[1:-1]]
    curve = x + np.r_[0, delta, 0]
    assert np.all(np.diff(curve) >= 0)
    b = reference[split:]
    edges = (b > .1) & (b < .9)
    error = lambda prediction: abs(prediction - target[split:][edges]).mean()
    return [overlap, area(target) / area(reference) - 1, np.median(diff[mid]),
            error(b[edges]), error(np.interp(b[edges], x, curve)), *delta]


if __name__ == "__main__":
    files = sys.argv[1:]
    assert len(files) == len(set(files)) == 9
    rows = []
    for top, bottom, split, base, targets in [(120, 970, 660, 2, (1, 3)),
                                             (120, 1080, 760, 6, (5, 4)),
                                             (560, 1820, 980, 9, (8, 7))]:
        reference = coverage(files[base - 1], top, bottom)
        for n in targets:
            values = measure(coverage(files[n - 1], top, bottom), reference, split)
            rows.append([base, n, *[f"{100 * v:.3f}" for v in values]])
    with Path(__file__).with_name("pairs.csv").open("w", newline="") as output:
        writer = csv.writer(output, lineterminator="\n")
        writer.writerow(["base", "target", "iou_pct", "area_change_pct", "mid_pp", "raw_mae_pp",
                         "fit_mae_pp", *[f"delta_{i}0_pp" for i in range(1, 10)]])
        writer.writerows(rows)
