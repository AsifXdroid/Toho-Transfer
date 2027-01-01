package com.asif.phonetransfer;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Preview a photo/video from this phone before sending (Asif,
 * 2027-01-01): tap in the Send grid opens it full screen — photo pinch
 * zoom + swipe to neighbours, video plays with controls, true
 * immersive full screen like the laptop player. A clear Select /
 * Selected pill picks it without leaving the preview; picked count +
 * Send stay reachable; back returns to the same grid place with the
 * selection synced (result intent).
 */
public final class LocalPreviewActivity extends Activity {
    public static final String EXTRA_URIS = "uris";
    public static final String EXTRA_NAMES = "names";
    public static final String EXTRA_VIDEOS = "videos";
    public static final String EXTRA_INDEX = "index";
    public static final String EXTRA_SELECTED = "selected";
    public static final String RESULT_SELECTED = "selected";
    public static final String RESULT_SEND = "send";
    public static final String EXTRA_DEST = "dest";
    public static final String EXTRA_DEST_EXPLICIT = "destExplicit";
    public static final String RESULT_DEST = "dest";
    public static final String RESULT_DEST_EXPLICIT = "destExplicit";

    private String[] uris = new String[0];
    private String[] names = new String[0];
    private boolean[] videos = new boolean[0];
    private int index;
    private int initialIndex;
    private boolean finishingShared;
    private final Set<String> selected = new LinkedHashSet<>();

    private LinearLayout topBar;
    private View backButton;
    private LinearLayout bottomBar;
    private TextView titleText;
    private TextView statusText;
    private FrameLayout stage;
    private LinearLayout videoControls;
    private LinearLayout playPill;
    private SeekBar seek;
    private TextView timeText;
    private LinearLayout selectPill;
    private LinearLayout sendPill;
    private LinearLayout folderButton;
    private Prefs prefs;
    private String destPath = "";
    private boolean destExplicit;
    private boolean controlsVisible = true;
    private boolean videoCurrent;
    private boolean seeking;
    private int videoWidth;
    private int videoHeight;
    private final Runnable hideRunnable = () -> setControlsVisible(false);

    private MediaPlayer player;
    private SurfaceView surface;
    private android.widget.ImageView poster;
    private boolean surfaceReady;
    private boolean prepared;
    private android.media.AudioFocusRequest audioFocus;
    private boolean wantPlay = true;
    private int generation;

    private final ExecutorService io = Executors.newFixedThreadPool(3);
    // Neighbour bitmaps preloaded so a swipe slide is never blank.
    private final java.util.Map<Integer, Bitmap> bitmapCache =
            new java.util.HashMap<>();
    private final java.util.Map<Integer, Bitmap> thumbCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            updateTime();
            main.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        Intent in = getIntent();
        if (in != null) {
            String d = in.getStringExtra(EXTRA_DEST);
            destPath = d == null ? "" : d;
            destExplicit = in.getBooleanExtra(EXTRA_DEST_EXPLICIT, false);
        }
        if (in != null) {
            try {
                if (in.getStringArrayExtra(EXTRA_URIS) != null) {
                    uris = in.getStringArrayExtra(EXTRA_URIS);
                }
                if (in.getStringArrayExtra(EXTRA_NAMES) != null) {
                    names = in.getStringArrayExtra(EXTRA_NAMES);
                }
                if (in.getBooleanArrayExtra(EXTRA_VIDEOS) != null) {
                    videos = in.getBooleanArrayExtra(EXTRA_VIDEOS);
                }
                ArrayList<String> picked =
                        in.getStringArrayListExtra(EXTRA_SELECTED);
                if (picked != null) selected.addAll(picked);
            } catch (Throwable ignored) {
                // Bad extras: empty preview with plain note, no crash.
                uris = new String[0];
            }
        }
        // Normalise lengths: a short names/videos array must never
        // index-crash the preview (defensive, v1.3.8).
        if (names.length != uris.length) {
            String[] fixed = new String[uris.length];
            for (int i = 0; i < uris.length; i++) {
                fixed[i] = i < names.length && names[i] != null
                        ? names[i] : "Photo or video";
            }
            names = fixed;
        }
        if (videos.length != uris.length) {
            boolean[] fixed = new boolean[uris.length];
            System.arraycopy(videos, 0, fixed, 0,
                    Math.min(videos.length, uris.length));
            videos = fixed;
        }
        index = Math.max(0, Math.min(
                in == null ? 0 : in.getIntExtra(EXTRA_INDEX, 0),
                Math.max(0, uris.length - 1)));

