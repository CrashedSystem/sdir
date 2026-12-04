#!/data/data/com.termux/files/usr/bin/bash
# sdir APK build: aapt2 -> javac -> d8 -> apksigner.
#
# There is no Gradle here on purpose. The app has no dependencies beyond the platform jar
# and org.json (which android.jar already contains), so a build plugin would be a 200 MB
# download to run four commands. The same four commands run on a phone and on a CI runner,
# which is what keeps the two from drifting.
#
#   ./app/build.sh                  -> app/build/sdir.apk
#   ./app/build.sh --clean          remove app/build first
#
# Tools: aapt2, d8, apksigner, zipalign, javac, keytool.
# On Termux:  pkg install aapt2 d8 apksigner openjdk-21
# zipalign is missing from Termux's repo; alignment is optional for an APK with no native
# libraries, so the build only uses it when present.
set -euo pipefail

# Report which step died. `set -e` alone exits silently, so a CI failure showed only the last
# note javac printed and an exit code - no clue which of aapt2, javac, d8, zipalign or apksigner
# had failed. ERR trap prints the failing line before the shell exits.
trap 'echo "빌드 중단: line $LINENO: $BASH_COMMAND" >&2' ERR

ROOT=$(cd "$(dirname "$0")/.." && pwd)
APP="$ROOT/app"
OUT="$APP/build"
MANIFEST="$APP/AndroidManifest.xml"

die() { echo "빌드 중단: $*" >&2; exit 1; }
need() { command -v "$1" >/dev/null 2>&1 || die "$1 이(가) 없습니다. $2"; }

[ "${1:-}" = "--clean" ] && rm -rf "$OUT"

need aapt2 "pkg install aapt2"
need d8 "pkg install d8"
need apksigner "pkg install apksigner"
need javac "pkg install openjdk-21"
need keytool "pkg install openjdk-21"

# android.jar: the platform classes the app compiles against. Gradle downloads this; here it
# is an explicit path, and the error says exactly where to put it.
SDKJAR=${SDKJAR:-}
if [ -z "$SDKJAR" ]; then
  for cand in \
      "$HOME/android-sdk/platforms/android-36/android.jar" \
      "$HOME/android-sdk/platforms/android-35/android.jar" \
      "$HOME/android-sdk/platforms/android-34/android.jar" \
      "$HOME/android-sdk/android-36/android.jar" \
      "${ANDROID_HOME:-}/platforms/android-36/android.jar" \
      "$HOME/build/android/android.jar"; do
    [ -f "$cand" ] && SDKJAR=$cand && break
  done
fi
[ -n "${SDKJAR:-}" ] && [ -f "$SDKJAR" ] || die "android.jar 을 찾지 못했습니다.
  경로를 지정:  SDKJAR=/path/to/android.jar ./app/build.sh"

AAPT2=$(command -v aapt2)
D8=$(command -v d8)
APKSIGNER=$(command -v apksigner)
JAVAC=$(command -v javac)
KEYTOOL=$(command -v keytool)
ZIPALIGN=$(command -v zipalign || true)

VERSION=$(grep -o 'versionName="[^"]*"' "$MANIFEST" | head -1 | cut -d'"' -f2)
echo "sdir $VERSION"
echo "android.jar  $SDKJAR"

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/flat" "$OUT/classes" "$OUT/dex"

# ---------------------------------------------------------------- 1. resources
# aapt2 compile takes one file per invocation for correct incremental behavior; a loop keeps
# it honest and costs a few hundred milliseconds on this tree size.
find "$APP/res" -type f \( -name "*.xml" \) -print0 \
  | while IFS= read -r -d '' file; do
      "$AAPT2" compile -o "$OUT/res" "$file"
    done

[ -n "$(ls -A "$OUT/res")" ] || die "컴파일된 리소스가 없습니다"

