package io.github.crashedsystem.sdir;

import java.util.ArrayList;
import java.util.List;

/**
 * Markdown parser: source text to a list of blocks, with no Android types.
 *
 * <p>The reason this exists separately from {@link Markdown}: android.jar is a stub on the
 * JVM, so anything that builds a {@code SpannableStringBuilder} cannot be run in a test. The
 * parsing - which is where the bugs are - has no business touching a span, so it produces a
 * plain block list and {@code Markdown} turns that into spans. The tests here run for real.
 */
final class MarkdownParser {

    enum Kind {
        HEADING, PARAGRAPH, BULLET, ORDERED, CODE, QUOTE, RULE, TABLE
    }

    static final class Block {
        final Kind kind;
        /** Heading level 1-6, or 0. */
        final int level;
        /** The ordered list's number, or null. */
        final String marker;
        /** Raw text, still containing inline markers. */
        final String text;
        /** Code lines for {@link Kind#CODE}; table rows for {@link Kind#TABLE}. */
        final List<String> lines;

        Block(Kind kind, int level, String marker, String text, List<String> lines) {
            this.kind = kind;
            this.level = level;
            this.marker = marker;
            this.text = text;
            this.lines = lines;
        }

        @Override
        public String toString() {
            return kind + String.valueOf(level) + ":" + text;
        }
    }

    private MarkdownParser() {
    }

    static List<Block> parse(String source) {
        List<Block> blocks = new ArrayList<>();
        if (source == null) {
            return blocks;
        }
        String[] lines = source.replace("\r\n", "\n").split("\n", -1);

        boolean inCode = false;
        List<String> code = new ArrayList<>();
        StringBuilder paragraph = new StringBuilder();

        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            String line = lines[lineIndex];
            String trimmed = line.trim();

            if (trimmed.startsWith("```")) {
                flushParagraph(blocks, paragraph);
                if (inCode) {
                    blocks.add(new Block(Kind.CODE, 0, null, "", new ArrayList<>(code)));
                    code.clear();
                    inCode = false;
                } else {
                    inCode = true;
                }
                continue;
            }
            if (inCode) {
                code.add(line);
                continue;
            }

            if (trimmed.isEmpty()) {
                flushParagraph(blocks, paragraph);
                continue;
            }

            int heading = headingLevel(trimmed);
            if (heading > 0) {
                flushParagraph(blocks, paragraph);
                blocks.add(new Block(Kind.HEADING, heading, null,
                        trimmed.substring(heading).trim(), null));
                continue;
            }

            if (trimmed.startsWith(">")) {
                flushParagraph(blocks, paragraph);
                String text = trimmed.substring(1).trim();
                blocks.add(new Block(Kind.QUOTE, 0, null, text, null));
                continue;
            }

            if (isBullet(trimmed)) {
                flushParagraph(blocks, paragraph);
                blocks.add(new Block(Kind.BULLET, 0, null, trimmed.substring(2).trim(), null));
                continue;
            }

            String marker = orderedMarker(trimmed);
            if (marker != null) {
                flushParagraph(blocks, paragraph);
                blocks.add(new Block(Kind.ORDERED, 0, marker,
                        trimmed.substring(markerLength(trimmed)).trim(), null));
                continue;
            }

            if (isRule(trimmed)) {
                flushParagraph(blocks, paragraph);
                blocks.add(new Block(Kind.RULE, 0, null, "", null));
                continue;
            }

            if (isTableStart(trimmed, lines, lineIndex)) {
                flushParagraph(blocks, paragraph);
                List<String> rows = new ArrayList<>();
                // Consume the header, the separator, and every following row of the table.
                while (lineIndex < lines.length
                        && lines[lineIndex].trim().startsWith("|")) {
                    String row = lines[lineIndex].trim();
                    if (!isSeparatorRow(row)) {
                        rows.add(row);
                    }
                    lineIndex++;
                }
                lineIndex--;
                blocks.add(new Block(Kind.TABLE, 0, null, "", rows));
                continue;
            }

            // Soft wrap: a line that does not start a block continues the paragraph.
            if (paragraph.length() > 0) {
                paragraph.append(' ');
            }
            paragraph.append(trimmed);
        }

