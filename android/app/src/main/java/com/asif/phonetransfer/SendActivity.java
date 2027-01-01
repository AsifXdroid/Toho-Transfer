package com.asif.phonetransfer;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.content.ContentUris;
import android.content.Intent;
import android.content.IntentSender;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Send screen: edge-to-edge album grid under small floating pills
 * ("Send to Laptop", "Select all") that hide on scroll down and
 * return on scroll up — only the floating back button always stays
 * (Asif, 2027-01-01). No count plate. The selection bar is Send plus
 * a folder button naming the destination: Send sends straight to the
 * auto default (photos/videos remembered, mixed = Settings default),
 * tapping the folder button opens the chooser. Tap
 * previews full screen (Select/Send inside);
 * long-press enters select mode, then taps toggle picks (white ring +
 * count badge); floating pill "N selected · Send" only when something
 * is selected. Progress is a
 * bottom sheet with big percentage, speed and time left.
 *
 * After a successful send a tiny FOLDED strip appears at the bottom
 * ("Sent ✓  N items  ⌄"). It is quiet, non-blocking and auto-dismisses in
 * ~7s. Ignoring it keeps everything on the phone (keep-by-default). Only
 * if the user deliberately taps to expand does "Delete from phone"
 * appear, and only for items the laptop confirmed receiving. Deleting
 * always goes through Android's system confirmation — never silent.
 */
public final class SendActivity extends Activity implements TransferService.UiListener {
    private static final int REQ_DELETE = 71;
    private static final int REQ_PREVIEW = 72;
    private static final long STRIP_DISMISS_MS = 7000;

