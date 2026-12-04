package io.github.crashedsystem.sickdir;

import android.app.Activity;
import android.os.Build;
import android.window.OnBackInvokedDispatcher;

/**
 * Routes the system back gesture to one place.
 *
 * <p>From targetSdk 33 with {@code enableOnBackInvokedCallback="true"}, Android registers the
 * activity with the predictive back system and <b>stops calling {@code onBackPressed()}</b>.
 * An app that only overrides that method therefore has a back gesture that does nothing -
 * which on this screen meant leaving the folder stack entirely and landing on the launcher.
 *
 * <p>So the callback is registered on 33+, and {@code onBackPressed()} is kept for 26-32.
 * Both call the same handler, so the two paths cannot drift.
 */
final class Back {

    private Back() {
    }

    /**
     * @param handler what back should do. Called on the UI thread, for every back gesture
     *                and every back key press.
     */
    static void install(Activity activity, Runnable handler) {
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, handler::run);
        }
        // Below 33 the activity's onBackPressed() is the only entry point. The activity
        // overrides it and calls the same handler.
    }
}
