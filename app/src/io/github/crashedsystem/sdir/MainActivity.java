package io.github.crashedsystem.sdir;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * The browser, in the shape of a Finder window.
 *
 * <p>Four things a file manager needs that a list of rows does not give you: places on the left
 * so a known folder is one tap, a breadcrumb so you can see and jump the path, a view switch
 * because pictures want a grid and names want a list, and a status line saying how much is
 * here. All four are on screen at once.
 *
 * <p>Navigation state is a {@link Trail}, not a single parent: back retraces where you were.
 */
public final class MainActivity extends Activity {

    /** Optional start path, so another app (or a test) can open a specific folder. */
    static final String EXTRA_START_PATH = "io.github.crashedsystem.sdir.START_PATH";

    private Prefs prefs;
    /** The token the launching intent carried, if any. Consumed once. */
    private String intentToken;
    private TokenBridge bridge;
    private Api api;
    private EntryAdapter adapter;
    private TileAdapter tileAdapter;
    private TileAdapter galleryAdapter;
    private Thumbs thumbs;

    private ListView list;
    private GridView grid;
    private View empty;
    private TextView emptyTitle;
    private TextView emptyHint;
    private ProgressBar spinner;
    private TextView title;
    private TextView statusLeft;
    private TextView statusRight;
    private LinearLayout crumbs;
    private LinearLayout placeList;
    private View drawerPanel;
    private View scratch;
    private ImageView btnView;
    private TextView drawerInfo;

    private String currentPath = "~";
    private String parentPath;
    private final Trail trail = new Trail();
    private boolean searching;
    private boolean drawerOpen;
    /** False when the current folder is inside a read-only root (the Termux data directory). */
    private boolean writableHere = true;
    /** The machine being browsed, or null for this phone. */
    private String currentHost;
    /** The machine the clipboard's files came from, so a paste knows whether to upload. */
    private String clipboardHost;
    /** True while browsing system paths through Shizuku instead of the local roots. */
    private boolean systemMode;
    /** Last known system-access status, so the settings row can label itself without a request. */
    private JSONObject cachedSystemStatus;
    /** Files waiting for a folder to be pasted into. Lives as long as the screen does. */
    private final Clipboard clipboard = new Clipboard();
    /** Open tabs, in strip order. Never empty: closing the last one opens the start folder. */
    private final java.util.List<Tab> tabs = new java.util.ArrayList<>();
    private Tab activeTab;
    private LinearLayout tabStrip;
    private View tabStripScroll;
    private View searchBar;
    private View toolbar;
    private EditText searchInput;
    private TextView searchScope;
    private View pasteBar;
    private TextView pasteHint;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = new Prefs(this);
        intentToken = getIntent() == null ? null
                : getIntent().getStringExtra(TokenBridge.EXTRA_TOKEN);
        bridge = new TokenBridge(this);

