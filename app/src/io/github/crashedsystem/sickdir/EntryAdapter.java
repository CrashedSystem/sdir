package io.github.crashedsystem.sickdir;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Rows for the folder listing.
 *
 * <p>Finder's list: an icon, the name, and the size/date pushed to the right edge as one
 * column. Stacking metadata under the name is what a settings screen does; this is a file list,
 * and the eye should be able to run down the names without reading numbers.
 *
 * <p>Selection is by path rather than position, because a refresh rebuilds the list and a
 * position-based selection would then point at a different file.
 */
final class EntryAdapter extends BaseAdapter {

    private final List<Api.Entry> items = new ArrayList<>();
    private final List<String> selected = new ArrayList<>();

    void setItems(List<Api.Entry> entries) {
        items.clear();
        if (entries != null) {
            items.addAll(entries);
        }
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
        if (position < 0 || position >= items.size()) {
            return null;
        }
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
        // AbsListView asks for an id before checking the count, so a position past the end is a
        // normal call rather than a caller error; returning NO_ID avoids a crash on an empty
        // folder.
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

        ImageView icon = row.findViewById(R.id.icon);
        TextView name = row.findViewById(R.id.name);
        TextView meta = row.findViewById(R.id.meta);
        ImageView chevron = row.findViewById(R.id.chevron);

        icon.setImageResource(Kinds.iconFor(entry));
        // No tint: each glyph carries its own colors, and tinting them is what made ten kinds
        // of file look like ten copies of the same blue folder.

        name.setText(entry.name);
        name.setAlpha(entry.hidden ? 0.55f : 1f);

        // Size for files, another folder's date for directories: a folder has no size worth
        // showing without walking it, and the date is what tells two similar folders apart.
        meta.setText(entry.isDir() ? "" : Fmt.size(entry.size));
        chevron.setVisibility(entry.isDir() ? View.VISIBLE : View.INVISIBLE);

        row.setActivated(isSelected(entry));
        row.setContentDescription(entry.name + ", " + (entry.isDir() ? "폴더" : Fmt.size(entry.size)));
        return row;
    }
}
