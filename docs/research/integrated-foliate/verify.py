"""Check the merged manifest and the signed trial, not the Gradle intent."""
from pathlib import Path
import argparse
import hashlib
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / '.github/scripts'))
import apk_identity as sdk

sys.path.insert(0, str(ROOT / 'tools/foliate'))
import fetch as foliate_fetch

ASSETS = ROOT / 'app/src/foliate/assets'


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def source_assets(assets: Path | None = None) -> dict[str, str]:
    assets = ASSETS if assets is None else Path(assets)
    if not assets.is_dir():
        sys.exit(f'Trial assets directory missing: {assets}')
    files = {
        path.relative_to(assets).as_posix(): sha256(path.read_bytes())
        for path in sorted(assets.rglob('*'))
        if path.is_file() and path.name != '.gitignore'
    }
    missing_host = [
        name for name in sorted(foliate_fetch.REQUIRED_HOST_FILES)
        if name not in files
    ]
    if missing_host:
        sys.exit('Source trial host asset(s) missing: ' + ', '.join(missing_host))
    for name, expected in foliate_fetch.FINAL_HASHES.items():
        if files.get(name) != expected:
            sys.exit(f'Source package mismatch for {name}')
    if files.get(foliate_fetch.ZIP_LICENSE_NAME) != foliate_fetch.ZIP_LICENSE_SHA256:
        sys.exit(f"Source package mismatch for {foliate_fetch.ZIP_LICENSE_NAME}")
    manifest_path = assets / 'UPSTREAM.json'
    if not manifest_path.is_file():
        sys.exit('Source UPSTREAM.json missing')
    try:
        import json
        manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
    except (OSError, ValueError) as error:
        sys.exit(f'Source UPSTREAM.json unreadable: {error}')
    if manifest != foliate_fetch.expected_manifest():
        sys.exit('Source UPSTREAM.json does not match the pinned package')
    return files


def verify_packaged_assets(
    apk: str, expected: dict[str, str], assets: Path | None = None
) -> None:
    assets = ASSETS if assets is None else Path(assets)
    source_manifest = (assets / 'UPSTREAM.json').read_bytes()
    required = set(expected) | set(foliate_fetch.REQUIRED_HOST_FILES)
    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
        missing = [name for name in sorted(required) if f'assets/{name}' not in names]
        if missing:
            sys.exit('APK lacks trial asset(s): ' + ', '.join(missing))
        changed = [
            name for name, digest in sorted(expected.items())
            if sha256(archive.read(f'assets/{name}')) != digest
        ]
        if changed:
            sys.exit('APK trial asset(s) differ from checkout: ' + ', '.join(changed))
        if archive.read('assets/UPSTREAM.json') != source_manifest:
            sys.exit('APK UPSTREAM.json differs from checkout')
        known = {f'assets/{name}' for name in required}
        unexpected = []
        for name in archive.namelist():
            if name.endswith('/'):
                continue
            if (name.startswith('assets/') and name.endswith('.js')) or name in (
                'assets/LICENSE', 'assets/index.html', 'assets/UPSTREAM.json',
            ):
                if name not in known:
                    unexpected.append(name)
        if unexpected:
            sys.exit('APK has unexpected Foliate asset(s): ' + ', '.join(sorted(unexpected)))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument('apk')
    parser.add_argument('--release', action='store_true')
    args = parser.parse_args()
    apk = args.apk
    expected_assets = source_assets()
    pkg = 'org.evsyukov.perigee.foliatetrial'
    flags = [] if args.release else ['--debuggable', '--abi', 'arm64-v8a', '--abi', 'x86_64']
    status = sdk.main(['--apk', apk, '--application-id', pkg, '--label', 'Perigee Foliate Trial', *flags])
    if status:
        return status
    subprocess.run([Path(sdk.default_aapt2()).with_name('apksigner'), 'verify', '--print-certs', apk], check=True)
    xml = subprocess.check_output([sdk.default_analyzer(), 'manifest', 'print', apk])
    manifest = ET.fromstring(xml)
    a = '{http://schemas.android.com/apk/res/android}'
    authorities = [p.attrib[a + 'authorities'] for p in manifest.findall('application/provider')]
    if (b'android.permission.INTERNET' in xml or b'oauth2-callback' in xml or b'SignInRedirectActivity' in xml
            or pkg + '.quote-files' not in authorities
            or not all(auth.startswith(pkg + '.') and ';' not in auth for auth in authorities)):
        sys.exit('Trial is not isolated')
    verify_packaged_assets(apk, expected_assets)
    if args.release:
        if sdk.badging(Path(apk), sdk.default_aapt2(), subprocess.run)[1]:
            sys.exit('Release trial is debuggable')
        with zipfile.ZipFile(apk) as archive:
            for name in archive.namelist():
                if name.endswith('/' + sdk.ENGINE) or (
                    name.startswith('assets/crengine/') and not name.startswith('assets/crengine/fonts/')
                ):
                    sys.exit('Unexpected engine file: ' + name)
    print('Offline trial manifest and pinned assets OK:', *authorities)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
