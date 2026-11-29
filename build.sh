#!/bin/bash
# Builds the signed APK from app/ (manifest, resources, Java sources) and web/index.html (the screen).
# Result: dist/LIFE-GROWTH-Planner-v<versionName>.apk
#
# Needs
#   tools/android.jar   Android platform jar (API 34)
#   tools/uas.jar       uber-apk-signer (zipalign + v2/v3 signing)
#   a jar with D8       default tools/jadx/lib/jadx-1.5.1-all.jar, or set D8_JAR
#   aapt2               default: the PyPI package "aapt2", or set AAPT2
#   a keystore          NOT in the repository. LG_KEYSTORE (default ./lifegrowth.jks), LG_KEY_ALIAS (default lg),
#                       LG_KEYSTORE_PASS (default: contents of ./keystore.txt)
# Every release must be signed with the same key, or Android refuses to install it over the previous one.
set -e
cd "$(dirname "$0")"
AAPT=${AAPT2:-/usr/local/lib/python3.13/site-packages/aapt2/bin/Linux/aapt2}
D8JAR=${D8_JAR:-tools/jadx/lib/jadx-1.5.1-all.jar}
KS=${LG_KEYSTORE:-lifegrowth.jks}
ALIAS=${LG_KEY_ALIAS:-lg}
PW=${LG_KEYSTORE_PASS:-$(cat keystore.txt)}

# web/index.html is the whole screen; the copy inside the app file is the one shown until a newer one is downloaded
cp web/index.html app/assets/index.html
python3 - <<'PY'
import re, sys
page = open('web/index.html', encoding='utf-8').read()
man = open('app/AndroidManifest.xml', encoding='utf-8').read()
tag = lambda n: re.search(r'<meta name="lg-%s" content="([^"]*)"' % n, page).group(1)
code = re.search(r'android:versionCode="(\d+)"', man).group(1); name = re.search(r'android:versionName="([^"]+)"', man).group(1)
problems = []
if tag('apk-code') != code: problems.append('lg-apk-code %s != versionCode %s' % (tag('apk-code'), code))
if not tag('apk-url').endswith('LIFE-GROWTH-Planner-v%s.apk' % name): problems.append('lg-apk-url does not point at v%s' % name)
if int(tag('min-shell')) > int(code): problems.append('lg-min-shell is above this versionCode')
if page.find('<!--LG-PLANNER-PAGE-->') > 600 or not page.rstrip().endswith('</html>'): problems.append('page marker or closing tag missing')
if problems: sys.exit('build.sh: ' + '; '.join(problems))
PY
VER=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' app/AndroidManifest.xml)

rm -rf build && mkdir -p build/gen build/classes build/dex build/out dist
"$AAPT" compile --dir app/res -o build/res.zip
"$AAPT" link -o build/base.apk -I tools/android.jar --manifest app/AndroidManifest.xml --java build/gen -A app/assets build/res.zip
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath tools/android.jar -Xlint:-options -d build/classes $(find app/src build/gen -name "*.java") 2>&1 | grep -v "^Picked up\|^Note:" || true
java -cp "$D8JAR" com.android.tools.r8.D8 --release --min-api 26 --lib tools/android.jar --output build/dex $(find build/classes -name "*.class") 2>&1 | grep -v "^Picked up" || true
python3 -c "
import zipfile, shutil
shutil.copy('build/base.apk','build/unsigned.apk')
z=zipfile.ZipFile('build/unsigned.apk','a',zipfile.ZIP_DEFLATED); z.write('build/dex/classes.dex','classes.dex'); z.close()"
java -jar tools/uas.jar -a build/unsigned.apk --ks "$KS" --ksAlias "$ALIAS" --ksPass "$PW" --ksKeyPass "$PW" -o build/out 2>&1 | grep -E "success|verified|error|Error" || true
cp build/out/unsigned-aligned-signed.apk "dist/LIFE-GROWTH-Planner-v$VER.apk"
ls -la "dist/LIFE-GROWTH-Planner-v$VER.apk"
