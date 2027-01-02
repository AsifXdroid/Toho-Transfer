package com.asif.phonetransfer;

import android.app.Activity;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Get screen: full independence over the laptop folder from the phone.
 * ONE slim floating row only (Asif minimal rule, 2027-01-01): title
 * pill + one actions (dots) pill; Sort/Refresh/Select all live
 * in its sheet (no search — Asif removed it), new folder is a
 * floating plus button bottom-right (not a plate), no title/
 * folder-name line in the main folder, Select all also appears
 * in select
 * mode, folders are grid cells, no breadcrumb plate (small up-chip
 * only inside a subfolder). Row hides on scroll down, returns on
 * scroll up — only floating back always stays.
 * Browse folders in/out (grid cells + up-chip + floating back), create/rename/delete
 * folders, rename/move/delete files (delete = laptop trash, recoverable),
 * sort, multi-select for save/move/delete. Duplicates tagged
 * "Already on phone", excluded by default. Default path stays simple:
 * tap files, Save to gallery.
 */
public final class GetActivity extends Activity implements TransferService.UiListener {
    private Prefs prefs;
    private GridView grid;
    private RemoteAdapter adapter;
    private final List<HelperClient.RemoteFile> folders = new ArrayList<>();
    private final List<HelperClient.RemoteFile> items = new ArrayList<>();
    // Tab-filtered views of the cached listing (instant, no reload).
    private final List<HelperClient.RemoteFile> visibleFolders = new ArrayList<>();
    private final List<HelperClient.RemoteFile> visibleItems = new ArrayList<>();
    private int tab; // 0 All, 1 Photos, 2 Videos, 3 Folders
    private LinearLayout tabRow;
    private View tabIndicator;
    private android.animation.ValueAnimator tabAnim;
    private final TextView[] tabViews = new TextView[4];
    private final Set<String> selected = new LinkedHashSet<>();
    private final Set<String> onPhone = new HashSet<>();
    private final Set<String> warned = new HashSet<>();
    private TextView countText;
    private LinearLayout statusPill;
    private LinearLayout selectAllButton;
    private LinearLayout countPill;
    private LinearLayout upChip;
    private Ui.HideOnScroll hideOnScroll;
    private FrameLayout pillContainer;
    private LinearLayout selectionRow;
    private LinearLayout selectionPill;
    private LinearLayout newFolderButton;
    private LinearLayout actionsButton;
    private LinearLayout skeleton;
    private android.animation.ValueAnimator skeletonPulse;
    private boolean loading;
    private boolean newFolderShown = true;
    private int pillShownCount = -1;
    private TransferUi transferUi;
    private Discovery.Found endpoint;
    private Ui.DownloadProgress shareProgress;
    private volatile HelperClient shareClient;
    // Cached folder listings: reopening a folder shows instantly,
    // refresh happens silently behind it (lag fix, Asif 2027-01-01).
    private static final class CachedListing {
        List<HelperClient.RemoteFile> folders;
        List<HelperClient.RemoteFile> items;
    }
    private final Map<String, CachedListing> listingCache = new HashMap<>();
    private Set<String> phoneKeysCache;
    private long phoneKeysAtMs;
    private boolean phoneKeysRunning;
    private String currentPath = "";
    // Load generation: stale queued folder loads skip the network
    // entirely instead of serialising behind the current one.
    private int loadGen;
    private boolean listingRefreshing;
    private String lastAppliedPath;
    private long lastSignature;
    private boolean lastRunningForPill;
    private int lastPrefetchFirst = -99;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService phoneKeysIo =
            Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        cleanShareCache(); // temp share copies never pile up

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.BG);

        // File grid fills the screen; pills float over it.
        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setVerticalSpacing(Ui.dp(this, 2));
        grid.setHorizontalSpacing(Ui.dp(this, 2));
        grid.setBackgroundColor(Ui.BG);
        grid.setClipToPadding(false);
        grid.setPadding(0, Ui.dp(this, 96), 0, Ui.dp(this, 96));
        grid.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (position < visibleFolders.size()) { openFolder(visibleFolders.get(position)); return; }
            HelperClient.RemoteFile f = visibleItems.get(position - visibleFolders.size());
            // Tap = watch/view/listen straight from the laptop (streaming,
            // nothing saved). Picking still works: once anything is picked
            // (long-press > Select, or Select all), taps toggle picks.
            // Non-previewable files (documents…) tap = pick, as before.
            if (selected.isEmpty() && HelperClient.isPreviewableName(f.name)) {
                // Setting ON: videos always open in another app.
                // Default OFF: play inside; external only if ours fails.
                if (HelperClient.isVideoName(f.name) && prefs.alwaysExternalVideo()) {
                    openExternal(f);
                } else {
                    openPreview(f, view);
                }
                return;
            }
            // Selecting while a transfer runs in the background is fine.
            boolean wasSelected = selected.contains(f.path);
            if (!selected.remove(f.path)) {
                if (onPhone.contains(f.path) && !warned.contains(f.path)) {
                    warned.add(f.path);
                    Toast.makeText(this,
                            "Already on this phone. Tap again to save another copy.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                selected.add(f.path);
            }
            adapter.notifyDataSetChanged();
            Ui.tick(view);
            if (!wasSelected && selected.contains(f.path)
                    && view instanceof FrameLayout
                    && ((FrameLayout) view).getChildCount() > 2) {
                View badge = ((FrameLayout) view).getChildAt(2);
                view.post(() -> Ui.popIn(badge, 0));
            }
            updateCount();
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < visibleFolders.size()) showFolderActions(visibleFolders.get(position));
            else showFileActions(visibleItems.get(position - visibleFolders.size()));
            return true;
        });
        frame.addView(grid);

        // Loading skeleton over the grid from the first frame:
        // empty black must never look like "nothing sent".
        skeleton = Ui.skeletonGrid(this);
        Ui.insetPadding(this, skeleton, 0, 96, 0, 0);
        frame.addView(skeleton, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating pill bar (hideable on scroll; back stays separate).
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.VERTICAL);
        Ui.insetPadding(this, topBar, 72, 12, 16, 0); // pills clear bars/cutout

        // ONE slim compact row, no title/folder-name line (Asif):
        // small up-chip only inside a subfolder, small Select all
        // only while picking, one actions pill for everything else.
        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        pillRow.setGravity(Gravity.CENTER_VERTICAL);
        pillRow.setMinimumHeight(Ui.dp(this, 38)); // swap never jumps
        upChip = Ui.topPill(this, Icons.Kind.CHEVRON_LEFT, "Up", true);
        upChip.setContentDescription("Go to the folder above");
        upChip.setVisibility(View.GONE);
        upChip.setOnClickListener(v -> {
            currentPath = FolderPicker.parentOf(currentPath);
            selected.clear();
            loadList();
        });
        pillRow.addView(upChip);
        // Selection mode: "N selected" where a title would be.
        countPill = Ui.countPill(this, "0 selected");
        countPill.setVisibility(View.GONE);
        pillRow.addView(countPill);
        pillRow.addView(new View(this), new LinearLayout.LayoutParams(
                0, Ui.dp(this, 1), 1f));
        selectAllButton = Ui.smallTopPill(this, "Select all");
        selectAllButton.setContentDescription("Select all files here");
        selectAllButton.setVisibility(View.GONE); // select mode only
        selectAllButton.setOnClickListener(v -> toggleSelectAll());
        pillRow.addView(selectAllButton);
        actionsButton = Ui.iconPill(this, Icons.Kind.MORE);
        actionsButton.setContentDescription("More actions");
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.leftMargin = Ui.dp(this, 8);
        actionsButton.setLayoutParams(actLp);
        actionsButton.setOnClickListener(v -> showActionsSheet());
        pillRow.addView(actionsButton);
        topBar.addView(pillRow, matchWrap());

        // Organisation tabs (Asif): All / Photos / Videos / Folders.
        // Small text tabs only, no plate: selected white on a quiet
        // glass pill, unselected grey. Hides on scroll with the top
        // row; hidden in selection mode (count + Select all instead).
        // Tab pill glide: one glass pill slides under the labels.
        FrameLayout tabWrap = new FrameLayout(this);
        tabIndicator = new View(this);
        tabIndicator.setBackground(Ui.glassButton(this, 999));
        tabWrap.addView(tabIndicator, new FrameLayout.LayoutParams(0, 0));
        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tabRowLp = matchWrap();
        tabRowLp.topMargin = Ui.dp(this, 6);
        String[] tabNames = {"All", "Photos", "Videos", "Folders"};
        for (int i = 0; i < tabNames.length; i++) {
            TextView t = Ui.text(this, tabNames[i], 14, Ui.MUTED, Ui.W_MEDIUM);
            t.setPadding(Ui.dp(this, 14), Ui.dp(this, 7),
                    Ui.dp(this, 14), Ui.dp(this, 7));
            t.setClickable(true);
            t.setFocusable(true);
            t.setContentDescription(tabNames[i] + " tab");
            final int at = i;
            t.setOnClickListener(v -> setTab(at));
            Ui.pressScale(t, 0.96f);
            tabViews[i] = t;
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) tLp.leftMargin = Ui.dp(this, 4);
            tabRow.addView(t, tLp);
        }
        tabWrap.addView(tabRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        topBar.addView(tabWrap, tabRowLp);
        renderTabs(false);
        tabRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) ->
                positionTabIndicator(false));

        // Status only (finding / empty / error), hidden once files show.
        statusPill = Ui.glassPill(this);
        countText = Ui.text(this, "Loading from laptop\u2026", 13, Ui.MUTED, Ui.W_MEDIUM);
        Ui.tabular(countText);
        countText.setMaxLines(3);
        countText.setMaxWidth(Ui.dp(this, 260));
        countText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        countText.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        statusPill.addView(countText);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = Ui.dp(this, 8);
        statusLp.gravity = Gravity.START;
        topBar.addView(statusPill, statusLp);


        hideOnScroll = new Ui.HideOnScroll(topBar);
        grid.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(
                    android.widget.AbsListView view, int state) {
                hideOnScroll.onScrollStateChanged(view, state);
            }
            @Override public void onScroll(android.widget.AbsListView view,
                    int first, int visible, int total) {
                hideOnScroll.onScroll(view, first, visible, total);
                // Prefetch visible + next row only when the window
                // actually moved a row; no work per scroll event.
                if (adapter != null && Math.abs(first - lastPrefetchFirst) >= 3) {
                    lastPrefetchFirst = first;
                    adapter.prefetchRange(first, first + visible + 6);
                }
            }
        });
        // First grid row starts below the pills, then scrolls under them.
        topBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            int pad = b + Ui.dp(this, 10);
            if (grid.getPaddingTop() != pad) {
                grid.setPadding(0, pad, 0, Ui.dp(this, 96));
            }
        });

        pillContainer = new FrameLayout(this);
        Ui.insetPadding(this, pillContainer, 0, 0, 0, 0);
        frame.addView(pillContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        transferUi = new TransferUi(this, frame);
        frame.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        View getBack = Ui.floatingBack(this, this::handleBack);
        frame.addView(getBack, Ui.floatingBackParams(this));
        Ui.insetMargins(this, getBack, 16, 12, 0, 0);

        // New folder = floating plus, bottom-right (Asif). The transfer
        // progress pill sits above it (bottom margin 92); the button
        // hides while picking or while the progress sheet is up, so
        // nothing overlaps the selection pill / sheet.
        newFolderButton = Ui.floatingPlus(this, this::createFolderHere);
        frame.addView(newFolderButton, Ui.floatingPlusParams(this));
        Ui.insetMargins(this, newFolderButton, 0, 0, 20, 24);

        setContentView(frame);
        renderUpChip();
        loadList();
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** Everything else lives here, hidden until asked (minimal rule). */
    private void showActionsSheet() {
        List<Ui.SheetAction> actions = new ArrayList<>();
        int selectable = 0;
        for (HelperClient.RemoteFile f : items) {
            if (!onPhone.contains(f.path)) selectable++;
        }
        boolean allPicked = selectable > 0 && selected.size() >= selectable;
        actions.add(new Ui.SheetAction(allPicked ? "Clear selection" : "Select all",
                null, Icons.Kind.CHECK, false, this::toggleSelectAll));
        actions.add(new Ui.SheetAction("Sort", null, Icons.Kind.MORE,
                false, this::showSortSheet));
        actions.add(new Ui.SheetAction("Refresh", null, Icons.Kind.REFRESH,
                false, this::loadList));
        Ui.actionSheet(this, "Get from Laptop", null, actions);
    }

    private void openFolder(HelperClient.RemoteFile f) {
        currentPath = f.path;
        selected.clear();
        loadList();
    }

    /** Back: sheet to pill, folder up, clear picks, exit. Never cancels. */
    private void handleBack() {
        if (transferUi.isSheetVisible()) {
            transferUi.hideSheet();
            transferUi.refresh();
            updateNewFolderButton();
        } else if (!currentPath.isEmpty()) {
            currentPath = FolderPicker.parentOf(currentPath);
            selected.clear();
            loadList();
        } else if (!selected.isEmpty()) {
            selected.clear();
            if (adapter != null) adapter.notifyDataSetChanged();
            updateCount();
        } else {
            finish();
        }
    }

    @Override public void onBackPressed() { handleBack(); }

    @Override public void finish() {
        super.finish();
        Ui.transitionBack(this);
    }

    @Override protected void onResume() {
        super.onResume();
        Ui.refreshGlass(this);
        TransferService.setUiListener(this);
        transferUi.refresh();
        updateNewFolderButton();
        TransferService.Finished finished =
                TransferService.takeFinished(TransferJob.Kind.GET);
        if (finished != null) handleResults(finished.results);
        updateCount();
    }

    @Override protected void onPause() {
        TransferService.setUiListener(null);
        super.onPause();
    }

    @Override protected void onDestroy() {
        Ui.stopPulse(skeleton, skeletonPulse);
        skeletonPulse = null;
        loadGen++; // queued loads become no-ops
        if (adapter != null) adapter.shutdown();
        io.shutdownNow();
        phoneKeysIo.shutdownNow();
        super.onDestroy();
    }

    /** No title/folder-name line at all (Asif): main folder shows
     *  nothing; inside a subfolder only a small up-chip naming the
     *  folder above, so going up stays obvious. */
    private void renderUpChip() {
        if (currentPath.isEmpty() || !selected.isEmpty()) {
            upChip.setVisibility(View.GONE);
        } else {
            String parent = FolderPicker.parentOf(currentPath);
            Ui.setTopPillLabel(upChip,
                    parent.isEmpty() ? "Main folder" : FolderPicker.displayName(parent));
            upChip.setVisibility(View.VISIBLE);
        }
    }

    // ---- list from laptop -----------------------------------------------------------

    private HelperClient clientOrDiscover() throws Exception {
        return clientOrDiscover(false);
    }

    /** Reuse the known endpoint: UDP discovery on every folder open
     *  was a big part of the Get lag. Discover only when unknown or
     *  forced (after a failure, the laptop may have a new address). */
    private HelperClient clientOrDiscover(boolean forceDiscover) throws Exception {
        if (!forceDiscover) {
            if (endpoint == null) endpoint = AppState.lastFound;
            if (endpoint != null) {
                return new HelperClient(endpoint.host, endpoint.port,
                        prefs.fingerprint(), prefs.token());
            }
        }
        Discovery.Found best = Discovery.best(Discovery.discover(), prefs.helperId());
        if (best != null) {
            String stored = HashUtil.normalizeFingerprint(prefs.fingerprint());
            String seen = HashUtil.normalizeFingerprint(best.tlsFingerprint);
            if (!stored.isEmpty() && !seen.isEmpty() && !stored.equals(seen)) {
                throw new java.io.IOException("fingerprint mismatch");
            }
            endpoint = best;
            AppState.remember(best);
        }
        if (endpoint == null) throw new java.io.IOException("laptop not found");
        return new HelperClient(endpoint.host, endpoint.port,
                prefs.fingerprint(), prefs.token());
    }

    private void setTab(int next) {
        if (tab == next) return;
        tab = next;
        renderTabs(true);
        refilter();
        if (adapter != null) {
            adapter.notifyDataSetChanged();
            adapter.prefetchRange(0, 18);
        }
        grid.setSelection(0);
        lastPrefetchFirst = 0;
        updateCount();
    }

    private void renderTabs(boolean animate) {
        for (int i = 0; i < tabViews.length; i++) {
            if (tabViews[i] == null) continue;
            boolean selectedTab = i == tab;
            tabViews[i].setBackground(null); // pill is the gliding indicator
            if (animate) Ui.colorFade(tabViews[i],
                    selectedTab ? Ui.TEXT : Ui.MUTED, 200);
            else tabViews[i].setTextColor(selectedTab ? Ui.TEXT : Ui.MUTED);
        }
        positionTabIndicator(animate);
    }

    /** Glide the glass pill to the selected tab (240ms, decelerate). */
    private void positionTabIndicator(boolean animate) {
        if (tabIndicator == null || tabViews[tab] == null) return;
        TextView target = tabViews[tab];
        if (target.getWidth() == 0) return; // layout listener retries
        float toX = target.getLeft();
        int toW = target.getWidth();
        int toH = target.getHeight();
        FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) tabIndicator.getLayoutParams();
        long d = animate ? Ui.dur(this, 240) : 0;
        if (tabAnim != null) tabAnim.cancel();
        if (d == 0 || lp.width == 0) {
            lp.width = toW; lp.height = toH;
            tabIndicator.setLayoutParams(lp);
            tabIndicator.setTranslationX(toX);
            tabIndicator.setTranslationY(target.getTop());
            return;
        }
        final float fromX = tabIndicator.getTranslationX();
        final int fromW = lp.width;
        tabAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        tabAnim.setDuration(d);
        tabAnim.setInterpolator(
                new android.view.animation.DecelerateInterpolator());
        tabAnim.addUpdateListener(anim -> {
            float f = (Float) anim.getAnimatedValue();
            tabIndicator.setTranslationX(fromX + (toX - fromX) * f);
            lp.width = Math.round(fromW + (toW - fromW) * f);
            lp.height = toH;
            tabIndicator.setLayoutParams(lp);
        });
        tabAnim.start();
    }

    /** Client-side filter of the cached listing: instant, no reload. */
    private void refilter() {
        visibleFolders.clear();
        visibleItems.clear();
        if (tab == 0 || tab == 3) visibleFolders.addAll(folders);
        if (tab != 3) {
            for (HelperClient.RemoteFile f : items) {
                if (tab == 1 && !HelperClient.isImageName(f.name)) continue;
                if (tab == 2 && !HelperClient.isVideoName(f.name)) continue;
                visibleItems.add(f);
            }
        }
    }

    private String emptyTabMessage(String path) {
        switch (tab) {
            case 1: return "No photos here.";
            case 2: return "No videos here.";
            case 3: return "No folders here. Tap + to make one.";
            default: return path.isEmpty()
                    ? "The laptop folder is empty. Send something first."
                    : "This folder is empty.";
        }
    }

    private void loadList() { loadList(false); }

    /** silent = background refresh over a cached listing: no skeleton,
     *  no status pill, no stagger replay.
     *  Perf (Asif video lag): listing posts as soon as it arrives —
     *  the MediaStore duplicate scan no longer blocks it; stale
     *  queued loads (folder tapped twice) skip the network; an
     *  unchanged silent refresh does not rebind the grid. */
    private void loadList(boolean silent) {
        if (!prefs.isPaired()) {
            hideLoading();
            showStatus("Pair with the laptop first, from the home screen.");
            return;
        }
        renderUpChip();
        final String path = currentPath;
        final int gen = ++loadGen;
        CachedListing cached = listingCache.get(path);
        if (cached != null && !silent) {
            // Instant: show what we have, refresh behind it.
            applyListing(cached.folders, cached.items, path);
            silent = true;
        }
        listingRefreshing = true;
        if (!silent) showLoading();
        else if (visibleItems.isEmpty() && visibleFolders.isEmpty()) {
            // Cached-empty while refreshing: say loading, never flash
            // "empty" before the refresh confirms it.
            showStatus("Loading from laptop\u2026");
        }
        final boolean quiet = silent;
        io.execute(() -> {
            if (gen != loadGen) return; // superseded while queued
            Exception failure = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                if (gen != loadGen) return;
                try {
                    HelperClient client = clientOrDiscover(attempt == 1);
                    List<HelperClient.RemoteFile> all = client.listFiles(
                            path, prefs.sortBy(), prefs.sortOrder(), "");
                    List<HelperClient.RemoteFile> newFolders = new ArrayList<>();
                    List<HelperClient.RemoteFile> files = new ArrayList<>();
                    for (HelperClient.RemoteFile f : all) {
                        if (f.isDir) newFolders.add(f); else files.add(f);
                    }
                    main.post(() -> {
                        if (isFinishing() || gen != loadGen
                                || !path.equals(currentPath)) return;
                        listingRefreshing = false;
                        CachedListing entry = new CachedListing();
                        entry.folders = newFolders;
                        entry.items = files;
                        listingCache.put(path, entry);
                        applyListing(newFolders, files, path);
                        schedulePhoneKeys(path, files);
                    });
                    return;
                } catch (Exception e) {
                    failure = e;
                    endpoint = null; // retry once with fresh discovery
                }
            }
            final Exception e = failure;
            main.post(() -> {
                if (isFinishing() || gen != loadGen) return;
                listingRefreshing = false;
                hideLoading();
                if (quiet && (!folders.isEmpty() || !items.isEmpty())) {
                    updateCount();
                    return; // cached listing stays; no error over it
                }
                showStatus(TransferEngine.plainMessage(e));
                Ui.resultSheet(this, "Laptop not reachable",
                        "Check the laptop is on and on the same Wi-Fi — or turn "
                                + "on the phone hotspot, or plug in the USB cable "
                                + "and turn on USB tethering.",
                        "Nothing was lost. Your files stay on the laptop.",
                        "Try again", this::loadList,
                        "Go to home screen", this::finish,
                        String.valueOf(e));
            });
        });
    }

    private static long signatureOf(List<HelperClient.RemoteFile> folders,
            List<HelperClient.RemoteFile> files) {
        long h = folders.size() * 31L + files.size();
        for (HelperClient.RemoteFile f : folders) h = mix(h, f);
        for (HelperClient.RemoteFile f : files) h = mix(h, f);
        return h;
    }

    private static long mix(long h, HelperClient.RemoteFile f) {
        h = h * 1000003L ^ f.path.hashCode();
        h = h * 1000003L ^ f.size;
        h = h * 1000003L ^ f.modifiedUnix;
        return h;
    }

    private void applyListing(List<HelperClient.RemoteFile> newFolders,
            List<HelperClient.RemoteFile> files, String path) {
        long signature = signatureOf(newFolders, files);
        boolean samePath = path.equals(lastAppliedPath);
        folders.clear();
        folders.addAll(newFolders);
        items.clear();
        items.addAll(files);
        selected.retainAll(pathsOf(files));
        hideLoading();
        if (samePath && signature == lastSignature && adapter != null) {
            // Silent refresh found nothing new: no rebind, no thumb
            // flicker, no animation. This was half the folder lag.
            updateCount();
            return;
        }
        lastAppliedPath = path;
        lastSignature = signature;
        refilter();
        if (adapter == null) {
            adapter = new RemoteAdapter();
            grid.setAdapter(adapter);
        } else {
            adapter.notifyDataSetChanged();
            if (!samePath) {
                // One calm 200ms fade for the whole grid on folder
                // change; never per-cell stagger replay.
                Ui.fadeSlideIn(grid, 4, 200, 0);
            }
        }
        adapter.prefetchRange(0, 18);
        lastPrefetchFirst = 0;
        hideOnScroll.show();
        if (visibleItems.isEmpty() && visibleFolders.isEmpty()
                && !listingRefreshing) {
            showStatus(emptyTabMessage(path));
        }
        updateCount();
    }

    private static Set<String> pathsOf(List<HelperClient.RemoteFile> files) {
        Set<String> out = new HashSet<>();
        for (HelperClient.RemoteFile f : files) out.add(f.path);
        return out;
    }

    /** Duplicate ("On phone") tags, off the listing path: full
     *  MediaStore scan on its own thread, cached 5 min, coalesced.
     *  Listing shows first; tags land a moment later only if changed. */
    private void schedulePhoneKeys(String path,
            List<HelperClient.RemoteFile> files) {
        if (phoneKeysRunning) return;
        phoneKeysRunning = true;
        phoneKeysIo.execute(() -> {
            Set<String> keys = phoneMediaKeys();
            main.post(() -> {
                phoneKeysRunning = false;
                if (isFinishing() || !path.equals(currentPath)) return;
                Set<String> next = new HashSet<>();
                for (HelperClient.RemoteFile f : files) {
                    if (keys.contains(f.name + "|" + f.size)) next.add(f.path);
                }
                if (!next.equals(onPhone)) {
                    onPhone.clear();
                    onPhone.addAll(next);
                    if (adapter != null) adapter.notifyDataSetChanged();
                    updateCount();
                }
            });
        });
    }

    private Set<String> phoneMediaKeys() {
        long now = System.currentTimeMillis();
        if (phoneKeysCache != null && now - phoneKeysAtMs < 300_000) {
            return phoneKeysCache;
        }
        Set<String> keys = new HashSet<>();
        addMediaKeys(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, keys);
        addMediaKeys(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, keys);
        phoneKeysCache = keys;
        phoneKeysAtMs = now;
        return keys;
    }

    private void addMediaKeys(Uri collection, Set<String> keys) {
        String[] projection = {
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE};
        try (Cursor c = getContentResolver().query(collection, projection, null, null, null)) {
            if (c == null) return;
            int nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
            int sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);
            while (c.moveToNext()) {
                String name = c.getString(nameCol);
                if (name != null) keys.add(name + "|" + c.getLong(sizeCol));
            }
        } catch (SecurityException ignored) {
        }
    }

    // ---- selection --------------------------------------------------------------------

    private void toggleSelectAll() {
        int selectable = 0;
        for (HelperClient.RemoteFile f : visibleItems) {
            if (!onPhone.contains(f.path)) selectable++;
        }
        if (selected.size() >= selectable && selectable > 0) {
            selected.clear();
        } else {
            for (HelperClient.RemoteFile f : visibleItems) {
                if (!onPhone.contains(f.path)) selected.add(f.path);
            }
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        updateCount();
    }

    private void showStatus(String text) {
        countText.setText(text);
        statusPill.setVisibility(View.VISIBLE);
        if (hideOnScroll != null) hideOnScroll.show();
    }

    /** Calm loading: skeleton cells + small pill, immediately on
     *  open/refresh/folder change. Empty is only said after load. */
    private void showLoading() {
        loading = true;
        if (skeleton != null) {
            skeleton.setVisibility(View.VISIBLE);
            if (skeletonPulse == null) {
                skeletonPulse = Ui.startSkeletonPulse(skeleton);
            }
        }
        showStatus("Loading from laptop\u2026");
    }

    private void hideLoading() {
        loading = false;
        Ui.stopPulse(skeleton, skeletonPulse);
        skeletonPulse = null;
        if (skeleton != null) skeleton.setVisibility(View.GONE);
    }

    /** Plus button: hidden while picking (selection pill owns the
     *  bottom) or while the progress sheet is up; the progress pill
     *  stacks above it, so a running transfer alone keeps it. */
    private void updateNewFolderButton() {
        if (newFolderButton == null) return;
        boolean show = selected.isEmpty()
                && (transferUi == null || !transferUi.isSheetVisible());
        if (show == newFolderShown
                && (show || newFolderButton.getVisibility() != View.VISIBLE)) {
            return;
        }
        newFolderShown = show;
        if (show) {
            newFolderButton.setVisibility(View.VISIBLE);
            Ui.slideUpIn(newFolderButton, 16, 220);
        } else {
            Ui.slideDownOut(newFolderButton, 16, 180,
                    () -> { if (!newFolderShown) {
                        newFolderButton.setVisibility(View.GONE);
                    } });
        }
    }

    private void updateCount() {
        // No count plate: picked count lives in the selection pill;
        // status pill hides once files are showing.
        if (!loading && (!visibleItems.isEmpty() || !visibleFolders.isEmpty())) {
            statusPill.setVisibility(View.GONE);
        } else if (!loading && !listingRefreshing && adapter != null) {
            showStatus(emptyTabMessage(currentPath));
        }
        if (tabRow != null) {
            tabRow.setVisibility(selected.isEmpty() ? View.VISIBLE : View.GONE);
        }
        int selectable = 0;
        for (HelperClient.RemoteFile f : visibleItems) {
            if (!onPhone.contains(f.path)) selectable++;
        }
        Ui.setTopPillLabel(selectAllButton,
                selectable > 0 && selected.size() >= selectable
                        ? "Clear" : "Select all");
        // Selecting (Asif): "N selected" up top, small Select all
        // stays visible; only other toggles hide — dots
        // (Sort/Refresh), up-chip, plus button. Back always stays
        // (separate floating button). Top row locks visible while
        // selecting. Exiting restores toggles, hides count.
        boolean selecting = !selected.isEmpty();
        if (countPill != null) {
            Ui.rollCountPill(countPill, selected.size());
            countPill.setVisibility(selecting ? View.VISIBLE : View.GONE);
        }
        selectAllButton.setVisibility(
                selecting ? View.VISIBLE : View.GONE);
        if (actionsButton != null) {
            actionsButton.setVisibility(
                    selecting ? View.GONE : View.VISIBLE);
        }
        if (hideOnScroll != null) hideOnScroll.setLockedVisible(selecting);
        renderUpChip();

        // Selection pill slides up on first pick, down when cleared;
        // count changes update in place with a small pop (no rebuild).
        if (selected.isEmpty()) {
            if (selectionRow != null) {
                final LinearLayout old = selectionRow;
                selectionRow = null;
                selectionPill = null;
                pillShownCount = -1;
                Ui.slideDownOut(old, 20, 200,
                        () -> pillContainer.removeView(old));
            }
        } else {
            String action = TransferService.isRunning()
                    ? "Save next" : "Save to gallery";
            if (selectionRow == null) {
                // Spacious bar (Asif): big Save takes most width,
                // only a little dots button beside it. Count is
                // up top, not crammed into Save.
                selectionRow = new LinearLayout(this);
                selectionRow.setOrientation(LinearLayout.HORIZONTAL);
                selectionRow.setGravity(Gravity.CENTER_VERTICAL);
                selectionPill = Ui.bigActionPill(this, action);
                selectionPill.setContentDescription(action);
                selectionPill.setOnClickListener(v -> startDownload());
                selectionRow.addView(selectionPill,
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                LinearLayout more = Ui.iconPill(this, Icons.Kind.MORE);
                more.setMinimumWidth(Ui.dp(this, 56));
                more.setMinimumHeight(Ui.dp(this, 56));
                more.setContentDescription("More actions for selected files");
                LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                moreLp.leftMargin = Ui.dp(this, 10);
                more.setOnClickListener(v -> showSelectionActions());
                selectionRow.addView(more, moreLp);
                pillContainer.addView(selectionRow, Ui.selectionBarParams(this));
                Ui.slideUpIn(selectionRow, 24, 260);
            } else {
                Ui.setBigActionLabel(selectionPill, action);
                selectionPill.setContentDescription(action);
            }
            pillShownCount = selected.size();
        }
        updateNewFolderButton();
    }

    private List<HelperClient.RemoteFile> chosenFiles() {
        List<HelperClient.RemoteFile> chosen = new ArrayList<>();
        for (HelperClient.RemoteFile f : items) {
            if (selected.contains(f.path)) chosen.add(f);
        }
        return chosen;
    }

    // ---- file management ----------------------------------------------------------------

    private void showSortSheet() {
        List<Ui.SheetAction> actions = new ArrayList<>();
        actions.add(new Ui.SheetAction("Newest first", null, null, false,
                () -> { prefs.setSort("date", "desc"); loadList(); }));
        actions.add(new Ui.SheetAction("Oldest first", null, null, false,
                () -> { prefs.setSort("date", "asc"); loadList(); }));
        actions.add(new Ui.SheetAction("Name A to Z", null, null, false,
                () -> { prefs.setSort("name", "asc"); loadList(); }));
        actions.add(new Ui.SheetAction("Name Z to A", null, null, false,
                () -> { prefs.setSort("name", "desc"); loadList(); }));
        actions.add(new Ui.SheetAction("Largest first", null, null, false,
                () -> { prefs.setSort("size", "desc"); loadList(); }));
        actions.add(new Ui.SheetAction("Smallest first", null, null, false,
                () -> { prefs.setSort("size", "asc"); loadList(); }));
        Ui.actionSheet(this, "Sort", null, actions);
    }

    private void createFolderHere() {
        Ui.textInputSheet(this, "New folder",
                currentPath.isEmpty() ? null
                        : "Inside " + FolderPicker.displayName(currentPath) + ".",
                "", "Create folder", name -> {
            String clean = name.trim().replace("/", " ").replace("\\", " ");
            if (clean.isEmpty()) {
                Toast.makeText(this, "Give the folder a name first.",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            // Optimistic: folder cell appears instantly, mkdir runs
            // behind it, silent refresh confirms. Failure removes it.
            HelperClient.RemoteFile optimistic = new HelperClient.RemoteFile();
            optimistic.name = clean;
            optimistic.path = FolderPicker.join(currentPath, clean);
            optimistic.isDir = true;
            optimistic.modifiedUnix = System.currentTimeMillis() / 1000;
            folders.add(0, optimistic);
            refilter();
            if (adapter == null) {
                adapter = new RemoteAdapter();
                grid.setAdapter(adapter);
            } else {
                adapter.notifyDataSetChanged();
            }
            hideLoading();
            updateCount();
            final String atPath = currentPath;
            io.execute(() -> {
                try {
                    clientOrDiscover().mkdir(optimistic.path);
                    main.post(() -> {
                        if (!isFinishing() && atPath.equals(currentPath)) {
                            loadList(true);
                        }
                    });
                } catch (Exception e) {
                    main.post(() -> {
                        folders.remove(optimistic);
                        refilter();
                        if (adapter != null) adapter.notifyDataSetChanged();
                        if (isFinishing()) return;
                        Ui.resultSheet(this, "Folder was not created",
                                TransferEngine.plainMessage(e),
                                "Nothing was changed on the laptop.",
                                "Try again", this::createFolderHere,
                                "Refresh list", this::loadList,
                                String.valueOf(e));
                    });
                }
            });
        });
    }

    private interface OpCall { void run(HelperClient client) throws Exception; }

    private void runOp(String doing, OpCall call) {
        showStatus(doing);
        io.execute(() -> {
            try {
                call.run(clientOrDiscover());
                main.post(() -> {
                    if (isFinishing()) return;
                    selected.clear();
                    listingCache.remove(currentPath);
                    loadList(true);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (isFinishing()) return;
                    Ui.resultSheet(this, "That did not work",
                            TransferEngine.plainMessage(e),
                            "Nothing was changed on the laptop.",
                            "Try again", () -> runOp(doing, call),
                            "Refresh list", this::loadList,
                            String.valueOf(e));
                });
            }
        });
    }

    private void showFolderActions(HelperClient.RemoteFile folder) {
        List<Ui.SheetAction> actions = new ArrayList<>();
        actions.add(new Ui.SheetAction("Open folder", null, Icons.Kind.FOLDER, false, () -> {
            currentPath = folder.path;
            selected.clear();
            loadList();
        }));
        actions.add(new Ui.SheetAction("Rename folder", null, Icons.Kind.FILE, false,
                () -> renameEntry(folder)));
        actions.add(new Ui.SheetAction("Move folder", "To another folder on the laptop",
                Icons.Kind.FOLDER, false, () -> moveEntries(
                        Collections.singletonList(folder))));
        actions.add(new Ui.SheetAction("Delete folder",
                "Goes to the laptop trash, so it can be brought back",
                Icons.Kind.TRASH, true, () -> confirmDelete(
                        Collections.singletonList(folder), true)));
        Ui.actionSheet(this, folder.name, null, actions);
    }

    /** Stream preview: all previewable files here, starting at the tapped one. */
    private void openPreview(HelperClient.RemoteFile tapped, View cell) {
        if (endpoint == null) {
            Toast.makeText(this, "Finding laptop — try again in a moment.",
                    Toast.LENGTH_SHORT).show();
            loadList();
            return;
        }
        List<String> paths = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<Long> sizes = new ArrayList<>();
        int start = 0;
        for (HelperClient.RemoteFile f : items) {
            if (!HelperClient.isPreviewableName(f.name)) continue;
            if (f.path.equals(tapped.path)) start = paths.size();
            paths.add(f.path);
            names.add(f.name);
            sizes.add(f.size);
        }
        long[] sizeArr = new long[sizes.size()];
        for (int i = 0; i < sizes.size(); i++) sizeArr[i] = sizes.get(i);
        android.content.Intent intent =
                new android.content.Intent(this, PreviewActivity.class);
        intent.putExtra(PreviewActivity.EXTRA_PATHS, paths.toArray(new String[0]));
        intent.putExtra(PreviewActivity.EXTRA_NAMES, names.toArray(new String[0]));
        intent.putExtra(PreviewActivity.EXTRA_SIZES, sizeArr);
        intent.putExtra(PreviewActivity.EXTRA_INDEX, start);
        intent.putExtra(PreviewActivity.EXTRA_HOST, endpoint.host);
        intent.putExtra(PreviewActivity.EXTRA_PORT, endpoint.port);
        if (!Ui.startSharedPreview(this, intent, cell, -1)) {
            startActivity(intent);
            Ui.transitionForward(this);
        }
    }

    /** Hand any laptop file to another app, streaming (no download first). */
    private void openExternal(HelperClient.RemoteFile file) {
        if (endpoint == null) {
            Toast.makeText(this, "Finding laptop — try again in a moment.",
                    Toast.LENGTH_SHORT).show();
            loadList();
            return;
        }
        StreamService.streamExternal(this, endpoint.host, endpoint.port,
                file.path, file.name, url -> {
                    if (url == null) {
                        Ui.resultSheet(this, "Laptop not reachable",
                                "Check the laptop is on and on the same Wi-Fi — or "
                                        + "turn on the phone hotspot, or plug in the "
                                        + "USB cable and turn on USB tethering.",
                                "Nothing was downloaded. The file stays on your laptop.",
                                "Try again", () -> openExternal(file),
                                "Refresh list", this::loadList, null);
                        return;
                    }
                    android.content.Intent view =
                            new android.content.Intent(android.content.Intent.ACTION_VIEW);
                    view.setDataAndType(android.net.Uri.parse(url),
                            HelperClient.mimeForName(file.name));
                    view.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        startActivity(android.content.Intent.createChooser(view,
                                "Open with another app"));
                        Toast.makeText(this,
                                "Streaming from your laptop. "
                                        + "Stop it anytime from the notification.",
                                Toast.LENGTH_LONG).show();
                    } catch (android.content.ActivityNotFoundException e) {
                        Ui.resultSheet(this, "No app on this phone can open this",
                                "Install an app that opens this kind of file, "
                                        + "or save it to the phone first.",
                                "Nothing was downloaded. The file stays on your laptop.",
                                "Save to phone", () -> {
                                    selected.clear();
                                    selected.add(file.path);
                                    updateCount();
                                    startDownload();
                                },
                                "Keep on laptop", () -> {}, null, false);
                    }
                });
    }

    private void showFileActions(HelperClient.RemoteFile file) {
        List<Ui.SheetAction> actions = new ArrayList<>();
        if (HelperClient.isPreviewableName(file.name)) {
            String verb = HelperClient.isVideoName(file.name) ? "Watch"
                    : HelperClient.isAudioName(file.name) ? "Listen" : "View";
            actions.add(new Ui.SheetAction(verb + " now", null,
                    Icons.Kind.PLAY, false, () -> openPreview(file, null)));
        }
        // External app is NOT in every file menu (Asif): only for files
        // our app cannot open at all (documents etc.). Videos/photos/audio
        // open inside first; external appears if playback fails, or when
        // the "always open videos in another app" setting is on.
        if (!HelperClient.isPreviewableName(file.name)) {
            actions.add(new Ui.SheetAction("Open with another app", null,
                    Icons.Kind.PLAY, false, () -> openExternal(file)));
        }
        if (HelperClient.isVideoName(file.name)) {
            boolean on = prefs.alwaysExternalVideo();
            actions.add(new Ui.SheetAction(
                    "Always open videos in another app: " + (on ? "On" : "Off"),
                    on ? "Tap to play inside Toho again"
                            : "Tap so videos open in MX Player or similar",
                    Icons.Kind.VIDEO, false, () -> {
                        prefs.setAlwaysExternalVideo(!on);
                        Toast.makeText(this, !on
                                ? "Videos will open in another app."
                                : "Videos will play inside Toho.",
                                Toast.LENGTH_LONG).show();
                    }));
        }
        actions.add(new Ui.SheetAction("Select", null,
                Icons.Kind.CHECK, false, () -> {
                    selected.add(file.path);
                    if (adapter != null) adapter.notifyDataSetChanged();
                    updateCount();
                }));
        actions.add(new Ui.SheetAction("Save to gallery",
                Ui.humanSize(file.size), Icons.Kind.DOWNLOAD, false, () -> {
                    selected.clear();
                    selected.add(file.path);
                    updateCount();
                    startDownload();
                }));
        actions.add(new Ui.SheetAction("Share",
                "WhatsApp or another app — not saved to gallery",
                Icons.Kind.SHARE, false,
                () -> shareFiles(Collections.singletonList(file))));
        actions.add(new Ui.SheetAction("Rename", null, Icons.Kind.FILE, false,
                () -> renameEntry(file)));
        actions.add(new Ui.SheetAction("Move", "To another folder on the laptop",
                Icons.Kind.FOLDER, false,
                () -> moveEntries(Collections.singletonList(file))));
        actions.add(new Ui.SheetAction("Delete",
                "Goes to the laptop trash, so it can be brought back",
                Icons.Kind.TRASH, true,
                () -> confirmDelete(Collections.singletonList(file), false)));
        Ui.actionSheet(this, file.name,
                FolderPicker.parentOf(file.path).isEmpty()
                        ? null
                        : "In " + FolderPicker.parentOf(file.path).replace("/", "  /  "),
                actions);
    }

    private void showSelectionActions() {
        List<HelperClient.RemoteFile> chosen = chosenFiles();
        if (chosen.isEmpty()) return;
        List<Ui.SheetAction> actions = new ArrayList<>();
        actions.add(new Ui.SheetAction(
                chosen.size() == 1 ? "Share" : "Share " + chosen.size() + " files",
                "WhatsApp or another app — not saved to gallery",
                Icons.Kind.SHARE, false, () -> shareFiles(chosen)));
        actions.add(new Ui.SheetAction("Select all", null, Icons.Kind.CHECK,
                false, this::toggleSelectAll));
        if (chosen.size() == 1) {
            actions.add(new Ui.SheetAction("Rename", null, Icons.Kind.FILE, false,
                    () -> renameEntry(chosen.get(0))));
        }
        actions.add(new Ui.SheetAction(
                chosen.size() == 1 ? "Move" : "Move " + chosen.size() + " files",
                "To another folder on the laptop", Icons.Kind.FOLDER, false,
                () -> moveEntries(chosen)));
        actions.add(new Ui.SheetAction(
                chosen.size() == 1 ? "Delete" : "Delete " + chosen.size() + " files",
                "Goes to the laptop trash, so it can be brought back",
                Icons.Kind.TRASH, true, () -> confirmDelete(chosen, false)));
        Ui.actionSheet(this, chosen.size() + " picked", null, actions);
    }


    // ---- share from laptop (temp cache only, never gallery) -------------------

    private void cleanShareCache() {
        io.execute(() -> deleteTree(new java.io.File(getCacheDir(), "share")));
    }

    private static void deleteTree(java.io.File f) {
        if (f == null || !f.exists()) return;
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** Share laptop files via WhatsApp/other apps without saving them:
     *  download to cache/share/<batch>, hand content URIs to the
     *  Android share sheet, old batches cleaned on next Get launch. */
    private void shareFiles(List<HelperClient.RemoteFile> files) {
        if (files == null || files.isEmpty() || shareProgress != null) return;
        if (endpoint == null) {
            Toast.makeText(this, "Finding laptop — try again in a moment.",
                    Toast.LENGTH_SHORT).show();
            loadList();
            return;
        }
        final List<HelperClient.RemoteFile> chosen = new ArrayList<>(files);
        final Discovery.Found use = endpoint;
        shareProgress = Ui.downloadProgress(this, "Preparing to share");
        shareProgress.setStage("Downloading from laptop… not saved to gallery.");
        // Cancel (button or back) aborts the socket at once.
        Runnable watcher = new Runnable() {
            @Override public void run() {
                if (shareProgress == null) return;
                if (shareProgress.cancelled && shareClient != null) {
                    shareClient.abortAll();
                    return;
                }
                main.postDelayed(this, 300);
            }
        };
        main.postDelayed(watcher, 300);
        io.execute(() -> {
            java.io.File batch = new java.io.File(
                    new java.io.File(getCacheDir(), "share"),
                    String.valueOf(System.currentTimeMillis()));
            try {
                // Old temp copies go first; only this batch stays.
                java.io.File shareRoot = batch.getParentFile();
                java.io.File[] old = shareRoot == null ? null : shareRoot.listFiles();
                if (old != null) for (java.io.File o : old) deleteTree(o);
                if (!batch.mkdirs() && !batch.isDirectory()) {
                    throw new java.io.IOException("could not prepare share folder");
                }
                HelperClient client = new HelperClient(use.host, use.port,
                        prefs.fingerprint(), prefs.token());
                shareClient = client;
                long total = 0;
                for (HelperClient.RemoteFile f : chosen) {
                    if (f.size > 0) total += f.size;
                }
                long done = 0;
                int lastPct = -1;
                List<android.net.Uri> uris = new ArrayList<>();
                Set<String> usedNames = new HashSet<>();
                for (HelperClient.RemoteFile f : chosen) {
                    if (shareProgress != null && shareProgress.cancelled) {
                        throw new java.io.IOException("cancelled");
                    }
                    String name = f.name.replace("/", " ").replace("\\", " ").trim();
                    if (name.isEmpty()) name = "file";
                    String base = name, ext = "";
                    int dot = name.lastIndexOf('.');
                    if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
                    int n = 2;
                    while (!usedNames.add(name.toLowerCase(java.util.Locale.US))) {
                        name = base + " (" + n++ + ")" + ext;
                    }
                    java.io.File out = new java.io.File(batch, name);
                    try (java.io.InputStream in = client.openDownload(f.path, 0);
                         java.io.OutputStream os = new java.io.FileOutputStream(out)) {
                        byte[] buf = new byte[65536];
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            if (shareProgress != null && shareProgress.cancelled) {
                                throw new java.io.IOException("cancelled");
                            }
                            os.write(buf, 0, read);
                            done += read;
                            int pct = total > 0 ? (int) (done * 100 / total) : -1;
                            if (pct != lastPct) {
                                lastPct = pct;
                                final long d = done, t = total;
                                main.post(() -> {
                                    if (shareProgress != null) {
                                        shareProgress.setProgress(d, t);
                                    }
                                });
                            }
                        }
                    }
                    if (f.size > 0 && out.length() != f.size) {
                        throw new java.io.IOException(
                                "download incomplete for " + f.name);
                    }
                    uris.add(new android.net.Uri.Builder()
                            .scheme("content")
                            .authority("com.asif.phonetransfer.fileprovider")
                            .appendPath("share")
                            .appendPath(batch.getName())
                            .appendPath(name)
                            .build());
                }
                main.post(() -> finishShare(chosen, uris));
            } catch (Exception e) {
                boolean cancelled = shareProgress != null && shareProgress.cancelled;
                deleteTree(batch);
                main.post(() -> {
                    if (shareProgress != null) shareProgress.dismiss();
                    shareProgress = null;
                    shareClient = null;
                    if (isFinishing()) return;
                    if (cancelled) {
                        Toast.makeText(this, "Share cancelled. Nothing was saved.",
                                Toast.LENGTH_SHORT).show();
                    } else {
                        Ui.resultSheet(this, "Could not prepare share",
                                "Check the laptop is on and on the same Wi-Fi — or "
                                        + "turn on the phone hotspot, or plug in the "
                                        + "USB cable and turn on USB tethering.",
                                "Nothing was saved to the gallery. The file stays on your laptop.",
                                "Try again", () -> shareFiles(chosen), String.valueOf(e));
                    }
                });
            }
        });
    }

    private void finishShare(List<HelperClient.RemoteFile> chosen,
                             List<android.net.Uri> uris) {
        if (shareProgress != null) shareProgress.dismiss();
        shareProgress = null;
        shareClient = null;
        if (isFinishing() || uris.isEmpty()) return;
        android.content.Intent send = new android.content.Intent(
                uris.size() == 1 ? android.content.Intent.ACTION_SEND
                        : android.content.Intent.ACTION_SEND_MULTIPLE);
        String type;
        if (uris.size() == 1) {
            type = HelperClient.mimeForName(chosen.get(0).name);
            send.putExtra(android.content.Intent.EXTRA_STREAM, uris.get(0));
        } else {
            String top = null;
            boolean sameTop = true;
            for (HelperClient.RemoteFile f : chosen) {
                String m = HelperClient.mimeForName(f.name);
                String t = m.contains("/") ? m.substring(0, m.indexOf('/')) : m;
                if (top == null) top = t;
                else if (!top.equals(t)) sameTop = false;
            }
            type = sameTop && top != null ? top + "/*" : "*/*";
            send.putParcelableArrayListExtra(
                    android.content.Intent.EXTRA_STREAM, new ArrayList<>(uris));
        }
        send.setType(type);
        android.content.ClipData clip = android.content.ClipData.newUri(
                getContentResolver(), "Toho Transfer", uris.get(0));
        for (int i = 1; i < uris.size(); i++) {
            clip.addItem(new android.content.ClipData.Item(uris.get(i)));
        }
        send.setClipData(clip);
        send.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(android.content.Intent.createChooser(send, "Share via"));
        } catch (android.content.ActivityNotFoundException e) {
            Ui.resultSheet(this, "No app can receive this",
                    "Install WhatsApp or another app that accepts this kind of file, "
                            + "or save it to the gallery instead.",
                    "Nothing was saved to the gallery.",
                    "Got it", () -> {}, null, false);
        }
    }

    private void renameEntry(HelperClient.RemoteFile entry) {
        Ui.textInputSheet(this, entry.isDir ? "Rename folder" : "Rename",
                null, entry.name, "Rename", name -> {
            String clean = name.trim().replace("/", " ").replace("\\", " ");
            if (clean.isEmpty() || clean.equals(entry.name)) return;
            runOp("Renaming", client -> client.rename(entry.path, clean));
        });
    }

    private void moveEntries(List<HelperClient.RemoteFile> entries) {
        FolderPicker.show(this, prefs, endpoint, "Move to which folder?",
                currentPath, picked -> {
            for (HelperClient.RemoteFile e : entries) {
                if (picked.equals(e.path) || picked.startsWith(e.path + "/")) {
                    Toast.makeText(this,
                            "A folder cannot be moved inside itself.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
            }
            runOp("Moving", client -> {
                if (entries.size() == 1) {
                    client.move(entries.get(0).path, picked);
                } else {
                    List<org.json.JSONObject> ops = new ArrayList<>();
                    for (HelperClient.RemoteFile e : entries) {
                        ops.add(HelperClient.moveOp(e.path, picked));
                    }
                    org.json.JSONArray results = client.opsBatch(ops);
                    for (int i = 0; i < results.length(); i++) {
                        org.json.JSONObject r = results.optJSONObject(i);
                        if (r != null && !r.optBoolean("ok", false)) {
                            throw new java.io.IOException(
                                    r.optString("error", "move failed"));
                        }
                    }
                }
            });
        });
    }

    private void confirmDelete(List<HelperClient.RemoteFile> entries, boolean folder) {
        String title = entries.size() == 1
                ? "Delete “" + entries.get(0).name + "”?"
                : "Delete " + entries.size() + " files?";
        String body = folder
                ? "The folder and everything inside it goes to the laptop trash. "
                        + "It can be brought back from there."
                : "Goes to the laptop trash. It can be brought back from there.";
        Ui.resultSheet(this, title, body,
                null,
                "Delete", () -> runOp("Deleting", client -> {
                    if (entries.size() == 1) {
                        client.deleteToTrash(entries.get(0).path);
                    } else {
                        List<org.json.JSONObject> ops = new ArrayList<>();
                        for (HelperClient.RemoteFile e : entries) {
                            ops.add(HelperClient.deleteOp(e.path));
                        }
                        org.json.JSONArray results = client.opsBatch(ops);
                        for (int i = 0; i < results.length(); i++) {
                            org.json.JSONObject r = results.optJSONObject(i);
                            if (r != null && !r.optBoolean("ok", false)) {
                                throw new java.io.IOException(
                                        r.optString("error", "delete failed"));
                            }
                        }
                    }
                }),
                "Keep", () -> {}, null, false);
    }

    // ---- downloading ------------------------------------------------------------------

    private void startDownload() {
        if (selected.isEmpty()) return;
        List<HelperClient.RemoteFile> chosen = chosenFiles();
        pillContainer.removeAllViews();
        selectionRow = null;
        selectionPill = null;
        pillShownCount = -1;
        transferUi.onJobStarted(TransferService.isRunning());
        updateNewFolderButton(); // sheet is up: plus hides under it
        io.execute(() -> {
            // Reuse the known endpoint; UDP discovery only if unknown
            // (it was adding seconds before every download).
            Discovery.Found known = endpoint != null ? endpoint : AppState.lastFound;
            Discovery.Found best = known != null ? known
                    : Discovery.best(Discovery.discover(), prefs.helperId());
            main.post(() -> {
                if (isFinishing()) return;
                if (transferUi.cancelRequested) { updateCount(); return; }
                Discovery.Found use = best != null ? best : endpoint;
                if (use == null) {
                    transferUi.hideSheet();
                    transferUi.refresh();
                    updateCount();
                    Ui.resultSheet(this, "Laptop not found",
                            "Check the laptop is on and on the same Wi-Fi — or turn "
                                    + "on the phone hotspot, or plug in the USB cable "
                                    + "and turn on USB tethering.",
                            "Nothing was lost. Your picks are still selected.",
                            "Try again", this::startDownload, null);
                    return;
                }
                endpoint = use;
                TransferJob job = new TransferJob(TransferJob.Kind.GET);
                job.host = use.host;
                job.port = use.port;
                job.fingerprint = prefs.fingerprint();
                job.token = prefs.token();
                job.helperId = prefs.helperId();
                job.getItems.addAll(chosen);
                int ahead = TransferService.startJob(this, job);
                selected.clear();
                if (adapter != null) adapter.notifyDataSetChanged();
                updateCount();
                if (ahead > 0) {
                    Toast.makeText(this,
                            "Queued — it will save after the current transfer.",
                            Toast.LENGTH_LONG).show();
                    transferUi.hideSheet();
                    transferUi.refresh();
                }
            });
        });
    }

    @Override public void onProgress(TransferJob.Progress p) {
        transferUi.onProgress(p);
        // updateCount loops the whole listing; progress ticks must
        // not pay that. Only the Save/Save-next label can change.
        boolean running = TransferService.isRunning();
        if (running != lastRunningForPill) {
            lastRunningForPill = running;
            updateCount();
        }
    }

    @Override public void onFinished(List<TransferJob.Result> results, TransferJob.Kind kind) {
        transferUi.onFinished();
        updateNewFolderButton();
        if (kind != TransferJob.Kind.GET || isFinishing()) return;
        TransferService.takeFinished(TransferJob.Kind.GET);
        phoneKeysCache = null;
        handleResults(results);
        loadList(true);
    }

    private void handleResults(List<TransferJob.Result> results) {
        updateCount();
        int ok = 0;
        List<TransferJob.Result> failed = new ArrayList<>();
        StringBuilder details = new StringBuilder();
        for (TransferJob.Result r : results) {
            if (r.confirmedOnLaptop()) ok++;
            else if (r.outcome == TransferJob.Outcome.FAILED) {
                failed.add(r);
                if (r.detail != null && !r.detail.isEmpty()) {
                    details.append(r.name).append(": ").append(r.detail).append("\n");
                }
            }
        }
        if (failed.isEmpty()) {
            if (ok > 0) {
                Toast.makeText(this,
                        ok + (ok == 1 ? " item" : " items")
                                + " saved to your gallery.",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        String kind = failed.get(0).errorKind;
        String title = "unreachable".equals(kind)
                ? "Laptop not reachable" : "Could not finish saving";
        String body = "unreachable".equals(kind)
                ? "Check the laptop is on and on the same Wi-Fi — or turn on the "
                        + "phone hotspot, or plug in the USB cable and turn on USB "
                        + "tethering. Then resume; saving continues from where it stopped."
                : failed.get(0).message + " Trying again usually fixes it.";
        String safe = ok > 0
                ? "Nothing was lost — " + ok + " of " + results.size()
                        + " already saved to your gallery."
                : "Nothing was lost. Your files stay on the laptop.";
        Ui.resultSheet(this, title, body, safe,
                "unreachable".equals(kind) ? "Resume" : "Try again",
                () -> {
                    selected.clear();
                    for (TransferJob.Result r : failed) {
                        for (HelperClient.RemoteFile f : items) {
                            if (f.name.equals(r.name)) selected.add(f.path);
                        }
                    }
                    updateCount();
                    if (!selected.isEmpty()) startDownload();
                    else loadList();
                },
                "Refresh list", this::loadList,
                details.toString());
    }

    // ---- grid adapter -------------------------------------------------------------------

    private final class RemoteAdapter extends BaseAdapter {
        // Separate pools: video frame grabs (gate 2, slow) must not
        // starve image thumbs queued behind them (black cells).
        private final ExecutorService thumbs = Executors.newFixedThreadPool(4);
        private final ExecutorService videoThumbs = Executors.newFixedThreadPool(2);
        // Byte-bounded memory cache (was: HashMap cleared wholesale
        // at 300, so every thumb re-downloaded after the clear).
        private final android.util.LruCache<String, Bitmap> cache =
                new android.util.LruCache<String, Bitmap>(24 * 1024 * 1024) {
                    @Override protected int sizeOf(String key, Bitmap bmp) {
                        return bmp.getByteCount();
                    }
                };
        private final Set<String> thumbInFlight =
                Collections.synchronizedSet(new HashSet<>());
        // Failure = cooldown + retry, NEVER permanent (v1.3.19: a
        // transient Wi-Fi/helper hiccup poisoned the tile black for
        // the whole session; prefetch failures poisoned visible cells).
        private final Map<String, Long> thumbRetryAt =
                Collections.synchronizedMap(new HashMap<>());
        private final Map<String, Integer> thumbAttempts =
                Collections.synchronizedMap(new HashMap<>());
        // Cells that asked while a load was in flight (prefetch first,
        // bind second): completion paints every waiter, not just the
        // first requester whose image was null.
        private final Map<String, java.util.List<Object[]>>
                thumbWaiters = Collections.synchronizedMap(new HashMap<>());
        private HelperClient thumbClient;
        private String thumbClientKey;
        private android.graphics.drawable.Drawable ring;
        private Map<String, Integer> selectedOrder;
        private final Map<Long, String> sizeText = new HashMap<>();
        private final Map<Long, String> dateText = new HashMap<>();
        private final java.text.SimpleDateFormat dateFmt =
                new java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.US);
        private final int iconPx = Ui.dp(GetActivity.this, 34);
        private final int tagMaxPx = Ui.dp(GetActivity.this, 104);

        @Override public int getCount() { return visibleFolders.size() + visibleItems.size(); }
        @Override public Object getItem(int position) {
            return position < visibleFolders.size() ? visibleFolders.get(position)
                    : visibleItems.get(position - visibleFolders.size());
        }
        @Override public long getItemId(int position) { return position; }

        private String sizeLabel(long size) {
            String t = sizeText.get(size);
            if (t == null) {
                if (sizeText.size() > 512) sizeText.clear();
                t = Ui.humanSize(size);
                sizeText.put(size, t);
            }
            return t;
        }

        private String dateLabel(long modifiedUnix) {
            String t = dateText.get(modifiedUnix);
            if (t == null) {
                if (dateText.size() > 512) dateText.clear();
                t = dateFmt.format(new java.util.Date(modifiedUnix * 1000));
                dateText.put(modifiedUnix, t);
            }
            return t;
        }

        private void setTextIfChanged(TextView tv, String text) {
            CharSequence cur = tv.getText();
            if (cur == null || !text.contentEquals(cur)) tv.setText(text);
        }

        /** Prefetch thumbs for a position range (visible + next row). */
        void prefetchRange(int from, int toExclusive) {
            if (endpoint == null) return;
            int total = getCount();
            for (int pos = Math.max(0, from);
                    pos < Math.min(total, toExclusive); pos++) {
                if (pos < visibleFolders.size()) continue;
                HelperClient.RemoteFile f =
                        visibleItems.get(pos - visibleFolders.size());
                if (HelperClient.isImageName(f.name) || f.isVideo) {
                    requestThumb(f, null, null, pos, true);
                }
            }
        }

        private synchronized HelperClient thumbClientFor(Discovery.Found ep) {
            String key = ep.host + ":" + ep.port;
            if (thumbClient == null || !key.equals(thumbClientKey)) {
                thumbClient = new HelperClient(ep.host, ep.port,
                        prefs.fingerprint(), prefs.token());
                thumbClientKey = key;
            }
            return thumbClient;
        }

        private java.io.File imageCacheFile(String thumbKey) {
            try {
                byte[] digest = java.security.MessageDigest
                        .getInstance("SHA-256").digest(thumbKey.getBytes("UTF-8"));
                StringBuilder sb = new StringBuilder();
                for (byte b : digest) sb.append(String.format("%02x", b));
                java.io.File dir = new java.io.File(
                        getCacheDir(), "image-thumbs-v3"); // v3: 768px, old helper q80 cache never reused
                if (!dir.exists()) dir.mkdirs();
                return new java.io.File(dir, sb + ".jpg");
            } catch (Exception e) {
                return null;
            }
        }

        /** Decode at grid size, never full-size into memory. */
        private Bitmap decodeThumb(byte[] jpeg) {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            while (bounds.outWidth / (opts.inSampleSize * 2) >= 768
                    && bounds.outHeight / (opts.inSampleSize * 2) >= 768) {
                opts.inSampleSize *= 2;
            }
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opts);
        }

        private void noteThumbFailure(String thumbKey) {
            int n = thumbAttempts.getOrDefault(thumbKey, 0) + 1;
            thumbAttempts.put(thumbKey, n);
            long cooldown = Math.min(30_000L, 1_500L << Math.min(4, n - 1));
            thumbRetryAt.put(thumbKey, System.currentTimeMillis() + cooldown);
            synchronized (thumbWaiters) { thumbWaiters.remove(thumbKey); }
            // Self-heal visible black cells without waiting for scroll.
            if (n <= 4) main.postDelayed(this::notifyDataSetChanged, cooldown + 50);
        }

        private void requestThumb(HelperClient.RemoteFile f, ImageView image,
                View iconView, int position, boolean prefetch) {
            String thumbKey = VideoThumb.key(f);
            if (cache.get(thumbKey) != null || endpoint == null) return;
            Long until = thumbRetryAt.get(thumbKey);
            if (until != null && System.currentTimeMillis() < until) return;
            if (!thumbInFlight.add(thumbKey)) {
                if (image != null) {
                    synchronized (thumbWaiters) {
                        thumbWaiters.computeIfAbsent(thumbKey,
                                k -> new java.util.ArrayList<>())
                                .add(new Object[]{
                                    new java.lang.ref.WeakReference<>(image),
                                    new java.lang.ref.WeakReference<>(iconView)});
                    }
                }
                return;
            }
            Discovery.Found ep = endpoint;
            (f.isVideo ? videoThumbs : thumbs).execute(() -> {
              try {
                // Stale-skip prefetch only; a targeted cell still
                // tagged with this key is on screen, always load it.
                if (prefetch) {
                    int first = grid.getFirstVisiblePosition();
                    int last = grid.getLastVisiblePosition();
                    if (last >= first && (position < first - 6
                            || position > last + 12)) {
                        return;
                    }
                }
                Bitmap bmp = null;
                if (f.isVideo) {
                    bmp = VideoThumb.load(GetActivity.this, ep, prefs, f);
                } else {
                    java.io.File cacheFile = imageCacheFile(thumbKey);
                    byte[] jpeg = null;
                    if (cacheFile != null && cacheFile.isFile()
                            && cacheFile.length() > 0) {
                        try {
                            jpeg = java.nio.file.Files.readAllBytes(
                                    cacheFile.toPath());
                        } catch (Exception ignored) { jpeg = null; }
                    }
                    if (jpeg != null) {
                        bmp = decodeThumb(jpeg);
                        if (bmp == null) {
                            // Corrupt/partial disk cache: drop and
                            // refetch in the SAME attempt (was: fail
                            // permanently, black cell).
                            cacheFile.delete();
                            jpeg = null;
                        }
                    }
                    if (jpeg == null) {
                        jpeg = thumbClientFor(ep).thumbnail(f.path);
                        if (jpeg != null) bmp = decodeThumb(jpeg);
                        if (bmp != null && cacheFile != null) {
                            // Atomic cache write: a killed write must
                            // not leave a half jpeg for next open.
                            try {
                                java.io.File tmp = new java.io.File(
                                        cacheFile.getParentFile(),
                                        cacheFile.getName() + ".tmp");
                                java.nio.file.Files.write(tmp.toPath(), jpeg);
                                if (!tmp.renameTo(cacheFile)) tmp.delete();
                            } catch (Exception ignored) {}
                        }
                    }
                    if (bmp == null && (f.size <= 0 || f.size <= 30_000_000L)) {
                        // Helper cannot thumb webp/bmp/heic (501):
                        // phone-decode the original, sampled to grid
                        // size, instead of a forever-black tile.
                        try (java.io.InputStream in = thumbClientFor(ep)
                                .openDownload(f.path, 0)) {
                            java.io.ByteArrayOutputStream bos =
                                    new java.io.ByteArrayOutputStream();
                            byte[] buf = new byte[32768];
                            int n;
                            while ((n = in.read(buf)) != -1
                                    && bos.size() <= 30_000_000) {
                                bos.write(buf, 0, n);
                            }
                            if (bos.size() <= 30_000_000) {
                                bmp = decodeThumb(bos.toByteArray());
                            }
                        } catch (Exception ignored) {}
                    }
                }
                java.util.List<Object[]> waiters;
                synchronized (thumbWaiters) {
                    waiters = thumbWaiters.remove(thumbKey);
                }
                if (bmp == null) {
                    noteThumbFailure(thumbKey);
                    // Placeholder icon stays visible: never plain black.
                    main.post(() -> {
                        if (image != null && thumbKey.equals(image.getTag())
                                && iconView != null) {
                            iconView.setVisibility(View.VISIBLE);
                        }
                        if (waiters != null) for (Object[] w : waiters) {
                            ImageView iv = (ImageView)
                                    ((java.lang.ref.WeakReference<?>) w[0]).get();
                            View ic = (View)
                                    ((java.lang.ref.WeakReference<?>) w[1]).get();
                            if (iv != null && ic != null
                                    && thumbKey.equals(iv.getTag())) {
                                ic.setVisibility(View.VISIBLE);
                            }
                        }
                    });
                    return;
                }
                thumbRetryAt.remove(thumbKey);
                thumbAttempts.remove(thumbKey);
                cache.put(thumbKey, bmp);
                Bitmap shown = bmp;
                main.post(() -> {
                    if (image != null && thumbKey.equals(image.getTag())) {
                        image.setImageBitmap(shown);
                        if (iconView != null) {
                            iconView.setVisibility(View.GONE);
                        }
                    }
                    if (waiters != null) for (Object[] w : waiters) {
                        ImageView iv = (ImageView)
                                ((java.lang.ref.WeakReference<?>) w[0]).get();
                        View ic = (View)
                                ((java.lang.ref.WeakReference<?>) w[1]).get();
                        if (iv != null && thumbKey.equals(iv.getTag())) {
                            iv.setImageBitmap(shown);
                            if (ic != null) ic.setVisibility(View.GONE);
                        }
                    }
                });
              } finally {
                thumbInFlight.remove(thumbKey);
              }
            });
        }

        public View getView(int position, View convertView, ViewGroup parent) {
            boolean isFolderCell = position < visibleFolders.size();
            HelperClient.RemoteFile f = isFolderCell ? visibleFolders.get(position)
                    : visibleItems.get(position - visibleFolders.size());
            FrameLayout cell;
            ImageView image;
            TextView badge;
            TextView marker;
            TextView tag;
            View typeIcon;
            LinearLayout folderTile;
            TextView folderName;
            TextView folderMeta;
            if (convertView instanceof FrameLayout) {
                cell = (FrameLayout) convertView;
                image = (ImageView) cell.getChildAt(0);
                typeIcon = cell.getChildAt(1);
                badge = (TextView) cell.getChildAt(2);
                marker = (TextView) cell.getChildAt(3);
                tag = (TextView) cell.getChildAt(4);
                folderTile = (LinearLayout) cell.getChildAt(5);
                folderName = (TextView) folderTile.getChildAt(2);
                folderMeta = (TextView) folderTile.getChildAt(3);
            } else {
                int size = getResources().getDisplayMetrics().widthPixels / 3;
                cell = new FrameLayout(GetActivity.this);
                cell.setLayoutParams(new android.widget.AbsListView.LayoutParams(size, size));
                image = new ImageView(GetActivity.this);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setBackgroundColor(Ui.CELL);
                cell.addView(image, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                typeIcon = Icons.view(GetActivity.this, Icons.Kind.FILE, 34, Ui.MUTED);
                typeIcon.setTag(Icons.Kind.FILE);
                cell.addView(typeIcon, new FrameLayout.LayoutParams(
                        iconPx, iconPx, Gravity.CENTER));
                badge = Ui.countBadge(GetActivity.this);
                FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                        Ui.dp(GetActivity.this, 24), Ui.dp(GetActivity.this, 24),
                        Gravity.TOP | Gravity.END);
                badgeLp.topMargin = Ui.dp(GetActivity.this, 6);
                badgeLp.rightMargin = Ui.dp(GetActivity.this, 6);
                cell.addView(badge, badgeLp);
                marker = Ui.cellMarker(GetActivity.this, "", 11);
                FrameLayout.LayoutParams markerLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.END);
                markerLp.bottomMargin = Ui.dp(GetActivity.this, 6);
                markerLp.rightMargin = Ui.dp(GetActivity.this, 6);
                cell.addView(marker, markerLp);
                tag = Ui.cellMarker(GetActivity.this, "Already on phone", 10.5f);
                tag.setMaxWidth(tagMaxPx);
                FrameLayout.LayoutParams tagLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.START);
                tagLp.bottomMargin = Ui.dp(GetActivity.this, 6);
                tagLp.leftMargin = Ui.dp(GetActivity.this, 6);
                cell.addView(tag, tagLp);
                // Folder tile (Asif: raw folder cell looked unfinished):
                // dark surface, hairline border, drawn folder icon with
                // clear space, tight name + quiet date, pressed state.
                // Same square size/radius as thumbnails, no plates.
                folderTile = new LinearLayout(GetActivity.this);
                folderTile.setOrientation(LinearLayout.VERTICAL);
                folderTile.setBackground(Ui.buttonBackground(GetActivity.this,
                        android.graphics.Color.rgb(18, 18, 18),
                        android.graphics.Color.rgb(42, 42, 42),
                        android.graphics.Color.rgb(52, 52, 52), 0)); // grid cell: flat, never glass
                int pad = Ui.dp(GetActivity.this, 14);
                folderTile.setPadding(pad, pad, pad, pad);
                folderTile.addView(Icons.view(GetActivity.this,
                        Icons.Kind.FOLDER, 40, Ui.TEXT),
                        new LinearLayout.LayoutParams(
                                Ui.dp(GetActivity.this, 40),
                                Ui.dp(GetActivity.this, 40)));
                folderTile.addView(new View(GetActivity.this),
                        new LinearLayout.LayoutParams(1, 0, 1f));
                folderName = Ui.text(GetActivity.this, "", 15,
                        Ui.TEXT, Ui.W_SEMIBOLD);
                folderName.setMaxLines(2);
                folderName.setEllipsize(android.text.TextUtils.TruncateAt.END);
                folderName.setLineSpacing(0, 1.1f);
                folderTile.addView(folderName);
                folderMeta = Ui.text(GetActivity.this, "", 11.5f,
                        Ui.MUTED, Ui.W_MEDIUM);
                Ui.tabular(folderMeta);
                folderMeta.setMaxLines(1);
                LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                metaLp.topMargin = Ui.dp(GetActivity.this, 3);
                folderTile.addView(folderMeta, metaLp);
                folderTile.setDuplicateParentStateEnabled(true);
                folderTile.setVisibility(View.GONE);
                cell.addView(folderTile, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }

            // No per-cell entrance stagger (read as lag on folder
            // open); one grid fade in applyListing is the transition.
            if (cell.getAlpha() != 1f) cell.setAlpha(1f);
            if (cell.getTranslationY() != 0f) cell.setTranslationY(0f);

            if (selectedOrder == null
                    || !selectedOrder.keySet().equals(selected)) {
                selectedOrder = new HashMap<>();
                int i = 1;
                for (String key : selected) selectedOrder.put(key, i++);
            }
            Integer orderBox = selectedOrder.get(f.path);
            int order = orderBox == null ? -1 : orderBox - 1;
            boolean isSelected = !isFolderCell && order >= 0;
            if (ring == null) ring = Ui.selectionRing(GetActivity.this);
            cell.setForeground(isSelected ? ring : null);
            badge.setVisibility(isSelected ? View.VISIBLE : View.GONE);
            if (isSelected) setTextIfChanged(badge, String.valueOf(order + 1));
            // ONE small badge per cell, never two overlapping: folder
            // name, or "On phone · size", or just size.
            folderTile.setVisibility(isFolderCell ? View.VISIBLE : View.GONE);
            if (isFolderCell) {
                marker.setVisibility(View.GONE);
                tag.setVisibility(View.GONE);
                setTextIfChanged(folderName, f.name);
                if (f.modifiedUnix > 0) {
                    setTextIfChanged(folderMeta, dateLabel(f.modifiedUnix));
                    folderMeta.setVisibility(View.VISIBLE);
                } else {
                    folderMeta.setVisibility(View.GONE);
                }
                cell.setContentDescription("Folder " + f.name);
            } else if (onPhone.contains(f.path)) {
                marker.setVisibility(View.GONE);
                setTextIfChanged(tag, "On phone  ·  " + sizeLabel(f.size));
                tag.setVisibility(View.VISIBLE);
            } else {
                tag.setVisibility(View.GONE);
                setTextIfChanged(marker, sizeLabel(f.size));
                marker.setVisibility(View.VISIBLE);
            }

            boolean isImage = HelperClient.isImageName(f.name);
            // Swap the drawn type icon when the kind changes on recycle.
            Icons.Kind want = isFolderCell ? Icons.Kind.FOLDER
                    : f.isVideo ? Icons.Kind.VIDEO
                    : isImage ? Icons.Kind.IMAGE : Icons.Kind.FILE;
            View freshIcon = cell.getChildAt(1);
            if (freshIcon.getTag() != want) {
                FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(
                        iconPx, iconPx, Gravity.CENTER);
                freshIcon = Icons.view(GetActivity.this, want, 34, Ui.MUTED);
                freshIcon.setTag(want);
                cell.removeViewAt(1);
                cell.addView(freshIcon, 1, iconLp);
            }
            final View iconView = freshIcon;
            iconView.setVisibility(View.VISIBLE); // placeholder until thumb lands, never black

            // Cache key carries size+mtime: a replaced file at the
            // same path never shows the old thumbnail.
            String thumbKey = VideoThumb.key(f);
            boolean sameCell = thumbKey.equals(image.getTag());
            image.setTag(thumbKey);
            Bitmap cached = isFolderCell ? null : cache.get(thumbKey);
            if (cached != null) {
                if (!sameCell) image.setImageBitmap(cached);
                iconView.setVisibility(View.GONE);
            } else {
                if (!sameCell) image.setImageBitmap(null);
                iconView.setVisibility(View.VISIBLE);
                if ((isImage || f.isVideo) && !isFolderCell) {
                    requestThumb(f, image, iconView, position, false);
                }
            }
            return cell;
        }

        void shutdown() { thumbs.shutdownNow(); videoThumbs.shutdownNow(); }
    }
}
