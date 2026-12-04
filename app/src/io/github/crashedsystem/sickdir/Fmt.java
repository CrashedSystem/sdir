package io.github.crashedsystem.sickdir;

import java.util.Locale;

/** Display formatting. Kept apart from the views so the tests can call it directly. */
final class Fmt {

    private Fmt() {
    }

    /** 1536 -> "1.5 KB". Uses 1024 and one decimal, which is what a file manager should show. */
    static String size(long bytes) {
        if (bytes < 0) {
            return "";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double value = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        if (value >= 100) {
            return String.format(Locale.US, "%.0f %s", value, units[unit]);
        }
        return String.format(Locale.US, "%.1f %s", value, units[unit]);
    }

    /** Folder row subtitle: item counts rather than a size, since a folder's size is a walk. */
    static String count(int dirs, int files) {
        if (dirs == 0 && files == 0) {
            return "비어 있음";
        }
        StringBuilder sb = new StringBuilder();
        if (dirs > 0) {
            sb.append(dirs).append("개 폴더");
        }
        if (files > 0) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(files).append("개 파일");
        }
        return sb.toString();
    }

    /** The row's second line: size and date, or a symlink's target. */
    static String subtitle(Api.Entry entry) {
        if (entry.isDir()) {
            return entry.symlink && entry.target != null ? "→ " + entry.target : "폴더";
        }
        String size = size(entry.size);
        if (entry.symlink && entry.target != null) {
            return size + " · → " + entry.target;
        }
        return size;
    }

    /**
     * A label for the icon badge. Extension for files, a folder glyph for directories.
     * Uppercased and clipped so a 9-character extension cannot push the row's text.
     */
    static String badge(Api.Entry entry) {
        if (entry.isDir()) {
            return "";
        }
        String ext = entry.ext == null ? "" : entry.ext.toUpperCase(Locale.US);
        if (ext.length() > 4) {
            ext = ext.substring(0, 4);
        }
        return ext;
    }

    /** Shortens a path from the middle for the top bar: /data/…/home/projects. */
    static String shortPath(String path, int max) {
        if (path == null) {
            return "";
        }
        if (path.length() <= max) {
            return path;
        }
        int keep = Math.max(4, (max - 1) / 2);
        return path.substring(0, keep) + "…" + path.substring(path.length() - keep);
    }

    /** Last path segment, for a dialog title. */
    static String baseName(String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        int cut = path.lastIndexOf('/');
        return cut >= 0 && cut < path.length() - 1 ? path.substring(cut + 1) : path;
    }
}
