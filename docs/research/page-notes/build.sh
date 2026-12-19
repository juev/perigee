#!/bin/sh
# Build only the fixture viewer; no production modules, credentials or signing config.
set -eu
umask 077
fixture=$(realpath "$1")
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
cd "$work"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/build-tools/36.0.0:$PATH"
android=$ANDROID_HOME/platforms/android-36/android.jar
curl -fsSL https://registry.npmjs.org/@vivliostyle/core/-/core-2.47.2.tgz -o core.tgz
curl -fsSL https://raw.githubusercontent.com/vivliostyle/vivliostyle.js/v2.47.2/LICENSE -o LICENSE
printf '%s  %s\n' afdd0ae32ea99dedf0170efc88b8cf1357ebb02a30c1da7197a5af810cde9c52 core.tgz 57c8ff33c9c0cfc3ef00e650a1cc910d7ee479a8bc509f6c9209a7c2a11399d6 LICENSE | sha256sum -c -
cp "$fixture" book.epub
printf '%s  %s\n' 91d03d317b71157b855372d66f84925347f8f551de11c38df03b683e19348d5d book.epub | sha256sum -c -
java -jar "$EPUBCHECK" book.epub
mkdir assets dex
python3 -m zipfile -e book.epub assets/book
tar xOf core.tgz package/lib/vivliostyle.js > assets/vivliostyle.js
cp LICENSE "$here/index.html" assets/
javac --release 17 -cp "$android" -d classes "$here/Probe.java"
d8 --min-api 30 --lib "$android" --output dex classes/org/evsyukov/perigee/vivlioprobe/*.class
aapt2 link -I "$android" --manifest "$here/AndroidManifest.xml" -A assets -o unsigned.apk
jar uf unsigned.apk -C dex classes.dex
zipalign -p 4 unsigned.apk aligned.apk
keytool -genkeypair -keystore probe.p12 -storepass android -alias trial -keyalg RSA -validity 365 -dname CN=Probe
apksigner sign --ks probe.p12 --ks-pass pass:android --out Perigee-Vivliostyle-Probe.apk aligned.apk
apksigner verify --verbose Perigee-Vivliostyle-Probe.apk
printf 'Output: %s\n' "$work"
