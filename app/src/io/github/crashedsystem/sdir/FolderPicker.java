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
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * "Pick a folder" as a bottom sheet, not an AlertDialog.
 *
 * <p>An AlertDialog stacks its buttons in a row at the bottom and puts the content between a
 * title and them. For a browser that is wrong twice: the buttons move as the title's path grows,
 * and the sheets elsewhere in this app slide from the bottom with a handle, so a dialog here
 * looks like a different app.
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

    static void pick(Activity activity, Api api, String startPath, OnPick callback) {
        Dialog dialog = new Dialog(activity, R.style.SheetTheme);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setGravity(Gravity.BOTTOM);
            window.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.sheet_bg);
        root.setPadding(0, dp(activity, 8), 0, dp(activity, 10));

        View handle = new View(activity);
        handle.setBackgroundResource(R.drawable.sheet_handle);
        LinearLayout.LayoutParams handleLp =
                new LinearLayout.LayoutParams(dp(activity, 36), dp(activity, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.topMargin = dp(activity, 4);
        handleLp.bottomMargin = dp(activity, 12);
        root.addView(handle, handleLp);

        TextView title = new TextView(activity);
        title.setText("이동할 폴더");
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(activity.getColor(R.color.fg));
        title.setPadding(dp(activity, 22), 0, dp(activity, 22), dp(activity, 4));
        root.addView(title);

        TextView here = new TextView(activity);
        here.setTextSize(11);
        here.setTextColor(activity.getColor(R.color.fg_faint));
        here.setMaxLines(1);
        here.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        here.setPadding(dp(activity, 22), 0, dp(activity, 22), dp(activity, 10));
        here.setText(startPath);
        root.addView(here);

        ProgressBar spinner = new ProgressBar(activity);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList
                .valueOf(activity.getColor(R.color.accent)));
        spinner.setVisibility(View.GONE);
        LinearLayout.LayoutParams spinnerLp = new LinearLayout.LayoutParams(dp(activity, 26),
                dp(activity, 26));
        spinnerLp.gravity = Gravity.CENTER_HORIZONTAL;
        spinnerLp.bottomMargin = dp(activity, 8);
        root.addView(spinner, spinnerLp);

        ListView list = new ListView(activity);
        list.setBackgroundColor(activity.getColor(R.color.bg));
        list.setDivider(null);
        FoldAdapter adapter = new FoldAdapter(activity);
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 300)));

        // A row of its own rather than the system's button strip: same shape as every other
        // sheet in the app, and the label stays readable when the path is long.
        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(activity, 16), dp(activity, 6), dp(activity, 8), dp(activity, 4));

        TextView up = new TextView(activity);
        up.setText("↑ 위로");
        up.setTextSize(13);
        up.setTextColor(activity.getColor(R.color.fg_dim));
        up.setPadding(dp(activity, 10), dp(activity, 10), dp(activity, 14), dp(activity, 10));
        up.setOnClickListener(v -> {
            if (adapter.parent != null) {
                load(api, adapter, adapter.parent, here, spinner);
            }
        });
        actions.addView(up);
        actions.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView cancel = new TextView(activity);
        cancel.setText("취소");
        cancel.setTextSize(13);
        cancel.setTextColor(activity.getColor(R.color.fg_dim));
        cancel.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 10));
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel);

        TextView choose = new TextView(activity);
        choose.setText("여기로");
        choose.setTextSize(13);
        choose.setTypeface(Typeface.DEFAULT_BOLD);
        choose.setTextColor(activity.getColor(R.color.accent));
        choose.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        choose.setOnClickListener(v -> {
            dialog.dismiss();
            callback.picked(adapter.current);
        });
        actions.addView(choose);
        root.addView(actions);

        list.setOnItemClickListener((parent, view, position, id) ->
                load(api, adapter, adapter.rows.get(position), here, spinner));

        dialog.setContentView(root);
        dialog.show();
        load(api, adapter, startPath, here, spinner);
    }

    private static void load(Api api, FoldAdapter adapter, String path, TextView here,
                             ProgressBar spinner) {
        spinner.setVisibility(View.VISIBLE);
        Io.read(() -> api.list(null, path, "name", false), listing -> {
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
        }, error -> {
            spinner.setVisibility(View.GONE);
            here.setText("읽을 수 없습니다: " + error.getMessage());
        });
    }

    private static int dp(Activity activity, int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density);
    }

    private static final class FoldAdapter extends BaseAdapter {
        private final Activity activity;
        String current;
        String parent;
        List<String> rows = new ArrayList<>();

        FoldAdapter(Activity activity) {
            this.activity = activity;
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
        public View getView(int position, View convert, ViewGroup parent) {
            TextView view = convert instanceof TextView ? (TextView) convert
                    : new TextView(activity);
            view.setText(FmtBase.baseName(rows.get(position)));
            view.setTextColor(activity.getColor(R.color.fg));
            view.setTextSize(14);
            int pad = dp(activity, 16);
            view.setPadding(pad, pad, pad, pad);
            return view;
        }
    }
}
