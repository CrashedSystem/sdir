package io.github.crashedsystem.sdir;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * A sheet that slides up from the bottom, instead of a PopupMenu.
 *
 * <p>A popup menu is the platform's default and it looks like it: a floating box that anchors
 * to a button, with no room for an icon, no room for a subtitle, and a shadow that belongs to
 * another decade. A bottom sheet is the shape a phone app uses now - full width, rows with a
 * glyph each, a drag handle, and the whole screen behind it dimmed so it reads as a layer on
 * top rather than a menu that might close.
 *
 * <p>Written directly against Dialog rather than BottomSheetDialog for the same reason as
 * everything else here: no dependencies. A dialog with a bottom gravity window and a sliding
 * content view is the whole of what is needed.
 */
final class Sheet {

    interface OnPick {
        void pick(String id);
    }

    static final class Item {
        final String id;
        final String label;
        final String detail;
        final int icon;
        final boolean danger;

        Item(String id, String label, String detail, int icon, boolean danger) {
            this.id = id;
            this.label = label;
            this.detail = detail;
            this.icon = icon;
            this.danger = danger;
        }
    }

    private Sheet() {
    }

    static final class Builder {
        private final Activity activity;
        private final List<Item> items = new ArrayList<>();
        private String title;
        private String subtitle;

        Builder(Activity activity) {
            this.activity = activity;
        }

        Builder title(String value) {
            this.title = value;
            return this;
        }

        Builder subtitle(String value) {
            this.subtitle = value;
            return this;
        }

        Builder item(String id, String label, int icon) {
            items.add(new Item(id, label, null, icon, false));
            return this;
        }

        Builder item(String id, String label, String detail, int icon) {
            items.add(new Item(id, label, detail, icon, false));
            return this;
        }

        Builder danger(String id, String label, int icon) {
            items.add(new Item(id, label, null, icon, true));
            return this;
        }

        void show(OnPick onPick) {
            Dialog dialog = new Dialog(activity, R.style.SheetTheme);
            Window window = dialog.getWindow();
            if (window != null) {
                window.setGravity(Gravity.BOTTOM);
                window.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                // Dim the screen behind it, which a PopupMenu does not do and is most of why
                // this reads as a layer rather than a menu.
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            }

            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundResource(R.drawable.sheet_bg);
            root.setPadding(0, dp(8), 0, dp(12));

            // Drag handle: the visual grammar that says "this came from the bottom".
            View handle = new View(activity);
            handle.setBackgroundResource(R.drawable.sheet_handle);
            LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(36), dp(4));
            handleLp.gravity = Gravity.CENTER_HORIZONTAL;
            handleLp.topMargin = dp(4);
            handleLp.bottomMargin = dp(10);
            root.addView(handle, handleLp);

            if (title != null) {
                TextView heading = new TextView(activity);
                heading.setText(title);
                heading.setTextColor(activity.getColor(R.color.fg));
                heading.setTextSize(16);
                heading.setTypeface(Typeface.DEFAULT_BOLD);
                heading.setPadding(dp(22), dp(6), dp(22), subtitle == null ? dp(12) : dp(2));
                root.addView(heading);
            }
            if (subtitle != null) {
                TextView sub = new TextView(activity);
                sub.setText(subtitle);
                sub.setTextColor(activity.getColor(R.color.fg_faint));
                sub.setTextSize(12);
                sub.setPadding(dp(22), 0, dp(22), dp(12));
                root.addView(sub);
            }

            for (Item item : items) {
                root.addView(row(activity, item, id -> {
                    dialog.dismiss();
                    onPick.pick(id);
                }));
            }

            dialog.setContentView(root);
            dialog.show();
        }

        private View row(Activity activity, Item item, OnPick onPick) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.sheet_row);
            row.setPadding(dp(22), dp(13), dp(22), dp(13));
            // Ripple on press, which is what makes a row feel touchable rather than printed.
            row.setClickable(true);
            row.setFocusable(true);
            android.util.TypedValue ripple = new android.util.TypedValue();
            activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            row.setForeground(activity.getDrawable(ripple.resourceId));

            if (item.icon != 0) {
                ImageView icon = new ImageView(activity);
                icon.setImageResource(item.icon);
                int size = dp(21);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(size, size);
                iconLp.setMarginEnd(dp(16));
                row.addView(icon, iconLp);
            }

            LinearLayout text = new LinearLayout(activity);
            text.setOrientation(LinearLayout.VERTICAL);
            TextView label = new TextView(activity);
            label.setText(item.label);
            label.setTextSize(15);
            label.setTextColor(activity.getColor(item.danger ? R.color.danger : R.color.fg));
            text.addView(label);
            if (item.detail != null) {
                TextView detail = new TextView(activity);
                detail.setText(item.detail);
                detail.setTextSize(11);
                detail.setTextColor(activity.getColor(R.color.fg_faint));
                detail.setPadding(0, dp(2), 0, 0);
                text.addView(detail);
            }
            row.addView(text, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            row.setOnClickListener(v -> onPick.pick(item.id));
            return row;
        }

        private int dp(int value) {
            return (int) (value * activity.getResources().getDisplayMetrics().density);
        }
    }
}
