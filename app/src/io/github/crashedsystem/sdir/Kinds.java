package io.github.crashedsystem.sdir;

/**
 * Maps a file to its colored glyph.
 *
 * <p>The daemon decides the kind (`preview` on every entry); this picks the picture. Keeping
 * the mapping here rather than in an adapter means the list and both tile views cannot disagree
 * about what a file looks like - which is what happened when the list had a text badge and the
 * grid had an icon.
 *
 * <p>Every icon carries its own colors. A single accent tint applied to all of them is what
 * made the last version unreadable: ten kinds of file all drew the same blue folder.
 */
final class Kinds {

    private Kinds() {
    }

    static int iconFor(Api.Entry entry) {
        if (entry.isDir()) {
            return R.drawable.ic_folder_blue;
        }
        String ext = entry.ext == null ? "" : entry.ext;
        // Extension first, preview second: `.apk` and `.zip` are both "archive" to the daemon
        // but only one of them installs, and that is the distinction a user cares about.
        switch (ext) {
            case "apk":
                return R.drawable.ic_file_apk;
            case "zip":
            case "tar":
            case "gz":
            case "xz":
            case "zst":
            case "7z":
            case "jar":
                return R.drawable.ic_file_archive;
            case "pdf":
                return R.drawable.ic_file_pdf;
            case "png":
            case "jpg":
            case "jpeg":
            case "webp":
            case "gif":
            case "bmp":
            case "heic":
            case "avif":
            case "svg":
                return R.drawable.ic_file_image;
            case "mp4":
            case "mkv":
            case "webm":
            case "mov":
            case "avi":
            case "3gp":
                return R.drawable.ic_file_video;
            case "mp3":
            case "m4a":
            case "flac":
            case "ogg":
            case "wav":
            case "opus":
            case "aac":
                return R.drawable.ic_file_audio;
            case "rs":
            case "py":
            case "js":
            case "ts":
            case "tsx":
            case "jsx":
            case "java":
            case "kt":
            case "c":
            case "h":
            case "cpp":
            case "go":
            case "sh":
            case "bash":
            case "json":
            case "xml":
            case "html":
            case "css":
            case "sql":
            case "toml":
            case "yml":
            case "yaml":
                return R.drawable.ic_file_code;
            case "md":
            case "markdown":
                return R.drawable.ic_file_markdown;
            case "txt":
            case "log":
            case "conf":
            case "ini":
            case "env":
                return R.drawable.ic_file_text;
            default:
                break;
        }
        switch (entry.preview == null ? "" : entry.preview) {
            case "image":
                return R.drawable.ic_file_image;
            case "video":
                return R.drawable.ic_file_video;
            case "audio":
                return R.drawable.ic_file_audio;
            case "code":
                return R.drawable.ic_file_code;
            case "archive":
                return R.drawable.ic_file_archive;
            case "pdf":
                return R.drawable.ic_file_pdf;
            case "markdown":
                return R.drawable.ic_file_markdown;
            case "text":
                return R.drawable.ic_file_text;
            default:
                return R.drawable.ic_file_generic;
        }
    }

    /** A pinned folder's icon, keyed by the name the pin stores. */
    static int iconForPin(String icon) {
        switch (icon == null ? "" : icon) {
            case "star":
                return R.drawable.ic_pin;
            case "home":
                return R.drawable.ic_place_home;
            case "image":
                return R.drawable.ic_place_image;
            case "video":
                return R.drawable.ic_place_video;
            case "audio":
                return R.drawable.ic_place_audio;
            case "code":
                return R.drawable.ic_file_code;
            case "document":
                return R.drawable.ic_place_document;
            case "download":
                return R.drawable.ic_place_download;
            case "storage":
                return R.drawable.ic_place_storage;
            default:
                return R.drawable.ic_folder_blue;
        }
    }

    /** The sidebar's icons, keyed by the daemon's `icon` name. */
    static int iconForPlace(String name) {
        switch (name == null ? "" : name) {
            case "home":
                return R.drawable.ic_place_home;
            case "folder":
                return R.drawable.ic_folder_blue;
            case "download":
                return R.drawable.ic_place_download;
            case "storage":
                return R.drawable.ic_place_storage;
            case "image":
                return R.drawable.ic_place_image;
            case "video":
                return R.drawable.ic_place_video;
            case "audio":
                return R.drawable.ic_place_audio;
            case "document":
                return R.drawable.ic_place_document;
            default:
                return R.drawable.ic_file_generic;
        }
    }
}