"$AAPT2" link \
  -o "$OUT/base.apk" \
  -I "$SDKJAR" \
  --manifest "$MANIFEST" \
  --min-sdk-version 26 \
  --target-sdk-version 36 \
  --version-code "$(grep -o 'versionCode="[^"]*"' "$MANIFEST" | head -1 | cut -d'"' -f2)" \
  --version-name "$VERSION" \
  --java "$OUT/gen" \
  --auto-add-overlay \
  --no-version-vectors \
  "$OUT"/res/*.flat

# ---------------------------------------------------------------- 2. java
mkdir -p "$OUT/gen"
SOURCES=()
while IFS= read -r -d '' file; do
  SOURCES+=("$file")
done < <(find "$APP/src" "$OUT/gen" -name "*.java" -print0)

"$JAVAC" --release 11 \
  -classpath "$SDKJAR" \
  -d "$OUT/classes" \
  -encoding UTF-8 \
  -Xlint:-options \
  -nowarn \
  "${SOURCES[@]}"

# ---------------------------------------------------------------- 3. dex
# d8 consumes the class output and the platform jar; --lib is what tells it that android.*
# classes are already on the device and must not be packaged.
"$D8" --release \
  --lib "$SDKJAR" \
  --min-api 26 \
  --output "$OUT/dex" \
  $(find "$OUT/classes" -name "*.class" -print | tr '\n' ' ')

[ -f "$OUT/dex/classes.dex" ] || die "classes.dex 가 만들어지지 않았습니다"

# ---------------------------------------------------------------- 4. package
# The zip tool is whatever this machine has; Termux ships zip, a bare runner may only have
# python3. Both write the same central directory.
cp "$OUT/base.apk" "$OUT/unsigned.apk"
if command -v zip >/dev/null 2>&1; then
  (cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes.dex)
else
  python3 - "$OUT/unsigned.apk" "$OUT/dex/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
PY
fi

ALIGNED="$OUT/unsigned.apk"
if [ -n "$ZIPALIGN" ]; then
  "$ZIPALIGN" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
  ALIGNED="$OUT/aligned.apk"
else
  echo "zipalign 없음 — 네이티브 라이브러리가 없어 정렬 없이도 설치됩니다"
fi

# ---------------------------------------------------------------- 5. sign
# The keystore lives beside the sources, not under build/. build.sh wipes build/ on every
# run, and a regenerated key means every update fails with INSTALL_FAILED_UPDATE_INCOMPATIBLE
# - the new APK is signed by a different identity than the installed one. Kept here, a
# rebuild replaces the installed app cleanly.
#
# Never a release key: this app is not distributed through a store.
KS="$APP/sdir.jks"
# keytool refuses a key password shorter than 6 characters, which "sdir" is. A local build
# passes the release store password in; this default only exists so a checkout with no keystore
# can still produce an installable APK (CI, a fresh clone).
KS_PASS="${KS_PASS:-sdir-local}"
# The alias is whatever the keystore holds, not the app name: this keystore predates a rename
# and still says sickdir. Read it rather than guessing - a wrong alias fails with "does not
# contain a key", which says nothing about the real cause.
if [ -z "${KS_ALIAS:-}" ] && [ -f "$KS" ]; then
  # "sickdir, Dec 4, 2026, PrivateKeyEntry," -> "sickdir": the line carries the creation date,
  # so the alias is only the text before the first comma.
  # `|| true`: keytool exits 1 for a keystore it cannot read, and pipefail turned that into a
  # build failure with no message. A keystore that cannot be listed simply has no alias to
  # inherit, which is the "generate a new one" case CI is in.
  KS_ALIAS=$("$KEYTOOL" -list -keystore "$KS" -storepass "$KS_PASS" 2>/dev/null \
    | sed -n 's/^\([^,]*\),.*PrivateKeyEntry.*/\1/p' | head -1 || true)
fi
KS_ALIAS="${KS_ALIAS:-sdir}"

# A keystore that cannot be opened with the password we are about to sign with is worse than
# no keystore: signing fails with "password was incorrect", which says nothing about the cause.
# This happens whenever KS_PASS changes or a keystore is copied in from elsewhere, so verify
# once and regenerate rather than fail later.
if [ -f "$KS" ] && ! "$KEYTOOL" -list -keystore "$KS" -storetype PKCS12 \
    -storepass "$KS_PASS" >/dev/null 2>&1; then
  echo "키스토어를 열 수 없습니다 — 새로 만듭니다: $KS" >&2
  rm -f "$KS"
fi

if [ ! -f "$KS" ]; then
  # KeyStoreExplorer-style generation is overkill; keytool does the whole job.
  # -storetype PKCS12, stated rather than defaulted. JDK 21 creates PKCS12 and JDK 17 creates
  # JKS, so the two keytools disagreed about what was on disk; and PKCS12 ignores -keypass,
  # storing the key under the store password. apksigner is told the same type explicitly below,
  # so neither end has to guess.
  "$KEYTOOL" -genkeypair \
    -storetype PKCS12 \
    -keystore "$KS" \
    -storepass "$KS_PASS" \
    -keypass "$KS_PASS" \
    -alias "$KS_ALIAS" \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=sdir, OU=none, O=none, L=none, ST=none, C=KR" \
    -noprompt >/dev/null 2>&1 || die "keytool 실패"
  echo "서명 키 생성: $KS"
fi

# When signing fails, say what the keystore actually contains. apksigner reports only "password
# was incorrect", which is true of four different mistakes: wrong store password, wrong key
# password, wrong alias, or a keystore that is not what it claims.
if ! "$APKSIGNER" sign --ks "$KS" --ks-type PKCS12 --ks-pass "pass:$KS_PASS" \
  --key-pass "pass:$KS_PASS" \
  --ks-key-alias "$KS_ALIAS" --min-sdk-version 26 --v2-signing-enabled true \
  --v3-signing-enabled true --out "$OUT/sdir.apk" "$ALIGNED" 2>"$OUT/sign.err"; then
  echo "서명 실패. 키스토어 상태:" >&2
  "$KEYTOOL" -list -keystore "$KS" -storepass "$KS_PASS" >&2 2>&1 || true
  echo "-- ks_type: $(head -c 4 "$KS" | od -An -tx1 | tr -d ' \n')" >&2
  echo "-- alias:   ${KS_ALIAS}" >&2
  echo "-- pass len: ${#KS_PASS}" >&2
  cat "$OUT/sign.err" >&2
  die "apksigner 실패"
fi

: <<'SIGN_OLD'
"$APKSIGNER" sign \
  --ks "$KS" \
  --ks-pass "pass:$KS_PASS" \
  --key-pass "pass:$KS_PASS" \
  --ks-key-alias "$KS_ALIAS" \
  --min-sdk-version 26 \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$OUT/sdir.apk" \
  "$ALIGNED"
SIGN_OLD

"$APKSIGNER" verify --min-sdk-version 26 "$OUT/sdir.apk" >/dev/null 2>&1 \
  || die "서명 검증 실패"

SIZE=$(stat -c %s "$OUT/sdir.apk" 2>/dev/null || stat -f %z "$OUT/sdir.apk")
echo
echo "OK  $OUT/sdir.apk  ($((SIZE / 1024)) KB)"
