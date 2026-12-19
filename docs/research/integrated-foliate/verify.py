"""Check the merged manifest and the signed trial, not the Gradle intent."""
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / '.github/scripts'))
import apk_identity as sdk

apk = sys.argv[1]
pkg = 'org.evsyukov.perigee.foliatetrial'
status = sdk.main(['--apk', apk, '--application-id', pkg, '--label', 'Perigee Foliate Trial',
                   '--debuggable', '--abi', 'arm64-v8a', '--abi', 'x86_64'])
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
    archive.getinfo('assets/index.html')
print('Offline trial manifest OK:', *authorities)
