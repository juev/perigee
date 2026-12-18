from pathlib import Path
import csv
from PIL import ImageFont
import numpy as np

with Path('docs/research/glyph-coverage/pairs.csv').open() as f:
    curves = {int(row['target']): [float(row[f'delta_{i}0_pp'])/100 for i in range(1,10)] for row in csv.DictReader(f)}
levels = np.arange(256)/255
print('face,px,profile,gain_pct')
for path in sorted(Path('engine/src/main/assets/crengine/fonts').glob('*.ttf')) + [Path('engine/tools/desktop/fonts/Roboto-Variable.ttf')]:
    for px in (24,32,42,49,63,77,98):
        font = ImageFont.truetype(str(path), px)
        mask = np.asarray(font.getmask('Тихий дождь. Ёж у реки.', mode='L'))
        assert mask.max()==255 and mask.min()==0
        for profile in (4,7):
            lut = np.rint(255*(levels+np.interp(levels,np.linspace(0,1,11),[0,*curves[profile],0])))
            assert lut[0]==0 and lut[-1]==255 and np.all(np.diff(lut)>=0)
            print(path.stem,px,profile,round(100*(lut[mask].sum()/mask.sum()-1),3),sep=',')
