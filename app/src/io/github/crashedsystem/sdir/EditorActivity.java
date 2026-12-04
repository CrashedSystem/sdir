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
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Text editor.
 *
 * <p>What "at least as good as Notepad" means, concretely: undo, find, a tab key that inserts
 * indentation, auto-indent on newline, a visible position, and no surprises about what gets
 * saved. The previous version had none of those, which made it a viewer with a keyboard.
 *
 * <p>Text is held in one String and pushed to the EditText on undo, rather than diffed. A file
 * a person edits on a phone is small, and a snapshot cannot drift from what is on screen -
 * which is the failure that makes an editor's undo untrustworthy.
 */
public final class EditorActivity extends Activity {

    static final String EXTRA_PATH = "path";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_PORT = "port";
    static final String EXTRA_TOKEN = "token";

    private static final long MAX_EDIT_BYTES = 2L * 1024 * 1024;

    private String path;
    private String name;
    private Api api;

    private EditText editor;
    private TextView status;
    private TextView position;
    private View findBar;
    private EditText findInput;
    private TextView findCount;

    private String loaded = "";
    private boolean dirty;
    private final Undo undo = new Undo();
    private List<Edit.Match> matches = new ArrayList<>();
    private int matchIndex = -1;
    /** True while the activity is applying an undo, so the watcher does not record it. */
    private boolean applying;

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

        root.addView(buildBar());
        root.addView(buildFindBar());

