"""Check the merged manifest and the signed trial, not the Gradle intent."""
from pathlib import Path
import argparse
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / '.github/scripts'))
import apk_identity as sdk

parser = argparse.ArgumentParser()
parser.add_argument('apk')
parser.add_argument('--release', action='store_true')
args = parser.parse_args()
apk = args.apk
pkg = 'org.evsyukov.perigee.foliatetrial'
flags = [] if args.release else ['--debuggable', '--abi', 'arm64-v8a', '--abi', 'x86_64']
status = sdk.main(['--apk', apk, '--application-id', pkg, '--label', 'Perigee Foliate Trial', *flags])
if status:
    sys.exit(status)
subprocess.run([Path(sdk.default_aapt2()).with_name('apksigner'), 'verify', '--print-certs', apk], check=True)
xml = subprocess.check_output([sdk.default_analyzer(), 'manifest', 'print', apk])
manifest = ET.fromstring(xml)
a = '{http://schemas.android.com/apk/res/android}'
authorities = [p.attrib[a + 'authorities'] for p in manifest.findall('application/provider')]
if (b'android.permission.INTERNET' in xml or b'oauth2-callback' in xml or b'SignInRedirectActivity' in xml
        or pkg + '.quote-files' not in authorities
        or not all(auth.startswith(pkg + '.') and ';' not in auth for auth in authorities)):
    sys.exit('Trial is not isolated')
with zipfile.ZipFile(apk) as archive:
    for name in ('index.html', 'reader.js', 'notes.js', 'features.js', 'view.js', 'vendor/zip.js'):
        archive.getinfo('assets/' + name)
    if args.release:
        if sdk.badging(Path(apk), sdk.default_aapt2(), subprocess.run)[1]:
            sys.exit('Release trial is debuggable')
        for name in archive.namelist():
            if name.endswith('/' + sdk.ENGINE) or (
                name.startswith('assets/crengine/') and not name.startswith('assets/crengine/fonts/')
            ):
                sys.exit('Unexpected engine file: ' + name)
print('Offline trial manifest OK:', *authorities)