        initialIndex = index;
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.BG);
        stage = new FrameLayout(this);
        stage.setBackgroundColor(Ui.BG);
        Ui.prepareSharedPreview(this, stage);
        frame.addView(stage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        stage.setOnClickListener(v -> toggleControls());

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(scrim(true));
        Ui.insetPaddingCutout(this, topBar, 80, 14, 16, 20);
        titleText = Ui.text(this, "", 17, Ui.TEXT, Ui.W_SEMIBOLD);
        titleText.setMaxLines(1);
        titleText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        topBar.addView(titleText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        frame.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        statusText = Ui.text(this, "", 15.5f, Ui.MUTED, Ui.W_MEDIUM);
        statusText.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        statusLp.leftMargin = Ui.dp(this, 32);
        statusLp.rightMargin = Ui.dp(this, 32);
        frame.addView(statusText, statusLp);

        bottomBar = buildBottomBar();
        frame.addView(bottomBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        backButton = Ui.floatingBack(this, this::finish);
        frame.addView(backButton, Ui.floatingBackParams(this));
        Ui.insetMarginsCutout(this, backButton, 16, 12, 0, 0);
        setContentView(frame);
        enterImmersive();
        publishResult(false);
        if (uris.length == 0) {
            statusText.setText("Nothing to preview. Go back and tap a photo or video.");
            return;
        }
        showCurrent();
    }

    private LinearLayout buildBottomBar() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackground(scrim(false));
        Ui.insetPaddingCutout(this, col, 24, 24, 24, 20);

        // Video controls (seek + play/time/rotate), hidden for photos.
        videoControls = new LinearLayout(this);
        videoControls.setOrientation(LinearLayout.VERTICAL);
        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.getProgressDrawable().setTint(Ui.ACCENT);
        seek.getThumb().setTint(Ui.TEXT);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                if (fromUser && prepared && player != null) {
                    int dur = safeDuration();
                    if (dur > 0) timeText.setText(
                            clock(dur * p / 1000) + "  /  " + clock(dur));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                seeking = true;
                main.removeCallbacks(hideRunnable);
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                if (prepared && player != null) {
                    int dur = safeDuration();
                    if (dur > 0) player.seekTo(dur * bar.getProgress() / 1000);
                }
                scheduleHide();
            }
        });
        videoControls.addView(seek);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        playPill = Ui.primaryPill(this, Icons.Kind.PAUSE, "Pause");
        playPill.setPadding(Ui.dp(this, 22), Ui.dp(this, 13),
                Ui.dp(this, 22), Ui.dp(this, 13));
        playPill.setOnClickListener(v -> togglePlay());
        row.addView(playPill);
        timeText = Ui.text(this, "0:00  /  0:00", 14.5f, Ui.MUTED, Ui.W_MEDIUM);
        Ui.tabular(timeText);
        LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        timeLp.leftMargin = Ui.dp(this, 16);
        row.addView(timeText, timeLp);
        LinearLayout rotate = new LinearLayout(this);
        rotate.setOrientation(LinearLayout.HORIZONTAL);
        rotate.setGravity(Gravity.CENTER);
        rotate.setBackground(Ui.glassButton(this, 999));
        rotate.setPadding(Ui.dp(this, 12), Ui.dp(this, 12),
                Ui.dp(this, 12), Ui.dp(this, 12));
        rotate.setClickable(true);
        rotate.setFocusable(true);
        rotate.setContentDescription("Rotate full screen");
        rotate.addView(Icons.view(this, Icons.Kind.EXPAND, 22, Ui.TEXT),
                new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        Ui.pressScale(rotate, 0.94f);
        rotate.setOnClickListener(v -> { toggleOrientation(); showControls(); });
        row.addView(rotate);
        videoControls.addView(row);
        col.addView(videoControls);

        // Select + Send: always reachable in the preview.
        LinearLayout pickRow = new LinearLayout(this);
        pickRow.setOrientation(LinearLayout.HORIZONTAL);
        pickRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pickLp.topMargin = Ui.dp(this, 14);
        selectPill = Ui.primaryPill(this, Icons.Kind.CHECK, "Select");
        selectPill.setPadding(Ui.dp(this, 28), Ui.dp(this, 15),
                Ui.dp(this, 28), Ui.dp(this, 15));
        selectPill.setContentDescription("Select this for sending");
        selectPill.setOnClickListener(v -> toggleSelected());
        pickRow.addView(selectPill);
        sendPill = Ui.pill(this, "0 selected", "Send");
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sendLp.leftMargin = Ui.dp(this, 12);
        sendPill.setLayoutParams(sendLp);
        sendPill.setOnClickListener(v -> {
            publishResult(true);
            finish();
        });
        pickRow.addView(sendPill);
        folderButton = Ui.topPill(this, Icons.Kind.FOLDER, destLabel(), true);
        folderButton.setMinimumHeight(Ui.dp(this, 52));
        TextView folderText = Ui.topPillText(folderButton);
        if (folderText != null) folderText.setMaxWidth(Ui.dp(this, 110));
        folderButton.setOnClickListener(v -> chooseFolder());
        LinearLayout.LayoutParams folderLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        folderLp.leftMargin = Ui.dp(this, 10);
        pickRow.addView(folderButton, folderLp);
        col.addView(pickRow, pickLp);
        return col;
    }

    // ---- current file ---------------------------------------------------------

    private String currentUri() { return uris[index]; }
    private String currentName() {
        return index < names.length ? names[index] : "";
    }
    private boolean currentIsVideo() {
        return index < videos.length && videos[index];
    }

    private void showCurrent() {
        generation++;
        prepared = false;
        wantPlay = true;
        releasePlayer();
        stage.removeAllViews();
        videoWidth = 0;
        videoHeight = 0;
        videoCurrent = currentIsVideo();
        titleText.setText(currentName());
        statusText.setVisibility(View.GONE);
        updatePickPills();
        if (videoCurrent) {
            videoControls.setVisibility(View.VISIBLE);
            setPlayPill(true);
            seek.setProgress(0);
            timeText.setText("0:00  /  0:00");
            showVideo();
        } else {
            videoControls.setVisibility(View.GONE);
            showPhoto();
        }
        showControls();
        preloadNeighbours();
    }

    private void step(int dir) {
        int next = index + dir;
        if (next < 0 || next >= uris.length) {
            Toast.makeText(this, dir > 0 ? "Last one here." : "First one here.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        index = next;
        showCurrent();
    }

    private PreviewSwipe.Callback pagerCallback() {
        return new PreviewSwipe.Callback() {
            @Override public View makeNeighbour(int dir) {
                int next = index + dir;
                if (next < 0 || next >= uris.length) return null;
                return neighbourView(next);
            }
            @Override public void commit(int dir) { step(dir); }
            @Override public void edge(int dir) {
                Toast.makeText(LocalPreviewActivity.this,
                        dir > 0 ? "Last one here." : "First one here.",
                        Toast.LENGTH_SHORT).show();
            }
        };
    }

    /** Neighbour page: full, else 512px thumb, else placeholder
     *  that fills in — never a plain black page sliding in. */
    private View neighbourView(int at) {
        FrameLayout page = new FrameLayout(this);
        page.setBackgroundColor(Ui.BG);
        android.widget.ImageView img = new android.widget.ImageView(this);
        img.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        Bitmap bmp = bitmapCache.get(at);
        if (bmp == null) bmp = thumbCache.get(at);
        if (bmp != null) img.setImageBitmap(bmp);
        page.addView(img, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        if (bmp == null) {
            View icon = Icons.view(this, Icons.Kind.IMAGE, 40, Ui.MUTED);
            page.addView(icon, new FrameLayout.LayoutParams(
                    Ui.dp(this, 40), Ui.dp(this, 40), Gravity.CENTER));
            io.execute(() -> {
                Bitmap t = loadThumbBitmap(at);
                if (t == null) return;
                thumbCache.put(at, t);
                main.post(() -> {
                    if (img.getParent() != null && img.getDrawable() == null) {
                        img.setImageBitmap(t);
                        icon.setVisibility(View.GONE);
                    }
                });
            });
        }
        return page;
    }

    private void preloadNeighbours() {
        final int at = index;
        for (int d : new int[]{-1, 1}) {
            int next = at + d;
            if (next < 0 || next >= uris.length) continue;
            if (bitmapCache.containsKey(next)) continue;
            io.execute(() -> {
                if (!thumbCache.containsKey(next)) {
                    Bitmap t = loadThumbBitmap(next);
                    if (t != null) thumbCache.put(next, t);
                }
                Bitmap bmp = loadBitmap(next);
                if (bmp != null) {
                    main.post(() -> {
                        bitmapCache.put(next, bmp);
                        bitmapCache.keySet().removeIf(
                                k -> Math.abs(k - index) > 1);
                        thumbCache.keySet().removeIf(
                                k -> Math.abs(k - index) > 1);
                    });
                }
            });
        }
    }

    private Bitmap loadThumbBitmap(int at) {
        try {
            return getContentResolver().loadThumbnail(
                    Uri.parse(uris[at]), new Size(512, 512), null);
        } catch (Exception e) {
            return null;
        }
    }

    /** Photo: decode the ORIGINAL file (v1.3.20). loadThumbnail
     *  returned the phone's small cached thumb full-screen on Asif's
     *  phone and never sharpened. Sampled decode of the real bytes,
     *  long edge up to 4096 (zoom headroom), EXIF rotation applied.
     *  Video poster keeps loadThumbnail. */
    private Bitmap loadBitmap(int at) {
        Uri uri = Uri.parse(uris[at]);
        if (videos[at]) {
            try {
                return getContentResolver().loadThumbnail(
                        uri, new Size(720, 720), null);
            } catch (Exception e) { return null; }
        }
        try {
            int target = Math.min(4096, Math.max(2560, 2 * Math.max(
                    getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels)));
            android.graphics.BitmapFactory.Options bounds =
                    new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (java.io.InputStream in =
                         getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                android.graphics.BitmapFactory.decodeStream(in, null, bounds);
            }
            android.graphics.BitmapFactory.Options opts =
                    new android.graphics.BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            opts.inSampleSize = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight)
                    / (opts.inSampleSize * 2) >= target) {
                opts.inSampleSize *= 2;
            }
            Bitmap bmp;
            try (java.io.InputStream in =
                         getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                bmp = android.graphics.BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null) {
                // Undecodable original (rare format): thumb fallback.
                return getContentResolver().loadThumbnail(
                        uri, new Size(1024, 1024), null);
            }
            // EXIF rotation from the original stream.
            try (java.io.InputStream in =
                         getContentResolver().openInputStream(uri)) {
                if (in != null) {
                    android.media.ExifInterface exif =
                            new android.media.ExifInterface(in);
                    int o = exif.getAttributeInt(
                            android.media.ExifInterface.TAG_ORIENTATION,
                            android.media.ExifInterface.ORIENTATION_NORMAL);
                    int deg = o == android.media.ExifInterface.ORIENTATION_ROTATE_90 ? 90
                            : o == android.media.ExifInterface.ORIENTATION_ROTATE_180 ? 180
                            : o == android.media.ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
                    if (deg != 0) {
                        android.graphics.Matrix m = new android.graphics.Matrix();
                        m.postRotate(deg);
                        Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0,
                                bmp.getWidth(), bmp.getHeight(), m, true);
                        if (rotated != bmp) bmp.recycle();
                        bmp = rotated;
                    }
                }
            } catch (Exception ignored) {}
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    // ---- selection --------------------------------------------------------------

    private void toggleSelected() {
        String key = currentUri();
        if (!selected.remove(key)) selected.add(key);
        Ui.tick(selectPill);
        updatePickPills();
        publishResult(false);
        showControls(); // keep Select/Send in reach after picking
    }

    private void updatePickPills() {
        boolean picked = uris.length > 0 && selected.contains(currentUri());
        // Picked: green check + "Selected" on the white pill; tap removes.
        Ui.setPillIcon(selectPill, Icons.Kind.CHECK,
                picked ? Ui.ACCENT : Color.BLACK);
        Ui.setPillLabel(selectPill, picked ? "Selected" : "Select");
        selectPill.setContentDescription(picked
                ? "Selected for sending. Tap to unselect"
                : "Select this for sending");
        if (selected.isEmpty()) {
            sendPill.setVisibility(View.GONE);
            if (folderButton != null) folderButton.setVisibility(View.GONE);
        } else {
            sendPill.setVisibility(View.VISIBLE);
            Ui.setSelectionPill(sendPill, selected.size() + " selected", "Send"); // count roll below
            if (sendPill.getChildCount() > 0 && sendPill.getChildAt(0) instanceof TextView) Ui.rollText((TextView) sendPill.getChildAt(0), selected.size() + " selected", true);
            if (!destExplicit) destPath = autoDest();
            if (folderButton != null) {
                folderButton.setVisibility(View.VISIBLE);
                Ui.setTopPillLabel(folderButton, destLabel());
                folderButton.setContentDescription("Destination folder: "
                        + destLabel() + ". Tap to change.");
            }
        }
    }

    /** Kind of the known picks: 0 photos, 1 videos, 2 mixed/unknown. */
    private int selectionKind() {
        boolean photo = false, video = false;
        java.util.Set<String> known = new LinkedHashSet<>();
        for (int i = 0; i < uris.length; i++) {
            known.add(uris[i]);
            if (!selected.contains(uris[i])) continue;
            if (videos[i]) video = true; else photo = true;
        }
        for (String key : selected) {
            if (!known.contains(key)) return 2; // picked outside window
        }
        return video && photo ? 2 : (video ? 1 : 0);
    }

    private String autoDest() {
        int kind = selectionKind();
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

    private String destLabel() {
        return destPath == null || destPath.isEmpty()
                ? "Main" : FolderPicker.displayName(destPath);
    }

    /** Folder button: chooser sheet; confirm sets destination only. */
    private void chooseFolder() {
        if (selected.isEmpty()) return;
        final int kind = selectionKind();
        String subtitle = selected.size()
                + (selected.size() == 1 ? " item" : " items");
        SendFolderSheet.show(this, prefs, AppState.lastFound, subtitle,
                destPath, "Use this folder", picked -> {
                    destPath = picked;
                    destExplicit = true;
                    if (kind == 0) prefs.setPhotosDestFolder(picked);
                    else if (kind == 1) prefs.setVideosDestFolder(picked);
                    else prefs.setLastDestFolder(picked);
                    publishResult(false);
                    updatePickPills();
                    showControls();
                });
    }

    private void publishResult(boolean send) {
        Intent result = new Intent();
        result.putStringArrayListExtra(RESULT_SELECTED,
                new ArrayList<>(selected));
        result.putExtra(RESULT_SEND, send);
        result.putExtra(RESULT_DEST, destPath);
        result.putExtra(RESULT_DEST_EXPLICIT, destExplicit);
        setResult(RESULT_OK, result);
    }

    @Override public void finish() {
        if (!finishingShared && index == initialIndex
                && Ui.hasSharedPreview(this, stage)) {
            finishingShared = true;
            finishAfterTransition();
            return;
        }
        if (stage != null) stage.setTransitionName(null);
        super.finish();
        Ui.transitionBack(this);
    }

    // ---- photo --------------------------------------------------------------------

    private void showPhoto() {
        final int gen = generation;
        PreviewActivity.ZoomImageView image =
                new PreviewActivity.ZoomImageView(this);
        image.setBackgroundColor(Ui.BG);
        image.pager = pagerCallback();
        image.onTap = this::toggleControls;
        stage.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        final int at = index;
        Bitmap cached = bitmapCache.get(at);
        if (cached != null) {
            statusText.setVisibility(View.GONE);
            image.setImageBitmap(cached);
            return;
        }
        // Progressive: 512px thumb instantly, original sharpens in
        // place, same view, no black/flicker.
        Bitmap thumb = thumbCache.get(at);
        if (thumb != null) {
            statusText.setVisibility(View.GONE);
            image.setImageBitmap(thumb);
        } else {
            statusText.setText("Loading…");
            statusText.setVisibility(View.VISIBLE);
            io.execute(() -> {
                Bitmap t = loadThumbBitmap(at);
                if (t == null) return;
                thumbCache.put(at, t);
                main.post(() -> {
                    if (gen != generation || isFinishing()) return;
                    if (image.getDrawable() == null) {
                        statusText.setVisibility(View.GONE);
                        image.setImageBitmap(t);
                    }
                });
            });
        }
        io.execute(() -> {
            Bitmap bmp = loadBitmap(at);
            main.post(() -> {
                if (bmp != null) bitmapCache.put(at, bmp);
                if (gen != generation || isFinishing()) return;
                if (bmp == null) {
                    if (image.getDrawable() == null) {
                        statusText.setText("This photo could not be opened.");
                    }
                } else {
                    statusText.setVisibility(View.GONE);
                    image.setImageBitmap(bmp);
                }
            });
        });
    }

    // ---- video ----------------------------------------------------------------------

    private void showVideo() {
        final int gen = generation;
        statusText.setText("Loading…");
        statusText.setVisibility(View.VISIBLE);
        surface = new SurfaceView(this);
        surfaceReady = false;
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) {
                surfaceReady = true;
                if (player != null) player.setSurface(h.getSurface());
            }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int ht) {}
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                surfaceReady = false;
            }
        });
        FrameLayout videoPage = new FrameLayout(this);
        videoPage.setBackgroundColor(Ui.BG);
        videoPage.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        android.graphics.Bitmap cachedPoster = bitmapCache.get(index);
        if (cachedPoster != null) {
            poster = new android.widget.ImageView(this);
            poster.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            poster.setBackgroundColor(Ui.BG);
            poster.setImageBitmap(cachedPoster);
            videoPage.addView(poster, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            statusText.setVisibility(View.GONE);
        } else {
            poster = null;
        }
        stage.addView(videoPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        stage.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> fitSurface());
        // Finger-follow swipe to neighbour; tap toggles overlay.
        // Seek bar lives in the bottom bar, untouched by this.
        PreviewSwipe videoSwipe = new PreviewSwipe(videoPage, pagerCallback());
        surface.setOnTouchListener((v, e) -> {
            if (videoSwipe.handle(e, true)) return true;
            if (e.getActionMasked() == MotionEvent.ACTION_UP
                    && e.getEventTime() - e.getDownTime() < 250) {
                toggleControls();
            }
            return true;
        });

        try {
            player = new MediaPlayer();
            PlayerAudio.configure(player);
            audioFocus = PlayerAudio.requestFocus(this, focus -> {
                if (focus == android.media.AudioManager.AUDIOFOCUS_LOSS
                        || focus == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    if (player != null && prepared) {
                        try {
                            if (player.isPlaying()) player.pause();
                            setPlayPill(false);
                        } catch (IllegalStateException ignored) {}
                    }
                }
            });
            player.setDataSource(this, Uri.parse(currentUri()));
            if (surfaceReady) player.setSurface(surface.getHolder().getSurface());
            player.setOnPreparedListener(mp -> {
                if (gen != generation) return;
                prepared = true;
                statusText.setVisibility(View.GONE);
                videoWidth = mp.getVideoWidth();
                videoHeight = mp.getVideoHeight();
                fitSurface();
                boolean hasAudio = PlayerAudio.ensureAudioTrack(mp);
                if (wantPlay) mp.start();
                if (!hasAudio) {
                    statusText.setText("This video's sound can't play here. "
                            + "You can still select and send it.");
                    statusText.setVisibility(View.VISIBLE);
                }
                setPlayPill(wantPlay);
                scheduleHide();
                updateTime();
            });
            player.setOnInfoListener((mp, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START
                        && poster != null) {
                    final View p = poster;
                    poster = null;
                    p.animate().alpha(0f).setDuration(Ui.dur(this, 140))
                            .withEndAction(() -> p.setVisibility(View.GONE))
                            .start();
                }
                return true;
            });
            player.setOnCompletionListener(mp -> {
                if (gen != generation) return;
                setPlayPill(false);
                showControls();
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (gen != generation) return true;
                statusText.setText("This video could not be played here. "
                        + "You can still select and send it.");
                statusText.setVisibility(View.VISIBLE);
                setPlayPill(false);
                showControls();
                return true;
            });
            player.setOnVideoSizeChangedListener((mp, w, h) -> {
                if (gen != generation) return;
                videoWidth = w;
                videoHeight = h;
                fitSurface();
            });
            player.prepareAsync();
            main.removeCallbacks(ticker);
            main.post(ticker);
        } catch (Exception e) {
            statusText.setText("This video could not be played here. "
                    + "You can still select and send it.");
            statusText.setVisibility(View.VISIBLE);
        }
    }

    private void togglePlay() {
        if (player == null || !prepared) {
            wantPlay = !wantPlay;
            setPlayPill(wantPlay);
            return;
        }
        try {
            if (player.isPlaying()) {
                player.pause();
                setPlayPill(false);
                showControls();
            } else {
                player.start();
                setPlayPill(true);
                scheduleHide();
            }
        } catch (IllegalStateException ignored) {}
    }

    private void setPlayPill(boolean playing) {
        Ui.setPillIcon(playPill, playing ? Icons.Kind.PAUSE : Icons.Kind.PLAY,
                Color.BLACK);
        Ui.setPillLabel(playPill, playing ? "Pause" : "Play");
    }

    private void toggleOrientation() {
        int o = getResources().getConfiguration().orientation;
        setRequestedOrientation(
                o == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                        ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
    }

    private void fitSurface() {
        if (surface == null || videoWidth <= 0 || videoHeight <= 0) return;
        int sw = stage.getWidth(), sh = stage.getHeight();
        if (sw <= 0 || sh <= 0) return;
        float scale = Math.min((float) sw / videoWidth, (float) sh / videoHeight);
        int w = Math.max(1, Math.round(videoWidth * scale));
        int h = Math.max(1, Math.round(videoHeight * scale));
        ViewGroup.LayoutParams lp = surface.getLayoutParams();
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            surface.setLayoutParams(lp);
        }
    }

    private int safeDuration() {
        try {
            return player == null ? 0 : Math.max(0, player.getDuration());
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    private void updateTime() {
        if (player == null || !prepared || seeking) return;
        try {
            int dur = safeDuration();
            int pos = Math.max(0, player.getCurrentPosition());
            if (dur > 0) seek.setProgress((int) (pos * 1000L / dur));
            timeText.setText(clock(pos) + "  /  " + clock(dur));
            if (player.isPlaying()) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (IllegalStateException ignored) {}
    }

    private static String clock(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0
                ? h + ":" + String.format("%02d:%02d", m, sec)
                : m + ":" + String.format("%02d", sec);
    }

    // ---- true full screen overlay ------------------------------------------------

    private GradientDrawable scrim(boolean top) {
        return new GradientDrawable(
                top ? GradientDrawable.Orientation.TOP_BOTTOM
                        : GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Color.argb(165, 0, 0, 0), Color.TRANSPARENT});
    }

    private void enterImmersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersive();
    }

    private void toggleControls() {
        if (controlsVisible) setControlsVisible(false);
        else showControls();
    }

    private void showControls() {
        setControlsVisible(true);
        scheduleHide();
    }

    private void scheduleHide() {
        main.removeCallbacks(hideRunnable);
        boolean playing = false;
        try {
            playing = player != null && prepared && player.isPlaying();
        } catch (IllegalStateException ignored) {}
        // Auto-hide while playing or viewing a photo; paused/loading
        // keeps Select/Send reachable.
        if (playing || !videoCurrent) {
            main.postDelayed(hideRunnable, 3000);
        }
    }

    private void setControlsVisible(boolean visible) {
        controlsVisible = visible;
        if (!visible) main.removeCallbacks(hideRunnable);
        View[] overlay = {topBar, bottomBar, backButton};
        for (View v : overlay) {
            if (v == null) continue;
            v.animate().cancel();
            if (visible) {
                if (v.getVisibility() == View.VISIBLE && v.getAlpha() == 1f) continue;
                v.setVisibility(View.VISIBLE);
                v.animate().alpha(1f).setDuration(Ui.dur(this, 200)).start();
            } else {
                v.animate().alpha(0f).setDuration(Ui.dur(this, 220))
                        .withEndAction(() -> {
                            if (!controlsVisible) v.setVisibility(View.INVISIBLE);
                        }).start();
            }
        }
    }

    private void releasePlayer() {
        main.removeCallbacks(ticker);
        if (player != null) {
            try { player.release(); } catch (Exception ignored) {}
            PlayerAudio.abandonFocus(this, audioFocus);
            audioFocus = null;
            player = null;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override protected void onResume() {
        super.onResume();
        Ui.refreshGlass(this);
        enterImmersive();
    }

    @Override protected void onPause() {
        if (player != null && prepared) {
            try {
                if (player.isPlaying()) player.pause();
                setPlayPill(false);
            } catch (IllegalStateException ignored) {}
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        main.removeCallbacks(hideRunnable);
        generation++;
        releasePlayer();
        io.shutdownNow();
        super.onDestroy();
    }
}
