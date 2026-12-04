package io.github.crashedsystem.sickdir;

import java.util.ArrayList;
import java.util.List;

/**
 * The folders visited, so back walks the way the user came.
 *
 * <p>The previous version kept only the parent of the current folder, which is a different
 * thing: after jumping to a root, or after a search, the parent says where you are, not where
 * you were. Walking back then went somewhere the user had never been.
 *
 * <p>Bounded to {@link #LIMIT} entries: a long session of tapping into folders should not grow
 * without limit, and nobody walks back more than fifty folders.
 */
final class Trail {

    static final int LIMIT = 50;

    private final List<String> stack = new ArrayList<>();

    /** Record a folder the user just entered. Never records the same path twice in a row. */
    void push(String path) {
        if (path == null || path.isEmpty()) {
            return;
        }
        if (!stack.isEmpty() && stack.get(stack.size() - 1).equals(path)) {
            return;
        }
        stack.add(path);
        if (stack.size() > LIMIT) {
            stack.remove(0);
        }
    }

    /**
     * Replace the top of the stack, for the case where the daemon answered with a canonical
     * path that differs from the one requested (`~` vs the absolute home).
     */
    void replaceTop(String path) {
        if (path == null || path.isEmpty()) {
            return;
        }
        if (stack.isEmpty()) {
            stack.add(path);
        } else {
            stack.set(stack.size() - 1, path);
        }
    }

    /** Drop the top and return the folder beneath it, or null when there is nothing to go back to. */
    String pop() {
        if (stack.size() <= 1) {
            return null;
        }
        stack.remove(stack.size() - 1);
        return stack.get(stack.size() - 1);
    }

    /** Drop everything deeper than `path`, so back does not walk through a branch that was left. */
    void truncateTo(String path) {
        int at = stack.lastIndexOf(path);
        if (at < 0) {
            return;
        }
        while (stack.size() > at + 1) {
            stack.remove(stack.size() - 1);
        }
    }

    String current() {
        return stack.isEmpty() ? null : stack.get(stack.size() - 1);
    }

    /** True when back has somewhere to go inside the app. */
    boolean canGoBack() {
        return stack.size() > 1;
    }

    int size() {
        return stack.size();
    }

    /** The path below the top, peeking without removing. Used by tests and by the header. */
    String below() {
        return stack.size() < 2 ? null : stack.get(stack.size() - 2);
    }

    void clear() {
        stack.clear();
    }

    /** A copy of the paths, oldest first. For tests and for anything that must not mutate. */
    List<String> snapshot() {
        return new ArrayList<>(stack);
    }
}
