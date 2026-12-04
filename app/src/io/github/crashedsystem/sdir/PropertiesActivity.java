package io.github.crashedsystem.sdir;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * File information: size, dates, permissions, and what is inside a folder.
 *
 * <p>A file browser without this is a browser you cannot trust: "why can't I write here" and
 * "how big is this folder really" are the two questions that send people back to a terminal.
 * The size of a folder is a walk, so it is asked for separately and reported when it arrives
 * rather than holding up the screen.
 */
public final class PropertiesActivity extends Activity {

    static final String EXTRA_PATH = "path";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_PORT = "port";
    static final String EXTRA_TOKEN = "token";
    static final String EXTRA_IS_DIR = "is_dir";

    private Api api;
    private String path;
    private LinearLayout rows;
    private TextView sizeValue;
    private String unit = "B";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent intent = getIntent();
        path = intent.getStringExtra(EXTRA_PATH);
        String name = intent.getStringExtra(EXTRA_NAME);
        boolean isDir = intent.getBooleanExtra(EXTRA_IS_DIR, false);
        api = new Api(intent.getIntExtra(EXTRA_PORT, Api.DEFAULT_PORT),
                intent.getStringExtra(EXTRA_TOKEN), getCacheDir());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(8), dp(8), dp(8));
        bar.setBackgroundColor(getColor(R.color.bg_elev));

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(26);
        back.setTextColor(getColor(R.color.accent));
        back.setPadding(dp(10), 0, dp(14), 0);
        back.setOnClickListener(v -> finish());
        bar.addView(back);

        TextView heading = new TextView(this);
        heading.setText(name == null ? "" : name);
        heading.setTextColor(getColor(R.color.fg));
        heading.setTextSize(15);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setMaxLines(1);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        bar.addView(heading, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(bar);

        ScrollView scroll = new ScrollView(this);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, dp(8), 0, dp(32));
        scroll.addView(rows);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Back.install(this, this::finish);
        Insets.apply(root);
        setContentView(root);

        load(isDir);
    }

    private void load(boolean isDir) {
        Io.read(() -> api.stat(path), entry -> {
            if (entry == null) {
                row("파일을 찾을 수 없습니다", path);
                return;
            }
            row("경로", entry.path);
            row("종류", kindLabel(entry));
            if (isDir) {
                // A folder's size is a walk; show it when it arrives.
                sizeValue = row("크기", "계산 중…");
                Io.read(() -> api.usage(entry.path), usage -> {
                    sizeValue.setText(usage.optString("human", Fmt.size(usage.optLong("bytes")))
                            + "  ·  파일 " + usage.optLong("files")
                            + "개, 폴더 " + usage.optLong("dirs") + "개");
                }, error -> sizeValue.setText("계산할 수 없습니다"));
            } else {
                row("크기", Fmt.size(entry.size) + " (" + entry.size + " 바이트)");
            }
            row("수정한 날짜", entry.mtimeText);
            if (entry.symlink) {
                row("가리키는 곳", entry.target == null ? "?" : entry.target);
            }
            row("MIME", entry.mime);
            row("권한", permissions(entry.mode));
            row("소유자", "u0_a399 · termux"); // the only uid the daemon runs as
        }, error -> row("읽을 수 없습니다", String.valueOf(error.getMessage())));
    }

    private static String kindLabel(Api.Entry entry) {
        if (entry.isDir()) {
            return "폴더";
        }
        if (entry.ext == null || entry.ext.isEmpty()) {
            return "확장자 없음";
        }
        return entry.ext.toUpperCase(java.util.Locale.US) + " 파일";
    }

    /** `0644` plus the letters, because both are useful and neither is sufficient. */
    private static String permissions(int mode) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(java.util.Locale.US, "0%o  ", mode));
        char[] bits = {'r', 'w', 'x'};
        for (int group = 8; group >= 0; group -= 3) {
            for (int bit = 0; bit < 3; bit++) {
                boolean on = ((mode >> (group - bit)) & 1) != 0;
                sb.append(on ? bits[bit] : '-');
            }
        }
        return sb.toString();
    }

    /** One label/value pair. Values wrap, because a path is long and a size can be a sentence. */
    private TextView row(String label, String value) {
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.VERTICAL);
        line.setPadding(dp(20), dp(11), dp(20), dp(11));

        TextView key = new TextView(this);
        key.setText(label);
        key.setTextSize(11);
        key.setTextColor(getColor(R.color.fg_faint));
        line.addView(key);

        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(14);
        text.setTextColor(getColor(R.color.fg));
        text.setTextIsSelectable(true);
        text.setPadding(0, dp(3), 0, 0);
        line.addView(text);

        View divider = new View(this);
        divider.setBackgroundColor(getColor(R.color.divider));
        line.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1) {{
            topMargin = dp(11);
        }});

        rows.addView(line);
        return text;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }
}
