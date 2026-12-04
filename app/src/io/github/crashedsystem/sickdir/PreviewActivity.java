package io.github.crashedsystem.sickdir;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Preview for anything whose contents are worth showing.
 *
 * <p>Every preview is read through the same API the listing uses, so nothing here needs a
 * second permission or a second path convention.
 */
public final class PreviewActivity extends Activity {

    static final String EXTRA_PATH = "path";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_KIND = "kind";
    static final String EXTRA_SIZE = "size";
    static final String EXTRA_PORT = "port";
    static final String EXTRA_TOKEN = "token";

    /** Images larger than this are not decoded: a 40 MP photo would exhaust the heap. */
    private static final long MAX_IMAGE_BYTES = 32L * 1024 * 1024;
    /** Text is capped harder: nobody reads more than this on a phone, and the daemon's
     *  response would be pointless memory pressure. */
    private static final long MAX_TEXT_BYTES = 2L * 1024 * 1024;

    private String path;
    private String name;
    private String kind;
    private Api api;

    private LinearLayout root;
    private ProgressBar spinner;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent intent = getIntent();
        path = intent.getStringExtra(EXTRA_PATH);
        name = intent.getStringExtra(EXTRA_NAME);
        kind = intent.getStringExtra(EXTRA_KIND);
        api = new Api(intent.getIntExtra(EXTRA_PORT, Api.DEFAULT_PORT),
                intent.getStringExtra(EXTRA_TOKEN));

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(12), dp(10));
        bar.setBackgroundColor(getColor(R.color.bg_elev));

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(26);
        back.setTextColor(getColor(R.color.accent));
        back.setPadding(dp(10), 0, dp(16), 0);
        back.setOnClickListener(v -> finish());
        bar.addView(back);

        TextView heading = new TextView(this);
        heading.setText(name == null ? "" : name);
        heading.setTextColor(getColor(R.color.fg));
        heading.setTextSize(15);
        heading.setMaxLines(1);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        bar.addView(heading, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList
                .valueOf(getColor(R.color.accent)));
        LinearLayout.LayoutParams spinnerLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        spinnerLp.gravity = Gravity.CENTER_HORIZONTAL;
        spinnerLp.topMargin = dp(64);
        root.addView(spinner, spinnerLp);

        Insets.apply(root);
        setContentView(root);
        // Same reason as the editor: the system back gesture on 33+ does not reach
        // onBackPressed(), and this activity does not override it at all.
        Back.install(this, this::finish);
        load();
    }

    private void load() {
        switch (kind == null ? "" : kind) {
            case "image":
                loadImage();
                break;
            case "text":
            case "code":
                loadText();
                break;
            case "audio":
            case "video":
                showInfo("이 형식은 이 화면에서 재생하지 않습니다");
                break;
            case "pdf":
                showInfo("PDF 미리보기는 다음 단계에서 지원됩니다");
                break;
            default:
                showInfo("미리보기를 지원하지 않는 형식입니다");
                break;
        }
    }

    private void loadImage() {
        Io.read(() -> api.read(path, MAX_IMAGE_BYTES), bytes -> {
            spinner.setVisibility(View.GONE);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                showInfo("이미지로 읽을 수 없습니다");
                return;
            }
            // Decode at the largest power-of-two reduction that still leaves the long edge
            // above the screen, which is what keeps a 40 MP photo inside the heap.
            int screen = Math.max(getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels);
            int sample = 1;
            int longEdge = Math.max(bounds.outWidth, bounds.outHeight);
            while (longEdge / sample > screen * 2) {
                sample *= 2;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (bitmap == null) {
                showInfo("이미지를 열 수 없습니다");
                return;
            }
            ImageView view = new ImageView(this);
            view.setImageBitmap(bitmap);
            view.setAdjustViewBounds(true);
            view.setScaleType(ImageView.ScaleType.FIT_CENTER);
            // Black in both themes on purpose: a photo mat should not become the page color.
            view.setBackgroundColor(0xFF000000);
            root.addView(view, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            TextView edit = new TextView(this);
            edit.setText("편집");
            edit.setTextColor(getColor(R.color.accent));
            edit.setTextSize(14);
            edit.setPadding(dp(16), dp(10), dp(16), dp(10));
            edit.setOnClickListener(v -> openEditor());
            root.addView(edit, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView meta = new TextView(this);
            meta.setText(Fmt.size(bytes.length) + " · " + bounds.outWidth + "×" + bounds.outHeight);
            meta.setTextColor(getColor(R.color.fg_faint));
            meta.setTextSize(11);
            meta.setPadding(dp(16), dp(8), dp(16), dp(14));
            meta.setGravity(Gravity.CENTER_HORIZONTAL);
            root.addView(meta);
        }, error -> {
            spinner.setVisibility(View.GONE);
            showInfo("이미지를 읽을 수 없습니다\n" + error.getMessage());
        });
    }

    private void loadText() {
        Io.read(() -> api.read(path, MAX_TEXT_BYTES), bytes -> {
            spinner.setVisibility(View.GONE);
            String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            TextView view = new TextView(this);
            view.setText(text);
            view.setTextColor(getColor(R.color.fg));
            view.setTextSize(12);
            view.setTypeface(android.graphics.Typeface.MONOSPACE);
            view.setTextIsSelectable(true);
            view.setHorizontallyScrolling(true);
            view.setPadding(dp(16), dp(12), dp(16), dp(28));

            TextView edit = new TextView(this);
            edit.setText("편집");
            edit.setTextColor(getColor(R.color.accent));
            edit.setTextSize(14);
            edit.setPadding(dp(16), dp(10), dp(16), dp(10));
            edit.setOnClickListener(v -> openEditor());
            root.addView(edit, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            ScrollView scroll = new ScrollView(this);
            android.widget.HorizontalScrollView horizontal = new android.widget.HorizontalScrollView(this);
            horizontal.addView(view);
            scroll.addView(horizontal);
            root.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }, error -> {
            spinner.setVisibility(View.GONE);
            showInfo("파일을 읽을 수 없습니다\n" + error.getMessage());
        });
    }

    private void showInfo(String message) {
        spinner.setVisibility(View.GONE);
        TextView view = new TextView(this);
        view.setText(message);
        view.setTextColor(getColor(R.color.fg_dim));
        view.setTextSize(13);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(28), dp(40), dp(28), dp(28));
        root.addView(view, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView pathView = new TextView(this);
        pathView.setText(path);
        pathView.setTextColor(getColor(R.color.fg_faint));
        pathView.setTextSize(10);
        pathView.setTextIsSelectable(true);
        pathView.setGravity(Gravity.CENTER);
        pathView.setPadding(dp(24), 0, dp(24), dp(24));
        root.addView(pathView);
    }

    private void openEditor() {
        Intent intent = new Intent(this, EditorActivity.class);
        intent.putExtra(EditorActivity.EXTRA_PATH, path);
        intent.putExtra(EditorActivity.EXTRA_NAME, name);
        intent.putExtra(EditorActivity.EXTRA_PORT, api.port());
        intent.putExtra(EditorActivity.EXTRA_TOKEN, getIntent().getStringExtra(EXTRA_TOKEN));
        startActivity(intent);
        // Coming back from a save should show the saved text, not the text as it was.
        finish();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }
}
