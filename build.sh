#!/usr/bin/env bash
set -euo pipefail
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/jdk-17}"
export PATH="$JAVA_HOME/bin:$PATH"
ANDROID_HOME="${ANDROID_HOME:-$HOME/workspace/android-sdk}"
BT="$ANDROID_HOME/build-tools/34.0.0"
AJAR="$ANDROID_HOME/platforms/android-34/android.jar"
rm -rf build/classes build/dex build/gen build/unsigned.apk build/aligned.apk build/XAPKInstaller-v1.5.apk
mkdir -p build/classes build/dex build/gen
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$AJAR" --manifest AndroidManifest.xml --java build/gen --min-sdk-version 26 --target-sdk-version 34 --version-code 6 --version-name 1.5 build/res.zip
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" -classpath "$AJAR" -d build/classes $(find src -name '*.java') $(find build/gen -name '*.java')
jar cf build/classes.jar -C build/classes .
"$BT/d8" --lib "$AJAR" --output build/dex build/classes.jar
python3 - <<'PY'
import zipfile
with zipfile.ZipFile('build/unsigned.apk', 'a', zipfile.ZIP_STORED) as z:
    z.write('build/dex/classes.dex', 'classes.dex')
PY
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
if [ ! -f build/debug.keystore ]; then
  keytool -genkeypair -v -keystore build/debug.keystore -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null
fi
"$BT/apksigner" sign --ks build/debug.keystore --ks-pass pass:android --key-pass pass:android --out build/XAPKInstaller-v1.5.apk build/aligned.apk
"$BT/apksigner" verify --verbose build/XAPKInstaller-v1.5.apk
mkdir -p "$HOME/workspace/your_files/xapk-installer"
cp build/XAPKInstaller-v1.5.apk "$HOME/workspace/your_files/xapk-installer/XAPKInstaller-v1.5.apk"
sha256sum "$HOME/workspace/your_files/xapk-installer/XAPKInstaller-v1.5.apk"
