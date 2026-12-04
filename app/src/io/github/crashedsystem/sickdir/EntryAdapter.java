package io.github.crashedsystem.sickdir;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Rows for the folder listing.
 *
 * <p>Selection is by path rather than by position: a refresh rebuilds the backing list, and a
 * position-based selection would then silently point at a different file. Multi-select is
 * only entered from a long press, so a plain tap never has to be undone.
 */
final class EntryAdapter extends BaseAdapter {

    private final List<Api.Entry> items = new ArrayList<>();
    private final List<String> selected = new ArrayList<>();

    void setItems(List<Api.Entry> entries) {
        items.clear();
        if (entries != null) {
            items.addAll(entries);
        }
        // Drop selections whose file is no longer listed; keeping them would arm a delete
        // against something the user can no longer see.
        selected.removeIf(path -> {
            for (Api.Entry e : items) {
                if (e.path.equals(path)) {
                    return false;
                }
            }
            return true;
        });
        notifyDataSetChanged();
    }

    List<Api.Entry> items() {
        return items;
    }

    Api.Entry get(int position) {
        return items.get(position);
    }

    boolean isSelecting() {
        return !selected.isEmpty();
    }

    int selectedCount() {
        return selected.size();
    }

    List<String> selectedPaths() {
        return new ArrayList<>(selected);
    }

    void clearSelection() {
        if (selected.isEmpty()) {
            return;
        }
        selected.clear();
        notifyDataSetChanged();
    }

    void toggle(Api.Entry entry) {
        if (selected.contains(entry.path)) {
            selected.remove(entry.path);
        } else {
            selected.add(entry.path);
        }
        notifyDataSetChanged();
    }

    void selectOnly(Api.Entry entry) {
        selected.clear();
        selected.add(entry.path);
        notifyDataSetChanged();
    }

    boolean isSelected(Api.Entry entry) {
        return selected.contains(entry.path);
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Object getItem(int position) {
        if (position < 0 || position >= items.size()) {
            return null;
        }
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        // AbsListView asks for an id before it has checked the count, so a position past the
        // end is a normal call rather than a caller error. Returning NO_ID keeps that from
        // turning into a crash on an empty folder.
        if (position < 0 || position >= items.size()) {
            return android.widget.AdapterView.INVALID_ROW_ID;
        }
        return items.get(position).path.hashCode();
    }

    @Override
    public View getView(int position, View convert, ViewGroup parent) {
        View row = convert;
        if (row == null) {
            row = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.row_entry, parent, false);
        }
        Api.Entry entry = items.get(position);

        TextView badge = row.findViewById(R.id.badge);
        TextView name = row.findViewById(R.id.name);
        TextView meta = row.findViewById(R.id.meta);
        TextView chevron = row.findViewById(R.id.chevron);

        String badgeText = Fmt.badge(entry);
        badge.setText(badgeText.isEmpty() ? "▸" : badgeText);
        badge.setTextColor(row.getContext().getColor(
                entry.isDir() ? R.color.dir : badgeColor(entry.preview)));

        name.setText(entry.name);
        // A hidden file stays dim even when shown, so it does not read as a normal entry.
        name.setAlpha(entry.hidden ? 0.55f : 1f);

        String detail = Fmt.subtitle(entry);
        if (entry.isDir() && entry.mtimeText != null && !entry.mtimeText.isEmpty()) {
            meta.setText(detail.equals("폴더") ? entry.mtimeText : detail + " · " + entry.mtimeText);
        } else {
            meta.setText(detail + (entry.mtimeText.isEmpty() ? "" : " · " + entry.mtimeText));
        }

        chevron.setText(entry.isDir() ? "›" : "");
        chevron.setTextColor(row.getContext().getColor(R.color.fg_faint));

        row.setBackgroundResource(isSelected(entry) ? R.drawable.row_bg : R.drawable.row_bg);
        row.setActivated(isSelected(entry));
        row.setContentDescription(entry.name + ", " + (entry.isDir() ? "폴더" : detail));
        return row;
    }

    private static int badgeColor(String preview) {
        switch (preview == null ? "" : preview) {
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

    /** Lowercased name for the search filter, computed once per item rather than per keystroke. */
    static String fold(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
