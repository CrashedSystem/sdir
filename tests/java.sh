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
SRC="$ROOT/app/src/io/github/crashedsystem/sdir"
TEST="$ROOT/tests/java/io/github/crashedsystem/sdir/TrailTest.java"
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
# Trail and BackSteps need no Android; Markdown needs android.text, which is in android.jar
# but only as stubs, so its test checks structure rather than pixels.
# Trail, BackSteps and MarkdownParser touch no Android type, so they compile against nothing
# and run for real. Markdown.java (the span builder) is deliberately not here: android.jar is
# a stub on the JVM and every method throws.
javac -d "$OUT" -encoding UTF-8 -nowarn \
  "$SRC/Trail.java" "$SRC/BackSteps.java" "$SRC/MarkdownParser.java" "$SRC/Clipboard.java" \
  "$SRC/Tab.java" "$SRC/FmtBase.java" "$SRC/Search.java" "$SRC/Edit.java" "$SRC/Undo.java" \
  "$TEST" \
  "$ROOT/tests/java/io/github/crashedsystem/sdir/BackStepsTest.java" \
  "$ROOT/tests/java/io/github/crashedsystem/sdir/MarkdownTest.java" \
  "$ROOT/tests/java/io/github/crashedsystem/sdir/ClipboardTest.java" \
  "$ROOT/tests/java/io/github/crashedsystem/sdir/TabTest.java" \
  "$ROOT/tests/java/io/github/crashedsystem/sdir/SearchTest.java" \
  "$ROOT/tests/java/io/github/crashedsystem/sdir/EditTest.java" \
  "$ROOT/tests/java/io/github/crashedsystem/sdir/ReplaceTest.java" \
  2>&1 | head -20 || exit 1

fail=0
for test in TrailTest BackStepsTest MarkdownTest ClipboardTest TabTest SearchTest EditTest ReplaceTest; do
  echo "-- $test --"
  # android.jar on the runtime classpath too: the span classes are real declarations even
  # though their methods throw, which is enough for getSpans and toString.
  result=$(java -cp "$OUT:$SDKJAR" "io.github.crashedsystem.sdir.$test" 2>&1)
  echo "$result"
  echo "$result" | grep -q "FAIL" && fail=1
done
exit $fail
