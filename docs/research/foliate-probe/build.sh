#!/bin/sh
# Build only the fixture viewer; no production modules, credentials or signing config.
set -eu
umask 077
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
cd "$work"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/build-tools/36.0.0:$PATH"
android=$ANDROID_HOME/platforms/android-36/android.jar
rev=78914aef4466eb960965702401634c2cb348e9b1
curl -fsSL "https://codeload.github.com/johnfactotum/foliate-js/tar.gz/$rev" -o source.tar.gz
curl -fsSL https://raw.githubusercontent.com/gildas-lormeau/zip.js/63b6a4ec87f97cd2c20d2998556fdcfef7131879/LICENSE -o zip-license.txt
printf '%s  %s\n' 4878cd5f04073af5046ea543da73a963a7f9e1a4b30ddc63ac86cea5adf02f38 source.tar.gz 1b7ebc8d7889ed25491484ab2b102370742ca6c0b26650a0c62cc2269b579b84 zip-license.txt | sha256sum -c -
tar xzf source.tar.gz
mkdir -p assets/vendor dex
for file in LICENSE view.js epub.js epubcfi.js progress.js overlayer.js text-walker.js paginator.js vendor/zip.js; do
    cp "foliate-js-$rev/$file" "assets/$file"
done
cp zip-license.txt "$here/index.html" "$here/notes.js" assets/
python3 "$here/book.py" "$work/assets/book.epub"
java -jar "$EPUBCHECK" assets/book.epub
javac --release 17 -cp "$android" -d classes "$here/Probe.java"
d8 --min-api 30 --lib "$android" --output dex classes/org/evsyukov/perigee/foliatenotes/*.class
aapt2 link -I "$android" --manifest "$here/AndroidManifest.xml" -A assets -o unsigned.apk
jar uf unsigned.apk -C dex classes.dex
zipalign -p 4 unsigned.apk aligned.apk
keytool -genkeypair -keystore probe.p12 -storepass android -alias trial -keyalg RSA -validity 365 -dname CN=Probe
apksigner sign --ks probe.p12 --ks-pass pass:android --out Perigee-Foliate-Notes.apk aligned.apk
apksigner verify --verbose Perigee-Foliate-Notes.apk
printf 'Output: %s\n' "$work"
