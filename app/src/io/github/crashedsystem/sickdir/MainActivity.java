package io.github.crashedsystem.sickdir;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * The folder browser.
 *
 * <p>Navigation is path-based and the back gesture walks up the tree, which is the one
 * behaviour a file manager cannot get wrong. Selection is entered only by a long press, so a
 * tap always means "open".
 */
public final class MainActivity extends Activity {

    /** Optional start path, so another app (or a test) can open a specific folder. */
    static final String EXTRA_START_PATH = "io.github.crashedsystem.sickdir.START_PATH";

    private Prefs prefs;
    private TokenBridge bridge;
    private Api api;
    private EntryAdapter adapter;
    private GridAdapter gridAdapter;
    private Thumbs thumbs;

    private ListView list;
    private GridView grid;
    private View empty;
    private TextView emptyTitle;
    private TextView emptyHint;
    private ProgressBar spinner;
    private TextView title;
    private TextView subtitle;

    private String currentPath = "~";
    private String parentPath;
    /** Where the user came from, so back retraces the visit rather than guessing a parent. */
    private final Trail trail = new Trail();
    /** Set when the user is mid-search; back returns to the folder instead of the tree. */
    private boolean searching;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = new Prefs(this);
        bridge = new TokenBridge(this);

        list = findViewById(R.id.list);
        grid = findViewById(R.id.grid);
        empty = findViewById(R.id.empty);
        emptyTitle = findViewById(R.id.emptyTitle);
        emptyHint = findViewById(R.id.emptyHint);
        spinner = findViewById(R.id.spinner);
        title = findViewById(R.id.title);
        subtitle = findViewById(R.id.subtitle);

        adapter = new EntryAdapter();
        list.setAdapter(adapter);

