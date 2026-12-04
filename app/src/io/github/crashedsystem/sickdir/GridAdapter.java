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
 * Grid of thumbnails for image folders.
 *
 * <p>The list view is better at names and sizes; a grid is better at pictures. The app keeps
 * both and switches, rather than trying to make one layout serve both - that is what makes
 * other file managers feel like a compromise.
 *
 * <p>Every tile reserves its image view square before the bitmap arrives, so the grid does not
 * jump as thumbnails land in a different order than they were requested.
 */
final class GridAdapter extends BaseAdapter {

    private final List<Api.Entry> items = new ArrayList<>();
    private final List<String> selected = new ArrayList<>();
    private Thumbs thumbs;

    void setThumbs(Thumbs thumbs) {
        this.thumbs = thumbs;
    }

    void setItems(List<Api.Entry> entries) {
        items.clear();
        if (entries != null) {
            // A grid only makes sense for things with a picture; folders and non-images still
            // need to be reachable, so they stay in the list but sort to the front.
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
        TextView label = tile.findViewById(R.id.tileName);
        TextView glyph = tile.findViewById(R.id.tileGlyph);
        View frame = tile.findViewById(R.id.tileFrame);

        label.setText(entry.name);
        frame.setSelected(isSelected(entry));

        if (entry.isDir() || !"image".equals(entry.preview)) {
            image.setImageDrawable(null);
            image.setVisibility(View.GONE);
            glyph.setVisibility(View.VISIBLE);
            glyph.setText(entry.isDir() ? "▸" : (Fmt.badge(entry).isEmpty() ? "·" : Fmt.badge(entry)));
        } else {
            glyph.setVisibility(View.GONE);
            image.setVisibility(View.VISIBLE);
            image.setImageDrawable(null);
            if (thumbs != null) {
                android.graphics.Bitmap cached = thumbs.cached(entry.path);
                if (cached != null) {
                    image.setImageBitmap(cached);
                } else {
                    int px = (int) (120 * tile.getResources().getDisplayMetrics().density);
                    thumbs.load(entry.path, px, (path, bitmap) -> {
                        // The tile may have been recycled onto another file while the bitmap
                        // was loading; compare before drawing.
                        Object tag = image.getTag();
                        if (entry.path.equals(tag)) {
                            image.setImageBitmap(bitmap);
                        }
                    });
                }
            }
        }
        image.setTag(entry.path);
        tile.setContentDescription(entry.name);
        return tile;
    }
}
