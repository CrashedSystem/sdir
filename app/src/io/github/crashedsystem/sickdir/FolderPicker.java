package io.github.crashedsystem.sickdir;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * "Pick a folder" dialog that browses the daemon instead of asking for a typed path.
 *
 * <p>Typing a Termux path on a phone keyboard is the thing this app exists to remove, so a
 * destination is chosen the same way a source is: by tapping.
 */
final class FolderPicker {

    interface OnPick {
        void picked(String path);
    }

    private FolderPicker() {
    }

    static void pick(Context context, Api api, String startPath, OnPick callback) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * context.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView here = new TextView(context);
        here.setTextColor(context.getColor(R.color.fg_dim));
        here.setTextSize(11);
        here.setMaxLines(2);
        here.setText(Fmt.shortPath(startPath, 60));
        box.addView(here);

        ProgressBar spinner = new ProgressBar(context);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(
                context.getColor(R.color.accent)));
        LinearLayout.LayoutParams spinnerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spinnerLp.gravity = Gravity.CENTER_HORIZONTAL;
        spinnerLp.topMargin = pad;
        spinner.setVisibility(View.GONE);
        box.addView(spinner, spinnerLp);

        ListView list = new ListView(context);
        list.setBackgroundColor(context.getColor(R.color.bg_elev));
        list.setDivider(null);
        FoldAdapter adapter = new FoldAdapter(context);
        list.setAdapter(adapter);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (320 * context.getResources()
                .getDisplayMetrics().density));
        box.addView(list, listLp);

        AlertDialog dialog = new AlertDialog.Builder(context, R.style.DialogTheme)
                .setTitle("이동할 폴더")
                .setView(box)
                .setPositiveButton("여기로", (d, w) -> callback.picked(adapter.current))
                .setNeutralButton("위로", null)
                .setNegativeButton("취소", null)
                .create();

        Runnable goUp = () -> {
            if (adapter.parent != null) {
                load(api, adapter, adapter.parent, here, spinner, dialog);
            }
        };
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                .setOnClickListener(v -> goUp.run()));

        list.setOnItemClickListener((AdapterView<?> parent, View view, int position, long id) ->
                load(api, adapter, adapter.rows.get(position), here, spinner, dialog));

        dialog.show();
        // The dialog's own buttons need to exist before a load can update them.
        load(api, adapter, startPath, here, spinner, dialog);
    }

    private static void load(Api api, FoldAdapter adapter, String path, TextView here,
                             ProgressBar spinner, AlertDialog dialog) {
        spinner.setVisibility(View.VISIBLE);
        Io.read(() -> api.list(path, "name", false), listing -> {
            spinner.setVisibility(View.GONE);
            adapter.current = listing.path;
            adapter.parent = listing.parent;
            List<String> dirs = new ArrayList<>();
            for (Api.Entry entry : listing.entries) {
                if (entry.isDir() && !entry.hidden) {
                    dirs.add(entry.path);
                }
            }
            adapter.rows = dirs;
            adapter.notifyDataSetChanged();
            here.setText(Fmt.shortPath(listing.path, 60));
            if (dialog.isShowing()) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                        .setEnabled(adapter.parent != null);
                dialog.setTitle("이동: " + listing.name);
            }
        }, error -> {
            spinner.setVisibility(View.GONE);
            here.setText("읽을 수 없습니다: " + error.getMessage());
        });
    }

    private static final class FoldAdapter extends BaseAdapter {
        private final Context context;
        String current;
        String parent;
        List<String> rows = new ArrayList<>();

        FoldAdapter(Context context) {
            this.context = context;
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return rows.get(position).hashCode();
        }

        @Override
        public View getView(int position, View convert, ViewGroup p) {
            TextView view = convert instanceof TextView ? (TextView) convert : new TextView(context);
            String path = rows.get(position);
            view.setText("▸  " + Fmt.baseName(path));
            view.setTextColor(context.getColor(R.color.fg));
            view.setTextSize(14);
            int pad = (int) (14 * context.getResources().getDisplayMetrics().density);
            view.setPadding(pad, pad, pad, pad);
            return view;
        }
    }
}