        list = findViewById(R.id.list);
        grid = findViewById(R.id.grid);
        empty = findViewById(R.id.empty);
        emptyTitle = findViewById(R.id.emptyTitle);
        emptyHint = findViewById(R.id.emptyHint);
        spinner = findViewById(R.id.spinner);
        title = findViewById(R.id.title);
        statusLeft = findViewById(R.id.statusLeft);
        statusRight = findViewById(R.id.statusRight);
        crumbs = findViewById(R.id.crumbs);
        placeList = findViewById(R.id.placeList);
        findViewById(R.id.drawerSettings).setOnClickListener(v -> showSettings());
        drawerPanel = findViewById(R.id.drawerPanel);
        scratch = findViewById(R.id.scratch);
        btnView = findViewById(R.id.btnView);
        drawerInfo = findViewById(R.id.drawerInfo);
        searchBar = findViewById(R.id.searchBar);
        toolbar = findViewById(R.id.toolbar);
        searchInput = findViewById(R.id.searchInput);
        searchScope = findViewById(R.id.searchScope);
        tabStrip = findViewById(R.id.tabStrip);
        tabStripScroll = findViewById(R.id.tabStripScroll);
        findViewById(R.id.btnRefresh).setOnClickListener(v -> reload());
        pasteBar = findViewById(R.id.pasteBar);
        pasteHint = findViewById(R.id.pasteHint);
        findViewById(R.id.pasteGo).setOnClickListener(v -> paste());
        findViewById(R.id.searchBack).setOnClickListener(v -> closeSearch());
        findViewById(R.id.searchClear).setOnClickListener(v -> {
            searchInput.setText("");
            searchAsYouType("");
        });
        searchInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                searchAsYouType(s.toString());
            }
        });
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            // Enter hides the keyboard but keeps the results: the query is still on screen.
            android.view.inputmethod.InputMethodManager ime =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (ime != null) {
                ime.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
            }
            return true;
        });
        findViewById(R.id.pasteCancel).setOnClickListener(v -> {
            clipboard.clear();
            updatePasteBar();
        });

        adapter = new EntryAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(this::onRowClick);
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            adapter.toggle(adapter.get(position));
            refreshSelectionUi();
            return true;
        });

        tileAdapter = new TileAdapter(false);
        galleryAdapter = new TileAdapter(true);
        grid.setOnItemClickListener(this::onGridClick);
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            activeTiles().toggle(activeTiles().get(position));
            refreshSelectionUi();
            return true;
        });

        Back.install(this, this::handleBack);
        // targetSdk 36 draws under the status bar and the gesture handle. The content column
        // takes the inset as padding; the drawer panel takes only the top, because its bottom
        // edge is the screen edge.
        Insets.apply(findViewById(R.id.main));
        Insets.applyTop(findViewById(R.id.drawerPanel));

        findViewById(R.id.btnPlaces).setOnClickListener(v -> toggleDrawer());
        scratch.setOnClickListener(v -> closeDrawer());
        findViewById(R.id.btnMenu).setOnClickListener(this::showMenu);
        findViewById(R.id.btnSearch).setOnClickListener(v -> openSearch());
        btnView.setOnClickListener(v -> toggleLayout());

        currentPath = initialPath();
        activeTab = new Tab(currentPath, prefs.viewMode().name());
        tabs.add(activeTab);
        String requested = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_START_PATH);
        if (requested != null && !requested.isEmpty()) {
            currentPath = requested;
        }
        if (!ensureToken()) {
            return;
        }
        thumbs = new Thumbs(prefs.port(), prefs.token());
        loadPlaces();
        if (requested != null && !requested.isEmpty()) {
            openPathIfFile(requested);
            return;
        }
        trail.push(currentPath);
        load(currentPath);
    }

    /**
     * The folder to open on launch.
     *
     * <p>An explicit path from `sdir` wins (handled by the caller); otherwise the setting
     * decides. The default is the Termux home rather than "wherever I was last", because a
     * file manager that reopens in a random deep folder is disorienting, and the case where
     * returning to the last folder is useful is exactly the case `sdir` already covers.
     */
    private String initialPath() {
        switch (prefs.startMode()) {
            case LAST:
                return prefs.lastPath();
            case SHARED:
                return "/storage/emulated/0";
            case HOME:
            default:
                return "~";
        }
    }

    // ------------------------------------------------------------------ drawer

    private void toggleDrawer() {
        if (drawerOpen) {
            closeDrawer();
            return;
        }
        loadPlaces();
        drawerOpen = true;
        drawerPanel.setVisibility(View.VISIBLE);
        scratch.setVisibility(View.VISIBLE);
        drawerPanel.setTranslationX(-drawerPanel.getWidth());
        drawerPanel.animate().translationX(0).setDuration(180).start();
        scratch.setAlpha(0f);
        scratch.animate().alpha(1f).setDuration(180).start();
    }

    private void closeDrawer() {
        if (!drawerOpen) {
            return;
        }
        drawerOpen = false;
        drawerPanel.animate()
                .translationX(-drawerPanel.getWidth())
                .setDuration(150)
                .withEndAction(() -> {
                    drawerPanel.setVisibility(View.GONE);
                    scratch.setVisibility(View.GONE);
                })
                .start();
    }

    /**
     * Settings, as a sheet. Three rows is not worth a screen with its own activity, and a
     * preference that lives behind a gear icon on a second screen is a preference nobody finds.
     */
    private void showSettings() {
        closeDrawer();
        new Sheet.Builder(this)
                .title("설정")
                .subtitle("시작 폴더: " + prefs.startMode().label)
                .item("home", "Termux 홈", "권장",
                        prefs.startMode() == Prefs.StartMode.HOME
                                ? R.drawable.ic_check : R.drawable.ic_doc_home)
                .item("last", "마지막 폴더", null,
                        prefs.startMode() == Prefs.StartMode.LAST
                                ? R.drawable.ic_check : R.drawable.ic_history)
                .item("shared", "내부 저장소", "/storage/emulated/0",
                        prefs.startMode() == Prefs.StartMode.SHARED
                                ? R.drawable.ic_check : R.drawable.ic_doc_storage)
                .item("fullpath", prefs.fullPath() ? "전체 경로 숨기기" : "전체 경로 표시",
                        prefs.fullPath() ? "폴더 이름만" : "제목에 전체 경로", R.drawable.ic_route)
                .item("system", systemLabel(), systemDetail(), R.drawable.ic_shield)
                .show(id -> {
                    switch (id) {
                        case "home": prefs.startMode(Prefs.StartMode.HOME); break;
                        case "last": prefs.startMode(Prefs.StartMode.LAST); break;
                        case "shared": prefs.startMode(Prefs.StartMode.SHARED); break;
                        case "fullpath":
                            prefs.fullPath(!prefs.fullPath());
                            reload();
                            break;
                        case "system": promptSystemAccess(); break;
                        default: return;
                    }
                    toast("시작 폴더: " + prefs.startMode().label);
                });
    }

    /**
     * The drawer: two fixed places, then the user's pins.
     *
     * <p>Two sections, not one list. The first is what the app is for and never changes. The
     * second is whatever the user pinned, plus a row to pin the current folder - so the answer
     * to "where is my project" is a folder they chose rather than one the app guessed at.
     */
    private void loadPlaces() {
        if (api == null) {
            return;
        }
        Io.read(() -> {
            // One round trip for the three lists the drawer needs. The system status may fail
            // (Shizuku down); that is a fact the drawer displays, not an error that stops it.
            JSONObject sys;
            try {
                sys = api.systemStatus();
            } catch (Exception e) {
                sys = new JSONObject();
            }
            return new Object[]{api.places(), api.pins(), sys};
        }, result -> {
            @SuppressWarnings("unchecked")
            java.util.List<Api.Place> places = (java.util.List<Api.Place>) result[0];
            @SuppressWarnings("unchecked")
            java.util.List<Api.Pin> pins = (java.util.List<Api.Pin>) result[1];
            cachedSystemStatus = (JSONObject) result[2];

            placeList.removeAllViews();

            placeList.addView(sectionHeader("장소"));
            for (Api.Place place : places) {
                placeList.addView(placeRow(place.label, place.path,
                        Kinds.iconForPlace(place.icon), null));
            }

            // The remote machines are fetched alongside the places; a host that cannot be
            // reached must not stop the drawer from drawing, so a failure here is empty.
            java.util.List<Api.Host> hosts;
            try {
                hosts = api.hosts();
            } catch (Exception e) {
                hosts = java.util.Collections.emptyList();
            }
            if (!hosts.isEmpty()) {
                placeList.addView(sectionHeader("다른 컴퓨터"));
                for (Api.Host h : hosts) {
                    placeList.addView(placeRow(h.label, null, R.drawable.ic_remote, h));
                }
            }

            if (cachedSystemStatus != null && cachedSystemStatus.optBoolean("enabled")) {
                placeList.addView(sectionHeader("시스템"));
                View sys = placeRow("시스템 루트 (/)", null, R.drawable.ic_shield, "SYSTEM_ROOT");
                placeList.addView(sys);
            }

            placeList.addView(sectionHeader("고정한 폴더"));
            if (pins.isEmpty()) {
                TextView hint = new TextView(this);
                hint.setText("지금 폴더를 고정하면 여기에 나옵니다");
                hint.setTextColor(getColor(R.color.fg_faint));
                hint.setTextSize(11);
                hint.setPadding(dp(22), dp(4), dp(22), dp(10));
                placeList.addView(hint);
            }
            for (Api.Pin pin : pins) {
                placeList.addView(placeRow(pin.display(), pin.path,
                        Kinds.iconForPin(pin.icon), pin));
            }
            placeList.addView(placeRow("지금 폴더 고정", null, R.drawable.ic_pin, "PIN_CURRENT"));

            drawerInfo.setText(Fmt.shortPath(currentPath, 30));
        }, error -> drawerInfo.setText("장소를 읽을 수 없습니다"));
    }

    private TextView sectionHeader(String text) {
        TextView header = new TextView(this);
        header.setText(text);
        header.setTextSize(11);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextColor(getColor(R.color.fg_faint));
        header.setPadding(dp(22), dp(14), dp(22), dp(6));
        return header;
    }

    /**
     * One drawer row. `pin` is null for a fixed place, a Pin for a pinned folder, and the
     * string "PIN_CURRENT" for the action row.
     */
    private View placeRow(String label, String path, int icon, Object pin) {
        View row = getLayoutInflater().inflate(R.layout.row_place, placeList, false);
        ImageView iconView = row.findViewById(R.id.placeIcon);
        TextView labelView = row.findViewById(R.id.placeLabel);
        iconView.setImageResource(icon);
        labelView.setText(label);

        if (pin instanceof Api.Host) {
            Api.Host host = (Api.Host) pin;
            labelView.setTextColor(getColor(R.color.fg));
            row.setOnClickListener(v -> {
                closeDrawer();
                currentHost = host.name;
                trail.clear();
                // "" means the remote home, which the listing resolves. The trail records the
                // resolved path so back does not land on an empty string.
                trail.push(host.name + ":");
                load("");
            });
            return row;
        }

        if ("SYSTEM_ROOT".equals(pin)) {
            row.setSelected(currentPath != null && currentPath.startsWith("/") && systemMode);
            row.setOnClickListener(v -> {
                closeDrawer();
                systemMode = true;
                currentHost = null;
                trail.clear();
                trail.push("/");
                loadSystem("/");
            });
            return row;
        }

        boolean isPinAction = pin instanceof String;
        if (isPinAction) {
            labelView.setTextColor(getColor(R.color.accent));
            iconView.setAlpha(0.9f);
            row.setOnClickListener(v -> {
                pinCurrentFolder();
            });
            return row;
        }

        if (path != null) {
            row.setSelected(path.equals(currentPath));
        }
        row.setOnClickListener(v -> {
            closeDrawer();
            if (path != null) {
                trail.clear();
                trail.push(path);
                load(path);
            }
        });
        if (pin instanceof Api.Pin) {
            final Api.Pin p = (Api.Pin) pin;
            row.setOnLongClickListener(v -> {
                showPinOptions(p);
                return true;
            });
        }
        return row;
    }

    /** Pin the folder on screen, with an icon chosen from a fixed set. */
    private void pinCurrentFolder() {
        closeDrawer();
        new Sheet.Builder(this)
                .title("아이콘 선택")
                .subtitle(Fmt.baseName(currentPath))
                .item("folder", "폴더", R.drawable.ic_folder_blue)
                .item("star", "별", R.drawable.ic_pin)
                .item("image", "사진", R.drawable.ic_doc_image)
                .item("video", "동영상", R.drawable.ic_doc_video)
                .item("audio", "음악", R.drawable.ic_doc_audio)
                .item("code", "코드", R.drawable.ic_doc_code)
                .item("document", "문서", R.drawable.ic_doc_text)
                .item("download", "다운로드", R.drawable.ic_doc_download)
                .item("storage", "저장소", R.drawable.ic_doc_storage)
                .show(icon -> Io.write(() -> {
                    long id = api.addPin(currentPath);
                    api.updatePin(id, "", icon);
                    return id;
                }, id -> {
                    toast("고정했습니다");
                    loadPlaces();
                }, error -> toast("고정할 수 없습니다: " + error.getMessage())));
    }

    /** Long-press a pin: change its icon or remove it. */
    private void showPinOptions(Api.Pin pin) {
        new Sheet.Builder(this)
                .title(pin.display())
                .subtitle(Fmt.shortPath(pin.path, 44))
                .item("icon", "아이콘 변경", null, R.drawable.ic_pin)
                .danger("remove", "고정 해제", R.drawable.ic_delete)
                .show(id -> {
                    if ("remove".equals(id)) {
                        Io.write(() -> {
                            api.removePin(pin.id);
                            return pin.id;
                        }, ignored -> loadPlaces(),
                                error -> toast("해제할 수 없습니다: " + error.getMessage()));
                        return;
                    }
                    new Sheet.Builder(this)
                            .title("아이콘 선택")
                            .item("folder", "폴더", R.drawable.ic_folder_blue)
                            .item("star", "별", R.drawable.ic_pin)
                            .item("image", "사진", R.drawable.ic_doc_image)
                            .item("video", "동영상", R.drawable.ic_doc_video)
                            .item("audio", "음악", R.drawable.ic_doc_audio)
                            .item("code", "코드", R.drawable.ic_doc_code)
                            .item("document", "문서", R.drawable.ic_doc_text)
                            .item("download", "다운로드", R.drawable.ic_doc_download)
                            .item("storage", "저장소", R.drawable.ic_doc_storage)
                            .show(icon -> Io.write(() -> {
                                api.updatePin(pin.id, pin.label, icon);
                                return pin.id;
                            }, ignored -> loadPlaces(),
                                    error -> toast("바꿀 수 없습니다: " + error.getMessage())));
                });
    }

    // ------------------------------------------------------------------ listing

    /**
     * Browse a system path through Shizuku.
     *
     * <p>A separate load rather than a flag inside `load`, because the daemon answers system
     * paths from a different endpoint: they are not inside any root, so the local listing would
     * refuse them before the question was even asked.
     */
    private void loadSystem(String path) {
        spinner.setVisibility(View.VISIBLE);
        empty.setVisibility(View.GONE);
        Io.read(() -> api.systemList(path), listing -> {
            spinner.setVisibility(View.GONE);
            currentPath = listing.path;
            parentPath = listing.parent;
            systemMode = true;
            currentHost = null;
            searching = false;
            String qualified = "system:" + listing.path;
            tab().path = listing.path;
            tab().trail.push(qualified);
            renderTabs();
            adapter.setItems(listing.entries);
            tileAdapter.setThumbs(thumbs);
            tileAdapter.setItems(listing.entries);
            galleryAdapter.setThumbs(thumbs);
            galleryAdapter.setItems(listing.entries);
            title.setText(prefs.fullPath() ? listing.path
                    : (listing.name.isEmpty() ? listing.path : listing.name));
            buildCrumbs(listing.path);
            updateEmpty(listing.entries.isEmpty());
            applyLayout();
            // Everything in a system path is shell-owned; the daemon checks with rish.
            writableHere = true;
            updateStatus(listing);
            refreshSelectionUi();
            if (!listing.entries.isEmpty()) {
                list.setSelection(0);
            }
        }, error -> {
            spinner.setVisibility(View.GONE);
            updateEmpty(true);
            showError("시스템 경로를 읽을 수 없습니다", error);
        });
    }

    /**
     * Open a folder on the current machine.
     *
     * <p>An empty path means the remote home. The trail entry is written as "host:path" so a
     * back step returns to the same machine, not to whatever the phone has at that path - the
     * two machines have different filesystems and the same path on both is normal.
     */
    private void load(String path) {
        systemMode = false;
        load(path, false);
    }

    /**
     * Reload whatever is on screen, in whichever mode it was loaded.
     *
     * <p>Every call site used to say `load(currentPath, true)`, which clears systemMode and asks
     * the local endpoint - so refreshing a system folder answered "allowed range" for a path the
     * user had just been looking at. One method, so the mode cannot be lost by accident.
     */
    private void reload() {
        reload(true);
    }

    private void reload(boolean keepSelection) {
        if (systemMode) {
            loadSystem(currentPath);
        } else {
            load(currentPath, keepSelection);
        }
    }

    private void load(String path, boolean keepSelection) {
        if (api == null) {
            return;
        }
        spinner.setVisibility(View.VISIBLE);
        empty.setVisibility(View.GONE);
        final String requested = path;
        Io.read(
                () -> api.list(currentHost, requested, prefs.sort(), prefs.hidden()),
                listing -> {
                    spinner.setVisibility(View.GONE);
                    currentPath = listing.path;
                    parentPath = listing.parent;
                    searching = false;
                    prefs.lastPath(listing.path);
                    if (!keepSelection) {
                        adapter.clearSelection();
                        tileAdapter.clearSelection();
                        galleryAdapter.clearSelection();
                    }
                    adapter.setItems(listing.entries);
                    tileAdapter.setThumbs(thumbs);
                    tileAdapter.setItems(listing.entries);
                    galleryAdapter.setThumbs(thumbs);
                    galleryAdapter.setItems(listing.entries);
                    String label = listing.name == null || listing.name.isEmpty()
                            ? "sdir" : listing.name;
                    if (prefs.fullPath()) {
                        // The whole path, with the machine in front when there is one.
                        label = listing.isRemote()
                                ? listing.host + ":" + listing.path : listing.path;
                    } else if (listing.isRemote()) {
                        label = label + "  ·  " + listing.host;
                    }
                    title.setText(label);
                    buildCrumbs(listing.isRemote() ? listing.path : listing.path);
                    updateEmpty(listing.entries.isEmpty());
                    applyLayout();
                    updateWritable(listing.path);
                    updateStatus(listing);
                    updatePasteBar();
                    refreshSelectionUi();
                    loadPlaces();
                    if (!listing.entries.isEmpty()) {
                        list.setSelection(0);
                    }
                },
                error -> {
                    spinner.setVisibility(View.GONE);
                    if (currentPath != null && !currentPath.equals(requested)) {
                        load(currentPath);
                        return;
                    }
                    updateEmpty(true);
                    showError("목록을 읽을 수 없습니다", error);
                });
    }

    /**
     * Breadcrumb: the real path, one chip per segment, ending at the folder you are in.
     *
     * <p>Two things it must not do, both of which it did before. It must not label the root
     * with the app's name - a breadcrumb that starts "sdir" tells you nothing about where you
     * are. And it must not collapse the middle with an ellipsis that jumps somewhere the user
     * never chose: a path is a series of folders, and every chip has to be one of them.
     *
     * <p>When the path is longer than the screen, the leading segments are dropped rather than
     * the trailing ones. The last chips are where you are; the first are context you already
     * know, and a horizontal scroll reaches them.
     */
    /**
     * The breadcrumb: the tail of the path, with the current folder left out.
     *
     * <p>Three things it used to do wrong. It repeated the folder name the title already shows
     * (`home` twice, one above the other). It always drew a leading `/` chip that goes nowhere a
     * file manager's user wants to go. And it never collapsed, so a Termux path spent a fifth of
     * the screen on `data / data / com.termux`.
     *
     * <p>Now it shows at most two ancestors, each tappable, starting with an ellipsis when there
     * are more. The current folder is the title, so it is not here.
     */
    private void buildCrumbs(String path) {
        crumbs.removeAllViews();
        if (path == null || path.isEmpty()) {
            return;
        }

        List<String[]> segments = new ArrayList<>();
        StringBuilder accumulate = new StringBuilder();
        for (String segment : path.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            accumulate.append('/').append(segment);
            segments.add(new String[]{segment, accumulate.toString()});
        }
        if (segments.size() <= 1) {
            // At the root there is nothing above to show, and a lone "/" chip is a dead end.
            return;
        }

        // The last segment is the current folder: shown as the title, so it is dropped here.
        int lastAncestor = segments.size() - 2;
        int from = Math.max(0, lastAncestor - 1);
        if (from > 0) {
            // More than two ancestors: an ellipsis that jumps to the one just above them.
            TextView more = new TextView(this);
            more.setText("…");
            more.setTextSize(12);
            more.setTextColor(getColor(R.color.fg_faint));
            more.setPadding(dp(4), dp(2), dp(4), dp(2));
            final String target = segments.get(from - 1)[1];
            more.setOnClickListener(v -> jumpTo(target));
            crumbs.addView(more);
            crumbs.addView(separator());
        }

        for (int i = from; i <= lastAncestor; i++) {
            if (i > from) {
                crumbs.addView(separator());
            }
            TextView chip = new TextView(this);
            chip.setText(segments.get(i)[0]);
            chip.setTextSize(12);
            chip.setMaxLines(1);
            chip.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            chip.setPadding(dp(5), dp(2), dp(5), dp(2));
            chip.setTextColor(getColor(R.color.accent));
            final String target = segments.get(i)[1];
            chip.setOnClickListener(v -> jumpTo(target));
            crumbs.addView(chip);
        }
    }

    private TextView separator() {
        TextView sep = new TextView(this);
        sep.setText("/");
        sep.setTextSize(12);
        sep.setTextColor(getColor(R.color.fg_faint));
        sep.setPadding(dp(1), 0, dp(1), 0);
        return sep;
    }

    /** Move to an ancestor, keeping the back history honest. */
    private void jumpTo(String target) {
        trail.truncateTo(target);
        if (!trail.canGoBack() && !currentPath.equals(target)) {
            trail.clear();
            trail.push(target);
        }
        load(target);
    }

    /**
     * Whether the folder on screen accepts writes.
     *
     * <p>Asked once per listing instead of per action: the daemon is the authority and would
     * refuse anyway, but a menu that offers "삭제" and then answers 403 is a menu that lied.
     * The rule mirrors the daemon's: writes are allowed in the home and in shared storage,
     * not in the Termux data directory that the breadcrumb can reach.
     */
    private void updateWritable(String path) {
        if (currentHost != null) {
            // A remote folder is writable if the remote user can write; the daemon cannot know
            // that without trying, so the actions are offered and the error, if any, comes back
            // from ssh - which is the only authority anyway.
            writableHere = true;
            return;
        }
        String p = path == null ? "" : path;
        boolean home = p.startsWith("/data/data/com.termux/files/home");
        boolean shared = p.startsWith("/storage/emulated/0");
        writableHere = home || shared;
    }

    /**
     * The status line: item count on one side, size on the other.
     *
     * <p>It used to say "13개 폴더, 5개 파일" on the left and "327 B · 항목 18" on the right - the
     * same count twice in two vocabularies, and a total size that means nothing for a folder
     * listing (a folder has no size until it is walked). "18개 항목" and the sum of the files
     * that are actually listed is what a file manager's status bar says.
     */
    private void updateStatus(Api.Listing listing) {
        int total = listing.entries.size();
        statusLeft.setText(total + "개 항목");
        long bytes = 0;
        for (Api.Entry entry : listing.entries) {
            bytes += entry.size;
        }
        statusRight.setText(bytes > 0 ? Fmt.size(bytes) : "");
    }

    private void updateEmpty(boolean isEmpty) {
        if (!isEmpty) {
            empty.setVisibility(View.GONE);
            return;
        }
        empty.setVisibility(View.VISIBLE);
        emptyTitle.setText("비어 있음");
        emptyHint.setText("오른쪽 위 메뉴에서 새 폴더를 만들 수 있습니다");
    }

    private void refreshSelectionUi() {
        boolean gridMode = tilesVisible();
        int count = gridMode ? activeTiles().selectedCount() : adapter.selectedCount();
        if (count == 0) {
            title.setTypeface(Typeface.DEFAULT_BOLD);
            if (parentPath != null) {
                String name = Fmt.baseName(currentPath);
                title.setText(name.isEmpty() ? currentPath : name);
            }
            return;
        }
        title.setText(count + "개 선택");
        List<String> names = gridMode ? activeTiles().selectedPaths() : adapter.selectedPaths();
        List<String> labels = new ArrayList<>();
        for (String path : names) {
            labels.add(Fmt.baseName(path));
        }
        statusLeft.setText(TextUtils.join(", ", labels.subList(0, Math.min(2, labels.size())))
                + (labels.size() > 2 ? " 외 " + (labels.size() - 2) + "개" : ""));
    }

    // ------------------------------------------------------------------ view mode

    /**
     * The grid is only offered when there is a picture to show: a grid of nine folders is
     * worse than the list, so the button switches between list and grid-of-images and refuses
     * to pretend otherwise.
     */
    /**
     * Show the stored mode, degrading to the list when the folder has no pictures to fill a
     * gallery: a grid of nine blue folders is worse than a list of nine names.
     */
    private void applyLayout() {
        ViewMode mode = prefs.viewMode();
        if (mode == ViewMode.THUMBS && !hasImages()) {
            mode = ViewMode.LIST;
        }
        boolean tiles = mode != ViewMode.LIST;
        grid.setVisibility(tiles ? View.VISIBLE : View.GONE);
        list.setVisibility(tiles ? View.GONE : View.VISIBLE);
        if (tiles) {
            grid.setAdapter(mode == ViewMode.THUMBS ? galleryAdapter : tileAdapter);
            grid.setNumColumns(3);
        }
        btnView.setImageResource(mode.icon);
        btnView.setContentDescription(mode.label + " 보기 · 누르면 " + mode.next().label);
        // THUMBS is only reachable when the folder has pictures, so the button stays live;
        // it is dimmed only when the folder has neither.
        btnView.setAlpha(hasImages() || mode != ViewMode.THUMBS ? 1f : 0.4f);
    }

    /** Whichever tile adapter is currently shown. */
    private TileAdapter activeTiles() {
        return prefs.viewMode() == ViewMode.THUMBS ? galleryAdapter : tileAdapter;
    }

    private boolean tilesVisible() {
        return grid.getVisibility() == View.VISIBLE;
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
        ViewMode next = prefs.viewMode().next();
        if (next == ViewMode.THUMBS && !hasImages()) {
            next = ViewMode.LIST;
        }
        prefs.viewMode(next);
        applyLayout();
        toast(next.label + " 보기");
    }

    // ------------------------------------------------------------------ row actions

    private void onRowClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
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

    private void onGridClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
        Api.Entry entry = activeTiles().get(position);
        if (activeTiles().isSelecting()) {
            activeTiles().toggle(entry);
            refreshSelectionUi();
            return;
        }
        if (entry.isDir()) {
            enter(entry.path);
            return;
        }
        openFile(entry);
    }

    private void enter(String path) {
        if (systemMode) {
            trail.push("system:" + path);
            loadSystem(path);
            return;
        }
        // The trail remembers the machine, so back returns to the same one.
        trail.push(currentHost == null ? path : currentHost + ":" + path);
        load(path);
    }

    private void openFile(Api.Entry entry) {
        if ("archive".equals(entry.preview)) {
            showArchive(entry);
            return;
        }
        // What this app does with a file, in order of how much it belongs here:
        //
        //   text/code  -> the editor, because that is a file operation (read, fix, save)
        //   markdown   -> the reader, because Android has no app that renders it
        //   archive    -> extract, which is the whole point of an archive on a phone
        //   everything else -> the app that owns the format
        //
        // Images, video, audio and PDF are deliberately not previewed here. A file manager
        // that grows a viewer grows a bad viewer: codecs, seeking, background playback and
        // transport controls are each somebody's full-time product, and the phone already has
        // them installed. Handing off is the smaller, better answer.
        if ("markdown".equals(entry.preview)) {
            openMarkdown(entry);
            return;
        }
        if ("text".equals(entry.preview) || "code".equals(entry.preview)) {
            openEditor(entry);
            return;
        }
        if ("none".equals(entry.preview)) {
            // An extension this app does not know: no preview kind, no MIME worth trusting.
            // Handing it to another app usually fails (nothing claims it), and a file with an
            // unknown extension is very often a text file - a dotfile, a `.env`, a config with
            // no suffix at all. So the choice is offered rather than guessed.
            showUnknown(entry);
            return;
        }
        openExternally(entry);
    }

    /**
     * A file whose kind is unknown: offer the two things that can actually work.
     *
     * <p>Opening it externally is tried first because that is what a file manager is for, but
     * it fails silently for an unclaimed type, so the editor is one tap away rather than behind
     * an error dialog.
     */
    private void showUnknown(Api.Entry entry) {
        new Sheet.Builder(this)
                .title(entry.name)
                .subtitle(Fmt.size(entry.size) + "  ·  " + entry.path)
                .item("text", "텍스트로 열기", "편집기에서 강제로 엽니다", R.drawable.ic_doc_text)
                .item("app", "다른 앱으로 열기", null, R.drawable.ic_open_external)
                .item("info", "속성", null, R.drawable.ic_info)
                .show(id -> {
                    switch (id) {
                        case "text":
                            // Opened as text even though the daemon called it "none": the
                            // user asked, which is the only kind of authority available for a
                            // file whose type nothing knows.
                            openEditor(entry);
                            break;
                        case "app":
                            openExternally(entry);
                            break;
                        case "info":
                            showProperties(entry);
                            break;
                        default:
                            break;
                    }
                });
    }

    /**
     * Hand a file to whichever app registered for its type.
     *
     * <p>The daemon's files are in Termux's home, which this app cannot expose as a path, so
     * the file is streamed into the cache and shared as {@code content://}. Streaming matters:
     * an earlier version read the whole file into a byte array, which is why a 194 MB APK
     * failed with "파일을 읽을 수 없습니다" instead of opening.
     */
    private void openExternally(Api.Entry entry) {
        spinner.setVisibility(View.VISIBLE);
        Io.read(() -> api.stageForShare(entry.path), file -> {
            spinner.setVisibility(View.GONE);
            String mime = entry.mime == null || entry.mime.isEmpty()
                    ? api.mimeFor(entry.path) : entry.mime;
            android.net.Uri uri = ShareProvider.uriFor(file);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                // NOT createChooser: a chooser forces the picker every single time and
                // deliberately opts out of Android's "always use this app" memory. A plain
                // ACTION_VIEW lets the system resolve the default, which is what a file
                // manager should do - the second tap on the same kind of file must not ask
                // again.
                startActivity(intent);
            } catch (android.content.ActivityNotFoundException e) {
                // "No app" is a real answer, not an error: an obscure extension has no owner on
                // a fresh phone, and saying so is better than a chooser with nothing in it.
                showInfo(entry);
            }
        }, error -> {
            spinner.setVisibility(View.GONE);
            showError("파일을 넘길 수 없습니다", error);
        });
    }

    /** Open `path` directly when it is a file; otherwise list it. */
    private void openPathIfFile(String path) {
        Io.read(() -> api.list(null, path, prefs.sort(), prefs.hidden()), listing -> {
            if (listing.parent != null && !listing.parent.equals(listing.path)) {
                trail.push(listing.parent);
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

    private void openMarkdown(Api.Entry entry) {
        Intent intent = new Intent(this, MarkdownActivity.class);
        intent.putExtra(MarkdownActivity.EXTRA_PATH, entry.path);
        intent.putExtra(MarkdownActivity.EXTRA_NAME, entry.name);
        intent.putExtra(MarkdownActivity.EXTRA_PORT, prefs.port());
        intent.putExtra(MarkdownActivity.EXTRA_TOKEN, prefs.token());
        startActivity(intent);
    }

    private void openEditor(Api.Entry entry) {
        Intent intent = new Intent(this, EditorActivity.class);
        intent.putExtra(EditorActivity.EXTRA_PATH, entry.path);
        intent.putExtra(EditorActivity.EXTRA_NAME, entry.name);
        intent.putExtra(EditorActivity.EXTRA_PORT, prefs.port());
        intent.putExtra(EditorActivity.EXTRA_TOKEN, prefs.token());
        startActivity(intent);
    }

    /**
     * An archive: say what can be done with it rather than only describing the bytes.
     *
     * <p>"Open with another app" is the important one. An APK has no preview and no extract
     * step; the only useful action is handing the file to the package installer, and that is
     * what the user expects a tap to do. Android refuses a file:// URI, so it is shared through
     * a content provider from this app's cache.
     */
    private void showArchive(Api.Entry entry) {
        String detail = entry.path
                + "\n\n" + Fmt.size(entry.size)
                + "  ·  " + entry.mtimeText
                + (entry.mime.isEmpty() ? "" : "\n" + entry.mime);
        AlertDialog.Builder b = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(entry.name)
                .setMessage(detail)
                .setPositiveButton("여기에 풀기", (d, w) -> extractHere(entry))
                .setNegativeButton("닫기", null)
                .setNeutralButton("앱으로 열기", (d, w) -> openExternally(entry));
        b.show();
    }

    /** Ask the daemon to unpack beside the archive, then show the new folder. */
    private void extractHere(Api.Entry entry) {
        spinner.setVisibility(View.VISIBLE);
        Io.write(() -> api.extract(entry.path), job -> {
            spinner.setVisibility(View.GONE);
            toast("압축을 푸는 중입니다");
            pollExtract(job.optLong("job"), job.optString("dest"), 0);
        }, error -> {
            spinner.setVisibility(View.GONE);
            showError("압축을 풀 수 없습니다", error);
        });
    }

    /** Follow an extraction job until it finishes, then reload the folder. */
    private void pollExtract(long jobId, String dest, int attempt) {
        if (attempt > 600) {
            return;
        }
        Io.read(() -> api.extractStatus(jobId), status -> {
            if (status.optBoolean("running")) {
                Io.ui(() -> {
                    try {
                        Thread.sleep(400);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    pollExtract(jobId, dest, attempt + 1);
                });
                return;
            }
            String error = status.isNull("error") ? null : status.optString("error");
            if (error != null && !error.isEmpty()) {
                showError("압축을 풀 수 없습니다", new Exception(error));
                return;
            }
            toast("압축을 풀었습니다");
            if (dest != null && !dest.isEmpty()) {
                enter(dest);
            } else {
                reload();
            }
        }, ignored -> reload());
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
                .setNeutralButton("경로 복사", (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("path", entry.path));
                    toast("경로를 복사했습니다");
                })
                .show();
    }

    // ------------------------------------------------------------------ menu

    /**
     * The actions menu, as a bottom sheet.
     *
     * <p>Which rows are shown, and in what order, is the difference between a menu that is
     * useful and one that is a dump of every method the class has: the selected-item actions
     * only appear when something is selected, and the folder actions only when nothing is.
     */
    private void showMenu(View anchor) {
        if (api == null) {
            showSetup(bridge.read(null).detail);
            return;
        }
        boolean tiles = tilesVisible();
        int selected = tiles ? activeTiles().selectedCount() : adapter.selectedCount();

        if (selected > 0) {
            Sheet.Builder sheet = new Sheet.Builder(this)
                    .title(selected + "개 선택")
                    .subtitle(writableHere
                            ? (selected == 1 ? Fmt.baseName(selectedPaths().get(0))
                                    : "여러 항목에 한 번에 적용됩니다")
                            : "읽기 전용 폴더입니다");
            if (writableHere) {
                sheet.item("cut", "잘라내기", "다른 폴더에 붙여넣기", R.drawable.ic_cut);
            }
            sheet.item("copy", "복사", "다른 폴더에 붙여넣기", R.drawable.ic_copy);
            if (writableHere && selected == 1) {
                sheet.item("rename", "이름 변경", null, R.drawable.ic_doc_text);
            }
            if (selected == 1) {
                sheet.item("edit", "편집", "텍스트로 열기", R.drawable.ic_doc_code)
                        .item("info", "속성", null, R.drawable.ic_info);
            } else {
                sheet.item("info", "속성", selected + "개", R.drawable.ic_info);
            }
            if (writableHere) {
                sheet.danger("delete", "삭제", R.drawable.ic_delete);
            }
            sheet.item("copyPath", "경로 복사",
                            selected == 1 ? null : selected + "개", R.drawable.ic_copy)
                    .item("clear", "선택 해제", null, R.drawable.ic_view_list);
            sheet.show(id -> {
                switch (id) {
                    case "cut": pickUp(Clipboard.Mode.CUT); break;
                    case "copy": pickUp(Clipboard.Mode.COPY); break;
                    case "info": showProperties(); break;
                    case "rename": promptRename(); break;
                    case "edit": promptEditSelected(); break;
                    case "delete": confirmDelete(); break;
                    case "copyPath": copySelectedPath(); break;
                    case "clear": clearSelection(); break;
                    default: break;
                }
            });
            return;
        }

        int count = adapter.items().size();
        new Sheet.Builder(this)
                .title(Fmt.baseName(currentPath).isEmpty() ? "sickdir" : Fmt.baseName(currentPath))
                .subtitle(Fmt.count(count, 0).isEmpty() ? null : count + "개 항목")
                .item("mkdir", writableHere ? "새 폴더" : "새 폴더 (읽기 전용)",
                        R.drawable.ic_folder_blue)
                .item("mkfile", "새 파일", R.drawable.ic_doc_text)
                .item("copyPath", "경로 복사", "지금 폴더",
                        R.drawable.ic_copy)
                .item("selectAll", "전체 선택", adapter.items().size() + "개",
                        R.drawable.ic_check)
                .item("info", "이 폴더의 속성", null, R.drawable.ic_info)
                .item("sort", "정렬", sortLabel(prefs.sort()) + " 순", R.drawable.ic_sort)
                .item("hidden", prefs.hidden() ? "숨김 파일 숨기기" : "숨김 파일 보기",
                        null, R.drawable.ic_eye)
                .item("newTab", "새 탭", "지금 폴더로", R.drawable.ic_tab)
                .item("conn", "연결 상태", "포트 " + prefs.port(), R.drawable.ic_status)
                .show(id -> {
                    switch (id) {
                        case "copyPath": copyCurrentPath(); break;
                        case "selectAll": selectAll(); break;
                        case "info": showProperties(); break;
                        case "mkdir":
                            if (!writableHere) {
                                toast("읽기 전용 폴더입니다");
                                break;
                            }
                            promptNewFolder();
                            break;
                        case "mkfile":
                            if (!writableHere) {
                                toast("읽기 전용 폴더입니다");
                                break;
                            }
                            promptNewFile();
                            break;
                        case "sort": cycleSort(); break;
                        case "hidden": prefs.hidden(!prefs.hidden()); reload(); break;
                        case "newTab": openTab(currentPath); break;
                        case "conn": showConnection(); break;
                        default: break;
                    }
                });
    }

    /**
     * Put something on the clipboard and show the bar that says so.
     *
     * <p>Nothing is moved yet: the files go where they go at paste time, so backing out costs
     * nothing. That is the whole reason cut and copy share one path.
     */
    // ------------------------------------------------------------------ tabs

    /** Redraw the strip. Hidden entirely with one tab: no room is spent on a feature unused. */
    private void renderTabs() {
        tabStrip.removeAllViews();
        tabStripScroll.setVisibility(tabs.size() > 1 ? View.VISIBLE : View.GONE);
        if (tabs.size() <= 1) {
            return;
        }
        for (Tab tab : tabs) {
            tabStrip.addView(tabChip(tab));
        }
        tabStrip.addView(newTabChip());
    }

    private View tabChip(Tab tab) {
        LinearLayout chip = new LinearLayout(this);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(android.view.Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(13), dp(7), dp(6), dp(7));
        chip.setBackgroundResource(tab == activeTab ? R.drawable.tab_active : R.drawable.tab_idle);

        TextView label = new TextView(this);
        label.setText(tab.label());
        label.setTextSize(12);
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        label.setTextColor(getColor(tab == activeTab ? R.color.fg : R.color.fg_dim));
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelLp.setMarginEnd(dp(6));
        chip.addView(label, labelLp);

        TextView close = new TextView(this);
        close.setText("×");
        close.setTextSize(15);
        close.setTextColor(getColor(R.color.fg_faint));
        close.setPadding(dp(6), 0, dp(6), 0);
        close.setOnClickListener(v -> closeTab(tab));
        chip.addView(close);

        chip.setOnClickListener(v -> switchTo(tab));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                (int) (150 * getResources().getDisplayMetrics().density),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(6));
        chip.setLayoutParams(lp);
        return chip;
    }

    private View newTabChip() {
        TextView add = new TextView(this);
        add.setText("+");
        add.setTextSize(18);
        add.setTextColor(getColor(R.color.accent));
        add.setPadding(dp(14), dp(2), dp(14), dp(2));
        add.setOnClickListener(v -> openTab(initialPath()));
        return add;
    }

    /** Save the active tab's state, then show another one. */
    private void switchTo(Tab tab) {
        if (tab == activeTab) {
            return;
        }
        stashActiveTab();
        activeTab = tab;
        applyTab(tab);
    }

    private void openTab(String path) {
        stashActiveTab();
        Tab tab = new Tab(path, prefs.viewMode().name());
        tabs.add(tab);
        activeTab = tab;
        applyTab(tab);
    }

    /**
     * Close a tab. Closing the last one opens a fresh tab rather than leaving a blank screen -
     * a file manager with no folder is not a state anybody asked for.
     */
    private void closeTab(Tab tab) {
        int index = tabs.indexOf(tab);
        if (index < 0) {
            return;
        }
        tabs.remove(index);
        if (tabs.isEmpty()) {
            Tab fresh = new Tab(initialPath(), prefs.viewMode().name());
            tabs.add(fresh);
            activeTab = fresh;
        } else if (tab == activeTab) {
            activeTab = tabs.get(Math.min(index, tabs.size() - 1));
        }
        applyTab(activeTab);
    }

    /** Remember where the tab was scrolled and what was selected before leaving it. */
    private void stashActiveTab() {
        if (activeTab == null) {
            return;
        }
        activeTab.path = currentPath;
        activeTab.scrollY = tilesVisible()
                ? grid.getFirstVisiblePosition()
                : list.getFirstVisiblePosition();
        activeTab.selected.clear();
        activeTab.selected.addAll(selectedPaths());
        activeTab.viewMode = prefs.viewMode().name();
    }

    /** Make a tab current: its folder, its selection, its scroll, its view mode. */
    private void applyTab(Tab tab) {
        prefs.viewMode(ViewMode.fromName(tab.viewMode));
        load(tab.path);
        renderTabs();
    }

    /**
     * Put the trail entry into effect: a "host:path" entry switches machine, a plain path stays
     * on the phone.
     */
    private void applyTrailEntry(String entry) {
        if (entry == null) {
            return;
        }
        int cut = entry.indexOf(':');
        // A Windows remote path starts with "/C:/...", so the colon test is only a host when the
        // part before it has no slash.
        if (entry.startsWith("system:")) {
            currentHost = null;
            loadSystem(entry.substring("system:".length()));
            return;
        }
        if (cut > 0 && !entry.substring(0, cut).contains("/")) {
            currentHost = entry.substring(0, cut);
            load(entry.substring(cut + 1));
        } else {
            currentHost = null;
            load(entry);
        }
    }

    /** The active tab, created on demand so nothing below has to null-check. */
    private Tab tab() {
        if (activeTab == null) {
            activeTab = new Tab(currentPath, prefs.viewMode().name());
            tabs.add(activeTab);
            renderTabs();
        }
        return activeTab;
    }

    /** Select every row, so "delete these thirty files" is two taps rather than thirty. */
    private void selectAll() {
        List<String> all = new ArrayList<>();
        for (Api.Entry entry : adapter.items()) {
            all.add(entry.path);
        }
        tab().selectAll(all);
        if (tilesVisible()) {
            for (Api.Entry entry : activeTiles().items()) {
                if (!activeTiles().isSelected(entry)) {
                    activeTiles().toggle(entry);
                }
            }
        } else {
            for (Api.Entry entry : adapter.items()) {
                if (!adapter.isSelected(entry)) {
                    adapter.toggle(entry);
                }
            }
        }
        refreshSelectionUi();
    }

    /**
     * Open the properties screen for the selection.
     *
     * <p>One entry opens that entry; several open the folder's own sheet with the count, because
     * "properties of three files" is a different question (total size) and answering it with
     * the first file's would be wrong.
     */
    /** Properties for one entry, without going through the selection. */
    private void showProperties(Api.Entry entry) {
        Intent intent = new Intent(this, PropertiesActivity.class);
        intent.putExtra(PropertiesActivity.EXTRA_PATH, entry.path);
        intent.putExtra(PropertiesActivity.EXTRA_NAME, entry.name);
        intent.putExtra(PropertiesActivity.EXTRA_IS_DIR, entry.isDir());
        intent.putExtra(PropertiesActivity.EXTRA_PORT, prefs.port());
        intent.putExtra(PropertiesActivity.EXTRA_TOKEN, prefs.token());
        startActivity(intent);
    }

    private void showProperties() {
        List<String> paths = selectedPaths();
        boolean single = paths.size() == 1;
        String path = single ? paths.get(0) : currentPath;
        boolean isDir = true;
        if (single) {
            for (Api.Entry entry : adapter.items()) {
                if (entry.path.equals(path)) {
                    isDir = entry.isDir();
                    break;
                }
            }
        }
        Intent intent = new Intent(this, PropertiesActivity.class);
        intent.putExtra(PropertiesActivity.EXTRA_PATH, path);
        intent.putExtra(PropertiesActivity.EXTRA_NAME,
                single ? Fmt.baseName(path) : Fmt.baseName(currentPath));
        intent.putExtra(PropertiesActivity.EXTRA_IS_DIR, isDir);
        intent.putExtra(PropertiesActivity.EXTRA_PORT, prefs.port());
        intent.putExtra(PropertiesActivity.EXTRA_TOKEN, prefs.token());
        startActivity(intent);
    }

    private void pickUp(Clipboard.Mode mode) {
        List<String> paths = selectedPaths();
        if (paths.isEmpty()) {
            return;
        }
        clipboard.set(mode, paths);
        clipboardHost = currentHost;
        clearSelection();
        updatePasteBar();
        toast(mode == Clipboard.Mode.CUT
                ? paths.size() + "개를 잘라냈습니다. 폴더로 이동해 붙여넣으세요."
                : paths.size() + "개를 복사했습니다. 폴더로 이동해 붙여넣으세요.");
    }

    private void updatePasteBar() {
        boolean show = clipboard.has();
        pasteBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) {
            return;
        }
        String what = clipboard.isCut() ? "잘라낸" : "복사한";
        String first = clipboard.count() == 1
                ? Fmt.baseName(clipboard.paths().get(0))
                : clipboard.count() + "개";
        pasteHint.setText(what + " 항목 " + first + " → " + Fmt.baseName(currentPath));
    }

    /** Move or copy the clipboard into the folder on screen. */
    private void paste() {
        if (!clipboard.has()) {
            return;
        }
        if (!writableHere) {
            toast("읽기 전용 폴더에는 붙여넣을 수 없습니다");
            return;
        }
        if (currentHost != null && currentPath.isEmpty()) {
            // A remote tab at "" has not resolved its home yet; pasting into "" would write to
            // the remote's working directory, which is not the same place.
            toast("폴더를 연 뒤에 붙여넣으세요");
            return;
        }
        List<String> targets = clipboard.paths();
        boolean cut = clipboard.isCut();
        String destination = currentPath;
        Io.write(() -> {
            int done = 0;
            List<String> failed = new ArrayList<>();
            for (String path : targets) {
                try {
                    api.copyOrMove(clipboardHost, path, currentHost, destination, cut);
                    done++;
                } catch (Exception e) {
                    failed.add(Fmt.baseName(path) + ": " + e.getMessage());
                }
            }
            return new Object[]{done, failed};
        }, result -> {
            int done = (Integer) result[0];
            @SuppressWarnings("unchecked")
            List<String> failed = (List<String>) result[1];
            clipboard.prune(p -> {
                try {
                    api.stat(p);
                    return true;
                } catch (Exception e) {
                    return false;
                }
            });
            updatePasteBar();
            reload();
            if (failed.isEmpty()) {
                toast(done + "개를 " + (cut ? "옮겼습니다" : "붙여넣었습니다"));
            } else {
                new AlertDialog.Builder(this, R.style.DialogTheme)
                        .setTitle(failed.size() + "개를 붙여넣지 못했습니다")
                        .setMessage(failed.get(0))
                        .setPositiveButton("확인", null)
                        .show();
            }
        }, error -> showError("붙여넣을 수 없습니다", error));
    }

    private void clearSelection() {
        tab().clearSelection();
        adapter.clearSelection();
        tileAdapter.clearSelection();
        galleryAdapter.clearSelection();
        refreshSelectionUi();
    }

    private List<String> selectedPaths() {
        return grid.getVisibility() == View.VISIBLE
                ? activeTiles().selectedPaths() : adapter.selectedPaths();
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
        reload();
        toast("정렬: " + sortLabel(next));
    }

    /**
     * Copy the current folder's path.
     *
     * <p>Plain, not as a cd command: the clipboard is used for more than a shell - pasting it
     * into a chat, a config file, or another app's file dialog is just as common, and a
     * `cd '...'` wrapper makes it wrong for all of those.
     */
    private void copyCurrentPath() {
        copyToClipboard("경로", currentPath);
    }

    /** What the settings row says about system access. */
    private String systemLabel() {
        JSONObject status = cachedSystemStatus;
        if (status == null) {
            return "시스템 접근";
        }
        if (status.optBoolean("enabled")) {
            return "시스템 접근 끄기";
        }
        return status.optBoolean("ok") ? "시스템 접근 켜기" : "시스템 접근 (Shizuku 꺼짐)";
    }

    private String systemDetail() {
        JSONObject status = cachedSystemStatus;
        if (status == null) {
            return null;
        }
        String note = status.optString("note", "");
        return note.isEmpty() ? null : note;
    }

    /**
     * Turn system access on or off, with the warning in front of the switch.
     *
     * <p>The warning is not a dialog to dismiss: turning this on makes /data/system, other apps'
     * data and the whole filesystem readable and writable. A file deleted here is gone, and some
     * of it is what the phone boots from.
     */
    private void promptSystemAccess() {
        Io.read(api::systemStatus, status -> {
            cachedSystemStatus = status;
            boolean enabled = status.optBoolean("enabled");
            if (enabled) {
                new AlertDialog.Builder(this, R.style.DialogTheme)
                        .setTitle("시스템 접근 끄기")
                        .setMessage("시스템 경로에 대한 접근을 닫습니다.")
                        .setPositiveButton("끄기", (d, w) -> setSystemAccess(false))
                        .setNegativeButton("취소", null)
                        .show();
                return;
            }
            new AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle("시스템 접근 켜기")
                    .setMessage("Shizuku(shell) 권한으로 시스템 경로를 읽고 쓸 수 있게 됩니다."
                            + "\n\n"
                            + "· /data/system, 다른 앱의 데이터, /system 에 접근합니다\n"
                            + "· 잘못 지우면 부팅이 안 될 수 있습니다\n"
                            + "· 이 기능은 껐다 켤 수 있습니다")
                    .setPositiveButton("켜기", (d, w) -> setSystemAccess(true))
                    .setNegativeButton("취소", null)
                    .show();
        }, error -> toast("상태를 읽을 수 없습니다"));
    }

    private void setSystemAccess(boolean on) {
        Io.write(() -> api.systemAccess(on), status -> {
            cachedSystemStatus = status;
            toast(on ? "시스템 접근을 켰습니다" : "시스템 접근을 껐습니다");
            loadPlaces();
        }, error -> showError(on ? "켤 수 없습니다" : "끌 수 없습니다", error));
    }

    /** Copy one entry's full path, from the selection menu. */
    private void copySelectedPath() {
        List<String> paths = selectedPaths();
        if (paths.isEmpty()) {
            return;
        }
        String what = paths.size() == 1 ? paths.get(0) : TextUtils.join("\n", paths);
        copyToClipboard(paths.size() == 1 ? "경로" : paths.size() + "개 경로", what);
    }

    private void copyToClipboard(String label, String text) {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null) {
            toast("클립보드를 쓸 수 없습니다");
            return;
        }
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text));
        toast(text.length() > 40 ? label + "를 복사했습니다" : "복사: " + text);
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
                            showSetup(bridge.read(null).detail);
                        }
                    })
                    .show();
        }, error -> new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("연결 실패")
                .setMessage(String.valueOf(error.getMessage())
                        + "\n\nTermux 에서 `sdird status` 를 확인해 주세요.")
                .setPositiveButton("닫기", null)
                .show());
    }

    // ------------------------------------------------------------------ mutations

    private void promptNewFolder() {
        promptName("새 폴더", "", name -> Io.write(() -> {
            api.mkdir(currentHost, currentPath, name);
            return name;
        }, created -> {
            reload();
            toast("폴더를 만들었습니다: " + created);
        }, error -> showError("폴더를 만들 수 없습니다", error)));
    }

    private void promptNewFile() {
        promptName("새 파일", "", name -> Io.write(() -> {
            if (currentHost != null) {
                throw new java.io.IOException("원격에서는 빈 파일을 만들 수 없습니다");
            }
            api.writeText(currentPath + "/" + name, "", false);
            return name;
        }, created -> {
            reload();
            toast("파일을 만들었습니다: " + created);
        }, error -> showError("파일을 만들 수 없습니다", error)));
    }

    private void promptRename() {
        List<String> paths = selectedPaths();
        if (paths.isEmpty()) {
            return;
        }
        if (paths.size() > 1) {
            toast("이름은 한 번에 하나만 바꿀 수 있습니다");
            return;
        }
        String path = paths.get(0);
        promptName("이름 변경", Fmt.baseName(path), name -> Io.write(() -> {
            api.rename(currentHost, path, name);
            return name;
        }, renamed -> {
            clearSelection();
            load(currentPath, true);
        }, error -> showError("이름을 바꿀 수 없습니다", error)));
    }

    private void confirmDelete() {
        List<String> paths = selectedPaths();
        if (paths.isEmpty()) {
            return;
        }
        String what = paths.size() == 1 ? Fmt.baseName(paths.get(0)) : paths.size() + "개 항목";
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("삭제")
                .setMessage(what + "을(를) 지울까요?\n\n되돌릴 수 없습니다.")
                .setPositiveButton("삭제", (d, w) -> {
                    List<String> targets = new ArrayList<>(paths);
                    Io.write(() -> {
                        api.delete(currentHost, targets);
                        return targets.size();
                    }, count -> {
                        clearSelection();
                        reload();
                        toast(count + "개를 지웠습니다");
                    }, error -> showError("삭제할 수 없습니다", error));
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void promptEditSelected() {
        List<String> paths = selectedPaths();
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

    // ------------------------------------------------------------------ search

    /** The root to search from: home when inside home, shared storage when inside it. */
    private String searchRoot() {
        return Search.scopeFor(currentPath);
    }

    /**
     * Open the search bar.
     *
     * <p>A dialog asked for a word, then closed, then showed results with no way to refine them.
     * The bar stays open above the results, so a typo is one backspace away and the query and
     * the answer are on screen together - which is the whole point of searching.
     */
    private void openSearch() {
        if (systemMode) {
            // The search index is the daemon's roots; a system path is outside them by design.
            // Saying that is better than a query that answers 403.
            toast("시스템 폴더에서는 검색을 지원하지 않습니다");
            return;
        }
        toolbar.setVisibility(View.GONE);
        searchBar.setVisibility(View.VISIBLE);
        searchScope.setText(Search.scopeLabel(currentPath));
        searchInput.setText("");
        searchInput.requestFocus();
        android.view.inputmethod.InputMethodManager ime =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (ime != null) {
            ime.showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void closeSearch() {
        toolbar.setVisibility(View.VISIBLE);
        searchBar.setVisibility(View.GONE);
        searchInput.setText("");
        findViewById(R.id.searchClear).setVisibility(View.GONE);
        String query = lastQuery;
        lastQuery = null;
        if (query != null) {
            searching = false;
            reload();
        }
        android.view.inputmethod.InputMethodManager ime =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (ime != null) {
            ime.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
    }

    /**
     * Search the whole tree, not the folder on screen.
     *
     * <p>Searching only the current folder is a filter, not a search: "where did I put that
     * file" is the question, and the answer is rarely in the folder you happen to be standing
     * in. The search runs from the outermost root that contains the current folder.
     */
    private final android.os.Handler searchHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingSearch;
    private String lastQuery;

    /**
     * Debounced search: type, and results arrive when typing pauses.
     *
     * <p>The delay is 250 ms. Shorter fires on every keystroke and the daemon walks the tree
     * ten times for one word; longer feels laggy. 250 ms is where typing a word produces one
     * walk and the result still lands while you are looking at the screen.
     */
    private void searchAsYouType(String query) {
        if (pendingSearch != null) {
            searchHandler.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
        findViewById(R.id.searchClear).setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
        if (!Search.shouldQuery(query)) {
            // Empty box: go back to showing the folder, so the search screen is never blank.
            searching = false;
            lastQuery = null;
            load(currentPath, true);
            return;
        }
        final String trimmed = Search.query(query);
        pendingSearch = () -> {
            lastQuery = trimmed;
            runSearch(trimmed);
        };
        searchHandler.postDelayed(pendingSearch, 250);
    }

    private void runSearch(String query) {
        spinner.setVisibility(View.VISIBLE);
        empty.setVisibility(View.GONE);
        final String root = searchRoot();
        Io.read(() -> api.search(root, query, 400), results -> {
            spinner.setVisibility(View.GONE);
            searching = true;
            adapter.clearSelection();
            tileAdapter.clearSelection();
            galleryAdapter.clearSelection();
            adapter.setItems(results);
            tileAdapter.setItems(results);
            galleryAdapter.setItems(results);
            applyLayout();
            title.setText("\"" + query + "\"");
            buildCrumbs(root);
            updateEmpty(results.isEmpty());
            if (results.isEmpty()) {
                emptyTitle.setText("결과 없음");
                emptyHint.setText("\"" + query + "\" 와(과) 이름이 맞는 항목이 없습니다");
            }
            statusLeft.setText(results.size() + "개 결과");
            statusRight.setText("");
        }, error -> {
            spinner.setVisibility(View.GONE);
            load(currentPath);
            showError("검색할 수 없습니다", error);
        });
    }

    // ------------------------------------------------------------------ helpers

    private void promptName(String heading, String initial, NameSink sink) {
        EditText input = new EditText(this);
        input.setText(initial);
        input.setSingleLine(true);
        input.setSelectAllOnFocus(true);
        input.setTextColor(getColor(R.color.fg));
        input.setHintTextColor(getColor(R.color.fg_faint));
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setPadding(dp(20), dp(10), dp(20), dp(10));

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(heading)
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
        fitForKeyboard(dialog);
        dialog.show();
        input.requestFocus();
    }

    /**
     * Let a dialog that contains a text field see the keyboard.
     *
     * <p>A dialog is its own window, so the activity's inset listener does not reach it. The
     * window flag is what makes the system resize it; the content padding then keeps the field
     * above the keyboard instead of under it.
     */
    private void fitForKeyboard(AlertDialog dialog) {
        android.view.Window window = dialog.getWindow();
        if (window == null) {
            return;
        }
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.setDimAmount(0.5f);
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

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onBackPressed() {
        handleBack();
    }

    /**
     * One handler for both back paths (the API 33+ callback and the older key press).
     *
     * <p>Order: close the drawer, undo a selection, leave a search, walk the folder trail, then
     * leave the app. The drawer is first because an open drawer is the topmost thing on screen.
     */
    private void handleBack() {
        if (searchBar.getVisibility() == View.VISIBLE) {
            closeSearch();
            return;
        }
        if (drawerOpen) {
            closeDrawer();
            return;
        }
        boolean gridMode = tilesVisible();
        boolean selecting = tilesVisible() ? activeTiles().isSelecting() : adapter.isSelecting();
        BackSteps.Step step = BackSteps.decide(selecting, searching, trail);
        switch (step.action) {
            case CLEAR_SELECTION:
                clearSelection();
                break;
            case LEAVE_SEARCH:
                searching = false;
                load(currentPath, true);
                break;
            case LOAD:
                applyTrailEntry(step.path);
                break;
            case EXIT:
            default:
                if (Build.VERSION.SDK_INT < 33) {
                    super.onBackPressed();
                } else {
                    finish();
                }
                break;
        }
    }

    /**
     * A second launch lands here, not in onCreate: the activity is singleTask so tapping the
     * icon again, or opening a path from another app, reuses this instance. Without this the
     * intent was dropped and the app stayed on whatever folder it had.
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null) {
            intentToken = intent.getStringExtra(TokenBridge.EXTRA_TOKEN);
        }
        String requested = intent == null ? null : intent.getStringExtra(EXTRA_START_PATH);
        if (requested != null && !requested.isEmpty()) {
            closeDrawer();
            // A search left open would keep showing results over the folder `sdir` just asked
            // for, which reads as the command having done nothing.
            if (searchBar.getVisibility() == View.VISIBLE) {
                closeSearch();
            }
            searching = false;
            openPathIfFile(requested);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (api == null) {
            if (ensureToken()) {
                empty.setVisibility(View.GONE);
                load(currentPath);
            }
            return;
        }
        TokenBridge.Result result = bridge.read(takeIntentToken());
        if (result.found && bridge.changedSinceLastSeen(result.token)) {
            prefs.token(result.token);
            api = new Api(prefs.port(), result.token, getCacheDir());
            thumbs = new Thumbs(prefs.port(), result.token);
            load(currentPath, true);
        }
    }

    // ------------------------------------------------------------------ token

    /**
     * Hand the intent's token to the bridge once, then forget it. `onResume` runs after every
     * dialog, and re-reading the same extra each time would keep re-deleting files and
     * re-creating the client for no reason.
     */
    private String takeIntentToken() {
        String token = intentToken;
        intentToken = null;
        return token;
    }

    private boolean ensureToken() {
        TokenBridge.Result result = bridge.read(takeIntentToken());
        if (result.found) {
            if (bridge.changedSinceLastSeen(result.token) || !result.token.equals(prefs.token())) {
                prefs.token(result.token);
                api = new Api(prefs.port(), result.token, getCacheDir());
                return true;
            }
            api = new Api(prefs.port(), prefs.token(), getCacheDir());
            return true;
        }
        if (prefs.hasToken()) {
            api = new Api(prefs.port(), prefs.token(), getCacheDir());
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
        empty.setVisibility(View.VISIBLE);
        emptyTitle.setText("데몬에 연결되지 않았습니다");
        emptyHint.setText(detail
                + "\n\nTermux 에서 아래를 실행한 뒤 다시 열어 주세요:\n"
                + "sdird token > /sdcard/Download/sdir-token");

        AlertDialog.Builder b = new AlertDialog.Builder(this, R.style.DialogTheme);
        b.setTitle("연결 설정");
        b.setMessage(detail);
        b.setPositiveButton("저장소 권한", (d, w) -> {
            try {
                startActivity(TokenBridge.allFilesIntent());
            } catch (Exception e) {
                toast(e.getMessage());
            }
        });
        b.setNeutralButton("다시 읽기", (d, w) -> {
            if (ensureToken()) {
                empty.setVisibility(View.GONE);
                load(currentPath);
            } else {
                showSetup(bridge.read(null).detail);
            }
        });
        b.setNegativeButton("토큰 직접 입력", (d, w) -> promptManualToken());
        b.show();
    }

    private void promptManualToken() {
        EditText input = new EditText(this);
        input.setHint("64자 토큰");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setTextColor(getColor(R.color.fg));
        input.setHintTextColor(getColor(R.color.fg_faint));
        input.setPadding(dp(20), dp(10), dp(20), dp(10));

        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("토큰 입력")
                .setView(input)
                .setPositiveButton("연결", (d, w) -> {
                    prefs.token(input.getText().toString().trim());
                    api = new Api(prefs.port(), prefs.token(), getCacheDir());
                    thumbs = new Thumbs(prefs.port(), prefs.token());
                    empty.setVisibility(View.GONE);
                    load(currentPath);
                })
                .setNegativeButton("취소", null)
                .show();
    }
}
