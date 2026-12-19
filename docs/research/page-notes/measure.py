"""Visible ink only. Arguments: light native, Foliate reader, Foliate book JPEGs."""
from itertools import groupby
from statistics import median
from sys import argv
from PIL import Image

for path, top, n in zip(argv[1:], [560, 850, 850], [15, 14, 14], strict=True):
    im = Image.open(path).convert('L')
    assert im.size == (1272, 2772)
    for threshold in (100, 140):
        mask = im.point(lambda v: 255 * int(v < threshold))
        rows = (i for i, ink in enumerate(mask.getprojection()[1]) if ink and i >= top)
        groups = groupby(enumerate(rows), lambda item: item[1] - item[0])
        bands = [[y for _, y in group] for _, group in groups]
        lines = [mask.crop((0, band[0], im.width, band[-1]+1)) for band in bands if len(band)>20][:n]
        assert len(lines) == n
        starts = [line.getbbox()[0] for line in lines]
        gaps = [[len(list(g)) for k, g in groupby(line.getprojection()[0]) if not k][1:-1] for line in lines]
        wide = [max(line) for line in gaps[:-1]]
        projection = lines[0].getprojection()[0]
        at = 0
        for filled, run in groupby(projection):
            length = len(list(run))
            if not filled and at > starts[0] and length > 12:
                break
            at += length
        print('first word width', at-starts[0])
        print(threshold, 'first/other left', starts[0], median(starts[1:]), 'first blanks',
              [x for x in gaps[0] if x>12], 'largest blank per nonfinal line', wide, 'median', median(wide))
