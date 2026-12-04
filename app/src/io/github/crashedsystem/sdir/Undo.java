package io.github.crashedsystem.sdir;

import java.util.ArrayList;
import java.util.List;

/**
 * Undo history for the editor.
 *
 * <p>Android's EditText has no undo. `UndoManager` in the framework only covers TextView's own
 * cut/copy API, not typing, and androidx is not available here. So this records the whole text
 * at edit boundaries rather than character deltas: a phone file is small, and a text snapshot
 * has no way to get out of sync with what is on screen, which is the failure that makes undo
 * untrustworthy in the editors people stop using.
 *
 * <p>Snapshots coalesce: typing a word is one undo step, not one per letter. The rule is a
 * pause of {@link #COALESCE_MS} or a change of kind (a newline, a deletion).
 */
final class Undo {

    /** Edits closer together than this become one step. */
    static final long COALESCE_MS = 900;
    /** Beyond this the oldest steps are dropped; a phone does not need more. */
    static final int LIMIT = 100;

    private static final class Step {
        final String text;
        final int selection;

        Step(String text, int selection) {
            this.text = text;
            this.selection = selection;
        }
    }

    private final List<Step> past = new ArrayList<>();
    private final List<Step> future = new ArrayList<>();
    private long lastPushAt = -1;
    private String lastKind = "";
    private int restoreSelection = -1;

    /** Record the state before a change. `kind` groups edits: "type", "newline", "delete". */
    void record(String before, int selection, long now, String kind) {
        boolean coalesce = now - lastPushAt < COALESCE_MS
                && kind.equals(lastKind)
                && !past.isEmpty();
        lastPushAt = now;
        lastKind = kind;
        if (coalesce) {
            // The previous snapshot already represents the start of this burst.
            return;
        }
        past.add(new Step(before, selection));
        if (past.size() > LIMIT) {
            past.remove(0);
        }
        future.clear();
    }

    boolean canUndo() {
        return !past.isEmpty();
    }

    boolean canRedo() {
        return !future.isEmpty();
    }

    /**
     * Step back. `current` is pushed onto the redo stack.
     *
     * @return the text to show, or null when there is nothing to undo
     */
    Step undo(String current, int selection) {
        if (past.isEmpty()) {
            return null;
        }
        future.add(new Step(current, selection));
        Step step = past.remove(past.size() - 1);
        lastPushAt = -1;
        return step;
    }

    Step redo(String current, int selection) {
        if (future.isEmpty()) {
            return null;
        }
        past.add(new Step(current, selection));
        Step step = future.remove(future.size() - 1);
        lastPushAt = -1;
        return step;
    }

    /**
     * Clear the history, for when the document changes wholesale (the file was reloaded).
     */
    void reset() {
        past.clear();
        future.clear();
        lastPushAt = -1;
        lastKind = "";
    }

    /** Exposed for the field the activity needs after an undo or redo. */
    int pendingSelection() {
        return restoreSelection;
    }

    int size() {
        return past.size();
    }

    int redoSize() {
        return future.size();
    }

    /** A read-only step, so the activity does not need to know the private type. */
    static final class Result {
        final String text;
        final int selection;

        Result(String text, int selection) {
            this.text = text;
            this.selection = selection;
        }
    }

    /** Undo, returning a value the activity can apply without touching Step. */
    Result undoResult(String current, int selection) {
        Step step = undo(current, selection);
        return step == null ? null : new Result(step.text, step.selection);
    }

    Result redoResult(String current, int selection) {
        Step step = redo(current, selection);
        return step == null ? null : new Result(step.text, step.selection);
    }
}
