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

    /**
     * What one tab press inserts.
     *
     * <p>Defaults to a tab character, not spaces, because a tab is what the majority of this
     * machine's files actually use and what several formats *require*: Makefile recipes, Go
     * source, and `git config` are broken by spaces, and no editor setting can fix a file that
     * has already been converted. The two-space default I had before was wrong for the same
     * reason in reverse - 2 spaces is a JavaScript convention, not a general one.
     *
     * <p>The other options exist because a JS or YAML file really does want spaces, and an
     * editor that cannot produce them is an editor that reformats other people's work.
     */
    enum Indent {
        TAB("탭", "\t"),
        TWO("공백 2칸", "  "),
        FOUR("공백 4칸", "    "),
        EIGHT("공백 8칸", "        ");

        final String label;
        final String unit;

        Indent(String label, String unit) {
            this.label = label;
            this.unit = unit;
        }

        static Indent fromName(String name) {
            if (name != null) {
                for (Indent value : values()) {
                    if (value.name().equals(name)) {
                        return value;
                    }
                }
            }
            return TAB;
        }
    }

    private Edit() {
    }

    /**
     * What to insert for one tab press.
     *
     * <p>A tab character is inserted as-is: its width is the reader's business, and "align to
     * the next tab stop" is exactly what the character means. Space indentation does align to
     * its own width, so a press in the middle of a line moves to the next stop rather than
     * inserting a ragged amount.
     */
    static String tabInsertion(Indent indent, int column) {
        if (indent.unit.equals("\t")) {
            return "\t";
        }
        int width = indent.unit.length();
        int missing = width - (column % width);
        if (missing == 0 || missing > width) {
            missing = width;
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
    static String indentForNewLine(String text, int cursor, Indent indent) {
        String line = currentLine(text, cursor);
        String leading = leadingWhitespace(line);
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return leading;
        }
        char last = trimmed.charAt(trimmed.length() - 1);
        if (last == '{' || last == ':' || last == '[' || last == '(') {
            return leading + indent.unit;
        }
        return leading;
    }

    /** The line containing `cursor`, without its newline. */
    /** Indent or outdent every line in `block` by one unit. */
    static String reindent(String block, Indent indent, boolean outdent) {
        StringBuilder out = new StringBuilder();
        String[] lines = block.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                out.append('\n');
            }
            if (outdent) {
                out.append(lines[i].startsWith(indent.unit)
                        ? lines[i].substring(indent.unit.length()) : lines[i]);
            } else {
                out.append(indent.unit).append(lines[i]);
            }
        }
        return out.toString();
    }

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