        gridAdapter = new GridAdapter();
        grid.setAdapter(gridAdapter);
        grid.setOnItemClickListener(this::onGridClick);
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            gridAdapter.toggle(gridAdapter.get(position));
            refreshSelectionUi();
            return true;
        });
        list.setOnItemClickListener(this::onRowClick);
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            adapter.toggle(adapter.get(position));
            refreshSelectionUi();
            return true;
        });

        Insets.apply(findViewById(android.R.id.content));

        // Without this, the back gesture on Android 13+ never reaches handleBack(): the
        // predictive back system calls the registered callback, not onBackPressed().
        Back.install(this, this::handleBack);

        findViewById(R.id.btnMenu).setOnClickListener(this::showMenu);
        findViewById(R.id.btnSearch).setOnClickListener(v -> promptSearch());
        findViewById(R.id.fab).setOnClickListener(v -> promptNewFolder());

        currentPath = prefs.lastPath();
        String requested = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_START_PATH);
        if (requested != null && !requested.isEmpty()) {
            currentPath = requested;
        }
        if (!ensureToken()) {
            return;
        }
        thumbs = new Thumbs(prefs.port(), prefs.token());
        // A START_PATH that names a file opens it the way a tap would, so the editor and the
        // preview are reachable from outside the app (a script, another app, a check).
        if (requested != null && !requested.isEmpty()) {
            openPathIfFile(requested);
            return;
        }
        trail.push(currentPath);
        load(currentPath);
    }

    // ------------------------------------------------------------------ token

    /**
     * Make sure there is a token to talk to the daemon with.
     *
     * <p>Order matters: retry the bridge first, because the daemon may have been restarted
     * after {@code reset-token}; only then fall back to what was stored, and only then ask.
     */
    private boolean ensureToken() {
        TokenBridge.Result result = bridge.read();
        if (result.found) {
            if (bridge.changedSinceLastSeen(result.token) || !result.token.equals(prefs.token())) {
                prefs.token(result.token);
                api = new Api(prefs.port(), result.token);
                return true;
            }
            api = new Api(prefs.port(), prefs.token());
            return true;
        }
        if (prefs.hasToken()) {
            // A stored token with no daemon is the "I rebooted the phone" case. Ask for it
            // before giving up, so the user does not have to know the keeper exists.
            api = new Api(prefs.port(), prefs.token());
            Io.read(() -> Boot.requestStart(prefs.port(), prefs.token()), up -> {
                if (up) {
                    load(currentPath);
                } else {
                    showSetup("데몬이 응답하지 않습니다 (포트 " + prefs.port() + ").\n"
                            + "Termux 에서 실행해 주세요:\n  " + Boot.manualCommand());
                }
            }, error -> showSetup("데몬이 응답하지 않습니다 (포트 " + prefs.port() + ")"));
            return true;
        }
        api = null;
        showSetup(result.detail);
        return false;
    }

    private void showSetup(String detail) {
        spinner.setVisibility(View.GONE);
        list.setVisibility(View.GONE);
        empty.setVisibility(View.VISIBLE);
        emptyTitle.setText("데몬에 연결되지 않았습니다");
        emptyHint.setText(detail
                + "\n\nTermux 에서 아래를 실행한 뒤 다시 열어 주세요:\n"
                + "sickdird token > /sdcard/Download/sickdir-token");

        AlertDialog.Builder b = new AlertDialog.Builder(this, R.style.DialogTheme);
        b.setTitle("연결 설정");
        b.setMessage(detail);
        b.setPositiveButton("저장소 권한", (d, w) -> {
            try {
                startActivity(TokenBridge.allFilesIntent());
            } catch (Exception e) {
                Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        b.setNeutralButton("다시 읽기", (d, w) -> {
            if (ensureToken()) {
                list.setVisibility(View.VISIBLE);
                empty.setVisibility(View.GONE);
                load(currentPath);
            } else {
                showSetup(bridge.read().detail);
            }
        });
        b.setNegativeButton("토큰 직접 입력", (d, w) -> promptManualToken());
        b.show();
    }

    private void promptManualToken() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        EditText input = new EditText(this);
        input.setHint("64자 토큰");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setTextColor(getColor(R.color.fg));
        box.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("토큰 입력")
                .setView(box)
                .setPositiveButton("연결", (d, w) -> {
                    String token = input.getText().toString().trim();
                    prefs.token(token);
                    api = new Api(prefs.port(), token);
                    list.setVisibility(View.VISIBLE);
                    empty.setVisibility(View.GONE);
                    load(currentPath);
                })
                .setNegativeButton("취소", null)
                .show();
    }

    // ------------------------------------------------------------------ listing

    private void load(String path) {
        load(path, false);
    }

    /** Enter a folder the user chose, recording it in the trail. */
    private void enter(String path) {
        trail.push(path);
        load(path);
    }

    private void load(String path, boolean keepSelection) {
        if (api == null) {
            return;
        }
        spinner.setVisibility(View.VISIBLE);
        empty.setVisibility(View.GONE);
        final String requested = path;
        Io.read(
                () -> api.list(requested, prefs.sort(), prefs.hidden()),
                listing -> {
                    spinner.setVisibility(View.GONE);
                    currentPath = listing.path;
                    parentPath = listing.parent;
                    searching = false;
                    prefs.lastPath(listing.path);
                    if (trail.current() == null) {
                        trail.push(listing.path);
                    } else if (!requested.equals(listing.path)) {
                        // The daemon answered with a canonical path (`~` -> the absolute home),
                        // so the entry the user pushed is not the one we now hold.
                        trail.replaceTop(listing.path);
                    }
                    if (!keepSelection) {
                        adapter.clearSelection();
                    }
                    adapter.setItems(listing.entries);
                    gridAdapter.setThumbs(thumbs);
                    gridAdapter.setItems(listing.entries);
                    updateHeader(listing.name, listing.path, listing.dirs, listing.files);
                    updateEmpty(listing.entries.isEmpty());
                    refreshSelectionUi();
                    applyLayout();
                    // Only when there is a row to select: calling this on an empty list asks
                    // AbsListView for item 0's id and it indexes the adapter unconditionally.
                    if (!listing.entries.isEmpty()) {
                        list.setSelection(0);
                    }
                },
                error -> {
                    spinner.setVisibility(View.GONE);
                    // A folder that vanished (deleted from Termux, storage unmounted) is
                    // recoverable: step up rather than leaving the screen stuck on an error.
                    if (currentPath != null && !currentPath.equals(requested)) {
                        load(currentPath);
                        return;
                    }
                    updateEmpty(true);
                    showError("목록을 읽을 수 없습니다", error);
                });
    }

    private void updateHeader(String name, String path, int dirs, int files) {
        title.setText(name == null || name.isEmpty() ? "sickdir" : name);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        subtitle.setText(Fmt.shortPath(path, 54) + " · " + Fmt.count(dirs, files));
    }

    private void updateEmpty(boolean isEmpty) {
        if (!isEmpty) {
            empty.setVisibility(View.GONE);
            return;
        }
        empty.setVisibility(View.VISIBLE);
        emptyTitle.setText("폴더가 비어 있습니다");
        emptyHint.setText("아래 + 버튼으로 새 폴더를 만들 수 있습니다");
    }

    private void refreshSelectionUi() {
        int count = adapter.selectedCount();
        if (count == 0) {
            title.setTypeface(Typeface.DEFAULT_BOLD);
            if (parentPath != null) {
                subtitle.setText(Fmt.shortPath(currentPath, 54));
            }
            return;
        }
        title.setText(count + "개 선택");
        List<String> names = new ArrayList<>();
        for (String path : adapter.selectedPaths()) {
            names.add(Fmt.baseName(path));
        }
        subtitle.setText(android.text.TextUtils.join(", ", names.subList(0, Math.min(3, names.size())))
                + (names.size() > 3 ? " 외 " + (names.size() - 3) + "개" : ""));
    }

    // ------------------------------------------------------------------ row actions

    private void onRowClick(AdapterView<?> parent, View view, int position, long id) {
        Api.Entry entry = adapter.get(position);
        if (adapter.isSelecting()) {
            adapter.toggle(entry);
            refreshSelectionUi();
            return;
        }
        if (entry.isDir()) {
            enter(entry.path);
            return;
        }
        openFile(entry);
    }

    private void onGridClick(AdapterView<?> parent, View view, int position, long id) {
        Api.Entry entry = gridAdapter.get(position);
        if (gridAdapter.isSelecting()) {
            gridAdapter.toggle(entry);
            refreshSelectionUi();
            return;
        }
        if (entry.isDir()) {
            enter(entry.path);
            return;
        }
        openFile(entry);
    }

    /**
     * Show the layout the user last chose, and only offer the grid when it would help: a
     * grid of nine folders with no pictures is worse than the list.
     */
    private void applyLayout() {
        boolean gridMode = prefs.grid() && hasImages();
        grid.setVisibility(gridMode ? View.VISIBLE : View.GONE);
        list.setVisibility(gridMode ? View.GONE : View.VISIBLE);
        // The empty state and the spinner sit above both, so nothing to do for them here.
    }

    private boolean hasImages() {
        for (Api.Entry entry : adapter.items()) {
            if ("image".equals(entry.preview)) {
                return true;
            }
        }
        return false;
    }

    private void toggleLayout() {
        if (!hasImages()) {
            toast("이 폴더에는 미리 볼 사진이 없습니다");
            return;
        }
        prefs.grid(!prefs.grid());
        applyLayout();
    }

    private void openFile(Api.Entry entry) {
        if ("none".equals(entry.preview) || "archive".equals(entry.preview)) {
            showInfo(entry);
            return;
        }
        if ("text".equals(entry.preview) || "code".equals(entry.preview)) {
            openEditor(entry);
            return;
        }
        Intent intent = new Intent(this, PreviewActivity.class);
        intent.putExtra(PreviewActivity.EXTRA_PATH, entry.path);
        intent.putExtra(PreviewActivity.EXTRA_NAME, entry.name);
        intent.putExtra(PreviewActivity.EXTRA_KIND, entry.preview);
        intent.putExtra(PreviewActivity.EXTRA_SIZE, entry.size);
        intent.putExtra(PreviewActivity.EXTRA_PORT, prefs.port());
        intent.putExtra(PreviewActivity.EXTRA_TOKEN, prefs.token());
        startActivity(intent);
    }

    /** Open `path` directly when it is a file; otherwise fall through to listing it. */
    private void openPathIfFile(String path) {
        Io.read(() -> api.list(path, prefs.sort(), prefs.hidden()), listing -> {
            // `list` on a file returns an error, so reaching the success branch means it is a
            // folder.
            //
            // Opened from outside at a deep folder, back should walk up rather than quit: the
            // parent chain is known from the listing, so the trail starts there. Without this
            // the first back press left the app, which is not what "back" means in a file
            // manager.
            List<String> chain = new ArrayList<>();
            String parent = listing.parent;
            while (parent != null && chain.size() < Trail.LIMIT && !parent.equals(listing.path)) {
                chain.add(0, parent);
                // One more parent is only knowable by asking; two levels of context is enough
                // for a deep link, and the first listing already gave us the immediate one.
                break;
            }
            for (String step : chain) {
                trail.push(step);
            }
            trail.push(listing.path);
            load(listing.path);
        }, error -> Io.read(() -> api.stat(path), entry -> {
            if (entry == null) {
                load(currentPath);
                return;
            }
            openFile(entry);
            finish();
        }, ignored -> load(currentPath)));
    }

    private void openEditor(Api.Entry entry) {
        Intent intent = new Intent(this, EditorActivity.class);
        intent.putExtra(EditorActivity.EXTRA_PATH, entry.path);
        intent.putExtra(EditorActivity.EXTRA_NAME, entry.name);
        intent.putExtra(EditorActivity.EXTRA_PORT, prefs.port());
        intent.putExtra(EditorActivity.EXTRA_TOKEN, prefs.token());
        startActivity(intent);
    }

    private void showInfo(Api.Entry entry) {
        String message = entry.path
                + "\n\n" + Fmt.size(entry.size)
                + "  ·  " + entry.mtimeText
                + (entry.mime.isEmpty() ? "" : "\n" + entry.mime);
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(entry.name)
                .setMessage(message)
                .setPositiveButton("닫기", null)
                .setNeutralButton("복사 경로", (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("path", entry.path));
                    toast("경로를 복사했습니다");
                })
                .show();
    }

    // ------------------------------------------------------------------ menu

    private void showMenu(View anchor) {
        if (api == null) {
            showSetup(bridge.read().detail);
            return;
        }
        PopupMenu menu = new PopupMenu(this, anchor);
        Menu m = menu.getMenu();

        if (adapter.isSelecting()) {
            m.add(0, 1, 0, "이동…");
            m.add(0, 2, 1, "이름 변경…");
            m.add(0, 3, 2, "삭제");
            if (adapter.selectedCount() == 1) {
                m.add(0, 5, 3, "편집");
            }
            m.add(0, 4, 4, "선택 해제");
        } else {
            m.add(0, 10, 0, "새 폴더");
            m.add(0, 11, 1, "새 파일");
            m.add(0, 12, 2, "정렬: " + sortLabel(prefs.sort()));
            m.add(0, 13, 3, prefs.hidden() ? "숨김 파일 숨기기" : "숨김 파일 보기");
            m.add(0, 17, 3, prefs.grid() ? "목록으로 보기" : "격자로 보기");
            m.add(0, 14, 4, "새로고침");
            m.add(0, 15, 5, "루트로 이동");
            m.add(0, 16, 6, "연결 상태");
        }

        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: promptMove(); return true;
                case 2: promptRename(); return true;
                case 3: confirmDelete(); return true;
                case 5: promptEditSelected(); return true;
                case 4: adapter.clearSelection(); refreshSelectionUi(); return true;
                case 10: promptNewFolder(); return true;
                case 11: promptNewFile(); return true;
                case 12: cycleSort(); return true;
                case 13: prefs.hidden(!prefs.hidden()); load(currentPath); return true;
                case 17: toggleLayout(); return true;
                case 14: load(currentPath, true); return true;
                case 15: showRoots(); return true;
                case 16: showConnection(); return true;
                default: return false;
            }
        });
        menu.show();
    }

    private static String sortLabel(String sort) {
        switch (sort) {
            case "mtime": return "수정일";
            case "size": return "크기";
            case "ext": return "종류";
            default: return "이름";
        }
    }

    private void cycleSort() {
        String next;
        switch (prefs.sort()) {
            case "name": next = "mtime"; break;
            case "mtime": next = "size"; break;
            case "size": next = "ext"; break;
            default: next = "name"; break;
        }
        prefs.sort(next);
        load(currentPath, true);
        toast("정렬: " + sortLabel(next));
    }

    private void showRoots() {
        Io.read(api::roots, roots -> {
            String[] labels = new String[roots.size()];
            for (int i = 0; i < roots.size(); i++) {
                labels[i] = roots.get(i).label + "\n" + roots.get(i).path;
            }
            new AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle("루트")
                    .setItems(labels, (d, which) -> {
                        String path = roots.get(which).path;
                        trail.clear();
                        trail.push(path);
                        load(path);
                    })
                    .setNegativeButton("취소", null)
                    .show();
        }, error -> showError("루트를 읽을 수 없습니다", error));
    }

    private void showConnection() {
        Io.read(api::health, health -> {
            String message = "pid " + health.optInt("pid")
                    + "\n포트 " + prefs.port()
                    + "\n가동 " + health.optLong("uptime_secs") + "초"
                    + "\n요청 " + health.optLong("requests") + "회";
            new AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle("연결됨")
                    .setMessage(message)
                    .setPositiveButton("닫기", null)
                    .setNeutralButton("토큰 다시 읽기", (d, w) -> {
                        prefs.token("");
                        if (ensureToken()) {
                            load(currentPath);
                            toast("토큰을 다시 읽었습니다");
                        } else {
                            showSetup(bridge.read().detail);
                        }
                    })
                    .show();
        }, error -> {
            new AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle("연결 실패")
                    .setMessage(String.valueOf(error.getMessage())
                            + "\n\nTermux 에서 `sickdird status` 를 확인해 주세요.")
                    .setPositiveButton("닫기", null)
                    .setNeutralButton("토큰 다시 읽기", (d, w) -> {
                        prefs.token("");
                        ensureToken();
                        load(currentPath);
                    })
                    .show();
        });
    }

    // ------------------------------------------------------------------ mutations

    private void promptNewFolder() {
        promptName("새 폴더", "", name -> Io.write(() -> {
            api.mkdir(currentPath, name);
            return name;
        }, created -> {
            load(currentPath, true);
            toast("폴더를 만들었습니다: " + created);
        }, error -> showError("폴더를 만들 수 없습니다", error)));
    }

    private void promptNewFile() {
        promptName("새 파일", "", name -> Io.write(() -> {
            api.writeText(currentPath + "/" + name, "", false);
            return name;
        }, created -> {
            load(currentPath, true);
            toast("파일을 만들었습니다: " + created);
        }, error -> showError("파일을 만들 수 없습니다", error)));
    }

    private void promptRename() {
        List<String> paths = adapter.selectedPaths();
        if (paths.isEmpty()) {
            return;
        }
        if (paths.size() > 1) {
            toast("이름은 한 번에 하나만 바꿀 수 있습니다");
            return;
        }
        String path = paths.get(0);
        promptName("이름 변경", Fmt.baseName(path), name -> Io.write(() -> {
            api.rename(path, name);
            return name;
        }, renamed -> {
            adapter.clearSelection();
            refreshSelectionUi();
            load(currentPath, true);
        }, error -> showError("이름을 바꿀 수 없습니다", error)));
    }

    private void confirmDelete() {
        List<String> paths = adapter.selectedPaths();
        if (paths.isEmpty()) {
            return;
        }
        String what = paths.size() == 1
                ? Fmt.baseName(paths.get(0))
                : paths.size() + "개 항목";
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("삭제")
                .setMessage(what + "을(를) 지울까요?\n\n되돌릴 수 없습니다.")
                .setPositiveButton("삭제", (d, w) -> {
                    List<String> targets = new ArrayList<>(paths);
                    Io.write(() -> {
                        api.delete(targets);
                        return targets.size();
                    }, count -> {
                        adapter.clearSelection();
                        refreshSelectionUi();
                        load(currentPath, true);
                        toast(count + "개를 지웠습니다");
                    }, error -> showError("삭제할 수 없습니다", error));
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void promptEditSelected() {
        List<String> paths = adapter.selectedPaths();
        if (paths.size() != 1) {
            return;
        }
        String path = paths.get(0);
        for (Api.Entry entry : adapter.items()) {
            if (entry.path.equals(path)) {
                openEditor(entry);
                return;
            }
        }
    }

    private void promptMove() {
        List<String> paths = adapter.selectedPaths();
        if (paths.isEmpty()) {
            return;
        }
        // Moving is "pick a destination folder", so the dialog browses instead of asking for
        // a typed path: nobody wants to type a Termux path on a phone keyboard.
        FolderPicker.pick(this, api, currentPath, destination -> {
            if (destination == null) {
                return;
            }
            List<String> targets = new ArrayList<>(paths);
            Io.write(() -> {
                for (String path : targets) {
                    api.copyOrMove(path, destination, true);
                }
                return targets.size();
            }, count -> {
                adapter.clearSelection();
                refreshSelectionUi();
                load(currentPath, true);
                toast(count + "개를 옮겼습니다");
            }, error -> showError("옮길 수 없습니다", error));
        });
    }

    // ------------------------------------------------------------------ search

    private void promptSearch() {
        EditText input = new EditText(this);
        input.setHint("이름의 일부");
        input.setSingleLine(true);
        input.setTextColor(getColor(R.color.fg));
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad / 2, pad, pad / 2);

        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("검색: " + Fmt.shortPath(currentPath, 40))
                .setView(input)
                .setPositiveButton("검색", (d, w) -> {
                    String query = input.getText().toString().trim();
                    if (!query.isEmpty()) {
                        runSearch(query);
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void runSearch(String query) {
        spinner.setVisibility(View.VISIBLE);
        list.setVisibility(View.GONE);
        empty.setVisibility(View.GONE);
        final String root = currentPath;
        Io.read(() -> api.search(root, query, 400), results -> {
            spinner.setVisibility(View.GONE);
            list.setVisibility(View.VISIBLE);
            searching = true;
            adapter.clearSelection();
            adapter.setItems(results);
            title.setText("\"" + query + "\"");
            subtitle.setText(results.size() + "개 결과 · " + Fmt.shortPath(root, 40));
            updateEmpty(results.isEmpty());
            if (results.isEmpty()) {
                emptyTitle.setText("결과가 없습니다");
                emptyHint.setText("\"" + query + "\" 와(과) 이름이 맞는 항목이 없습니다");
            }
        }, error -> {
            spinner.setVisibility(View.GONE);
            list.setVisibility(View.VISIBLE);
            load(currentPath);
            showError("검색할 수 없습니다", error);
        });
    }

    // ------------------------------------------------------------------ helpers

    private void promptName(String title, String initial, NameSink sink) {
        EditText input = new EditText(this);
        input.setText(initial);
        input.setSingleLine(true);
        input.setSelectAllOnFocus(true);
        input.setTextColor(getColor(R.color.fg));
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad / 2, pad, pad / 2);

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("확인", null)
                .setNegativeButton("취소", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        input.setError("이름이 비었습니다");
                        return;
                    }
                    if (name.contains("/")) {
                        input.setError("이름에 / 는 쓸 수 없습니다");
                        return;
                    }
                    dialog.dismiss();
                    sink.accept(name);
                }));
        dialog.show();
        input.requestFocus();
    }

    private interface NameSink {
        void accept(String name);
    }

    private void showError(String headline, Throwable error) {
        String detail = error == null ? "" : String.valueOf(error.getMessage());
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(headline)
                .setMessage(detail)
                .setPositiveButton("확인", null)
                .show();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onBackPressed() {
        handleBack();
    }

    /**
     * One handler for both back paths (the API 33+ callback and the older key press).
     *
     * <p>Order: undo a selection, leave a search, walk the folder trail, then leave the app.
     * Selection and search come first because both are things the user just did, and stepping
     * out of the folder to cancel them would lose their place.
     */
    private void handleBack() {
        // The decision itself lives in BackSteps so the ordering can be tested without a
        // device; this method only carries it out.
        BackSteps.Step step = BackSteps.decide(adapter.isSelecting(), searching, trail);
        switch (step.action) {
            case CLEAR_SELECTION:
                adapter.clearSelection();
                refreshSelectionUi();
                break;
            case LEAVE_SEARCH:
                searching = false;
                load(currentPath, true);
                break;
            case LOAD:
                load(step.path);
                break;
            case EXIT:
            default:
                if (Build.VERSION.SDK_INT < 33) {
                    super.onBackPressed();
                } else {
                    // On 33+ the system callback is what finishes the task; calling
                    // onBackPressed() there would be ignored.
                    finish();
                }
                break;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (api == null) {
            // Returning from the all-files settings screen is the common path here.
            if (ensureToken()) {
                list.setVisibility(View.VISIBLE);
                empty.setVisibility(View.GONE);
                load(currentPath);
            }
            return;
        }
        // The token can be rotated while the app is backgrounded; picking it up here means the
        // user never has to relaunch after `sickdird reset-token`.
        TokenBridge.Result result = bridge.read();
        if (result.found && bridge.changedSinceLastSeen(result.token)) {
            prefs.token(result.token);
            api = new Api(prefs.port(), result.token);
            load(currentPath, true);
        }
    }
}
