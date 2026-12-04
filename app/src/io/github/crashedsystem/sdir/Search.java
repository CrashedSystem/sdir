package io.github.crashedsystem.sdir;

/**
 * The rules behind the search bar, with no Android types.
 *
 * <p>Kept here rather than in the activity so they can be tested on the JVM: a debounce that
 * fires on every keystroke and a scope that only searches the current folder both look like
 * working code until someone uses them.
 */
final class Search {

    /** Keystrokes closer together than this collapse into one request. */
    static final long DEBOUNCE_MS = 250;

    private Search() {
    }

    /** The query as it will be sent: trimmed, because a trailing space matches nothing. */
    static String query(String raw) {
        return raw == null ? "" : raw.trim();
    }

    /** Whether a key press should start a search at all. */
    static boolean shouldQuery(String raw) {
        return !query(raw).isEmpty();
    }

    /**
     * The root to search from.
     *
     * <p>Searching only the folder on screen is a filter, not a search: "where did I put that
     * file" is rarely answered by the folder you happen to be standing in. So the scope is the
     * outermost tree that contains the folder - the Termux home for anything under it, shared
     * storage for anything under that.
     */
    static String scopeFor(String path) {
        if (path != null && path.startsWith("/storage/emulated/0")) {
            return "/storage/emulated/0";
        }
        return "~";
    }

    /** A human label for the scope, for the bar's trailing text. */
    static String scopeLabel(String path) {
        return "/storage/emulated/0".equals(scopeFor(path)) ? "저장소" : "홈";
    }

    /**
     * Debounce, as a small state machine rather than a Handler.
     *
     * <p>The activity drives it with the real clock; the test drives it with a fake one, which
     * is the only way to assert "five keystrokes produce one search" without sleeping.
     */
    static final class Debouncer {
        private final long window;
        private long lastTypeAt = -1;
        private String pending;
        private boolean fired;

        Debouncer(long windowMs) {
            this.window = windowMs;
        }

        /** Record a keystroke. Returns a query only if the window had already passed. */
        String type(String raw, long now) {
            if (fired && pending != null && !pending.equals(query(raw))) {
                // A new word after a completed search starts a new cycle.
                fired = false;
            }
            pending = query(raw);
            lastTypeAt = now;
            return null;
        }

        /**
         * The query that should run at `now`, or null.
         *
         * <p>Returns non-null exactly once per keystroke burst, which is what keeps one typed
         * word from being ten directory walks.
         */
        String dueAt(long now) {
            if (fired || pending == null || lastTypeAt < 0) {
                return null;
            }
            if (now - lastTypeAt < window) {
                return null;
            }
            fired = true;
            return pending;
        }
    }
}
