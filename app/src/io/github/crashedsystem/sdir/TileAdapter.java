package io.github.crashedsystem.sdir;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Tiles for the icon and gallery views.
 *
 * <p>One adapter for both: the difference is whether an image file shows its thumbnail or its
 * kind icon, which is one branch. Two adapters would be two places to fix a selection bug.
 *
 * <p>The icon view is what makes this look like a file manager rather than a list with
 * pictures: every kind gets its own colored glyph, so a folder of mixed files is readable at a
 * glance without reading a single name.
 */
final class TileAdapter extends BaseAdapter {

    private final List<Api.Entry> items = new ArrayList<>();
    private final List<String> selected = new ArrayList<>();
    private final boolean thumbnails;
    private Thumbs thumbs;

    TileAdapter(boolean thumbnails) {
        this.thumbnails = thumbnails;
    }

    void setThumbs(Thumbs thumbs) {
        this.thumbs = thumbs;
    }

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

    boolean isSelected(Api.Entry entry) {
        return selected.contains(entry.path);
    }

    void toggle(Api.Entry entry) {
        if (selected.contains(entry.path)) {
            selected.remove(entry.path);
        } else {
            selected.add(entry.path);
        }
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Object getItem(int position) {
        return get(position);
    }

    @Override
    public long getItemId(int position) {
        if (position < 0 || position >= items.size()) {
            return android.widget.AdapterView.INVALID_ROW_ID;
        }
        return items.get(position).path.hashCode();
    }

    @Override
    public View getView(int position, View convert, ViewGroup parent) {
        View tile = convert;
        if (tile == null) {
            tile = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.tile_entry, parent, false);
        }
        Api.Entry entry = items.get(position);

        ImageView image = tile.findViewById(R.id.tileImage);
        ImageView icon = tile.findViewById(R.id.tileIcon);
        TextView label = tile.findViewById(R.id.tileName);
        View frame = tile.findViewById(R.id.tileFrame);

        label.setText(entry.name);
        label.setAlpha(entry.hidden ? 0.55f : 1f);
        frame.setSelected(isSelected(entry));

        boolean showThumb = thumbnails && "image".equals(entry.preview) && !entry.isDir();
        if (showThumb) {
            icon.setVisibility(View.GONE);
            image.setVisibility(View.VISIBLE);
            image.setImageDrawable(null);
            image.setTag(entry.path);
            if (thumbs != null) {
                android.graphics.Bitmap cached = thumbs.cached(entry.path);
                if (cached != null) {
                    image.setImageBitmap(cached);
                } else {
                    int px = (int) (140 * tile.getResources().getDisplayMetrics().density);
                    thumbs.load(entry.path, px, (path, bitmap) -> {
                        // The tile may have been recycled for another file while the bitmap
                        // was loading, so compare before drawing.
                        if (entry.path.equals(image.getTag())) {
                            image.setImageBitmap(bitmap);
                        }
                    });
                }
            }
        } else {
            image.setVisibility(View.GONE);
            image.setImageDrawable(null);
            icon.setVisibility(View.VISIBLE);
            icon.setImageResource(Kinds.iconFor(entry));
        }
        tile.setContentDescription(entry.name);
        return tile;
    }
}
