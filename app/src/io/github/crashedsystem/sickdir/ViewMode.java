package io.github.crashedsystem.sickdir;

/**
 * Which of the three views the content is in.
 *
 * <p>Finder has four (icon, list, column, gallery) and the phone needs three: a compact list
 * for many names, a big-icon grid for pictures, and a medium list with a large icon that is
 * what people actually mean by "the Finder look". Storing it as an enum rather than a boolean
 * is what makes adding the fourth later a compiler error instead of a silent default.
 */
enum ViewMode {
    /** Icon, name, size in a column. The most rows per screen. */
    LIST("목록", R.drawable.ic_view_list),
    /** Large color icon, name below it, three across. The Finder look. */
    ICONS("아이콘", R.drawable.ic_view_grid),
    /** Thumbnail where there is one, three across. For folders of photos. */
    THUMBS("사진", R.drawable.ic_view_gallery);

    final String label;
    final int icon;

    ViewMode(String label, int icon) {
        this.label = label;
        this.icon = icon;
    }

    ViewMode next() {
        switch (this) {
            case LIST: return ICONS;
            case ICONS: return THUMBS;
            default: return LIST;
        }
    }

    static ViewMode fromName(String name) {
        if (name != null) {
            for (ViewMode mode : values()) {
                if (mode.name().equals(name)) {
                    return mode;
                }
            }
        }
        return LIST;
    }
}
