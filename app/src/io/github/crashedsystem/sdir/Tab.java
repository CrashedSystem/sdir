package io.github.crashedsystem.sdir;

import java.util.ArrayList;
import java.util.List;

/**
 * One browser tab: a folder, where it came from, and what is selected there.
 *
 * <p>Tabs matter for the same reason they matter in a browser: comparing two folders is a
 * thing people do, and "go back and forth between these two" is miserable without them. Each
 * tab carries its own back history, because pressing back in one tab must not walk the other.
 *
 * <p>Selection lives here too. Switching away and back should not silently lose the files the
 * user had ticked; that is the bug that makes people stop using multi-select.
 */
final class Tab {

    private static long nextId = 1;

    final long id;
    String path;
    final Trail trail = new Trail();
    /** Paths selected in this tab. Empty means nothing selected. */
    final List<String> selected = new ArrayList<>();
    /** Where the list was scrolled to, so returning to a tab does not jump to the top. */
    int scrollY;
    /** ViewMode's name, as a string: Tab must compile without Android, and ViewMode needs R. */
    String viewMode;

    Tab(String path, String viewMode) {
        this.id = nextId++;
        this.path = path;
        this.viewMode = viewMode;
        this.trail.push(path);
    }


    /** The label on the tab strip: the folder's own name, or the app's name at the root. */
    String label() {
        String name = FmtBase.baseName(path);
        if (name.isEmpty() || "/".equals(name)) {
            return "sdir";
        }
        // A Termux path's last segment is what identifies it; a long one is clipped by the view.
        return name;
    }

    void clearSelection() {
        selected.clear();
    }

    boolean isSelected(String path) {
        return selected.contains(path);
    }

    void toggle(String path) {
        if (!selected.remove(path)) {
            selected.add(path);
        }
    }

    void selectAll(List<String> paths) {
        selected.clear();
        selected.addAll(paths);
    }

    /**
     * Drop selected paths that are no longer in the folder.
     *
     * <p>Called after every listing: a selection pointing at a file that was deleted elsewhere
     * would arm a delete against something invisible.
     */
    void pruneSelection(java.util.function.Predicate<String> present) {
        selected.removeIf(path -> !present.test(path));
    }
}
