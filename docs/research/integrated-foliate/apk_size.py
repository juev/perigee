"""Compare on-disk ZIP entry sizes in a control and a trial APK (bytes, decimal MB, share of delta)."""
import collections, sys, zipfile, os

def measure(path):
    sums = collections.Counter()
    with zipfile.ZipFile(path) as apk:
        for item in apk.infolist():
            name = item.filename
            if name.endswith('.dex'): group = 'DEX'
            elif name.endswith('libperigee_engine.so'): group = 'crengine'
            elif name.startswith('assets/crengine/fonts/'): group = 'Fonts'
            elif name.startswith('assets/') and (name.endswith('.js') or name in ('assets/index.html','assets/LICENSE','assets/UPSTREAM.json')): group = 'Web'
            else: group = 'Other entries'
            sums[group] += item.compress_size
        print(path, [(i.filename,i.compress_type) for i in apk.infolist() if i.filename in ('classes.dex','lib/arm64-v8a/libperigee_engine.so')],sum(i.filename.endswith('.ttf') for i in apk.infolist()))
    sums['Packaging'] = os.stat(path).st_size - sum(sums.values())
    sums['Total'] = os.stat(path).st_size
    return sums

base,trial=map(measure,sys.argv[1:])
for k in ['DEX','crengine','Fonts','Web','Other entries','Packaging','Total']:
    delta = trial[k]-base[k]
    print(k,base[k],trial[k],delta,*(round(n/1e6,3) for n in [base[k],trial[k],delta]),round(100*delta/(trial['Total']-base['Total']),2) if trial['Total'] != base['Total'] else 'n/a')
