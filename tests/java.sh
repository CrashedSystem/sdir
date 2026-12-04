#!/data/data/com.termux/files/usr/bin/bash
# Trail unit tests. These are the back-navigation rules, run without a device.
#
# The Java is compiled against the same android.jar the app uses, then executed on the JVM.
# Only classes with no Android dependency are tested here - Trail, Fmt, and the pure helpers -
# because anything touching a View needs a device, and a test that needs a device is a test
# that does not run before every commit.
set -uo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT="$ROOT/app/build/tests"
SDKJAR=${SDKJAR:-$HOME/android-sdk/platforms/android-36/android.jar}
SRC="$ROOT/app/src/io/github/crashedsystem/sickdir"
TEST="$ROOT/tests/java/io/github/crashedsystem/sickdir/TrailTest.java"
PASS=0
FAIL=0

ok()  { PASS=$((PASS+1)); printf '  PASS  %s\n' "$1"; }
bad() { FAIL=$((FAIL+1)); printf '  FAIL  %s\n     %s\n' "$1" "$2"; }

[ -f "$SDKJAR" ] || { echo "android.jar 이 없습니다: $SDKJAR" >&2; exit 1; }
[ -d "$OUT" ] && rm -rf "$OUT"
mkdir -p "$OUT"

# Trail only: no android.* imports, so it runs on a plain JVM. Fmt is left out because its
# signature mentions Api.Entry, which would drag in the HTTP client and org.json.
# Trail, BackSteps: neither imports android.*, so both run on a plain JVM.
javac -d "$OUT" -encoding UTF-8 -nowarn \
  "$SRC/Trail.java" "$SRC/BackSteps.java" \
  "$TEST" "$ROOT/tests/java/io/github/crashedsystem/sickdir/BackStepsTest.java" \
  2>&1 | head -20 || exit 1

fail=0
for test in TrailTest BackStepsTest; do
  echo "-- $test --"
  result=$(java -cp "$OUT" "io.github.crashedsystem.sickdir.$test" 2>&1)
  echo "$result"
  echo "$result" | grep -q "FAIL" && fail=1
done
exit $fail
