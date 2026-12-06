#!/bin/bash
# Builds the signed APK from app/ (manifest, resources, Java sources) and web/ (the page and its texts).
# Result: dist/LIFE-GROWTH-Planner-v<versionName>.apk, dist/latest.json (version, file name, app/release-notes.txt)
#         and docs/index.html (the page for a browser on a computer)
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

# web/index.tpl.html + web/data.json (daily questions, weekly missions) -> app/assets/index.html (inside the app)
# and docs/index.html, the same page for a browser on a computer (GitHub Pages serves the docs folder).
python3 - <<'PY'
import json, os, re
t = open('web/index.tpl.html', encoding='utf-8').read()
data = json.load(open('web/data.json', encoding='utf-8'))
ver = re.search(r'android:versionName="([^"]+)"', open('app/AndroidManifest.xml', encoding='utf-8').read()).group(1)
page = t.replace('__DATA__', json.dumps(data, ensure_ascii=False)).replace('__VER__', ver)
os.makedirs('docs', exist_ok=True)
open('app/assets/index.html', 'w', encoding='utf-8').write(page)
# The browser copy can be installed like an app: iPad/iPhone "Add to Home Screen", Mac Safari "Add to Dock", Chrome "Install".
# It then opens in a window of its own with this icon (docs/icon-*.png are kept in the repository).
TITLE = '<title>LIFE &amp; GROWTH</title>'
HEAD = (TITLE + '\n<link rel="manifest" href="manifest.webmanifest">\n<link rel="apple-touch-icon" href="icon-180.png">\n'
        '<link rel="icon" type="image/png" sizes="192x192" href="icon-192.png">\n<meta name="apple-mobile-web-app-capable" content="yes">\n'
        '<meta name="mobile-web-app-capable" content="yes">\n<meta name="apple-mobile-web-app-title" content="L&amp;G 플래너">\n'
        '<meta name="apple-mobile-web-app-status-bar-style" content="default">\n<meta name="theme-color" content="#f2f4f6">')
assert page.count(TITLE) == 1
open('docs/index.html', 'w', encoding='utf-8').write(page.replace(TITLE, HEAD, 1))
json.dump({'name': 'LIFE & GROWTH 플래너', 'short_name': 'L&G 플래너', 'start_url': './', 'scope': './', 'display': 'standalone', 'lang': 'ko',
           'background_color': '#f2f4f6', 'theme_color': '#f2f4f6',
           'icons': [{'src': 'icon-192.png', 'sizes': '192x192', 'type': 'image/png'}, {'src': 'icon-512.png', 'sizes': '512x512', 'type': 'image/png'}]},
          open('docs/manifest.webmanifest', 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
open('docs/.nojekyll', 'w').close()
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

# dist/latest.json is what installed apps read to learn that a newer version exists (see Updater.java).
# Push it in the same commit as the APK it names, never before it.
python3 - <<'PY'
import json, os, re
m = open('app/AndroidManifest.xml', encoding='utf-8').read()
code = int(re.search(r'android:versionCode="(\d+)"', m).group(1))
name = re.search(r'android:versionName="([^"]+)"', m).group(1)
notes = open('app/release-notes.txt', encoding='utf-8').read().strip()[:200] if os.path.exists('app/release-notes.txt') else ''
apk = 'LIFE-GROWTH-Planner-v%s.apk' % name
assert os.path.exists('dist/' + apk), apk
json.dump({'versionCode': code, 'versionName': name, 'apk': apk, 'notes': notes}, open('dist/latest.json', 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
print('dist/latest.json ->', code, name, apk)
PY
