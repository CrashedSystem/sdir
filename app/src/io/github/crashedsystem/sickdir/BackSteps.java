package io.github.crashedsystem.sickdir;

import java.util.ArrayList;
import java.util.List;

/**
 * The exact decision `MainActivity.handleBack` makes, extracted so it can be tested.
 *
 * <p>The activity's version calls into views and the API, which needs a device. This has the
 * same order and the same outcomes with no Android types, so the ordering - the part that was
 * wrong - is verifiable on the JVM.
 */
final class BackSteps {

    /** What the caller should do. */
    enum Action {
        /** Selection existed and was cleared; stay on the folder. */
        CLEAR_SELECTION,
        /** A search was open and was dismissed; stay on the folder. */
        LEAVE_SEARCH,
        /** Go to this folder. */
        LOAD,
        /** Nothing left to undo: leave the app. */
        EXIT
    }

    static final class Step {
        final Action action;
        final String path;

        Step(Action action, String path) {
            this.action = action;
            this.path = path;
        }
    }

    private BackSteps() {
    }

    /**
     * @param selecting whether rows are selected
     * @param searching whether the list is showing search results
     * @param trail     the folder history
     */
    static Step decide(boolean selecting, boolean searching, Trail trail) {
        // Order matters and is the thing that was wrong before: back undoes what the user
        // most recently did. Selection and search are both more recent than the folder they
        // are shown in, so leaving the folder first would lose the user's place.
        if (selecting) {
            return new Step(Action.CLEAR_SELECTION, null);
        }
        if (searching) {
            return new Step(Action.LEAVE_SEARCH, null);
        }
        String previous = trail.pop();
        if (previous != null) {
            return new Step(Action.LOAD, previous);
        }
        return new Step(Action.EXIT, null);
    }

    /** The folders back would visit, deepest first, without mutating anything. */
    static List<String> backPath(Trail trail) {
        Trail copy = new Trail();
        // Trail has no clone; walking a copy keeps this honest without adding API to it.
        for (String path : trail.snapshot()) {
            copy.push(path);
        }
        List<String> out = new ArrayList<>();
        copy.pop();
        while (copy.current() != null) {
            out.add(copy.current());
            if (copy.pop() == null) {
                break;
            }
        }
        return out;
    }
}
