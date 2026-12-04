package io.github.crashedsystem.sdir;

/**
 * The one piece of {@link Fmt} that has no Android dependency.
 *
 * <p>`Fmt.baseName` is used by the tab strip, which is tested on the JVM, but `Fmt` as a whole
 * cannot be: its signatures mention `Api.Entry`, which drags in the HTTP client and org.json.
 * Splitting the pure function out is cheaper than compiling the world for a test.
 */
final class FmtBase {

    private FmtBase() {
    }

    static String baseName(String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        int cut = path.lastIndexOf('/');
        return cut >= 0 && cut < path.length() - 1 ? path.substring(cut + 1) : path;
    }
}