        if (inCode && !code.isEmpty()) {
            blocks.add(new Block(Kind.CODE, 0, null, "", new ArrayList<>(code)));
        }
        flushParagraph(blocks, paragraph);
        return blocks;
    }

    private static void flushParagraph(List<Block> blocks, StringBuilder paragraph) {
        if (paragraph.length() == 0) {
            return;
        }
        blocks.add(new Block(Kind.PARAGRAPH, 0, null, paragraph.toString(), null));
        paragraph.setLength(0);
    }

    static int headingLevel(String trimmed) {
        int level = 0;
        while (level < trimmed.length() && trimmed.charAt(level) == '#') {
            level++;
        }
        if (level == 0 || level > 6) {
            return 0;
        }
        // `#hashtag` is not a heading; Markdown requires a space after the hashes.
        if (level < trimmed.length() && trimmed.charAt(level) != ' ') {
            return 0;
        }
        if (level == trimmed.length()) {
            return level;
        }
        return level;
    }

    static boolean isBullet(String trimmed) {
        return trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ");
    }

    /** "3." or "3)", or null. */
    static String orderedMarker(String trimmed) {
        int i = 0;
        while (i < trimmed.length() && Character.isDigit(trimmed.charAt(i))) {
            i++;
        }
        if (i == 0 || i + 1 >= trimmed.length()) {
            return null;
        }
        char c = trimmed.charAt(i);
        if ((c == '.' || c == ')') && trimmed.charAt(i + 1) == ' ') {
            return trimmed.substring(0, i + 1);
        }
        return null;
    }

    static int markerLength(String trimmed) {
        int i = 0;
        while (i < trimmed.length() && (Character.isDigit(trimmed.charAt(i))
                || trimmed.charAt(i) == '.' || trimmed.charAt(i) == ')')) {
            i++;
        }
        return i + 1;
    }

    /**
     * A table starts with a pipe row whose next line is a separator (`|---|---|`).
     *
     * <p>The separator is what makes it a table rather than a paragraph that happens to contain
     * pipes, which is a distinction the source cannot express any other way.
     */
    static boolean isTableStart(String trimmed, String[] lines, int index) {
        if (!trimmed.startsWith("|") || index + 1 >= lines.length) {
            return false;
        }
        return isSeparatorRow(lines[index + 1].trim());
    }

    static boolean isSeparatorRow(String trimmed) {
        if (!trimmed.startsWith("|")) {
            return false;
        }
        int dashes = 0;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '-') {
                dashes++;
            } else if (c != '|' && c != ':' && c != ' ') {
                return false;
            }
        }
        return dashes >= 3;
    }

    /** Split one `| a | b |` row into its cells, dropping the outer pipe and the padding. */
    static List<String> cells(String row) {
        List<String> out = new ArrayList<>();
        String inner = row.trim();
        if (inner.startsWith("|")) {
            inner = inner.substring(1);
        }
        if (inner.endsWith("|")) {
            inner = inner.substring(0, inner.length() - 1);
        }
        for (String cell : inner.split("\\|", -1)) {
            out.add(cell.trim());
        }
        return out;
    }

    static boolean isRule(String trimmed) {
        if (trimmed.length() < 3) {
            return false;
        }
        char first = trimmed.charAt(0);
        if (first != '-' && first != '*' && first != '_') {
            return false;
        }
        int markers = 0;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == first) {
                markers++;
            } else if (c != ' ') {
                return false;
            }
        }
        return markers >= 3;
    }

    /** Inline pieces, so the span builder has nothing to parse. */
    enum InlineKind {
        TEXT, BOLD, ITALIC, CODE, LINK
    }

    static final class Inline {
        final InlineKind kind;
        final String text;
        /** Only for {@link InlineKind#LINK}. */
        final String url;

        Inline(InlineKind kind, String text, String url) {
            this.kind = kind;
            this.text = text;
            this.url = url;
        }

        @Override
        public String toString() {
            return kind + "(" + text + (url != null ? " -> " + url : "") + ")";
        }
    }

    /**
     * Split `text` into inline spans.
     *
     * <p>Code first, because a backtick run must not be read as emphasis. A `*` followed by a
     * space is arithmetic (`2 * 3`), not the start of italics.
     */
    static List<Inline> inline(String text) {
        List<Inline> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        StringBuilder plain = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);

            if (c == '`') {
                int close = text.indexOf('`', i + 1);
                if (close > i) {
                    flush(out, plain);
                    out.add(new Inline(InlineKind.CODE, text.substring(i + 1, close), null));
                    i = close + 1;
                    continue;
                }
            }

            if (c == '*' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                int close = text.indexOf("**", i + 2);
                if (close > i + 1) {
                    flush(out, plain);
                    // Nested markers resolve recursively, which is what `**a *b* c**` needs.
                    out.add(new Inline(InlineKind.BOLD, text.substring(i + 2, close), null));
                    i = close + 2;
                    continue;
                }
            }

            if (c == '*' || c == '_') {
                int close = text.indexOf(c, i + 1);
                if (close > i + 1 && text.charAt(i + 1) != ' '
                        && text.charAt(close - 1) != ' ') {
                    flush(out, plain);
                    out.add(new Inline(InlineKind.ITALIC, text.substring(i + 1, close), null));
                    i = close + 1;
                    continue;
                }
            }

            if (c == '[') {
                int closeBracket = text.indexOf(']', i + 1);
                if (closeBracket > i && closeBracket + 1 < text.length()
                        && text.charAt(closeBracket + 1) == '(') {
                    int closeParen = text.indexOf(')', closeBracket + 2);
                    if (closeParen > closeBracket) {
                        flush(out, plain);
                        out.add(new Inline(InlineKind.LINK,
                                text.substring(i + 1, closeBracket),
                                text.substring(closeBracket + 2, closeParen)));
                        i = closeParen + 1;
                        continue;
                    }
                }
            }

            if (c == 'h' && (text.startsWith("http://", i) || text.startsWith("https://", i))) {
                int end = i;
                while (end < text.length() && !Character.isWhitespace(text.charAt(end))) {
                    end++;
                }
                flush(out, plain);
                String url = text.substring(i, end);
                out.add(new Inline(InlineKind.LINK, url, url));
                i = end;
                continue;
            }

            plain.append(c);
            i++;
        }
        flush(out, plain);
        return out;
    }

    private static void flush(List<Inline> out, StringBuilder plain) {
        if (plain.length() > 0) {
            out.add(new Inline(InlineKind.TEXT, plain.toString(), null));
            plain.setLength(0);
        }
    }
}