    private Prefs prefs;
    private GridView grid;
    private AlbumAdapter adapter;
    private final List<TransferJob.MediaItem> items = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private TextView statusText;
    private LinearLayout statusPill;
    private LinearLayout hintPill;
    private boolean selectMode;
    private LinearLayout skeleton;
    private android.animation.ValueAnimator skeletonPulse;
    private LinearLayout titlePill;
    private LinearLayout countPill;
    private LinearLayout selectAllButton;
    private LinearLayout actionsButton;
    private Ui.HideOnScroll hideOnScroll;
    private FrameLayout pillContainer;
    private LinearLayout selectionPill;
    private LinearLayout selectionBar;
    private LinearLayout folderButton;
    private String destOverride;      // folder picked via folder button
    private int destOverrideKind = -1; // selection kind it was picked for
    private int pillShownCount = -1;
    private TransferUi transferUi;
    private String destPath = "";
    private FrameLayout stripContainer;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable stripDismiss;
    private List<Uri> pendingDeleteUris;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.BG);
        destPath = prefs.lastDestFolder();

        // Album grid fills the screen; pills float over it.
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
            // Selecting more while a transfer runs in the background is fine.
            if (selectMode) {
                togglePick(position, view);
            } else {
                dismissHint();
                Ui.tick(view);
                openPreview(position);
            }
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            // Long-press: enter select mode with this one picked.
            dismissHint();
            if (!selectMode) {
                selectMode = true;
                String key = items.get(position).uri.toString();
                if (!selected.contains(key)) togglePick(position, view);
                else { adapter.notifyDataSetChanged(); updateCount(); }
            } else {
                togglePick(position, view);
            }
            return true;
        });
        frame.addView(grid);

        // Loading skeleton over the grid from the first frame:
        // empty black must never look like an empty album.
        skeleton = Ui.skeletonGrid(this);
        Ui.insetPadding(this, skeleton, 0, 96, 0, 0);
        frame.addView(skeleton, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating pill bar: title pill + Select all pill.
        // Hides on scroll down, returns on scroll up / at top. The back
        // button is added separately below and always stays.
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.VERTICAL);
        Ui.insetPadding(this, topBar, 72, 12, 16, 0); // pills clear bars/cutout
        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        pillRow.setGravity(Gravity.CENTER_VERTICAL);
        pillRow.setMinimumHeight(Ui.dp(this, 38)); // swap never jumps
        titlePill = Ui.topPill(this, Icons.Kind.UPLOAD,
                "Send to Laptop", false);
        pillRow.addView(titlePill);
        // Selection mode: title goes, "N selected" takes its place.
        countPill = Ui.countPill(this, "0 selected");
        countPill.setVisibility(View.GONE);
        pillRow.addView(countPill);
        pillRow.addView(new View(this), new LinearLayout.LayoutParams(
                0, Ui.dp(this, 1), 1f));
        selectAllButton = Ui.smallTopPill(this, "Select all");
        selectAllButton.setContentDescription("Select all photos and videos");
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
        topBar.addView(pillRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // No count plate, no hint plate (Asif minimal): status pill
        // only for the empty-album message.
        statusPill = Ui.glassPill(this);
        statusText = Ui.text(this, "Loading photos and videos\u2026", 13, Ui.MUTED, Ui.W_MEDIUM);
        statusText.setMaxLines(3);
        statusText.setMaxWidth(Ui.dp(this, 260));
        statusText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusText.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        statusPill.addView(statusText);
        statusPill.setVisibility(View.VISIBLE); // loading, until album lands
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = Ui.dp(this, 8);
        statusLp.gravity = Gravity.START;
        topBar.addView(statusPill, statusLp);
        hideOnScroll = new Ui.HideOnScroll(topBar);
        grid.setOnScrollListener(hideOnScroll);
        // First grid row starts below the pills, then scrolls under them.
        topBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            int pad = b + Ui.dp(this, 10);
            if (grid.getPaddingTop() != pad) {
                grid.setPadding(0, pad, 0, Ui.dp(this, 96));
            }
        });

        // Floating pill, only when something is selected.
        pillContainer = new FrameLayout(this);
        Ui.insetPadding(this, pillContainer, 0, 0, 0, 0);
        frame.addView(pillContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        transferUi = new TransferUi(this, frame);
        frame.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        View sendBack = Ui.floatingBack(this, this::handleBack);
        frame.addView(sendBack, Ui.floatingBackParams(this));
        Ui.insetMargins(this, sendBack, 16, 12, 0, 0);

        // Folded post-send strip, over the content at the very bottom.
        stripContainer = new FrameLayout(this);
        Ui.insetPadding(this, stripContainer, 0, 0, 0, 0);
        frame.addView(stripContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));
        setContentView(frame);

        loadAlbum();
    }

    @Override protected void onResume() {
        super.onResume();
        TransferService.setUiListener(this);
        destPath = prefs.lastDestFolder(); // may have changed in Settings
        transferUi.refresh();
        TransferService.Finished finished =
                TransferService.takeFinished(TransferJob.Kind.SEND);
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
        if (adapter != null) adapter.shutdown();
        io.shutdownNow();
        super.onDestroy();
    }

    /** Back never cancels a transfer or silently loses picks. */
    private void handleBack() {
        if (transferUi.isSheetVisible()) {
            transferUi.hideSheet();
            transferUi.refresh(); // background pill, transfer keeps going
        } else if (selectMode || !selected.isEmpty()) {
            selectMode = false;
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

    // ---- album -------------------------------------------------------------------

    /** Calm loading: skeleton cells + small pill while the album
     *  loads. Empty is only said after the load completes. */
    private void showLoading() {
        if (skeleton != null) {
            skeleton.setVisibility(View.VISIBLE);
            if (skeletonPulse == null) {
                skeletonPulse = Ui.startSkeletonPulse(skeleton);
            }
        }
        if (statusText != null) {
            statusText.setText("Loading photos and videos\u2026");
            statusPill.setVisibility(View.VISIBLE);
        }
        if (hideOnScroll != null) hideOnScroll.show();
    }

    private void hideLoading() {
        Ui.stopPulse(skeleton, skeletonPulse);
        skeletonPulse = null;
        if (skeleton != null) skeleton.setVisibility(View.GONE);
    }

    private void loadAlbum() {
        showLoading();
        io.execute(() -> {
            List<TransferJob.MediaItem> loaded = queryAlbum();
            main.post(() -> {
                if (isFinishing()) return;
                hideLoading();
                items.clear();
                items.addAll(loaded);
                selected.retainAll(uriKeys(loaded));
                if (adapter == null) {
                    adapter = new AlbumAdapter(this, items, selected);
                    adapter.attachGrid(grid);
                    grid.setAdapter(adapter);
                } else {
                    adapter.notifyDataSetChanged();
                }
                adapter.prefetchRange(0, 18);
                if (items.isEmpty()) {
                    statusText.setText("No photos or videos found. If you did not "
                            + "allow photo permission, allow it in Settings, under "
                            + "Apps, Toho Transfer, Permissions.");
                    statusPill.setVisibility(View.VISIBLE);
                } else {
                    statusPill.setVisibility(View.GONE);
                }
                updateCount();
            });
        });
    }

    private static Set<String> uriKeys(List<TransferJob.MediaItem> list) {
        Set<String> keys = new LinkedHashSet<>();
        for (TransferJob.MediaItem m : list) keys.add(m.uri.toString());
        return keys;
    }

    private List<TransferJob.MediaItem> queryAlbum() {
        List<TransferJob.MediaItem> out = new ArrayList<>();
        queryCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, out);
        queryCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, out);
        Collections.sort(out, (a, b) -> Long.compare(b.modifiedUnix, a.modifiedUnix));
        return out;
    }

    private void queryCollection(Uri collection, boolean video,
                                 List<TransferJob.MediaItem> out) {
        String[] projection = video
                ? new String[]{
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.SIZE,
                        MediaStore.MediaColumns.DATE_MODIFIED,
                        MediaStore.Video.Media.DURATION}
                : new String[]{
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.SIZE,
                        MediaStore.MediaColumns.DATE_MODIFIED};
        try (Cursor c = getContentResolver().query(collection, projection,
                null, null, MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            if (c == null) return;
            int idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
            int nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
            int sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);
            int dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED);
            int durCol = video ? c.getColumnIndex(MediaStore.Video.Media.DURATION) : -1;
            while (c.moveToNext()) {
                TransferJob.MediaItem m = new TransferJob.MediaItem();
                m.uri = ContentUris.withAppendedId(collection, c.getLong(idCol));
                m.name = c.getString(nameCol);
                if (m.name == null || m.name.isEmpty()) m.name = video ? "video.mp4" : "photo.jpg";
                m.size = c.getLong(sizeCol);
                m.modifiedUnix = c.getLong(dateCol);
                m.isVideo = video;
                m.durationMs = durCol >= 0 ? c.getLong(durCol) : 0;
                out.add(m);
            }
        } catch (SecurityException e) {
            // No media permission: empty album + plain explanation on screen.
        }
    }

    /** Select all hidden here until select mode (minimal rule);
     *  the tap/hold hint lives in this sheet, not as a plate. */
    private void showActionsSheet() {
        java.util.List<Ui.SheetAction> actions = new java.util.ArrayList<>();
        boolean all = !items.isEmpty() && selected.size() == items.size();
        actions.add(new Ui.SheetAction(all ? "Clear selection" : "Select all",
                null, Icons.Kind.CHECK, false, this::toggleSelectAll));
        Ui.actionSheet(this, "Send to Laptop",
                "Tap to preview. Hold to select.", actions);
    }

    private void toggleSelectAll() {
        dismissHint();
        if (!items.isEmpty() && selected.size() == items.size()) {
            selected.clear();
            selectMode = false;
        } else {
            selectMode = true;
            for (TransferJob.MediaItem m : items) selected.add(m.uri.toString());
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        updateCount();
    }

    private void updateCount() {
        boolean selecting = selectMode || !selected.isEmpty();
        Ui.setTopPillLabel(selectAllButton,
                !items.isEmpty() && selected.size() == items.size()
                        ? "Clear" : "Select all");
        // Selecting (Asif): title removed, "N selected" in its
        // place, small Select all stays visible; only the other
        // toggles (three-dot) hide. Back always stays (separate
        // floating button). Top row locks visible while selecting
        // so count + Select all never scroll away. Exiting
        // selection restores title + three-dot, hides count.
        if (titlePill != null) {
            titlePill.setVisibility(selecting ? View.GONE : View.VISIBLE);
        }
        if (countPill != null) {
            Ui.setTopPillLabel(countPill, selected.size() + " selected");
            countPill.setVisibility(selecting ? View.VISIBLE : View.GONE);
        }
        selectAllButton.setVisibility(
                selecting ? View.VISIBLE : View.GONE);
        if (actionsButton != null) {
            actionsButton.setVisibility(
                    selecting ? View.GONE : View.VISIBLE);
        }
        if (hideOnScroll != null) hideOnScroll.setLockedVisible(selecting);

        // Selection pill slides up on first pick, down when cleared;
        // count changes update in place with a small pop (no rebuild).
        if (selected.isEmpty()) {
            destOverride = null;
            destOverrideKind = -1;
            if (selectionBar != null) {
                final LinearLayout old = selectionBar;
                selectionBar = null;
                selectionPill = null;
                folderButton = null;
                pillShownCount = -1;
                Ui.slideDownOut(old, 20, 200,
                        () -> pillContainer.removeView(old));
            }
        } else {
            String action = TransferService.isRunning() ? "Send next" : "Send";
            if (selectionBar == null) {
                // Spacious bar (Asif): big Send takes most width,
                // only a little folder button beside it. Count is
                // up top, not crammed into Send.
                selectionBar = new LinearLayout(this);
                selectionBar.setOrientation(LinearLayout.HORIZONTAL);
                selectionBar.setGravity(Gravity.CENTER_VERTICAL);
                selectionPill = Ui.bigActionPill(this, action);
                selectionPill.setContentDescription(action + " to "
                        + destLabel(effectiveDest()));
                selectionPill.setOnClickListener(v -> sendDirect());
                selectionBar.addView(selectionPill,
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                folderButton = Ui.topPill(this, Icons.Kind.FOLDER,
                        destLabel(effectiveDest()), true);
                folderButton.setMinimumHeight(Ui.dp(this, 56));
                TextView folderText = Ui.topPillText(folderButton);
                if (folderText != null) folderText.setMaxWidth(Ui.dp(this, 84));
                folderButton.setContentDescription("Destination folder: "
                        + destLabel(effectiveDest()) + ". Tap to change.");
                folderButton.setOnClickListener(v -> chooseFolder());
                LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                fLp.leftMargin = Ui.dp(this, 10);
                selectionBar.addView(folderButton, fLp);
                pillContainer.addView(selectionBar, Ui.selectionBarParams(this));
                Ui.slideUpIn(selectionBar, 24, 260);
            } else {
                Ui.setBigActionLabel(selectionPill, action);
                selectionPill.setContentDescription(action + " to "
                        + destLabel(effectiveDest()));
                Ui.setTopPillLabel(folderButton, destLabel(effectiveDest()));
                folderButton.setContentDescription("Destination folder: "
                        + destLabel(effectiveDest()) + ". Tap to change.");
                if (pillShownCount != selected.size() && countPill != null) {
                    Ui.tick(countPill);
                }
            }
            pillShownCount = selected.size();
        }
    }

    private void clearSelectionPill() {
        pillContainer.removeAllViews();
        selectionBar = null;
        selectionPill = null;
        folderButton = null;
        pillShownCount = -1;
    }

    // ---- preview / picking ---------------------------------------------------------

    private void togglePick(int position, View view) {
        TransferJob.MediaItem item = items.get(position);
        String key = item.uri.toString();
        boolean nowSelected = !selected.remove(key);
        if (nowSelected) selected.add(key);
        if (selected.isEmpty()) selectMode = false;
        adapter.notifyDataSetChanged();
        if (view != null) Ui.tick(view);
        if (nowSelected && view instanceof FrameLayout
                && ((FrameLayout) view).getChildCount() > 1) {
            View badge = ((FrameLayout) view).getChildAt(1);
            view.post(() -> Ui.popIn(badge, 0));
        }
        updateCount();
    }

    private void dismissHint() {
        if (hintPill != null && hintPill.getVisibility() == View.VISIBLE) {
            hintPill.setVisibility(View.GONE);
            prefs.setSendHintSeen();
        }
    }

    /** Tap opens the full-screen preview; selection syncs back by result,
     *  grid position/selection untouched while away. */
    private void openPreview(int position) {
        if (position < 0 || position >= items.size()) return;
        // Window around the tap: swipe neighbours without pushing a
        // huge album through the intent (binder limit).
        int from = Math.max(0, Math.min(position - 250, items.size() - 500));
        int to = Math.min(items.size(), from + 500);
        int n = to - from;
        String[] uris = new String[n];
        String[] names = new String[n];
        boolean[] videos = new boolean[n];
        for (int i = 0; i < n; i++) {
            TransferJob.MediaItem m = items.get(from + i);
            uris[i] = m.uri.toString();
            names[i] = m.name;
            videos[i] = m.isVideo;
        }
        Intent intent = new Intent(this, LocalPreviewActivity.class);
        intent.putExtra(LocalPreviewActivity.EXTRA_URIS, uris);
        intent.putExtra(LocalPreviewActivity.EXTRA_NAMES, names);
        intent.putExtra(LocalPreviewActivity.EXTRA_VIDEOS, videos);
        intent.putExtra(LocalPreviewActivity.EXTRA_INDEX, position - from);
        intent.putStringArrayListExtra(LocalPreviewActivity.EXTRA_SELECTED,
                new ArrayList<>(selected));
        // Destination for the preview folder button: explicit pick if
        // made, else the auto default for the current selection (or
        // this item's type when nothing is picked yet).
        int kind = selected.isEmpty()
                ? (items.get(position).isVideo ? 1 : 0) : selectionKind();
        boolean explicit = destOverride != null && destOverrideKind == kind;
        intent.putExtra(LocalPreviewActivity.EXTRA_DEST,
                explicit ? destOverride : autoDest(kind));
        intent.putExtra(LocalPreviewActivity.EXTRA_DEST_EXPLICIT, explicit);
        startActivityForResult(intent, REQ_PREVIEW);
        Ui.transitionForward(this);
    }

    // ---- sending -------------------------------------------------------------------

    /**
     * Destination folder (Asif): Send sends straight to the auto
     * default — photos-only to the remembered photos folder (first
     * time "Photos"), videos likewise, mixed to the Settings
     * default — no popup every time. The folder button beside Send
     * opens the chooser; confirming there sets the destination for
     * this send and remembers it for that type. Resends
     * (duplicate/failure) reuse the folder already set.
     */
    /** 0 = photos only, 1 = videos only, 2 = mixed. */
    private int selectionKind() {
        boolean photo = false, video = false;
        for (TransferJob.MediaItem m : items) {
            if (!selected.contains(m.uri.toString())) continue;
            if (m.isVideo) video = true; else photo = true;
        }
        return video && photo ? 2 : (video ? 1 : 0);
    }

    private String autoDest(int kind) {
        if (kind == 0) {
            String remembered = prefs.photosDestFolder();
            return remembered != null ? remembered : "Photos";
        }
        if (kind == 1) {
            String remembered = prefs.videosDestFolder();
            return remembered != null ? remembered : "Videos";
        }
        return prefs.lastDestFolder();
    }

    private String effectiveDest() {
        int kind = selectionKind();
        return destOverride != null && destOverrideKind == kind
                ? destOverride : autoDest(kind);
    }

    private static String destLabel(String path) {
        return path == null || path.isEmpty()
                ? "Main" : FolderPicker.displayName(path);
    }

    private void rememberDest(int kind, String path) {
        if (kind == 0) prefs.setPhotosDestFolder(path);
        else if (kind == 1) prefs.setVideosDestFolder(path);
        else prefs.setLastDestFolder(path);
    }

    private void sendDirect() {
        if (selected.isEmpty()) return;
        if (!prefs.isPaired()) {
            toast("Pair with the laptop first, from the home screen.");
            return;
        }
        int kind = selectionKind();
        destPath = effectiveDest();
        rememberDest(kind, destPath);
        startSend(false);
    }

    private void chooseFolder() {
        if (selected.isEmpty()) return;
        if (!prefs.isPaired()) {
            toast("Pair with the laptop first, from the home screen.");
            return;
        }
        int photos = 0, videos = 0;
        for (TransferJob.MediaItem m : items) {
            if (!selected.contains(m.uri.toString())) continue;
            if (m.isVideo) videos++; else photos++;
        }
        final int kind = selectionKind();
        String subtitle = kind == 0
                ? photos + (photos == 1 ? " photo" : " photos")
                : kind == 1
                        ? videos + (videos == 1 ? " video" : " videos")
                        : (photos + videos) + " items";
        SendFolderSheet.show(this, prefs, AppState.lastFound, subtitle,
                effectiveDest(), "Use this folder", picked -> {
                    destOverride = picked;
                    destOverrideKind = kind;
                    rememberDest(kind, picked);
                    updateCount(); // folder button label follows
                });
    }

    private void startSend(boolean forceDuplicate) {
        if (selected.isEmpty()) return;
        if (!prefs.isPaired()) {
            toast("Pair with the laptop first, from the home screen.");
            return;
        }
        hideStrip();
        clearSelectionPill();
        transferUi.onJobStarted(TransferService.isRunning());

        List<TransferJob.MediaItem> chosen = new ArrayList<>();
        for (TransferJob.MediaItem m : items) {
            if (selected.contains(m.uri.toString())) chosen.add(m);
        }
        io.execute(() -> {
            // Fresh discovery at send time: best path right now (cable > hotspot > Wi-Fi).
            Discovery.Found best = Discovery.best(Discovery.discover(), prefs.helperId());
            main.post(() -> {
                if (isFinishing()) return;
                if (transferUi.cancelRequested) { updateCount(); return; }
                if (best == null) {
                    transferUi.hideSheet();
                    transferUi.refresh();
                    updateCount();
                    Ui.resultSheet(this, "Laptop not found",
                            "Check the laptop is on and on the same Wi-Fi — or turn "
                                    + "on the phone hotspot, or plug in the USB cable "
                                    + "and turn on USB tethering.",
                            "Nothing was sent. Your picks are still selected.",
                            "Try again", () -> startSend(forceDuplicate), null);
                    return;
                }
                String stored = HashUtil.normalizeFingerprint(prefs.fingerprint());
                String seen = HashUtil.normalizeFingerprint(best.tlsFingerprint);
                if (!stored.isEmpty() && !seen.isEmpty() && !stored.equals(seen)) {
                    transferUi.hideSheet();
                    transferUi.refresh();
                    updateCount();
                    Ui.resultSheet(this, "Laptop identity changed",
                            "This laptop does not match the one paired before, so "
                                    + "nothing was sent. If the laptop was set up again, "
                                    + "pair again from the home screen.",
                            "Nothing was lost. Your picks are still selected.",
                            "Go to home screen", this::finish, null);
                    return;
                }
                AppState.remember(best);
                // Suggested Photos/Videos folder may not exist yet:
                // create it now (only once Send was actually tapped).
                // Idempotent; failure falls through to the send itself.
                if (destPath != null && !destPath.isEmpty()) {
                    final String dest = destPath;
                    io.execute(() -> {
                        try {
                            new HelperClient(best.host, best.port,
                                    prefs.fingerprint(), prefs.token())
                                    .mkdir(dest);
                        } catch (Exception ignored) {}
                        main.post(() -> {
                            if (!isFinishing()) beginJob(best, chosen, forceDuplicate);
                        });
                    });
                    return;
                }
                beginJob(best, chosen, forceDuplicate);
            });
        });
    }

    private void beginJob(Discovery.Found best,
                          List<TransferJob.MediaItem> chosen,
                          boolean forceDuplicate) {
        if (transferUi.cancelRequested) { updateCount(); return; }
        {
                TransferJob job = new TransferJob(TransferJob.Kind.SEND);
                job.host = best.host;
                job.port = best.port;
                job.fingerprint = prefs.fingerprint();
                job.token = prefs.token();
                job.destPath = destPath;
                job.helperId = prefs.helperId();
                job.forceDuplicate = forceDuplicate;
                job.sendItems.addAll(chosen);
                int ahead = TransferService.startJob(this, job);
                selected.clear();
                selectMode = false;
                if (adapter != null) adapter.notifyDataSetChanged();
                updateCount();
                if (ahead > 0) {
                    toast("Queued — it will send after the current transfer.");
                    transferUi.hideSheet();
                    transferUi.refresh();
                }
        }
    }

    @Override public void onProgress(TransferJob.Progress p) {
        transferUi.onProgress(p);
        updateCount();
    }

    @Override public void onFinished(List<TransferJob.Result> results, TransferJob.Kind kind) {
        transferUi.onFinished();
        if (kind != TransferJob.Kind.SEND || isFinishing()) return;
        TransferService.takeFinished(TransferJob.Kind.SEND);
        handleResults(results);
    }

    private void handleResults(List<TransferJob.Result> results) {
        updateCount();
        List<TransferJob.Result> confirmed = new ArrayList<>();
        List<TransferJob.Result> duplicates = new ArrayList<>();
        List<TransferJob.Result> failed = new ArrayList<>();
        StringBuilder notes = new StringBuilder();
        StringBuilder details = new StringBuilder();
        for (TransferJob.Result r : results) {
            if (r.outcome == TransferJob.Outcome.DUPLICATE) {
                duplicates.add(r);
                confirmed.add(r);
            } else if (r.confirmedOnLaptop()) {
                confirmed.add(r);
                if (r.message.contains("Saved on laptop as")) {
                    notes.append(r.name).append(": ").append(r.message).append("\n");
                }
            } else if (r.outcome == TransferJob.Outcome.FAILED) {
                failed.add(r);
                if (r.detail != null && !r.detail.isEmpty()) {
                    details.append(r.name).append(": ").append(r.detail).append("\n");
                }
            }
            // CANCELLED: user already settled it instantly; no dead dialog.
        }
        if (!confirmed.isEmpty()) {
            showFoldedStrip(confirmed);
        }
        if (!failed.isEmpty()) {
            showFailureSheet(failed, confirmed.size(), results.size(),
                    details.toString());
        } else if (!duplicates.isEmpty()) {
            int n = duplicates.size();
            Ui.resultSheet(this,
                    n == 1 ? "Already on the laptop" : n + " already on the laptop",
                    "The laptop already has " + (n == 1 ? "this exact file" : "these exact files")
                            + ", so nothing was sent again.",
                    null,
                    "Send anyway", () -> resend(duplicates, true),
                    "Skip", () -> {}, null);
        } else if (notes.length() > 0) {
            Ui.resultSheet(this, "Sent, with a note", notes.toString().trim(),
                    "Your files are safe on the laptop.",
                    "See them on laptop",
                    () -> {
                        startActivity(new Intent(this, GetActivity.class));
                        Ui.transitionForward(this);
                    }, null);
        }
    }

    /** Plain error: what happened, what is safe, concrete next actions. */
    private void showFailureSheet(List<TransferJob.Result> failed, int okCount,
                                  int total, String details) {
        String kind = failed.get(0).errorKind;
        String title;
        String body;
        String primary = "Try again";
        Runnable primaryAction = () -> resend(failed, false);
        String secondary = null;
        Runnable secondaryAction = null;
        switch (kind) {
            case "unreachable":
                title = "Laptop not reachable";
                body = "Check the laptop is on and on the same Wi-Fi — or turn on "
                        + "the phone hotspot, or plug in the USB cable and turn on "
                        + "USB tethering. Then resume; sending continues from "
                        + "where it stopped.";
                primary = "Resume";
                secondary = "Check laptop";
                secondaryAction = this::finish;
                break;
            case "full":
                title = "Laptop disk is full";
                body = "There is not enough free space on the laptop for "
                        + (failed.size() == 1 ? "this file" : "these files")
                        + ". Free some space, or choose another folder.";
                primary = "Choose another folder";
                primaryAction = () -> FolderPicker.show(this, prefs, AppState.lastFound,
                        "Send into which folder?", destPath, picked -> {
                            destPath = picked;
                            prefs.setLastDestFolder(picked);
                            resend(failed, false);
                        });
                secondary = "Try again";
                secondaryAction = () -> resend(failed, false);
                break;
            case "pairing":
                title = "Pairing problem";
                body = "The laptop does not recognise this phone any more. "
                        + "Pair again from the home screen, then send again.";
                primary = "Go to home screen";
                primaryAction = this::finish;
                break;
            case "file":
                title = "File problem";
                body = failed.get(0).message
                        + " Pick it again, or skip it and send the rest.";
                secondary = "Skip these";
                secondaryAction = () -> {};
                break;
            default:
                title = "Could not finish sending";
                body = failed.get(0).message + " Trying again usually fixes it.";
                break;
        }
        String safe = okCount > 0
                ? "Nothing was lost — " + okCount + " of " + total
                        + " already on the laptop."
                : "Nothing was lost. Your files are still on this phone.";
        StringBuilder list = new StringBuilder(body);
        if (failed.size() > 1) {
            list.append("\n\nNot sent yet: ");
            for (int i = 0; i < failed.size(); i++) {
                if (i > 0) list.append(", ");
                list.append(failed.get(i).name);
            }
        }
        Ui.resultSheet(this, title, list.toString(), safe,
                primary, primaryAction, secondary, secondaryAction, details);
    }

    private void resend(List<TransferJob.Result> itemsToResend, boolean force) {
        selected.clear();
        for (TransferJob.Result r : itemsToResend) {
            if (r.uriString != null) selected.add(r.uriString);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        updateCount();
        if (!selected.isEmpty()) startSend(force);
    }

    // ---- folded post-send strip (delete offer, folded by default) -------------------

    private void showFoldedStrip(List<TransferJob.Result> confirmed) {
        hideStrip();
        clearSelectionPill();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.hairline(this, Ui.GLASS, 999));
        card.setElevation(Ui.dp(this, 10));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER);
        header.setPadding(Ui.dp(this, 22), Ui.dp(this, 13), Ui.dp(this, 22), Ui.dp(this, 13));
        header.setClickable(true);
        header.setFocusable(true);
        Ui.pressScale(header, 0.98f);
        View check = Icons.view(this, Icons.Kind.CHECK, 18, Ui.ACCENT);
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 18), Ui.dp(this, 18));
        checkLp.rightMargin = Ui.dp(this, 8);
        header.addView(check, checkLp);
        TextView headerText = Ui.text(this,
                "Sent  ·  " + confirmed.size()
                        + (confirmed.size() == 1 ? " item" : " items"),
                14.5f, Ui.TEXT, Ui.W_SEMIBOLD);
        Ui.tabular(headerText);
        header.addView(headerText);
        View expandIcon = Icons.view(this, Icons.Kind.CHEVRON_DOWN, 18, Ui.MUTED);
        LinearLayout.LayoutParams expandLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 18), Ui.dp(this, 18));
        expandLp.leftMargin = Ui.dp(this, 8);
        header.addView(expandIcon, expandLp);
        card.addView(header);

        LinearLayout expanded = new LinearLayout(this);
        expanded.setOrientation(LinearLayout.VERTICAL);
        expanded.setVisibility(View.GONE);
        expanded.setPadding(Ui.dp(this, 22), 0, Ui.dp(this, 22), Ui.dp(this, 16));
        TextView explain = Ui.body(this,
                "Safe on the laptop. Delete the phone copies to free space?");
        explain.setTextSize(14);
        explain.setGravity(Gravity.CENTER);
        expanded.addView(explain);
        TextView delete = Ui.quietAction(this, "Delete from phone", Ui.DANGER);
        delete.setTypeface(Ui.weight(Ui.W_SEMIBOLD));
        delete.setOnClickListener(v -> {
            hideStrip();
            requestDelete(confirmed);
        });
        expanded.addView(delete);
        TextView keep = Ui.quietAction(this, "Keep on phone", Ui.MUTED);
        keep.setOnClickListener(v -> hideStrip());
        expanded.addView(keep);
        card.addView(expanded);

        // Deliberate tap expands; nothing about delete is visible before that.
        header.setOnClickListener(v -> {
            boolean nowExpanded = expanded.getVisibility() != View.VISIBLE;
            if (nowExpanded) Ui.expandView(expanded);
            else Ui.collapseView(expanded);
            card.setBackground(Ui.hairline(this, Ui.GLASS, nowExpanded ? 20 : 999));
            header.removeViewAt(2);
            View fresh = Icons.view(this,
                    nowExpanded ? Icons.Kind.CHEVRON_UP : Icons.Kind.CHEVRON_DOWN,
                    18, Ui.MUTED);
            LinearLayout.LayoutParams freshLp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 18), Ui.dp(this, 18));
            freshLp.leftMargin = Ui.dp(this, 8);
            header.addView(fresh, 2, freshLp);
            scheduleStripDismiss(); // fresh ~7s so the choice isn't rushed
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = Ui.dp(this, 24);
        lp.leftMargin = Ui.dp(this, 16);
        lp.rightMargin = Ui.dp(this, 16);
        stripContainer.addView(card, lp);
        Ui.slideUpIn(card, 24, 280); // Sent strip entrance
        Ui.popIn(check, 120);        // completion check scale/fade in
        scheduleStripDismiss();
    }

    private void scheduleStripDismiss() {
        if (stripDismiss != null) main.removeCallbacks(stripDismiss);
        stripDismiss = this::hideStrip;
        main.postDelayed(stripDismiss, STRIP_DISMISS_MS);
    }

    private void hideStrip() {
        if (stripDismiss != null) main.removeCallbacks(stripDismiss);
        stripDismiss = null;
        if (stripContainer.getChildCount() > 0) {
            final View old = stripContainer.getChildAt(0);
            Ui.slideDownOut(old, 20, 200, () -> stripContainer.removeView(old));
        }
        // Ignoring the strip = keep everything on the phone. Nothing else happens.
        updateCount();
    }

    // ---- delete from phone: system confirmation, never silent ------------------------

    private void requestDelete(List<TransferJob.Result> confirmed) {
        List<Uri> uris = new ArrayList<>();
        for (TransferJob.Result r : confirmed) {
            if (r.uriString != null) uris.add(Uri.parse(r.uriString));
        }
        if (uris.isEmpty()) return;
        pendingDeleteUris = uris;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { // API 30+
                PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(), uris);
                startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE,
                        null, 0, 0, 0);
            } else {
                // API 29: delete own media directly; system may still ask.
                int deleted = 0;
                for (Uri uri : uris) {
                    try {
                        deleted += getContentResolver().delete(uri, null, null);
                    } catch (RecoverableSecurityException e) {
                        startIntentSenderForResult(
                                e.getUserAction().getActionIntent().getIntentSender(),
                                REQ_DELETE, null, 0, 0, 0);
                        return;
                    }
                }
                onDeleteDone(deleted > 0);
            }
        } catch (IntentSender.SendIntentException e) {
            toast("Could not open the delete confirmation. Files kept on phone.");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PREVIEW) {
            if (resultCode == RESULT_OK && data != null) {
                ArrayList<String> picked = data.getStringArrayListExtra(
                        LocalPreviewActivity.RESULT_SELECTED);
                if (picked != null) {
                    selected.clear();
                    selected.addAll(picked);
                    selected.retainAll(uriKeys(items));
                    selectMode = !selected.isEmpty();
                    if (data.getBooleanExtra(
                            LocalPreviewActivity.RESULT_DEST_EXPLICIT, false)) {
                        destOverride = data.getStringExtra(
                                LocalPreviewActivity.RESULT_DEST);
                        destOverrideKind = selectionKind();
                    } else {
                        destOverride = null;
                        destOverrideKind = -1;
                    }
                    if (adapter != null) adapter.notifyDataSetChanged();
                    updateCount();
                    if (data.getBooleanExtra(
                            LocalPreviewActivity.RESULT_SEND, false)
                            && !selected.isEmpty()) {
                        sendDirect();
                    }
                }
            }
            return;
        }
        if (requestCode != REQ_DELETE) return;
        onDeleteDone(resultCode == RESULT_OK);
    }

    private void onDeleteDone(boolean deleted) {
        if (deleted) {
            if (pendingDeleteUris != null) {
                for (Uri uri : pendingDeleteUris) selected.remove(uri.toString());
            }
            toast("Deleted from phone. Copies are on the laptop.");
            loadAlbum();
        } else {
            toast("Kept on phone.");
        }
        pendingDeleteUris = null;
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }
}
