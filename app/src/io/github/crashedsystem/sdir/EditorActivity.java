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
import android.widget.FrameLayout;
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

    /**
     * How large a file the editor will open.
     *
     * <p>2 MB was too small. A Termux log anyone actually wants to read - a build log, a
     * daemon's own log after a week - passes that easily, and being told "too big" for the one
     * file you were trying to fix is the worst kind of limit. 16 MB is a log with a month of
     * output; the EditText holds it as one String, and 16 MB of text is about 32 MB on the Java
     * heap, inside the 256 MB the app gets.
     *
     * <p>Beyond this the honest answer is a terminal (`less`, `grep`), not a phone editor with
     * a 6-inch screen.
     */
    private static final long MAX_EDIT_BYTES = 16L * 1024 * 1024;

    private String path;
    private String name;
    private Api api;
    private Prefs prefs;

    private EditText editor;
    private TextView status;
    private TextView position;
    private View findBar;
    private Gutter gutter;
    private TextView placeholder;
    private TextView sizeLabel;
    private FrameLayout editorHost;
    /** Non-null only while wrapping is off. */
    private HorizontalScrollView editorHorizontal;
    private EditText findInput;
    private EditText replaceInput;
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
        prefs = new Prefs(this);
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
        editor.setTextSize(prefs.editorFontSize());
        editor.setTypeface(Typeface.MONOSPACE);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editor.setHorizontallyScrolling(true);
        editor.setPadding(dp(12), dp(6), dp(12), dp(8));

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
                            // No indent here. The key handler already inserts "\n" + indent in
                            // one edit; doing it again from the watcher inserted a second copy,
                            // one character to the wrong side, and that is why opening a file
                            // showed "변경됨" and one extra byte before anything was typed.
                            // An IME that sends Enter as text goes through the key handler too,
                            // because a soft keyboard sends a key event for it.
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
                if (gutter != null) {
                    gutter.invalidate();
                }
                // Tabs are drawn as arrows; the spans have to follow edits.
                TabSpan.apply(editor);
            }
        });
        // Tab and shift-tab arrive here rather than as text, so indentation can be inserted.
        editor.setOnKeyListener((v, keyCode, event) -> onEditorKey(keyCode, event));

        // Wrapping cannot be done from inside a HorizontalScrollView.
        //
        // HorizontalScrollView measures its child with an UNSPECIFIED width - that is the whole
        // point of it - so a MATCH_PARENT layout param on the editor is ignored and the text
        // view is always as wide as its longest line. Setting fillViewport and changing the
        // param therefore did nothing, which is why the wrap toggle appeared not to work.
        //
        // So the container is a plain FrameLayout, and the editor is added to it directly. The
        // horizontal scroller is only created when wrapping is off.
        ScrollView vertical = new ScrollView(this);
        editorHost = new FrameLayout(this);
        // The gutter is pinned outside the horizontal scroll, so scrolling a long line sideways
        // does not scroll the line numbers away.
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        // The gutter draws from the editor's layout, so it cannot drift: see Gutter.java. It is
        // a view that paints, not a second TextView laying out its own text.
        gutter = new Gutter(this, editor);
        gutter.setTextSize(prefs.editorFontSize());
        gutter.setPadding(dp(6), 0, dp(6), 0);
        editor.setLineSpacing(0f, 1.08f);
        gutter.setVisibility(prefs.showLineNumbers() ? View.VISIBLE : View.GONE);
        body.addView(gutter, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        editorHost.addView(editor, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(editorHost, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        vertical.setFillViewport(true);
        vertical.addView(body);
        root.addView(vertical, new LinearLayout.LayoutParams(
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
        bar.setPadding(dp(10), dp(3), dp(10), dp(3));

        status = new TextView(this);
        status.setTextColor(getColor(R.color.fg_dim));
        status.setTextSize(12);
        status.setMaxLines(1);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(status, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Font size, as a number between two arrows, sitting in the status bar. It was a toast
        // on every tap, which meant the new size appeared as a message that then vanished and
        // covered the text being resized. A number that is always there says the same thing
        // without ever hiding the page.
        bar.addView(sizeButton("−", -1));
        sizeLabel = new TextView(this);
        sizeLabel.setTextColor(getColor(R.color.fg));
        sizeLabel.setTextSize(12);
        sizeLabel.setGravity(Gravity.CENTER);
        sizeLabel.setPadding(dp(2), 0, dp(2), 0);
        sizeLabel.setMinWidth(dp(30));
        bar.addView(sizeLabel);
        bar.addView(sizeButton("+", 1));

        position = new TextView(this);
        position.setTextColor(getColor(R.color.fg_dim));
        position.setTextSize(12);
        position.setPadding(dp(8), 0, dp(2), 0);
        bar.addView(position);
        root.addView(bar);

        Back.install(this, this::tryFinish);
        Insets.applyWithIme(root);
        setContentView(root);
        applyWrap();
        updateSizeLabel();
        load();
    }

    // ------------------------------------------------------------------ chrome

    private View buildBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(2), dp(3), dp(2), dp(3));
        bar.setBackgroundColor(getColor(R.color.bg_elev));

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(26);
        back.setTextColor(getColor(R.color.accent));
        back.setPadding(dp(8), 0, dp(6), 0);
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
        bar.addView(action("찾기·바꾸기", R.drawable.ic_search, v -> openFind()));
        bar.addView(action("저장", R.drawable.ic_save, v -> save()));
        bar.addView(action("더 보기", R.drawable.ic_more, v -> showEditorMenu(v)));
        return bar;
    }

    /**
     * The one key a phone keyboard does not have: Tab.
     *
     * <p>An earlier version put sixteen keys here - arrows, Home/End, brackets - on the theory
     * that a software keyboard gives you none of them. That was wrong: a phone keyboard already
     * has arrows, brackets and quotes, and the row cost a strip of screen for keys the user
     * already had. Tab is the only one genuinely missing, so it is the only one here.
     */
    private View buildKeyRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackgroundColor(getColor(R.color.bg_row));
        row.setPadding(dp(4), dp(2), dp(4), dp(2));

        row.addView(key("Tab", v -> insertTab(false)));
        row.addView(key("⇤ Tab", v -> insertTab(true)));
        return row;
    }

    /** A small tappable char for the status bar. */
    private View sizeButton(String label, int delta) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(18);
        view.setTextColor(getColor(R.color.accent));
        view.setGravity(Gravity.CENTER);
        // 30dp square: a hit target a finger can find without looking, in a bar that is
        // otherwise text.
        view.setMinWidth(dp(30));
        view.setPadding(dp(6), 0, dp(6), 0);
        view.setOnClickListener(v -> changeFontSize(delta));
        return view;
    }

    /** Change the editor's text size, remember it, and show it in the bar. */
    private void changeFontSize(int delta) {
        int size = Math.max(Prefs.MIN_FONT_SP,
                Math.min(Prefs.MAX_FONT_SP, prefs.editorFontSize() + delta));
        prefs.editorFontSize(size);
        editor.setTextSize(size);
        if (gutter != null) {
            gutter.setTextSize(size);
        }
        TabSpan.apply(editor);
        updateSizeLabel();
    }

    private void updateSizeLabel() {
        if (sizeLabel != null) {
            sizeLabel.setText(prefs.editorFontSize() + "sp");
        }
    }

    private View action(String label, int icon, View.OnClickListener onClick) {
        TextView view = new TextView(this);
        view.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0);
        view.setContentDescription(label);
        view.setPadding(dp(8), dp(4), dp(8), dp(4));
        view.setOnClickListener(onClick);
        return view;
    }

    /** The actions that do not fit on the bar. */
    private void showEditorMenu(View anchor) {
        new Sheet.Builder(this)
                .title(name == null ? "편집기" : name)
                .item("redo", "다시 실행", null, R.drawable.ic_redo)
                .item("indent", "Tab 들여쓰기", prefs.indent().label, R.drawable.ic_config)
                .item("wrap", prefs.wrapLines() ? "줄바꿈 끄기" : "줄바꿈 켜기",
                        prefs.wrapLines() ? "긴 줄을 옆으로" : "긴 줄을 접어서", R.drawable.ic_wrap)
                .item("gutter", prefs.showLineNumbers() ? "줄 번호 숨기기" : "줄 번호 보기",
                        null, R.drawable.ic_view_list)
                .show(id -> {
                    switch (id) {
                        case "redo": doRedo(); break;
                        case "indent": chooseIndent(); break;
                        case "wrap": toggleWrap(); break;
                        case "gutter":
                            prefs.showLineNumbers(!prefs.showLineNumbers());
                            gutter.setVisibility(prefs.showLineNumbers()
                                    ? View.VISIBLE : View.GONE);
                            break;
                        default: break;
                    }
                });
    }

    /**
     * Switch between wrapping and horizontal scrolling.
     *
     * <p>Two modes because they answer different questions. Wrapping is for reading - a log
     * line or a long sentence is easier scanned when it does not run off the edge. Scrolling is
     * for editing - a wrapped line means the cursor's column no longer matches the file's, and
     * a diff reviewer counting characters wants the real line. Neither is right for both, so it
     * is a toggle rather than a decision made for the user.
     */
    private void toggleWrap() {
        prefs.wrapLines(!prefs.wrapLines());
        applyWrap();
        toast(prefs.wrapLines() ? "줄바꿈 켜짐" : "줄바꿈 꺼짐");
    }

    /**
     * Switch the editor between wrapping and horizontal scrolling.
     *
     * <p>The two are different containers, not a flag: a HorizontalScrollView measures its child
     * with an unbounded width, so text inside one can never wrap. Wrapping needs the editor to
     * be a direct child of a width-bounded parent, which means removing and re-adding it, not
     * changing a layout param.
     */
    private void applyWrap() {
        boolean wrap = prefs.wrapLines();
        editor.setHorizontallyScrolling(!wrap);

        // Take the editor out of whatever currently holds it.
        ViewGroup current = (ViewGroup) editor.getParent();
        if (current != null) {
            current.removeView(editor);
        }
        editorHost.removeAllViews();

        if (wrap) {
            // Bounded width: the editor fills the host and wraps at the screen edge.
            editorHost.addView(editor, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            editorHorizontal = null;
        } else {
            // Unbounded width inside a scroller: one row per line, dragged sideways.
            editorHorizontal = new HorizontalScrollView(this);
            editorHorizontal.setHorizontalScrollBarEnabled(false);
            editorHorizontal.addView(editor, new HorizontalScrollView.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            editorHost.addView(editorHorizontal, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        // The editor was detached, so the cursor and the focus have to be put back.
        int at = Math.min(editor.getSelectionStart(), editor.getText().length());
        editor.requestFocus();
        editor.setSelection(Math.max(0, at));
    }

    private View key(String label, View.OnClickListener onClick) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(13);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextColor(getColor(R.color.fg));
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(16), dp(7), dp(16), dp(7));
        view.setBackgroundResource(R.drawable.key_bg);
        view.setMinimumWidth(dp(52));
        view.setOnClickListener(onClick);
        return view;
    }

    /**
     * Insert a tab from the key row.
     *
     * <p>Calls the key handler directly rather than synthesising a KeyEvent and dispatching it.
     * The synthesised version had downTime and eventTime both zero, which is not a valid event
     * - and it went through dispatchKeyEvent, where the IME and the focus system both get a
     * say. A button that means "insert this character" should insert the character.
     */
    private void insertTab(boolean shift) {
        if (shift) {
            outdent();
        } else {
            editor.requestFocus();
            int start = Math.max(0, editor.getSelectionStart());
            int end = Math.max(0, editor.getSelectionEnd());
            String text = editor.getText().toString();
            if (start != end) {
                indentSelection(start, end, false);
                return;
            }
            editor.getText().replace(start, start,
                    Edit.tabInsertion(prefs.indent(), Edit.columnAt(text, start)));
        }
    }

    /** Remove one indent unit before the cursor, or from every selected line. */
    private void outdent() {
        editor.requestFocus();
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(0, editor.getSelectionEnd());
        if (start != end) {
            indentSelection(start, end, true);
            return;
        }
        String text = editor.getText().toString();
        int lineStart = text.lastIndexOf('\n', start - 1) + 1;
        String unit = prefs.indent().unit;
        int removable = 0;
        while (removable < unit.length()
                && start - removable > lineStart
                && text.charAt(start - removable - 1) == unit.charAt(0)) {
            removable++;
        }
        if (removable > 0) {
            editor.getText().delete(start - removable, start);
        }
    }

    /**
     * Find and replace, as two rows.
     *
     * <p>Replace without find is a command with no preview; find without replace makes you
     * retype what you found. Side by side they do not fit on a phone - two fields, a match
     * count and three buttons - so the bar is two rows: the query, then the replacement.
     */
    private View buildFindBar() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(getColor(R.color.bg_row));
        column.setVisibility(View.GONE);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(4), dp(6), dp(2));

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
        row.addView(findInput, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        findCount = new TextView(this);
        findCount.setTextColor(getColor(R.color.fg_faint));
        findCount.setTextSize(11);
        findCount.setPadding(dp(8), 0, dp(8), 0);
        row.addView(findCount);

        TextView next = new TextView(this);
        next.setText("▼");
        next.setTextSize(14);
        next.setTextColor(getColor(R.color.accent));
        next.setPadding(dp(10), dp(6), dp(10), dp(6));
        next.setOnClickListener(v -> doFindNext());
        row.addView(next);

        TextView close = new TextView(this);
        close.setText("×");
        close.setTextSize(18);
        close.setTextColor(getColor(R.color.fg_dim));
        close.setPadding(dp(10), dp(4), dp(10), dp(4));
        close.setOnClickListener(v -> closeFind());
        row.addView(close);
        column.addView(row);

        LinearLayout replaceRow = new LinearLayout(this);
        replaceRow.setOrientation(LinearLayout.HORIZONTAL);
        replaceRow.setGravity(Gravity.CENTER_VERTICAL);
        replaceRow.setPadding(dp(12), 0, dp(6), dp(4));

        replaceInput = new EditText(this);
        replaceInput.setHint("바꿀 문자열");
        replaceInput.setSingleLine(true);
        replaceInput.setTextSize(13);
        replaceInput.setTextColor(getColor(R.color.fg));
        replaceInput.setHintTextColor(getColor(R.color.fg_faint));
        replaceInput.setBackground(null);
        replaceInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        replaceRow.addView(replaceInput, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView one = new TextView(this);
        one.setText("바꾸기");
        one.setTextSize(12);
        one.setTextColor(getColor(R.color.accent));
        one.setPadding(dp(10), dp(6), dp(10), dp(6));
        one.setOnClickListener(v -> doReplace(false));
        replaceRow.addView(one);

        TextView all = new TextView(this);
        all.setText("모두");
        all.setTextSize(12);
        all.setTextColor(getColor(R.color.accent));
        all.setPadding(dp(10), dp(6), dp(10), dp(6));
        all.setOnClickListener(v -> doReplace(true));
        replaceRow.addView(all);
        column.addView(replaceRow);

        findBar = column;
        return column;
    }

    // ------------------------------------------------------------------ keys

    /**
     * Tab inserts indentation; shift-tab removes one level.
     *
     * <p>Handled as a key rather than as text because a real tab character on a phone is eight
     * columns of nothing, and because shift-tab has no text representation at all.
     */
    private boolean onEditorKey(int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
        }

        // Enter carries the indentation of the line it was pressed on, plus one level after an
        // opening brace or colon. Handled here rather than left to the IME because the IME
        // knows nothing about the document; the cost is that the soft keyboard's own Enter must
        // be routed here too, which it is on every keyboard that sends a key event.
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            int at = editor.getSelectionStart();
            String text = editor.getText().toString();
            String indent = Edit.indentForNewLine(text, at, prefs.indent());
            int to = editor.getSelectionEnd();
            applying = true;
            editor.getText().replace(Math.min(at, to), Math.max(at, to),
                    "\n" + indent);
            applying = false;
            return true;
        }

        if (keyCode != KeyEvent.KEYCODE_TAB) {
            return false;
        }
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(0, editor.getSelectionEnd());
        String text = editor.getText().toString();

        if (event.isShiftPressed()) {
            // Remove up to one level of spaces before the cursor, on the current line only.
            int lineStart = text.lastIndexOf('\n', start - 1) + 1;
            String unit = prefs.indent().unit;
            int removable = 0;
            while (removable < unit.length()
                    && start - removable > lineStart
                    && text.charAt(start - removable - 1) == unit.charAt(0)) {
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
        String insert = Edit.tabInsertion(prefs.indent(), Edit.columnAt(text, start));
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
        editor.getText().replace(firstLine, lastLine,
                Edit.reindent(block, prefs.indent(), outdent));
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

    /** Pick what Tab inserts. The file's own convention wins over any global default, so this
     *  is per-user rather than per-project: a person editing a Makefile and a YAML file in the
     *  same session needs both. */
    private void chooseIndent() {
        new Sheet.Builder(this)
                .title("Tab 들여쓰기")
                .subtitle("지금: " + prefs.indent().label)
                .item("tab", "탭 문자", "Makefile·Go·git config", R.drawable.ic_check)
                .item("two", "공백 2칸", "JS·TS·YAML", 0)
                .item("four", "공백 4칸", "Python·Java·C", 0)
                .item("eight", "공백 8칸", "옛 C 스타일", 0)
                .show(id -> {
                    switch (id) {
                        case "tab": prefs.indent(Edit.Indent.TAB); break;
                        case "two": prefs.indent(Edit.Indent.TWO); break;
                        case "four": prefs.indent(Edit.Indent.FOUR); break;
                        case "eight": prefs.indent(Edit.Indent.EIGHT); break;
                        default: return;
                    }
                    toast("Tab: " + prefs.indent().label);
                });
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

    /**
     * Replace the current match, or every match.
     *
     * <p>The replacement is a plain string, not a pattern: `$1` and backreferences are a
     * feature of a regex engine, and a phone find bar that silently interprets `$` would
     * surprise every user who typed a price. The replacement is taken literally, which is what
     * "바꾸기" means to anyone who is not writing sed.
     */
    private void doReplace(boolean all) {
        String needle = findInput.getText().toString();
        String replacement = replaceInput.getText().toString();
        if (needle.isEmpty()) {
            return;
        }
        String text = editor.getText().toString();

        if (all) {
            List<Edit.Match> found = Edit.findAll(text, needle, false);
            if (found.isEmpty()) {
                toast("바꿀 것이 없습니다");
                return;
            }
            // Build backwards so earlier offsets stay valid: replacing front to back would shift
            // every later match by the length difference.
            StringBuilder out = new StringBuilder(text);
            for (int i = found.size() - 1; i >= 0; i--) {
                Edit.Match match = found.get(i);
                out.replace(match.start, match.end, replacement);
            }
            applying = true;
            editor.setText(out.toString());
            applying = false;
            undo.record(text, editor.getSelectionStart(), System.currentTimeMillis(), "replace");
            runFind(needle, false);
            updateStatus();
            toast(found.size() + "개를 바꿨습니다");
            return;
        }

        int start = editor.getSelectionStart();
        int end = editor.getSelectionEnd();
        // One replace uses the selection when it is exactly the match; otherwise it jumps to
        // the next match first, so a tap is never a no-op.
        boolean selected = end > start
                && text.substring(Math.min(start, end), Math.max(start, end))
                        .equalsIgnoreCase(needle);
        if (!selected) {
            doFindNext();
            start = editor.getSelectionStart();
            end = editor.getSelectionEnd();
            if (end <= start) {
                return;
            }
        }
        undo.record(text, start, System.currentTimeMillis(), "replace");
        editor.getText().replace(Math.min(start, end), Math.max(start, end), replacement);
        runFind(needle, false);
        doFindNext();
        updateStatus();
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
                // A binary file in a text editor is a screen of nothing with a status line
                // saying why. Say it where the eye already is, and say what to do instead.
                loaded = "";
                editor.setEnabled(false);
                editor.setVisibility(View.GONE);
                status.setText("바이너리 파일 · " + Fmt.size(bytes.length));
                showPlaceholder("바이너리 파일입니다\n\n"
                        + "텍스트가 아니므로 편집할 수 없습니다.\n"
                        + "다른 앱으로 열려면 목록에서 이 파일을 길게 눌러 '앱으로 열기'를 쓰세요.");
                return;
            }
            applying = true;
            editor.setText(loaded);
            applying = false;
            TabSpan.apply(editor);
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

    /**
     * A centred message in place of the editor.
     *
     * <p>For the two cases where there is nothing to edit: a binary file, and an empty one. Both
     * used to leave a blank page, which reads as a failure rather than a fact.
     */
    private void showPlaceholder(String message) {
        if (placeholder != null) {
            placeholder.setText(message);
            return;
        }
        placeholder = new TextView(this);
        placeholder.setText(message);
        placeholder.setTextColor(getColor(R.color.fg_faint));
        placeholder.setTextSize(13);
        placeholder.setGravity(Gravity.CENTER);
        placeholder.setPadding(dp(32), dp(28), dp(32), dp(28));
        placeholder.setLineSpacing(dp(4), 1.1f);
        editorHost.addView(placeholder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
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
