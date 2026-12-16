#!/usr/bin/env bash
set -euo pipefail
: "${APP_COMMIT:?}" "${RUNNER_TEMP:?}"
export AARIS_TEST_OVERLAY="$PWD/.github/testing/AndroidManifest.xml"
builder="$PWD/.github/testing"
mkdir -p deliverables
out="$PWD/deliverables"
cd source
test "$(git rev-parse HEAD)" = "$APP_COMMIT"
git diff --exit-code
./gradlew --no-daemon --no-parallel --max-workers=1 --init-script "$builder/test-apk.gradle" :app:assembleRelease
# The runner may use a different SQLite writer. Verify its generated database
# against its own digest, and require every other tracked field to be identical.
git diff --exit-code HEAD -- . ':(exclude)app/src/main/assets/content-manifest.json'
python3 - <<'VERIFY'
import hashlib, json, pathlib, sqlite3, subprocess
manifest = pathlib.Path('app/src/main/assets/content-manifest.json')
prior = json.loads(subprocess.check_output(['git', 'show', 'HEAD:' + str(manifest)]))
current = json.loads(manifest.read_text())
db = manifest.with_name('quran.sqlite')
assert current.pop('sqlite_sha256') == hashlib.sha256(db.read_bytes()).hexdigest()
prior.pop('sqlite_sha256')
assert current == prior
with sqlite3.connect('file:' + str(db) + '?mode=ro', uri=True) as c:
    assert c.execute('PRAGMA quick_check').fetchone() == ('ok',)
    assert c.execute('SELECT COUNT(*) FROM ayah').fetchone()[0] == 6236
print('Verified the generated database and original source metadata')
VERIFY
tools="$ANDROID_HOME/build-tools/35.0.0"
unsigned="app/build/outputs/apk/release/app-release-unsigned.apk"
apk="Aaris-Audio-Test-0.5.4.apk"
test -s "$unsigned"
# A separate test identity is valid only for this isolated test package.
"$tools/aapt" dump badging "$unsigned" > "$RUNNER_TEMP/test-manifest.txt"
grep -F "package: name='com.aaris.quran.testing.audio' versionCode='10' versionName='0.5.4'" "$RUNNER_TEMP/test-manifest.txt"
grep -F "application-label:'Aaris Audio Test'" "$RUNNER_TEMP/test-manifest.txt"
grep -F "launchable-activity: name='com.aaris.quran.MainActivity'" "$RUNNER_TEMP/test-manifest.txt"
if grep -q '^application-debuggable' "$RUNNER_TEMP/test-manifest.txt"; then exit 1; fi
unzip -p "$unsigned" META-INF/version-control-info.textproto | grep -F "$APP_COMMIT"
umask 077
key_path="$RUNNER_TEMP/test-only-054.p12"
trap 'rm -f "$key_path"' EXIT
export TEST_PW="$(openssl rand -hex 32)"
keytool -genkeypair -storetype PKCS12 -keystore "$key_path" -alias test -storepass:env TEST_PW \
  -keyalg RSA -keysize 3072 -validity 3650 -dname "CN=Aaris Audio Test 0.5.4"
"$tools/apksigner" sign --ks "$key_path" --ks-key-alias test --ks-pass env:TEST_PW --out "$out/$apk" "$unsigned"
unset TEST_PW
cd "$out"
"$tools/apksigner" verify --verbose --print-certs "$apk"
"$tools/zipalign" -c 4 "$apk"
python3 - "$apk" <<'PY'
from zipfile import ZipFile
import sys
with ZipFile(sys.argv[1]) as a:
    assert a.testzip() is None
    dex=b'\n'.join(a.read(f) for f in a.namelist() if f.endswith('.dex'))
    for item in (b'Lcom/aaris/quran/QuranSearchLoader;',b'Lcom/aaris/quran/RecitationService;',b'Lcom/aaris/quran/WordAudioPlayer;',b'Tap an Arabic word to hear it offline. Play uses your selected reciter.'):
        assert item in dex, item
    for item in (b'playSequence',b'Playing downloaded word audio',b'Why this match?'):
        assert item not in dex, item
print('Verified recitation and word playback code in the signed APK')
PY
sha256sum "$apk" > Aaris-Audio-Test-0.5.4.sha256
