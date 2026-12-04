package io.github.crashedsystem.sickdir;

import android.os.Build;
import android.view.View;

/**
 * Makes a view stop at the system bars and, where it matters, at the keyboard.
 *
 * <p>targetSdk 36 means Android forces edge-to-edge: the app is drawn under the status bar and
 * the gesture handle whether it wants to be or not. Returning those insets as padding is what
 * keeps the top row readable and the last list item reachable.
 *
 * <p>{@code systemBars()} does <b>not</b> include the keyboard. That was the bug in the editor:
 * the window said {@code adjustResize} but targetSdk 36 ignores it, so the text view kept its
 * full height and the keyboard covered the bottom half of the file. A screen with a text field
 * needs {@link #applyWithIme}, which adds {@code ime()} to the bottom inset and goes to zero
 * when the keyboard closes.
 *
 * <p>{@code WindowInsets.Type} is API 30; minSdk is 26, so the older method is used below that,
 * where {@code getSystemWindowInsetBottom} already reports the keyboard.
 */
final class Insets {

    private Insets() {
    }

    /** Bars and cutout, no keyboard. For screens the keyboard cannot open over. */
    static void apply(View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                // Not CONSUMED: a child that needs the keyboard inset (the editor's text view)
                // would get zero if this swallowed the dispatch.
                return insets;
            });
        } else {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                view.setPadding(insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
                return insets;
            });
        }
        root.requestApplyInsets();
    }

    /**
     * Bars, cutout, and the keyboard. For any screen with an editable field.
     *
     * <p>The bottom padding is {@code max(bars, ime)} rather than their sum: the gesture bar
     * sits inside the keyboard when the keyboard is up, and adding both leaves a gap the height
     * of the handle between the last line of text and the keyboard.
     */
    static void applyWithIme(View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = insets.getInsets(
                        android.view.WindowInsets.Type.ime());
                int bottom = Math.max(bars.bottom, ime.bottom);
                view.setPadding(bars.left, bars.top, bars.right, bottom);
                return insets;
            });
        } else {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                // Below 30 the system already folds the keyboard into this inset when the
                // window is not fullscreen, which is the case here.
                view.setPadding(insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        Math.max(insets.getSystemWindowInsetBottom(),
                                insets.getSystemWindowInsetTop()));
                return insets;
            });
        }
        root.requestApplyInsets();
    }

    /**
     * Top inset only, for a panel that is itself flush with the bottom of the screen. Padding
     * the bottom would leave a strip of panel color under the gesture handle.
     */
    static void applyTop(View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.displayCutout());
                view.setPadding(view.getPaddingLeft(), bars.top,
                        view.getPaddingRight(), view.getPaddingBottom());
                return insets;
            });
        } else {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                view.setPadding(view.getPaddingLeft(), insets.getSystemWindowInsetTop(),
                        view.getPaddingRight(), view.getPaddingBottom());
                return insets;
            });
        }
        root.requestApplyInsets();
    }
}