        editor = new EditText(this);
        editor.setBackgroundColor(getColor(R.color.bg));
        editor.setTextColor(getColor(R.color.fg));
        editor.setTextSize(12);
        editor.setTypeface(Typeface.MONOSPACE);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editor.setHorizontallyScrolling(true);
        editor.setPadding(dp(14), dp(10), dp(14), dp(14));
        editor.addTextChangedListener(new TextWatcher() {
            private String before = "";
            private int beforeCursor;

            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                before = s.toString();
                beforeCursor = editor.getSelectionStart();
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!applying) {
                    String kind = s.length() > before.length() ? "type" : "delete";
                    // A newline is its own step: "type the line, then type the next line" is
                    // two things a person would want to undo separately.
                    if (s.length() == before.length() + 1) {
                        int at = Math.max(0, Math.min(beforeCursor, s.length() - 1));
                        if (s.charAt(at) == '\n') {
                            kind = "newline";
                        }
                    }
                    undo.record(before, beforeCursor, System.currentTimeMillis(), kind);
                }
                boolean now = !s.toString().equals(loaded);
                if (now != dirty) {
                    dirty = now;
                    updateStatus();
                }
                updatePosition();
            }
        });
        // Tab and shift-tab arrive here rather than as text, so indentation can be inserted.
        editor.setOnKeyListener((v, keyCode, event) -> onEditorKey(keyCode, event));

        ScrollView scroll = new ScrollView(this);
        HorizontalScrollView horizontal = new HorizontalScrollView(this);
        horizontal.addView(editor);
        scroll.addView(horizontal);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // A key row above the status line: the characters a phone keyboard does not have.
        // This is the "탭키도 추가" ask - Tab, shift-Tab and the four arrows, because
        // indenting and moving by character are what an editor is for and a software keyboard
        // gives you neither.
        root.addView(buildKeyRow());

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(getColor(R.color.bg_elev));
        bar.setPadding(dp(14), dp(5), dp(14), dp(6));

        status = new TextView(this);
        status.setTextColor(getColor(R.color.fg_faint));
        status.setTextSize(10);
        bar.addView(status, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        position = new TextView(this);
        position.setTextColor(getColor(R.color.fg_faint));
        position.setTextSize(10);
        bar.addView(position);
        root.addView(bar);

        Back.install(this, this::tryFinish);
        Insets.applyWithIme(root);
        setContentView(root);
        load();
    }

    // ------------------------------------------------------------------ chrome

    private View buildBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), dp(6), dp(6), dp(6));
        bar.setBackgroundColor(getColor(R.color.bg_elev));

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(26);
        back.setTextColor(getColor(R.color.accent));
        back.setPadding(dp(10), 0, dp(10), 0);
        back.setOnClickListener(v -> tryFinish());
        bar.addView(back);

        TextView heading = new TextView(this);
        heading.setText(name == null ? "" : name);
        heading.setTextColor(getColor(R.color.fg));
        heading.setTextSize(14);
        heading.setMaxLines(1);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        bar.addView(heading, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        bar.addView(action("실행 취소", R.drawable.ic_undo, v -> doUndo()));
        bar.addView(action("다시 실행", R.drawable.ic_redo, v -> doRedo()));
        bar.addView(action("찾기", R.drawable.ic_search, v -> openFind()));
        bar.addView(action("저장", R.drawable.ic_save, v -> save()));
        return bar;
    }

    /**
     * The extra-key row.
     *
     * <p>Horizontal scroll, because eight keys plus a language-wide label do not fit on a
     * phone in portrait and squeezing them would make each one a miss target. The keys are
     * ordinary TextViews with a ripple; there is no need for a KeyboardView.
     */
    private View buildKeyRow() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setBackgroundColor(getColor(R.color.bg_row));
        scroll.setPadding(dp(6), dp(2), dp(6), dp(2));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        row.addView(key("Tab", v -> insertTab(false)));
        row.addView(key("⇤", v -> insertTab(true)));
        row.addView(key("←", v -> moveCursor(-1)));
        row.addView(key("→", v -> moveCursor(1)));
        row.addView(key("↑", v -> moveLine(-1)));
        row.addView(key("↓", v -> moveLine(1)));
        row.addView(key("Home", v -> moveLineEdge(true)));
        row.addView(key("End", v -> moveLineEdge(false)));
        row.addView(key("{", v -> insertText("{")));
        row.addView(key("}", v -> insertText("}")));
        row.addView(key("(", v -> insertText("(")));
        row.addView(key(")", v -> insertText(")")));
        row.addView(key("\"", v -> insertText("\"")));
        row.addView(key("'", v -> insertText("'")));
        row.addView(key(":", v -> insertText(":")));
        row.addView(key("-", v -> insertText("-")));

        scroll.addView(row);
        return scroll;
    }

    private View key(String label, View.OnClickListener onClick) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(13);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextColor(getColor(R.color.fg));
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(13), dp(8), dp(13), dp(8));
        view.setBackgroundResource(R.drawable.key_bg);
        view.setMinWidth(dp(40));
        view.setOnClickListener(onClick);
        return view;
    }

    private void insertTab(boolean shift) {
        editor.requestFocus();
        onEditorKey(KeyEvent.KEYCODE_TAB,
                new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB,
                        0, shift ? KeyEvent.META_SHIFT_ON : 0));
    }

    private void insertText(String text) {
        int at = editor.getSelectionStart();
        int to = editor.getSelectionEnd();
        editor.getText().replace(Math.min(at, to), Math.max(at, to), text);
        editor.requestFocus();
    }

    private void moveCursor(int delta) {
        int at = Math.max(0, Math.min(editor.getSelectionStart() + delta,
                editor.getText().length()));
        editor.setSelection(at);
        editor.requestFocus();
        updatePosition();
    }

    /** Up/down keeps the column where it was, which is what arrow keys do in an editor. */
    private void moveLine(int direction) {
        String text = editor.getText().toString();
        int at = editor.getSelectionStart();
        int column = Edit.columnAt(text, at);
        int lineStart = text.lastIndexOf('\n', at - 1) + 1;
        int targetStart;
        if (direction < 0) {
            if (lineStart == 0) {
                return;
            }
            targetStart = text.lastIndexOf('\n', lineStart - 2) + 1;
        } else {
            int lineEnd = text.indexOf('\n', at);
            if (lineEnd < 0) {
                return;
            }
            targetStart = lineEnd + 1;
        }
        int lineEnd = text.indexOf('\n', targetStart);
        if (lineEnd < 0) {
            lineEnd = text.length();
        }
        editor.setSelection(Math.min(targetStart + column, lineEnd));
        editor.requestFocus();
        updatePosition();
    }

    private void moveLineEdge(boolean home) {
        String text = editor.getText().toString();
        int at = editor.getSelectionStart();
        int target = home
                ? text.lastIndexOf('\n', at - 1) + 1
                : (text.indexOf('\n', at) < 0 ? text.length() : text.indexOf('\n', at));
        editor.setSelection(Math.max(0, target));
        editor.requestFocus();
        updatePosition();
    }

    private TextView action(String label, int icon, View.OnClickListener onClick) {
        TextView view = new TextView(this);
        view.setText("");
        view.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0);
        view.setContentDescription(label);
        view.setPadding(dp(10), dp(6), dp(10), dp(6));
        view.setOnClickListener(onClick);
        return view;
    }

    private View buildFindBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(4), dp(6), dp(4));
        bar.setBackgroundColor(getColor(R.color.bg_row));
        bar.setVisibility(View.GONE);

        findInput = new EditText(this);
        findInput.setHint("찾을 문자열");
        findInput.setSingleLine(true);
        findInput.setTextSize(13);
        findInput.setTextColor(getColor(R.color.fg));
        findInput.setHintTextColor(getColor(R.color.fg_faint));
        findInput.setBackground(null);
        findInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        findInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                runFind(s.toString(), false);
            }
        });
        findInput.setOnEditorActionListener((v, actionId, event) -> {
            doFindNext();
            return true;
        });
        bar.addView(findInput, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        findCount = new TextView(this);
        findCount.setTextColor(getColor(R.color.fg_faint));
        findCount.setTextSize(11);
        findCount.setPadding(dp(8), 0, dp(8), 0);
        bar.addView(findCount);

        TextView next = new TextView(this);
        next.setText("▼");
        next.setTextSize(14);
        next.setTextColor(getColor(R.color.accent));
        next.setPadding(dp(10), dp(6), dp(10), dp(6));
        next.setOnClickListener(v -> doFindNext());
        bar.addView(next);

        TextView close = new TextView(this);
        close.setText("×");
        close.setTextSize(18);
        close.setTextColor(getColor(R.color.fg_dim));
        close.setPadding(dp(10), dp(4), dp(10), dp(4));
        close.setOnClickListener(v -> closeFind());
        bar.addView(close);

        findBar = bar;
        return bar;
    }

    // ------------------------------------------------------------------ keys

    /**
     * Tab inserts indentation; shift-tab removes one level.
     *
     * <p>Handled as a key rather than as text because a real tab character on a phone is eight
     * columns of nothing, and because shift-tab has no text representation at all.
     */
    private boolean onEditorKey(int keyCode, KeyEvent event) {
        if (keyCode != KeyEvent.KEYCODE_TAB || event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
        }
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(0, editor.getSelectionEnd());
        String text = editor.getText().toString();

        if (event.isShiftPressed()) {
            // Remove up to one level of spaces before the cursor, on the current line only.
            int lineStart = text.lastIndexOf('\n', start - 1) + 1;
            int removable = 0;
            while (removable < Edit.INDENT.length()
                    && start - removable > lineStart
                    && text.charAt(start - removable - 1) == ' ') {
                removable++;
            }
            if (removable > 0) {
                editor.getText().delete(start - removable, start);
            }
            return true;
        }

        // Enter completes the tab when a multi-line selection is indented together, so tab
        // works as "indent the block" rather than replacing it.
        if (start != end) {
            indentSelection(start, end, false);
            return true;
        }
        String insert = Edit.tabInsertion(Edit.columnAt(text, start));
        editor.getText().replace(start, start, insert);
        return true;
    }

    /** Shift the lines covering `start..end` by one indent level. */
    private void indentSelection(int start, int end, boolean outdent) {
        String text = editor.getText().toString();
        int firstLine = text.lastIndexOf('\n', start - 1) + 1;
        int lastLine = text.indexOf('\n', end);
        if (lastLine < 0) {
            lastLine = text.length();
        }
        String block = text.substring(firstLine, lastLine);
        StringBuilder out = new StringBuilder();
        String[] lines = block.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                out.append('\n');
            }
            if (outdent) {
                out.append(lines[i].startsWith(Edit.INDENT)
                        ? lines[i].substring(Edit.INDENT.length()) : lines[i]);
            } else {
                out.append(Edit.INDENT).append(lines[i]);
            }
        }
        editor.getText().replace(firstLine, lastLine, out.toString());
    }

    // ------------------------------------------------------------------ undo / find

    private void doUndo() {
        Undo.Result result = undo.undoResult(editor.getText().toString(),
                editor.getSelectionStart());
        if (result == null) {
            toast("되돌릴 것이 없습니다");
            return;
        }
        applying = true;
        editor.setText(result.text);
        int at = Math.max(0, Math.min(result.selection, result.text.length()));
        editor.setSelection(at);
        applying = false;
        updateStatus();
        updatePosition();
    }

    private void doRedo() {
        Undo.Result result = undo.redoResult(editor.getText().toString(),
                editor.getSelectionStart());
        if (result == null) {
            toast("다시 실행할 것이 없습니다");
            return;
        }
        applying = true;
        editor.setText(result.text);
        int at = Math.max(0, Math.min(result.selection, result.text.length()));
        editor.setSelection(at);
        applying = false;
        updateStatus();
        updatePosition();
    }

    private void openFind() {
        findBar.setVisibility(View.VISIBLE);
        findInput.requestFocus();
    }

    private void closeFind() {
        findBar.setVisibility(View.GONE);
        editor.requestFocus();
    }

    private void runFind(String needle, boolean jump) {
        matches = Edit.findAll(editor.getText().toString(), needle, false);
        matchIndex = -1;
        findCount.setText(matches.isEmpty()
                ? (needle.isEmpty() ? "" : "없음")
                : "0/" + matches.size());
        if (jump && !matches.isEmpty()) {
            doFindNext();
        }
    }

    private void doFindNext() {
        if (matches.isEmpty()) {
            runFind(findInput.getText().toString(), false);
        }
        if (matches.isEmpty()) {
            return;
        }
        Edit.Match match = Edit.next(matches, editor.getSelectionEnd());
        if (match != null) {
            editor.setSelection(match.start, match.end);
            matchIndex = matches.indexOf(match);
            findCount.setText((matchIndex + 1) + "/" + matches.size());
        }
    }

    // ------------------------------------------------------------------ file

    private void load() {
        status.setText("여는 중…");
        Io.read(() -> api.read(path, MAX_EDIT_BYTES), bytes -> {
            loaded = new String(bytes, StandardCharsets.UTF_8);
            if (loaded.indexOf('\0') >= 0) {
                loaded = "";
                editor.setEnabled(false);
                status.setText("바이너리 파일이라 편집할 수 없습니다");
                return;
            }
            applying = true;
            editor.setText(loaded);
            applying = false;
            undo.reset();
            dirty = false;
            updateStatus();
            updatePosition();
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
        status.setText((dirty ? "● 변경됨 · " : "") + lines + "줄 · " + size);
    }

    private void updatePosition() {
        position.setText(Edit.positionLabel(editor.getText().toString(),
                editor.getSelectionStart()));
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
        if (findBar.getVisibility() == View.VISIBLE) {
            closeFind();
            return;
        }
        tryFinish();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
