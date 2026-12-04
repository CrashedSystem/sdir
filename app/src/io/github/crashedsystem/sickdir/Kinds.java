package io.github.crashedsystem.sickdir;

/**
 * Maps a file kind to the glyph shown beside it.
 *
 * <p>The daemon already decides the kind (`preview` on every entry); this only picks a picture
 * for it. Keeping the mapping here rather than in the row adapter means the grid and the list
 * cannot disagree about what a file looks like.
 */
final class Kinds {

    private Kinds() {
    }

    /** One of the ic_kind_* drawables, chosen by the daemon's preview tag. */
    static int iconFor(Api.Entry entry) {
        if (entry.isDir()) {
            return R.drawable.ic_kind_folder;
        }
        switch (entry.preview == null ? "" : entry.preview) {
            case "image":
                return R.drawable.ic_kind_image;
            case "video":
                return R.drawable.ic_kind_video;
            case "audio":
                return R.drawable.ic_kind_audio;
            case "code":
                return R.drawable.ic_kind_code;
            case "archive":
                return R.drawable.ic_kind_archive;
            case "pdf":
                return R.drawable.ic_kind_pdf;
            case "text":
                return R.drawable.ic_kind_document;
            default:
                return R.drawable.ic_kind_file;
        }
    }

    /** The sidebar's icons, keyed by the daemon's `icon` name. */
    static int iconForPlace(String name) {
        switch (name == null ? "" : name) {
            case "home":
                return R.drawable.ic_kind_home;
            case "folder":
                return R.drawable.ic_kind_folder;
            case "download":
                return R.drawable.ic_kind_download;
            case "storage":
                return R.drawable.ic_kind_storage;
            case "image":
                return R.drawable.ic_kind_image;
            case "video":
                return R.drawable.ic_kind_video;
            case "audio":
                return R.drawable.ic_kind_audio;
            case "document":
                return R.drawable.ic_kind_document;
            default:
                return R.drawable.ic_kind_file;
        }
    }

    /** Tint for a kind, so a folder of mixed files is scannable without reading names. */
    static int tintFor(Api.Entry entry) {
        if (entry.isDir()) {
            return R.color.dir;
        }
        switch (entry.preview == null ? "" : entry.preview) {
            case "image":
                return R.color.image_tint;
            case "video":
                return R.color.video_tint;
            case "audio":
                return R.color.audio_tint;
            case "code":
                return R.color.code_tint;
            case "archive":
                return R.color.archive_tint;
            case "pdf":
                return R.color.pdf_tint;
            default:
                return R.color.fg_dim;
        }
    }
}
