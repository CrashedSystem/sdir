package io.github.crashedsystem.sdir;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.widget.EditText;

/**
 * Line numbers, drawn from the editor's own layout.
 *
 * <p>The previous version was a second TextView beside the editor, fed the same text and given
 * the same font size. It never lined up, for two reasons that a side-by-side TextView cannot
 * solve:
 *
 * <ul>
 *   <li>A TextView stacks lines by its own font metrics. When a line contains Hangul the
 *       fallback font has different ascent/descent, the editor's layout grows that line, and the
 *       gutter - which draws its number in a font with no Hangul - does not. Every such line
 *       shifts all the numbers below it.</li>
 *   <li>With wrapping on, one logical line becomes two or three rows. The gutter has no idea,
 *       so it draws one number per newline while the editor draws one per row.</li>
 * </ul>
 *
 * <p>Both disappear when the numbers are painted from {@link Layout#getLineTop} - which is the
 * editor's actual idea of where each row starts, Hangul and wrapping included. The gutter is a
 * view that draws, not a view that lays out text, so it cannot drift.
 */
final class Gutter extends android.view.View {

    private final EditText editor;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int width;

    Gutter(Context context, EditText editor) {
        super(context);
        this.editor = editor;
        paint.setTypeface(Typeface.MONOSPACE);
        // Colors come from the theme, not from constants: this view shipped with a light-only
        // grey and a white background, which is a white strip down the side of a dark editor.
        paint.setColor(context.getColor(R.color.fg_faint));
        paint.setTextAlign(Paint.Align.RIGHT);
        setBackgroundColor(context.getColor(R.color.bg_elev));
    }

    void setTextSize(int sp) {
        paint.setTextSize(sp * getResources().getDisplayMetrics().scaledDensity);
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        Layout layout = editor.getLayout();
        int digits = 1;
        if (layout != null) {
            digits = String.valueOf(layout.getLineCount()).length();
        }
        String widest = new String(new char[Math.max(2, digits)]).replace('\0', '8');
        // The gutter is as wide as the widest number at this font size, plus the padding.
        width = (int) Math.ceil(paint.measureText(widest))
                + getPaddingLeft() + getPaddingRight();
        int h = editor.getLayout() == null
                ? getSuggestedMinimumHeight()
                : editor.getLayout().getHeight() + editor.getPaddingTop() + editor.getPaddingBottom();
        setMeasuredDimension(width, Math.max(h, getSuggestedMinimumHeight()));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Layout layout = editor.getLayout();
        if (layout == null) {
            return;
        }
        int scrollY = editor.getScrollY();
        canvas.translate(0, -scrollY);
        int right = getWidth() - getPaddingRight();
        int top = editor.getPaddingTop();

        // One number per *row*, not per newline: with wrapping on, a logical line covers several
        // rows and only the first of them is numbered, which is what every editor does.
        int lineCount = layout.getLineCount();
        for (int i = 0; i < lineCount; i++) {
            if (i > 0 && !startsLogicalLine(layout, i)) {
                continue;
            }
            // The baseline of this row, taken from the layout the text is actually drawn with.
            int baseline = layout.getLineBaseline(i);
            Paint.FontMetrics fm = paint.getFontMetrics();
            // Centre the number on the row rather than on the baseline: a row's height is set by
            // the tallest glyph in it, and the number is usually the shortest thing on the line.
            float rowTop = top + layout.getLineTop(i);
            float rowBottom = top + layout.getLineBottom(i);
            float y = (rowTop + rowBottom) / 2f - (fm.ascent + fm.descent) / 2f;
            if (y < scrollY - 100 || y > scrollY + getHeight() + 100) {
                continue;   // off screen; skip the draw
            }
            canvas.drawText(String.valueOf(i + 1), right, y, paint);
            // Unused, but kept because the baseline is what the layout reports and a future
            // change to centring should have it in hand.
            if (baseline < 0) {
                break;
            }
        }
    }

    /** True when row `i` begins a logical line (i.e. the previous row was not a wrap). */
    private static boolean startsLogicalLine(Layout layout, int i) {
        // Layout exposes this indirectly: a wrapped row has no newline before it. Comparing the
        // start offsets against the text is the portable way, and the text is the editor's.
        CharSequence text = layout.getText();
        int start = layout.getLineStart(i);
        return start == 0 || (start - 1 < text.length() && text.charAt(start - 1) == '\n');
    }
}
