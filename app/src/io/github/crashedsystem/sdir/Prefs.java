package io.github.crashedsystem.sdir;

import android.content.Context;
import android.content.SharedPreferences;

/** Persisted settings. Small enough that SharedPreferences is the right store. */
final class Prefs {

    private static final String FILE = "sdir";

    private static final String KEY_PORT = "port";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_SORT = "sort";
    private static final String KEY_HIDDEN = "hidden";
    private static final String KEY_LAST_PATH = "last_path";
    private static final String KEY_START = "start_mode";
    private static final String KEY_INDENT = "indent";
    private static final String KEY_FONT = "editor_font_size";
    private static final String KEY_GUTTER = "editor_gutter";
    private static final String KEY_WRAP = "editor_wrap";
    private static final String KEY_FULL_PATH = "full_path";
    private static final String KEY_VIEW = "view_mode";
    private static final String KEY_INTRO_DONE = "intro_done";

    private final SharedPreferences prefs;

    Prefs(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    int port() {
        return prefs.getInt(KEY_PORT, Api.DEFAULT_PORT);
    }

    void port(int value) {
        prefs.edit().putInt(KEY_PORT, value).apply();
    }

    String token() {
        return prefs.getString(KEY_TOKEN, "");
    }

    void token(String value) {
        prefs.edit().putString(KEY_TOKEN, value == null ? "" : value).apply();
    }

    boolean hasToken() {
        return !token().isEmpty();
    }

    String sort() {
        return prefs.getString(KEY_SORT, "name");
    }

    void sort(String value) {
        prefs.edit().putString(KEY_SORT, value).apply();
    }

    boolean hidden() {
        return prefs.getBoolean(KEY_HIDDEN, false);
    }

    void hidden(boolean value) {
        prefs.edit().putBoolean(KEY_HIDDEN, value).apply();
    }

    String lastPath() {
        return prefs.getString(KEY_LAST_PATH, "~");
    }

    void lastPath(String value) {
        prefs.edit().putString(KEY_LAST_PATH, value).apply();
    }

    /**
     * Where the app opens.
     *
     * <p>Not "where I was last": reopening a file manager in whatever folder you happened to
     * leave it is surprising, and the one time it matters - coming back to a project - is
     * covered by the `sdir` command, which passes a path explicitly. The default is the Termux
     * home, because that is the tree this app exists for; the internal storage is one tap away
     * in the drawer.
     */
    enum StartMode {
        /** Termux's home directory. The default. */
        HOME("Termux 홈"),
        /** Last folder visited. */
        LAST("마지막 폴더"),
        /** Shared storage. */
        SHARED("내부 저장소");

        final String label;

        StartMode(String label) {
            this.label = label;
        }

        static StartMode fromName(String name) {
            if (name != null) {
                for (StartMode mode : values()) {
                    if (mode.name().equals(name)) {
                        return mode;
                    }
                }
            }
            return HOME;
        }
    }

    StartMode startMode() {
        return StartMode.fromName(prefs.getString(KEY_START, null));
    }

    void startMode(StartMode mode) {
        prefs.edit().putString(KEY_START, (mode == null ? StartMode.HOME : mode).name()).apply();
    }

    /** Tab width and character, as chosen in the editor. Defaults to a tab character. */
    Edit.Indent indent() {
        return Edit.Indent.fromName(prefs.getString(KEY_INDENT, null));
    }

    void indent(Edit.Indent value) {
        prefs.edit().putString(KEY_INDENT, (value == null ? Edit.Indent.TAB : value).name()).apply();
    }

    /**
     * Editor text size in sp.
     *
     * <p>The range runs from 4 to 28 because both ends are real: 4sp fits about 120 columns of
     * monospace on a phone, which is what a fixed-width table or an ASCII diagram needs, and
     * 28sp is a reading size for someone who does not want to zoom the whole screen. Clamping to
     * a "reasonable" middle — 9 to 24 — is a limit with no argument behind it.
     */
    /**
     * Editor text size in sp.
     *
     * <p>The range is 4 to 28 and the floor is not raised. 4sp fits about 120 monospace columns
     * on a phone, which is what a fixed-width table or an ASCII diagram needs; someone who set
     * it and left it there meant it. Clamping to a "readable" minimum is the same mistake as
     * any other limit invented without being asked for.
     */
    int editorFontSize() {
        return Math.max(MIN_FONT_SP, prefs.getInt(KEY_FONT, 13));
    }

    void editorFontSize(int sp) {
        prefs.edit().putInt(KEY_FONT, Math.max(MIN_FONT_SP, Math.min(MAX_FONT_SP, sp))).apply();
    }

    static final int MIN_FONT_SP = 4;
    static final int MAX_FONT_SP = 28;

    /**
     * Whether the title bar shows the whole path instead of just the folder name.
     *
     * <p>Off by default. The breadcrumb already carries the path, and a 78-character Termux path
     * in a 20sp title leaves room for nothing else. When someone is working in two folders with
     * the same name, the full path is the only thing that tells them apart - so it is a switch.
     */
    boolean fullPath() {
        return prefs.getBoolean(KEY_FULL_PATH, false);
    }

    void fullPath(boolean value) {
        prefs.edit().putBoolean(KEY_FULL_PATH, value).apply();
    }

    /** Whether the editor shows a line-number gutter. Off by default: it costs width. */
    boolean showLineNumbers() {
        return prefs.getBoolean(KEY_GUTTER, false);
    }

    void showLineNumbers(boolean value) {
        prefs.edit().putBoolean(KEY_GUTTER, value).apply();
    }

    /** Whether the editor wraps long lines instead of scrolling them. Off by default. */
    boolean wrapLines() {
        return prefs.getBoolean(KEY_WRAP, false);
    }

    void wrapLines(boolean value) {
        prefs.edit().putBoolean(KEY_WRAP, value).apply();
    }

    /** LIST, ICONS, or THUMBS. Stored by name so reordering the enum cannot change settings. */
    ViewMode viewMode() {
        return ViewMode.fromName(prefs.getString(KEY_VIEW, null));
    }

    void viewMode(ViewMode mode) {
        prefs.edit().putString(KEY_VIEW, mode == null ? ViewMode.LIST.name() : mode.name()).apply();
    }

    boolean introDone() {
        return prefs.getBoolean(KEY_INTRO_DONE, false);
    }

    void introDone(boolean value) {
        prefs.edit().putBoolean(KEY_INTRO_DONE, value).apply();
    }
}
