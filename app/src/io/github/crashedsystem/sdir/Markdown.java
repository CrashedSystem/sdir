package io.github.crashedsystem.sdir;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.BulletSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.URLSpan;

import java.util.List;

/**
 * Turns {@link MarkdownParser}'s blocks into span text.
 *
 * <p>Everything that decides what a document says lives in the parser, which has no Android
 * types and is tested on the JVM. This file only decides how it looks, which needs a device to
 * check and is cheap to change.
 */
final class Markdown {

    private Markdown() {
    }

    static final class Style {
        final int text;
        final int dim;
        final int accent;
        final int codeBg;

        Style(int text, int dim, int accent, int codeBg) {
            this.text = text;
            this.dim = dim;
            this.accent = accent;
            this.codeBg = codeBg;
        }
    }

    static Spanned render(String source, Style style) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        List<MarkdownParser.Block> blocks = MarkdownParser.parse(source);

        for (int index = 0; index < blocks.size(); index++) {
            MarkdownParser.Block block = blocks.get(index);
            if (index > 0 && needsGap(blocks.get(index - 1), block)) {
                out.append('\n');
            }
            switch (block.kind) {
                case HEADING: {
                    int start = out.length();
                    appendInline(out, block.text, style);
                    out.setSpan(new StyleSpan(Typeface.BOLD), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    float scale = block.level == 1 ? 1.5f
                            : block.level == 2 ? 1.28f
                            : block.level == 3 ? 1.14f : 1.04f;
                    out.setSpan(new RelativeSizeSpan(scale), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.append('\n');
                    break;
                }
                case PARAGRAPH:
                    appendInline(out, block.text, style);
                    out.append('\n');
                    break;
                case BULLET: {
                    int start = out.length();
                    appendInline(out, block.text, style);
                    out.setSpan(new BulletSpan(dp(14), style.dim), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.append('\n');
                    break;
                }
                case ORDERED: {
                    int start = out.length();
                    out.append(block.marker).append(' ');
                    appendInline(out, block.text, style);
                    out.setSpan(new LeadingMarginSpan.Standard(dp(16)), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.append('\n');
                    break;
                }
                case QUOTE: {
                    int start = out.length();
                    appendInline(out, block.text, style);
                    out.setSpan(new LeadingMarginSpan.Standard(dp(16)), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new StyleSpan(Typeface.ITALIC), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.append('\n');
                    break;
                }
                case RULE: {
                    int start = out.length();
                    out.append("───────────────");
                    out.setSpan(new RelativeSizeSpan(0.7f), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.append('\n');
                    break;
                }
                case TABLE: {
                    // A table is laid out as rows of cells joined by a wide gap. A real
                    // TableLayout is not available to a Spannable, and monospace alignment in
                    // a proportional font does not work; columns separated by a rule read
                    // better than either.
                    int start = out.length();
                    for (String row : block.lines) {
                        java.util.List<String> cells = MarkdownParser.cells(row);
                        // A row whose cells are all empty is the table's blank header
                        // (`| | |`); drawing it would put a lone dot above the data.
                        boolean anyContent = false;
                        for (String cell : cells) {
                            if (!cell.isEmpty()) {
                                anyContent = true;
                                break;
                            }
                        }
                        if (!anyContent) {
                            continue;
                        }
                        out.append(android.text.TextUtils.join("  ·  ", cells)).append('\n');
                    }
                    out.setSpan(new LeadingMarginSpan.Standard(dp(6)), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                }
                case CODE: {
                    // A blank line above and below, inside the monospace span, so the
                    // background reads as one panel rather than a stack of strips.
                    out.append('\n');
                    int start = out.length();
                    for (int i = 0; i < block.lines.size(); i++) {
                        out.append(block.lines.get(i));
                        if (i < block.lines.size() - 1) {
                            out.append('\n');
                        }
                    }
                    out.append('\n');
                    out.append('\n');
                    int end = out.length() - 1;
                    if (end > start) {
                        out.setSpan(new TypefaceSpan("monospace"), start, end,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new BackgroundColorSpan(style.codeBg), start, end,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new LeadingMarginSpan.Standard(dp(10)), start, end,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    break;
                }
                default:
                    break;
            }
        }
        return out;
    }

    /**
     * Whether a blank line belongs between two blocks.
     *
     * <p>Not between consecutive list items (that would turn a tight list into a loose one) and
     * not around a code block (its background is the separation already).
     */
    private static boolean needsGap(MarkdownParser.Block previous, MarkdownParser.Block current) {
        if (current.kind == MarkdownParser.Kind.CODE || previous.kind == MarkdownParser.Kind.CODE) {
            return false;
        }
        boolean previousList = previous.kind == MarkdownParser.Kind.BULLET
                || previous.kind == MarkdownParser.Kind.ORDERED;
        boolean currentList = current.kind == MarkdownParser.Kind.BULLET
                || current.kind == MarkdownParser.Kind.ORDERED;
        return !(previousList && currentList);
    }

    private static void appendInline(SpannableStringBuilder out, String raw, Style style) {
        for (MarkdownParser.Inline piece : MarkdownParser.inline(raw)) {
            int start = out.length();
            switch (piece.kind) {
                case TEXT:
                    out.append(piece.text);
                    break;
                case CODE:
                    out.append(piece.text);
                    out.setSpan(new TypefaceSpan("monospace"), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new BackgroundColorSpan(style.codeBg), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                case BOLD:
                    // The contents can have their own markers, so recurse.
                    appendInline(out, piece.text, style);
                    out.setSpan(new StyleSpan(Typeface.BOLD), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                case ITALIC:
                    appendInline(out, piece.text, style);
                    out.setSpan(new StyleSpan(Typeface.ITALIC), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                case LINK:
                    out.append(piece.text);
                    out.setSpan(new URLSpan(piece.url), start, out.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new android.text.style.ForegroundColorSpan(style.accent),
                            start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                default:
                    break;
            }
        }
    }

    private static int dp(int value) {
        return (int) (value * android.content.res.Resources.getSystem()
                .getDisplayMetrics().density);
    }
}
