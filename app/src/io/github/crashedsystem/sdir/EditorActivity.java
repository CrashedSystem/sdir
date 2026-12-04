package io.github.crashedsystem.sdir;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;

/**
 * Text editor for anything the daemon will hand back as text.
 *
 * <p>The point of this screen is to remove the `cd ~ && nano file` round trip, not to compete
 * with a code editor. So: monospace, line numbers are absent (they cost a layout pass per
 * keystroke and the file is the thing to read), and the only two actions are save and discard.
 *
 * <p>Dirty tracking is a single boolean against the text last loaded, not a hash per keystroke:
 * a phone editor for log files does not need finer resolution, and comparing on save is what
 * catches "typed then deleted back to the original" anyway.
 */
public final class EditorActivity extends Activity {

    static final String EXTRA_PATH = "path";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_PORT = "port";
    static final String EXTRA_TOKEN = "token";

    /**
     * Refuse to open whatever is bigger than this. A 50 MB log on a phone would spend the
     * heap and take seconds just to lay out; the message says so instead of hanging.
     */
    private static final long MAX_EDIT_BYTES = 1024 * 1024;

    private String path;
    private String name;
    private Api api;

    private EditText editor;
    private TextView status;
    private String loaded = "";
    private boolean dirty;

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
        back.setOnClickListener(v -> tryFinish());
        bar.addView(back);

        TextView heading = new TextView(this);
        heading.setText(name == null ? "" : name);
        heading.setTextColor(getColor(R.color.fg));
        heading.setTextSize(15);
        heading.setMaxLines(1);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        bar.addView(heading, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView save = new TextView(this);
        save.setText("저장");
        save.setTextSize(14);
        save.setTextColor(getColor(R.color.accent));
        save.setPadding(dp(16), dp(8), dp(16), dp(8));
        save.setOnClickListener(v -> save());
        bar.addView(save);

        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        editor = new EditText(this);
        editor.setBackgroundColor(getColor(R.color.bg));
        editor.setTextColor(getColor(R.color.fg));
        editor.setTextSize(12);
        editor.setTypeface(Typeface.MONOSPACE);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setHorizontallyScrolling(true);
        editor.setPadding(dp(14), dp(12), dp(14), dp(14));
        editor.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                boolean now = !s.toString().equals(loaded);
                if (now != dirty) {
                    dirty = now;
                    updateStatus();
                }
            }
        });
        root.addView(editor, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        status = new TextView(this);
        status.setTextColor(getColor(R.color.fg_faint));
        status.setTextSize(10);
        status.setPadding(dp(14), dp(6), dp(14), dp(10));
        status.setBackgroundColor(getColor(R.color.bg_elev));
        root.addView(status);

        // The keyboard inset, not just the bars: this screen exists to be typed into, and
        // targetSdk 36 ignores adjustResize, so without this the keyboard covers the file.
        Insets.applyWithIme(root);
        setContentView(root);
        installBack();
        load();
    }

    private void load() {
        status.setText("여는 중…");
        Io.read(() -> api.read(path, MAX_EDIT_BYTES), bytes -> {
            loaded = new String(bytes, StandardCharsets.UTF_8);
            // A NUL byte is the signature of a binary file that happened to have a text
            // extension; showing it as one long line of replacement characters is worse than
            // saying so.
            if (loaded.indexOf('\0') >= 0) {
                loaded = "";
                editor.setEnabled(false);
                status.setText("바이너리 파일이라 편집할 수 없습니다");
                return;
            }
            editor.setText(loaded);
            dirty = false;
            updateStatus();
            editor.setSelection(0);
        }, error -> {
            status.setText("열 수 없습니다: " + error.getMessage());
            editor.setEnabled(false);
        });
    }

    private void updateStatus() {
        String text = editor.getText().toString();
        int lines = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines++;
            }
        }
        String size = Fmt.size(text.getBytes(StandardCharsets.UTF_8).length);
        status.setText((dirty ? "● 변경됨 · " : "") + lines + "줄 · " + size
                + "  ·  " + Fmt.shortPath(path, 40));
    }

    private void save() {
        String text = editor.getText().toString();
        if (!dirty) {
            toast("변경된 내용이 없습니다");
            return;
        }
        status.setText("저장 중…");
        Io.write(() -> {
            api.writeText(path, text, true);
            return text;
        }, saved -> {
            loaded = saved;
            dirty = false;
            updateStatus();
            toast("저장했습니다");
        }, error -> {
            status.setText("저장 실패: " + error.getMessage());
            new AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle("저장할 수 없습니다")
                    .setMessage(String.valueOf(error.getMessage()))
                    .setPositiveButton("확인", null)
                    .show();
        });
    }

    private void tryFinish() {
        if (!dirty) {
            finish();
            return;
        }
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("저장하지 않고 닫을까요?")
                .setMessage("변경한 내용이 사라집니다.")
                .setPositiveButton("닫기", (d, w) -> finish())
                .setNegativeButton("계속 편집", null)
                .setNeutralButton("저장", (d, w) -> save())
                .show();
    }

    @Override
    public void onBackPressed() {
        tryFinish();
    }

    /**
     * The real back entry point on Android 13+: with enableOnBackInvokedCallback, the system
     * never calls onBackPressed(). Without this the editor discarded unsaved edits silently.
     */
    private void installBack() {
        Back.install(this, this::tryFinish);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
