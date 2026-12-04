package io.github.crashedsystem.sdir;

import java.util.List;

/**
 * Find and replace, tested where the bugs are.
 *
 * <p>The UI part is a text field and two buttons; the part that goes wrong is the offset
 * arithmetic. Replacing front-to-back shifts every later match, and a loop that does that
 * produces mangled text on the second match. This covers the ordering rule and the literal
 * (not regex) replacement that the editor promises.
 */
public final class ReplaceTest {

    private static int failures = 0;

    public static void main(String[] args) {
        replaceAllBackwards();
        replaceAllIsCaseInsensitive();
        replaceAllHandlesDifferentLengths();
        replaceAllWithNoMatches();
        replacementIsLiteral();

        if (failures > 0) {
            System.out.println("FAIL " + failures);
            System.exit(1);
        }
        System.out.println("PASS");
    }

    private static void check(String name, boolean condition, String detail) {
        if (condition) {
            System.out.println("  PASS  " + name);
        } else {
            failures++;
            System.out.println("  FAIL  " + name + "  (" + detail + ")");
        }
    }

    /**
     * The rule the activity uses: apply matches from the last to the first so earlier offsets
     * stay valid. This mirrors that loop exactly.
     */
    private static String replaceAll(String text, String needle, String replacement) {
        List<Edit.Match> found = Edit.findAll(text, needle, false);
        StringBuilder out = new StringBuilder(text);
        for (int i = found.size() - 1; i >= 0; i--) {
            Edit.Match match = found.get(i);
            out.replace(match.start, match.end, replacement);
        }
        return out.toString();
    }

    private static void replaceAllBackwards() {
        check("두 번 나오는 것을 모두 바꾼다",
                "b b b".equals(replaceAll("a a a", "a", "b")),
                replaceAll("a a a", "a", "b"));
    }

    private static void replaceAllIsCaseInsensitive() {
        check("대소문자가 달라도 바꾼다",
                "X X".equals(replaceAll("a A", "a", "X")),
                replaceAll("a A", "a", "X"));
    }

    private static void replaceAllHandlesDifferentLengths() {
        // The failure this guards against: replacing "a" with "longer" front-to-back makes the
        // second match's offset wrong by five, and the loop writes into the middle of a word.
        check("길이가 달라도 위치가 어긋나지 않는다",
                "longer b longer".equals(replaceAll("a b a", "a", "longer")),
                replaceAll("a b a", "a", "longer"));
        // "aaaa b aaaa" has two matches (0..4 and 7..11), so the result is "b b b": the
        // separate "b" in the middle stays. The expectation here was wrong at first, not the
        // code - which is the useful thing a test does.
        check("줄어드는 치환도 맞는다",
                "b b b".equals(replaceAll("aaaa b aaaa", "aaaa", "b")),
                replaceAll("aaaa b aaaa", "aaaa", "b"));
    }

    private static void replaceAllWithNoMatches() {
        check("일치가 없으면 그대로", "abc".equals(replaceAll("abc", "zz", "y")),
                replaceAll("abc", "zz", "y"));
    }

    private static void replacementIsLiteral() {
        // A replacement containing `$1` must stay `$1`. Interpreting it is a regex-engine
        // feature, and a phone find bar that silently expands `$` surprises everyone who typed
        // a price or a shell variable.
        check("$1 은 그대로 들어간다", "$1 b".equals(replaceAll("a b", "a", "$1")),
                replaceAll("a b", "a", "$1"));
        check("\\\\n 도 두 글자로 들어간다",
                "\\\\n b".equals(replaceAll("a b", "a", "\\\\n")),
                replaceAll("a b", "a", "\\\\n"));
    }
}
