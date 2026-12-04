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
        // Extension first: it is the only thing that separates an APK from a ZIP, a
        // Markdown file from text, or a photo from a video when the daemon calls both
        // "image". The preview tag is the fallback for extensions not listed here.
        switch (ext) {
            case "apk": case "aab": case "xapk": case "apks":
                return R.drawable.ic_doc_apk;
            case "zip": case "tar": case "gz": case "tgz": case "xz": case "txz":
            case "bz2": case "zst": case "7z": case "rar": case "jar": case "deb":
                return R.drawable.ic_doc_archive;
            case "pdf":
                return R.drawable.ic_doc_pdf;
            case "md": case "markdown": case "mdx":
                return R.drawable.ic_doc_markdown;
            case "png": case "jpg": case "jpeg": case "webp": case "gif": case "bmp":
            case "heic": case "heif": case "avif": case "svg": case "ico": case "tif": case "tiff":
                return R.drawable.ic_doc_image;
            // No "ts" here: TypeScript is far more common on a phone that has Termux than a
            // raw MPEG transport stream, and the app cannot tell them apart by name.
            case "mp4": case "mkv": case "webm": case "mov": case "avi": case "3gp":
            case "m4v": case "flv":
                return R.drawable.ic_doc_video;
            case "mp3": case "m4a": case "flac": case "ogg": case "wav": case "opus":
            case "aac": case "wma": case "m4b": case "mid":
                return R.drawable.ic_doc_audio;
            case "ttf": case "otf": case "woff": case "woff2": case "ttc":
                return R.drawable.ic_doc_font;
            case "db": case "sqlite": case "sqlite3": case "sql": case "db3":
                return R.drawable.ic_doc_sql;
            case "toml": case "yml": case "yaml": case "ini": case "conf": case "cfg":
            case "properties": case "env": case "plist":
                return R.drawable.ic_doc_config;
            case "csv": case "tsv": case "xls": case "xlsx": case "ods":
                return R.drawable.ic_doc_sheet;
            case "log": case "out": case "err":
                return R.drawable.ic_doc_log;
            case "pem": case "key": case "crt": case "cer": case "p12": case "pfx":
            case "gpg": case "asc":
                return R.drawable.ic_doc_key;
            case "epub": case "mobi": case "azw3": case "fb2":
                return R.drawable.ic_doc_ebook;
            case "ics": case "ical":
                return R.drawable.ic_doc_calendar;
            case "rs": case "py": case "js": case "ts": case "tsx": case "jsx": case "mjs":
            case "java": case "kt": case "kts": case "c": case "h": case "cpp": case "hpp":
            case "cc": case "go": case "rb": case "php": case "swift": case "cs": case "lua":
            case "pl": case "r": case "scala": case "dart": case "sh": case "bash":
            case "zsh": case "fish": case "ps1": case "bat": case "html": case "htm":
            case "css": case "scss": case "xml": case "vue": case "svelte":
                return R.drawable.ic_doc_code;
            case "txt": case "text": case "rst": case "org": case "nfo":
                return R.drawable.ic_doc_text;
            case "gitignore": case "gitattributes": case "gitmodules":
                return R.drawable.ic_doc_git;
            default:
                break;
        }
        switch (entry.preview == null ? "" : entry.preview) {
            case "markdown": return R.drawable.ic_doc_markdown;
            case "image": return R.drawable.ic_doc_image;
            case "video": return R.drawable.ic_doc_video;
            case "audio": return R.drawable.ic_doc_audio;
            case "code": return R.drawable.ic_doc_code;
            case "archive": return R.drawable.ic_doc_archive;
            case "pdf": return R.drawable.ic_doc_pdf;
            case "text": return R.drawable.ic_doc_text;
            default: return R.drawable.ic_doc_generic;
        }
    }

    /** A pinned folder's icon, keyed by the name the pin stores. */
    static int iconForPin(String icon) {
        switch (icon == null ? "" : icon) {
            case "star":
                return R.drawable.ic_pin;
            case "home":
                return R.drawable.ic_doc_home;
            case "image":
                return R.drawable.ic_doc_image;
            case "video":
                return R.drawable.ic_doc_video;
            case "audio":
                return R.drawable.ic_doc_audio;
            case "code":
                return R.drawable.ic_doc_code;
            case "document":
                return R.drawable.ic_doc_text;
            case "download":
                return R.drawable.ic_doc_download;
            case "storage":
                return R.drawable.ic_doc_storage;
            default:
                return R.drawable.ic_folder_blue;
        }
    }

    /** The sidebar's icons, keyed by the daemon's `icon` name. */
    static int iconForPlace(String name) {
        switch (name == null ? "" : name) {
            case "home":
                return R.drawable.ic_doc_home;
            case "folder":
                return R.drawable.ic_folder_blue;
            case "download":
                return R.drawable.ic_doc_download;
            case "storage":
                return R.drawable.ic_doc_storage;
            case "image":
                return R.drawable.ic_doc_image;
            case "video":
                return R.drawable.ic_doc_video;
            case "audio":
                return R.drawable.ic_doc_audio;
            case "document":
                return R.drawable.ic_doc_text;
            default:
                return R.drawable.ic_doc_generic;
        }
    }
}
