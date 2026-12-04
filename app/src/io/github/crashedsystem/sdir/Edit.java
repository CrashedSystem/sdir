package io.github.crashedsystem.sdir;

import java.util.ArrayList;
import java.util.List;

/**
 * Editing behaviour: indentation, tab insertion, and find.
 *
 * <p>The rules are here rather than in the activity so they can be checked on the JVM. An
 * editor that gets auto-indent wrong is worse than one with none - the user spends more time
 * fixing indentation than typing it - so the rule needs to be testable.
 */
final class Edit {

    /** What a tab inserts. Two spaces: wide enough to see, narrow enough for a phone screen. */
    static final String INDENT = "  ";

    private Edit() {
    }

    /**
     * What to insert for one tab press.
     *
     * <p>Spaces, not `\t`. A tab character on a phone is eight columns of nothing, and the
     * file is usually read again somewhere that renders it differently. Spaces are the same
     * width everywhere.
     */
    static String tabInsertion(int column) {
        // Round up to the next multiple of INDENT.length(), so a tab after "   " (three
        // spaces) lands on the same column as a tab after four, which is what a tab stop is.
        int missing = INDENT.length() - (column % INDENT.length());
        if (missing == 0 || missing > INDENT.length()) {
            missing = INDENT.length();
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < missing; i++) {
            sb.append(' ');
        }
        return sb.toString();
    }

    /** Column of `index` in `text`, counting from the last newline. */
    static int columnAt(String text, int index) {
        if (text == null || index <= 0) {
            return 0;
        }
        int cut = Math.min(index, text.length());
        int nl = text.lastIndexOf('\n', cut - 1);
        return cut - (nl + 1);
    }

    /**
     * The indentation to carry to the next line after pressing Enter.
     *
     * <p>Copies the current line's leading whitespace, and adds one level when the line ends
     * with an opening bracket or colon - the two cases where the next line is almost always
     * deeper. A blank line with trailing spaces is trimmed back to the indent, because
     * trailing whitespace in an editor is a thing people notice.
     */
    static String indentForNewLine(String text, int cursor) {
        String line = currentLine(text, cursor);
        String leading = leadingWhitespace(line);
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return leading;
        }
        char last = trimmed.charAt(trimmed.length() - 1);
        if (last == '{' || last == ':' || last == '[' || last == '(') {
            return leading + INDENT;
        }
        return leading;
    }

    /** The line containing `cursor`, without its newline. */
    static String currentLine(String text, int cursor) {
        if (text == null) {
            return "";
        }
        int at = Math.max(0, Math.min(cursor, text.length()));
        int start = text.lastIndexOf('\n', at - 1) + 1;
        int end = text.indexOf('\n', at);
        if (end < 0) {
            end = text.length();
        }
        return text.substring(start, Math.max(start, end));
    }

    private static String leadingWhitespace(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
            i++;
        }
        return line.substring(0, i);
    }

    /** One match of a find. Offsets are into the whole document. */
    static final class Match {
        final int start;
        final int end;

        Match(int start, int end) {
            this.start = start;
            this.end = end;
        }
    }

    /**
     * All occurrences of `needle` in `haystack`.
     *
     * <p>Case-insensitive by default, because finding "readme" should find "README". Overlaps
     * are not reported twice: advancing by the needle's length is what a find bar does, and
     * "aa" in "aaa" being two matches would make the counter lie.
     */
    static List<Match> findAll(String haystack, String needle, boolean caseSensitive) {
        List<Match> out = new ArrayList<>();
        if (haystack == null || needle == null || needle.isEmpty()) {
            return out;
        }
        String hay = caseSensitive ? haystack : haystack.toLowerCase(java.util.Locale.ROOT);
        String needleCmp = caseSensitive ? needle : needle.toLowerCase(java.util.Locale.ROOT);
        int from = 0;
        while (true) {
            int at = hay.indexOf(needleCmp, from);
            if (at < 0) {
                break;
            }
            out.add(new Match(at, at + needle.length()));
            from = at + needle.length();
        }
        return out;
    }

    /**
     * The match to jump to when finding forward from `cursor`, wrapping to the top.
     *
     * <p>Strictly after the cursor: the match the cursor is already sitting on is the one the
     * user just saw, and "find next" that stays put looks broken. Equality is what the first
     * version got wrong.
     */
    static Match next(List<Match> matches, int cursor) {
        if (matches.isEmpty()) {
            return null;
        }
        for (Match m : matches) {
            if (m.start > cursor) {
                return m;
            }
        }
        return matches.get(0);
    }

    /**
     * What the line-number gutter should say for a cursor position.
     *
     * <p>One line, "12 / 340": where you are and how long the file is. A full gutter column
     * costs horizontal space a phone does not have.
     */
    static String positionLabel(String text, int cursor) {
        int line = 1;
        int at = Math.max(0, Math.min(cursor, text == null ? 0 : text.length()));
        for (int i = 0; i < at; i++) {
            if (text != null && text.charAt(i) == '\n') {
                line++;
            }
        }
        int total = 1;
        if (text != null) {
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) == '\n') {
                    total++;
                }
            }
        }
        return line + " / " + total;
    }
}
