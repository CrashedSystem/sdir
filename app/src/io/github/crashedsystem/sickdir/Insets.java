package io.github.crashedsystem.sickdir;

import android.os.Build;
import android.view.View;

/**
 * Makes a view stop at the system bars.
 *
 * <p>targetSdk 36 means Android forces edge-to-edge: the app is drawn under the status bar
 * and the gesture handle whether it wants to be or not. Returning the insets as padding
 * (rather than ignoring them) is what keeps the top row readable and the last list item
 * reachable.
 *
 * <p>{@code WindowInsets.Type} is API 30, so the older method is used below that. Both
 * spellings exist because minSdk is 26.
 */
final class Insets {

    private Insets() {
    }

    static void apply(View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return android.view.WindowInsets.CONSUMED;
            });
        } else {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                view.setPadding(insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
                return insets.consumeSystemWindowInsets();
            });
        }
        root.requestApplyInsets();
    }
}
