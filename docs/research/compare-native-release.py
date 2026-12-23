#!/usr/bin/env python3
"""Compare native members in Play/F-Droid release workflow artifacts."""

import argparse
import hashlib
from pathlib import Path
from zipfile import ZipFile


def manifest(root, suffix, prefix, expected_abis):
    package, = root.rglob(f'*{suffix}')
    with ZipFile(package) as archive:
        names = [name for name in archive.namelist() if name.startswith(prefix) and name.endswith('.so')]
        if len(names) != len(set(names)):
            raise ValueError(f'{package}: duplicate native members')
        abis = {name.removeprefix(prefix).split('/')[0] for name in names}
        if abis != expected_abis or not all(f'{prefix}{abi}/libperigee_engine.so' in names for abi in abis):
            raise ValueError(f'{package}: unexpected ABI set or missing Perigee engine: {sorted(abis)}')
        return {name: hashlib.sha256(archive.read(name)).hexdigest() for name in names}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('uncached', type=Path)
    parser.add_argument('cached', type=Path)
    args = parser.parse_args()
    phone_abis = {'arm64-v8a', 'armeabi-v7a'}
    for suffix, prefix, abis in (('.apk', 'lib/', phone_abis), ('.aab', 'base/lib/', phone_abis | {'x86_64'})):
        uncached = manifest(args.uncached, suffix, prefix, abis)
        cached = manifest(args.cached, suffix, prefix, abis)
        differences = sorted(name for name in uncached.keys() | cached.keys() if uncached.get(name) != cached.get(name))
        if differences:
            parser.exit(1, f'{suffix}: missing or differing native members: {", ".join(differences)}\n')
        print(f'{suffix}: {len(cached)} native members identical; ABIs: {", ".join(sorted(abis))}')
