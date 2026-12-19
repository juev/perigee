"""Render three Sepia inks from identical masks. Run with a scratch directory argument."""
import csv
import hashlib
import itertools
import random
import sys
from pathlib import Path
from urllib.request import urlopen

import numpy as np
from fontTools.ttLib import TTFont
from PIL import Image, ImageDraw, ImageFont

root = Path(__file__).resolve().parents[3]
out = Path(sys.argv[1])
out.mkdir(exist_ok=True, parents=True)
assets = root / 'engine/src/main/assets/crengine/fonts'
fonts = {'Literata': assets/'Literata-Variable.ttf', 'PT Serif': assets/'PTSerif-Regular.ttf',
         'Roboto': root/'engine/tools/desktop/fonts/Roboto-Variable.ttf'}
for row in (root/'app/src/main/assets/font-catalog.tsv').read_text().splitlines():
    name, size, digest, url = row.split('\t')
    if name not in ('Alegreya', 'Source Serif 4', 'OpenDyslexic') or name in fonts:
        continue
    path = out / (digest + '.ttf')
    data = path.read_bytes() if path.exists() else urlopen(url, timeout=30).read(int(size)+1)
    assert len(data) == int(size) and hashlib.sha256(data).hexdigest() == digest
    if not path.exists():
        path.write_bytes(data)
    fonts[name] = path
assert len(fonts) == 6
paper = np.array([240,222,199])
current = np.array([100,77,50])
fixed = np.array([43,31,19])
probe = 'По тропинке вдоль озера шёл ёж. Солнце скрылось за лесом.'
text = 'Утром ветер стих. Над рекой висел лёгкий туман. На другом берегу показалась лодка. Вода у причала дрогнула, и по ней побежали мелкие волны.'

def density(face, line):
    mask = np.asarray(face.getmask(line, mode='L'), dtype=float)
    return mask.sum() / (255 * face.getlength(line) * face.size)

def luminance(rgb):
    c = rgb / 255
    return np.where(c <= .04045, c / 12.92, ((c + .055) / 1.055)**2.4) @ [.2126,.7152,.0722]

def render(face):
    lines = ['']
    for word in text.split():
        nxt = (lines[-1] + ' ' + word).strip()
        if face.getlength(nxt) > 1176:
            lines.append(word)
        else:
            lines[-1] = nxt
    pitch = round(face.size*1.45)
    mask = Image.new('L', (1272, pitch*len(lines)+48))
    for j,line in enumerate(lines):
        ImageDraw.Draw(mask).text((48,24+j*pitch+face.size),line,font=face,fill=255,anchor='ls')
    box = mask.getbbox()
    assert box is not None
    x,y,r,b = box
    assert min(x,y,1272-r,mask.height-b)>0
    return np.asarray(mask,dtype=int)

for name,path in fonts.items():
    with TTFont(path) as font:
        assert set(map(ord,probe+text)) <= font.getBestCmap().keys(), name
        print(name,font['name'].getBestSubFamilyName(),font['OS/2'].usWeightClass)
faces = {(n,px):ImageFont.truetype(p,px) for px in (63,49,84) for n,p in sorted(fonts.items())}
ref = np.median([density(f,probe) for (n,px),f in faces.items() if px==63])
orders = list(itertools.permutations(range(3)))
rng = random.Random(316)
label = ImageFont.truetype(fonts['Roboto'],38)
rows = []
for i,((name,px),face) in enumerate(faces.items()):
    if i%6 == 0:
        rng.shuffle(orders)
    alpha = render(face)
    rho = density(face,probe)
    gain = np.clip(ref/rho * (63/px)**.15, .85, 1.23)
    adaptive = np.rint(paper - gain*(paper-(current+fixed)/2)).astype(int)
    inks = [current, fixed, adaptive]
    order = orders[i%6]
    height = alpha.shape[0]+78
    page = Image.new('RGB',(1272,height*3),tuple(paper))
    for k,j in enumerate(order):
        ink = inks[j]
        assert np.all((0<=ink)&(ink<paper))
        lut = ink + (255-np.arange(256)[:,None])*(paper-ink)//255
        assert np.array_equal(lut[0],paper) and np.array_equal(lut[-1],ink)
        page.paste(Image.fromarray(lut[alpha].astype('uint8')),(0,k*height+78))
        ImageDraw.Draw(page).text((48,k*height+18),f'{i+1:02}    {name}   /   {px} px       ·       {k+1}',font=label,fill='#644D32')
    page.save(out/f'{i+1:02}.png')
    rows.append([i+1,name,px,round(rho,5),round(density(face,text),5),''.join('CFA'[j] for j in order),
                 '%02X%02X%02X'%tuple(adaptive),round((luminance(paper)+.05)/(luminance(adaptive)+.05),2)])
assert len(rows)==18 and len(set(r[5] for r in rows))==6
with (out/'results.csv').open('w', newline='') as f:
    writer = csv.writer(f,lineterminator='\n')
    writer.writerow(['id','face','px','probe','held_out','order','adaptive_rgb','adaptive_contrast'])
    writer.writerows(rows)

# Include wrapping and blank space; exclude the labels.
for px in (49, 63, 84):
    means = []
    for number, _, size, _, _, key, *_ in rows:
        if size != px:
            continue
        with Image.open(out/f'{number:02}.png') as image:
            blocks = np.asarray(image).reshape(3, -1, 1272, 3)[:,78:]
        masks = (blocks != paper).any(-1)
        assert (masks == masks[0]).all()
        means.append([(paper-blocks[key.index(k)]).mean((0,1)) @ [.299,.587,.114] for k in 'CFA'])
    assert len(means) == 6
    print(px, 'CV % (current, fixed, adaptive)', np.round(100*np.std(means,axis=0)/np.mean(means,axis=0),2))
