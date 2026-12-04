package io.github.crashedsystem.sdir;

import java.util.ArrayList;
import java.util.List;

/**
 * The clipboard: files picked up, waiting for a folder to be pasted into.
 *
 * <p>This is the standard file-manager model, and the one the user asked for: select items,
 * press "잘라내기" or "복사", navigate wherever, press "붙여넣기". The previous version had a
 * "이동" dialog that made you browse to the destination before you could move anything, which
 * is the same operation with an extra decision in the middle.
 *
 * <p>Cut items are not removed on cut. Removing at cut time would mean a mis-tap loses files
 * before they have gone anywhere; the move happens at paste, and cancelling leaves everything
 * where it was. That is why cut and copy share this one object and differ by a flag.
 *
 * <p>Kept in the daemon's process? No - it is per-app state, and a clipboard that survives a
 * restart would be a clipboard the user cannot see and did not ask for.
 */
final class Clipboard {

    enum Mode {
        NONE, COPY, CUT
    }

    private Mode mode = Mode.NONE;
    private final List<String> paths = new ArrayList<>();

    Mode mode() {
        return mode;
    }

    /** True when there is something to paste. */
    boolean has() {
        return mode != Mode.NONE && !paths.isEmpty();
    }

    int count() {
        return paths.size();
    }

    List<String> paths() {
        return new ArrayList<>(paths);
    }

    /** True when every item was cut, which is what decides whether the source is removed after. */
    boolean isCut() {
        return mode == Mode.CUT;
    }

    void set(Mode mode, List<String> paths) {
        this.mode = mode;
        this.paths.clear();
        if (paths != null) {
            this.paths.addAll(paths);
        }
    }

    void clear() {
        mode = Mode.NONE;
        paths.clear();
    }

    /**
     * Drop any item that no longer exists, and clear the clipboard when nothing is left.
     *
     * <p>Called after a paste and after a delete, so a clipboard cannot go stale and paste
     * files the user has already removed.
     */
    void prune(java.util.function.Predicate<String> exists) {
        paths.removeIf(path -> !exists.test(path));
        if (paths.isEmpty()) {
            mode = Mode.NONE;
        }
    }

    /** A label for the toolbar, e.g. "3개 붙여넣기". */
    String pasteLabel() {
        if (!has()) {
            return "붙여넣기";
        }
        return count() + "개 붙여넣기";
    }
}
