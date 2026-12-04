package io.github.crashedsystem.sdir;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;

/**
 * Reads a Markdown file as a document, with a way into the source.
 *
 * <p>Why a screen of its own rather than the preview: a README is meant to be read, and the
 * editor is for changing it. Two buttons, one purpose each - "원문" hands the same file to the
 * editor, which is also where a fix goes.
 */
public final class MarkdownActivity extends Activity {

    static final String EXTRA_PATH = "path";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_PORT = "port";
    static final String EXTRA_TOKEN = "token";

    private static final long MAX_BYTES = 2L * 1024 * 1024;

    private String path;
    private String name;
    private Api api;

    private LinearLayout column;
    private ProgressBar spinner;
    private String raw = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent intent = getIntent();
        path = intent.getStringExtra(EXTRA_PATH);
        name = intent.getStringExtra(EXTRA_NAME);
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
        heading.setTextSize(14);
        heading.setMaxLines(1);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        bar.addView(heading, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView source = new TextView(this);
        source.setText("원문");
        source.setTextSize(13);
        source.setTextColor(getColor(R.color.accent));
        source.setPadding(dp(14), dp(8), dp(14), dp(8));
        source.setOnClickListener(v -> openEditor());
        bar.addView(source);

        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(18), dp(12), dp(18), dp(40));
        scroll.addView(column, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList
                .valueOf(getColor(R.color.accent)));
        root.addView(spinner, new LinearLayout.LayoutParams(dp(30), dp(30)) {{
            gravity = Gravity.CENTER_HORIZONTAL;
        }});

        Back.install(this, this::finish);
        Insets.apply(root);
        setContentView(root);
        load();
    }

    private void load() {
        Io.read(() -> api.read(path, MAX_BYTES), bytes -> {
            spinner.setVisibility(View.GONE);
            raw = new String(bytes, StandardCharsets.UTF_8);
            render();
        }, error -> {
            spinner.setVisibility(View.GONE);
            TextView message = new TextView(this);
            message.setText("읽을 수 없습니다\n" + error.getMessage());
            message.setTextColor(getColor(R.color.fg_dim));
            message.setPadding(dp(4), dp(24), dp(4), 0);
            column.addView(message);
        });
    }

    private void render() {
        column.removeAllViews();
        Markdown.Style style = new Markdown.Style(
                getColor(R.color.fg),
                getColor(R.color.fg_dim),
                getColor(R.color.accent),
                getColor(R.color.bg_row));
        Spanned body = Markdown.render(raw, style);

        TextView view = new TextView(this);
        view.setText(body);
        view.setTextColor(getColor(R.color.fg));
        view.setTextSize(14);
        // No extra line spacing: the code block's background is painted per line, so added
        // leading shows as gaps between the strips. The block's own blank lines provide the
        // breathing room instead.
        view.setLineSpacing(0f, 1.08f);
        // Links are clickable and open in a browser; a README is mostly links.
        view.setMovementMethod(LinkMovementMethod.getInstance());
        view.setLinkTextColor(getColor(R.color.accent));
        view.setTextIsSelectable(true);
        column.addView(view, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void openEditor() {
        Intent intent = new Intent(this, EditorActivity.class);
        intent.putExtra(EditorActivity.EXTRA_PATH, path);
        intent.putExtra(EditorActivity.EXTRA_NAME, name);
        intent.putExtra(EditorActivity.EXTRA_PORT, api.port());
        intent.putExtra(EditorActivity.EXTRA_TOKEN,
                getIntent().getStringExtra(EXTRA_TOKEN));
        startActivity(intent);
        // Coming back from an edit should show the edited document, so this screen reloads
        // when it resumes rather than showing what it had.
        finish();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }
}
