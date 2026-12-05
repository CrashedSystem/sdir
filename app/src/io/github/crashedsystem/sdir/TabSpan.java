package io.github.crashedsystem.sdir;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.widget.EditText;

/**
 * Gives a tab character the width of a tab stop.
 *
 * <p>No arrow, no dot, no "show whitespace" mark. An editor draws a tab as blank space up to the
 * next tab stop, and that is the whole of what a tab means: VSCode does it, Notepad does it, and
 * an arrow in the margin is a debug view nobody leaves on.
 *
 * <p>A span rather than plain layout because Android's EditText does not expand tabs by itself.
 * Measured here: a line of two tabs rendered with the cursor at column zero, so an indented line
 * looked like an empty one. The span reserves the width and paints nothing, which is exactly
 * "indent by four columns".
 *
 * <p>Four columns, not eight: a phone is about forty characters wide when the editor is at a
 * readable size, and an eight-column tab pushes most code off the right edge.
 */
final class TabSpan extends ReplacementSpan {

    private static final int COLUMNS = 4;

    private final float spaceWidth;
    /** The column this tab starts at, so tabs line up on stops rather than on 4-space steps. */
    private final int column;

    TabSpan(float spaceWidth, int column) {
        this.spaceWidth = spaceWidth;
        this.column = column;
    }

    /** The text is indented to the next stop, so the file's own tabs line up with the gutter. */
    @Override
    public int getSize(Paint paint, CharSequence text, int start, int end,
                       Paint.FontMetricsInt fm) {
        int stop = ((column / COLUMNS) + 1) * COLUMNS;
        return Math.round(spaceWidth * (stop - column));
    }

    @Override
    public void draw(Canvas canvas, CharSequence text, int start, int end, float x, int top,
                     int y, int bottom, Paint paint) {
        // Nothing. A tab is space; drawing a mark here is a debug aid, not an editor.
    }

    /**
     * Put a span on every tab, replacing any previous ones.
     *
     * <p>The column is computed from the line's start so a tab after "abc" stops at the same
     * place as one after "abcd" - which is what a tab stop is, and what makes indentation line
     * up between lines of different length.
     */
    static void apply(EditText editor) {
        CharSequence text = editor.getText();
        if (!(text instanceof android.text.Spannable)) {
            return;
        }
        android.text.Spannable spannable = (android.text.Spannable) text;
        for (TabSpan old : spannable.getSpans(0, spannable.length(), TabSpan.class)) {
            spannable.removeSpan(old);
        }
        float spaceWidth = editor.getPaint().measureText(" ");
        String plain = text.toString();
        int lineStart = 0;
        for (int i = 0; i < plain.length(); i++) {
            char c = plain.charAt(i);
            if (c == '\t') {
                spannable.setSpan(new TabSpan(spaceWidth, i - lineStart), i, i + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (c == '\n') {
                lineStart = i + 1;
            }
        }
    }
}
