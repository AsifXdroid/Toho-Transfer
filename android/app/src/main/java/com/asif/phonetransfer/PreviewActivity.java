package com.asif.phonetransfer;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Watch / View / Listen straight from the laptop — nothing is saved to
 * the phone first. Video+audio stream through StreamProxy (loopback ->
 * pinned TLS -> helper Range endpoint), so seeking asks the laptop only
 * for the bytes around that moment. Photos stream full-size with pinch
 * zoom and swipe to the next/previous previewable file in the folder.
 *
 * Plain words only; errors say what happened + what is safe + next step.
 * Playback position is remembered per file on this phone.
 */
public final class PreviewActivity extends Activity {
    public static final String EXTRA_PATHS = "paths";
    public static final String EXTRA_NAMES = "names";
    public static final String EXTRA_SIZES = "sizes";
    public static final String EXTRA_INDEX = "index";
    public static final String EXTRA_HOST = "host";
    public static final String EXTRA_PORT = "port";

    private Prefs prefs;
    private String[] paths = new String[0];
    private String[] names = new String[0];
    private long[] sizes = new long[0];
    private int index;
    private int initialIndex;
    private boolean finishingShared;
    private String host;
    private int port;

    private LinearLayout topBar;
    private View backButton;
    private boolean controlsVisible = true;
    private boolean videoCurrent;
    private int videoWidth;
    private int videoHeight;
    private final Runnable hideControlsRunnable = () -> setControlsVisible(false);
    private TextView titleText;
    private TextView statusText;
    private FrameLayout stage;
    private LinearLayout controls;
    private LinearLayout playPill;
    private SeekBar seek;
    private TextView timeText;
    private boolean seeking;

    private StreamProxy proxy;
    private MediaPlayer player;
    private SurfaceView surface;
    private ImageView poster;
    private boolean surfaceReady;
    private boolean prepared;
    private boolean wantPlay = true;
    private boolean errorShown;
    private boolean noAudioShown;
    private android.media.AudioFocusRequest audioFocus;
    private int generation; // stale callbacks from a previous file die here

    private final ExecutorService io = Executors.newFixedThreadPool(3); // current + neighbours in parallel, no serial black wait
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
        if (in.getStringArrayExtra(EXTRA_PATHS) != null) {
            paths = in.getStringArrayExtra(EXTRA_PATHS);
        }
        if (in.getStringArrayExtra(EXTRA_NAMES) != null) {
            names = in.getStringArrayExtra(EXTRA_NAMES);
        }
        if (in.getLongArrayExtra(EXTRA_SIZES) != null) {
            sizes = in.getLongArrayExtra(EXTRA_SIZES);
        }
        index = Math.max(0, Math.min(in.getIntExtra(EXTRA_INDEX, 0),
                Math.max(0, paths.length - 1)));
        host = in.getStringExtra(EXTRA_HOST);
        port = in.getIntExtra(EXTRA_PORT, 47821);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.BG);

        initialIndex = index;
        stage = new FrameLayout(this);
        stage.setBackgroundColor(Ui.BG);
        Ui.prepareSharedPreview(this, stage);
        frame.addView(stage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top bar over the video: name + Save (saving stays one tap away,
        // never forced). Scrim keeps words readable on bright frames.
        LinearLayout top = new LinearLayout(this);
        topBar = top;
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackground(scrim(true));
        Ui.insetPaddingCutout(this, top, 80, 14, 16, 20);
        titleText = Ui.text(this, "", 17, Ui.TEXT, Ui.W_SEMIBOLD);
        titleText.setMaxLines(1);
        titleText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(titleText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // One dots pill only; Save lives in its sheet (minimal rule).
        LinearLayout more = Ui.iconPill(this, Icons.Kind.MORE);
        more.setContentDescription("More actions");
        more.setOnClickListener(v -> showMore());
        top.addView(more);
        frame.addView(top, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));

        statusText = Ui.text(this, "", 15.5f, Ui.MUTED, Ui.W_MEDIUM);
        statusText.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        statusLp.leftMargin = Ui.dp(this, 32);
        statusLp.rightMargin = Ui.dp(this, 32);
        frame.addView(statusText, statusLp);

        controls = buildControls();
        frame.addView(controls, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        backButton = Ui.floatingBack(this, this::finish);
        frame.addView(backButton, Ui.floatingBackParams(this));
        Ui.insetMarginsCutout(this, backButton, 16, 12, 0, 0);
        // Tap the stage (audio / empty area) toggles the overlay.
        stage.setOnClickListener(v -> toggleControls());
        setContentView(frame);
        enterImmersive();
        showControls();

        if (paths.length == 0 || host == null) {
            showError("Nothing to preview",
                    "Go back and tap a photo, video or song on the laptop.",
                    false);
            return;
        }
        showCurrent();
    }

    private LinearLayout buildControls() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackground(scrim(false));
        Ui.insetPaddingCutout(this, col, 24, 24, 24, 20);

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
                main.removeCallbacks(hideControlsRunnable);
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                if (prepared && player != null) {
                    int dur = safeDuration();
                    if (dur > 0) {
                        statusText.setText("Loading from laptop…");
                        statusText.setVisibility(View.VISIBLE);
                        player.seekTo(dur * bar.getProgress() / 1000);
                    }
                }
                scheduleHideControls();
            }
        });
        col.addView(seek);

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
        // Already true full screen: this drawn pill only rotates.
        LinearLayout full = new LinearLayout(this);
        full.setOrientation(LinearLayout.HORIZONTAL);
        full.setGravity(Gravity.CENTER);
        full.setBackground(Ui.glassButton(this, 999));
        full.setPadding(Ui.dp(this, 12), Ui.dp(this, 12),
                Ui.dp(this, 12), Ui.dp(this, 12));
        full.setClickable(true);
        full.setFocusable(true);
        full.setContentDescription("Rotate full screen");
        full.addView(Icons.view(this, Icons.Kind.EXPAND, 22, Ui.TEXT),
                new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        Ui.pressScale(full, 0.94f);
        full.setOnClickListener(v -> { toggleFullscreen(); showControls(); });
        row.addView(full);
        col.addView(row);
        return col;
    }

    // ---- current file -----------------------------------------------------------

    private String currentPath() { return paths[index]; }
    private String currentName() {
        return index < names.length ? names[index] : currentPath();
    }

    private void showCurrent() {
        generation++;
        errorShown = false;
        prepared = false;
        wantPlay = true;
        releasePlayer();
        stage.removeAllViews();
        videoWidth = 0;
        videoHeight = 0;
        videoCurrent = HelperClient.isVideoName(currentName());
        titleText.setText(currentName());
        String name = currentName();
        if (HelperClient.isImageName(name)) {
            controls.setVisibility(View.GONE);
            showPhoto();
        } else {
            controls.setVisibility(View.VISIBLE);
            setPlayPill(true);
            seek.setProgress(0);
            timeText.setText("0:00  /  0:00");
            showStream(HelperClient.isVideoName(name));
        }
        showControls(); // photo overlay auto-hides; video waits for play
        preloadNeighbours();
    }

    private PreviewSwipe.Callback pagerCallback() {
        return new PreviewSwipe.Callback() {
            @Override public View makeNeighbour(int dir) {
                int next = index + dir;
                if (next < 0 || next >= paths.length) return null;
                return neighbourView(next);
            }
            @Override public void commit(int dir) { step(dir); }
            @Override public void edge(int dir) {
                Toast.makeText(PreviewActivity.this,
                        dir > 0 ? "Last one here." : "First one here.",
                        Toast.LENGTH_SHORT).show();
            }
        };
    }

    /** Neighbour page shown during the slide: full bitmap if ready,
     *  else the 1024px thumb, else a placeholder that fills in when
     *  the thumb lands — never a plain black page sliding in. */
    private View neighbourView(int at) {
        FrameLayout page = new FrameLayout(this);
        page.setBackgroundColor(Ui.BG);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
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
        // No filename here: it doubled the title during the slide.
        return page;
    }

    private void preloadNeighbours() {
        final int at = index;
        for (int d : new int[]{-1, 1}) {
            int next = at + d;
            if (next < 0 || next >= paths.length) continue;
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

    /** Fast first paint (Asif: low quality first is fine, original
     *  within ~1s): 1024px helper thumb / cached video frame. */
    private Bitmap loadThumbBitmap(int at) {
        try {
            String name = at < names.length ? names[at] : paths[at];
            if (HelperClient.isVideoName(name)) {
                HelperClient.RemoteFile rf = new HelperClient.RemoteFile();
                rf.name = name; rf.path = paths[at]; rf.isVideo = true;
                if (at < sizes.length) rf.size = sizes[at];
                return VideoThumb.cached(this, rf);
            }
            if (!HelperClient.isImageName(name)) return null;
            byte[] thumb = client().thumbnail(paths[at], 1280);
            return thumb == null ? null
                    : BitmapFactory.decodeByteArray(thumb, 0, thumb.length);
        } catch (Exception e) {
            return null;
        }
    }

    /** Photo full-size decode, or helper thumbnail for other kinds. */
    private Bitmap loadBitmap(int at) {
        try {
            String name = at < names.length ? names[at] : paths[at];
            if (HelperClient.isVideoName(name)) {
                // Swipe neighbour for a video: same phone-side frame
                // grab as the Get grid (helper thumb is 501 for video).
                HelperClient.RemoteFile rf = new HelperClient.RemoteFile();
                rf.name = name; rf.path = paths[at]; rf.isVideo = true;
                if (at < sizes.length) rf.size = sizes[at];
                Discovery.Found ep = new Discovery.Found();
                ep.host = host; ep.port = port;
                return VideoThumb.load(this, ep, prefs, rf);
            }
            if (!HelperClient.isImageName(name)) {
                byte[] thumb = client().thumbnail(paths[at]);
                return thumb == null ? null
                        : BitmapFactory.decodeByteArray(thumb, 0, thumb.length);
            }
            try (InputStream in = client().openDownload(paths[at], 0)) {
                byte[] bytes = readAll(in);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                // Original quality, sensibly capped: long edge at
                // least 1920 / screen long edge, at most 2560 (zoom
                // headroom without decoding 8000px into memory).
                int target = Math.min(4096, Math.max(2560, 2 * Math.max(
                        getResources().getDisplayMetrics().widthPixels,
                        getResources().getDisplayMetrics().heightPixels)));
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                opts.inSampleSize = 1;
                while (Math.max(bounds.outWidth, bounds.outHeight)
                        / (opts.inSampleSize * 2) >= target) {
                    opts.inSampleSize *= 2;
                }
                Bitmap bmp = BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.length, opts);
                if (bmp == null) return null;
                int longest = Math.max(bmp.getWidth(), bmp.getHeight());
                if (longest > target * 5 / 4) { // keep sampled decode, no soft rescale
                    float k = target / (float) longest;
                    Bitmap scaled = Bitmap.createScaledBitmap(bmp,
                            Math.max(1, Math.round(bmp.getWidth() * k)),
                            Math.max(1, Math.round(bmp.getHeight() * k)),
                            true);
                    if (scaled != bmp) bmp.recycle();
                    bmp = scaled;
                }
                return applyExif(bytes, bmp);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap applyExif(byte[] bytes, Bitmap bmp) {
        try {
            android.media.ExifInterface exif = new android.media.ExifInterface(
                    new java.io.ByteArrayInputStream(bytes));
            int o = exif.getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL);
            int deg = o == android.media.ExifInterface.ORIENTATION_ROTATE_90 ? 90
                    : o == android.media.ExifInterface.ORIENTATION_ROTATE_180 ? 180
                    : o == android.media.ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
            if (deg == 0) return bmp;
            Matrix m = new Matrix();
            m.postRotate(deg);
            Bitmap rotated = Bitmap.createBitmap(
                    bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (rotated != bmp) bmp.recycle();
            return rotated;
        } catch (Exception e) {
            return bmp;
        }
    }

    private HelperClient client() {
        return new HelperClient(host, port, prefs.fingerprint(), prefs.token());
    }

    // ---- video / audio streaming --------------------------------------------------

    private void showStream(boolean video) {
        final int gen = generation;
        statusText.setText("Loading from laptop…");
        statusText.setVisibility(View.VISIBLE);
        if (video) {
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
            FrameLayout.LayoutParams surfaceLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
            // Full-size page wraps the surface so the slide travels the
            // whole screen width, letterbox included.
            FrameLayout videoPage = new FrameLayout(this);
            videoPage.setBackgroundColor(Ui.BG);
            videoPage.addView(surface, surfaceLp);
            // Poster: the neighbour frame stays up until the video's
            // first frame, so commit never flashes black/Loading.
            Bitmap cachedPoster = bitmapCache.get(index);
            if (cachedPoster != null) {
                poster = new ImageView(this);
                poster.setScaleType(ImageView.ScaleType.FIT_CENTER);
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
            // Re-fit on rotation / resize so aspect is never distorted.
            stage.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, orr, ob) -> fitSurface());
            // Finger-follow swipe to neighbour; tap toggles overlay.
            // Seek bar lives in the overlay, untouched by this.
            PreviewSwipe videoSwipe = new PreviewSwipe(videoPage, pagerCallback());
            surface.setOnTouchListener((v, e) -> {
                if (videoSwipe.handle(e, true)) return true;
                if (e.getActionMasked() == MotionEvent.ACTION_UP
                        && e.getEventTime() - e.getDownTime() < 250) {
                    toggleControls();
                }
                return true;
            });
        } else {
            surface = null;
            TextView note = Ui.text(this, "Playing from your laptop",
                    16, Ui.MUTED, Ui.W_MEDIUM);
            note.setGravity(Gravity.CENTER);
            FrameLayout audioPage = new FrameLayout(this);
            audioPage.setBackgroundColor(Ui.BG);
            audioPage.addView(note, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));
            stage.addView(audioPage, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            PreviewSwipe audioSwipe = new PreviewSwipe(audioPage, pagerCallback());
            audioPage.setOnTouchListener((v, e) -> {
                if (audioSwipe.handle(e, true)) return true;
                if (e.getActionMasked() == MotionEvent.ACTION_UP
                        && e.getEventTime() - e.getDownTime() < 250) {
                    toggleControls();
                }
                return true;
            });
        }

        io.execute(() -> {
            try {
                StreamProxy p = new StreamProxy(client(), currentPath());
                String url = p.start();
                main.post(() -> {
                    if (gen != generation || isFinishing()) { p.stop(); return; }
                    proxy = p;
                    startPlayer(url, gen);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (gen == generation) showConnectionError();
                });
            }
        });
    }

    private void startPlayer(String url, int gen) {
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
            player.setDataSource(url);
            if (surface != null && surfaceReady) {
                player.setSurface(surface.getHolder().getSurface());
            }
            player.setOnPreparedListener(mp -> {
                if (gen != generation) return;
                prepared = true;
                statusText.setVisibility(View.GONE);
                int dur = safeDuration();
                long resume = resumePosition(currentPath());
                if (resume > 5000 && dur > 0 && resume < dur - 10000) {
                    mp.seekTo((int) resume);
                    Toast.makeText(this, "Resumed where you left off.",
                            Toast.LENGTH_SHORT).show();
                }
                videoWidth = mp.getVideoWidth();
                videoHeight = mp.getVideoHeight();
                fitSurface();
                boolean hasAudio = PlayerAudio.ensureAudioTrack(mp);
                if (wantPlay) mp.start();
                if (!hasAudio && videoCurrent) showNoAudioSheet();
                setPlayPill(wantPlay);
                scheduleHideControls();
                updateTime();
            });
            player.setOnInfoListener((mp, what, extra) -> {
                if (gen != generation) return true;
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    statusText.setText("Loading from laptop…");
                    statusText.setVisibility(View.VISIBLE);
                } else if (what == MediaPlayer.MEDIA_INFO_AUDIO_NOT_PLAYING) {
                    if (videoCurrent) showNoAudioSheet();
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END
                        || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    statusText.setVisibility(View.GONE);
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START
                            && poster != null) {
                        final View p = poster;
                        poster = null;
                        p.animate().alpha(0f).setDuration(Ui.dur(this, 140))
                                .withEndAction(() -> p.setVisibility(View.GONE))
                                .start();
                    }
                }
                return true;
            });
            player.setOnSeekCompleteListener(mp -> {
                if (gen == generation) statusText.setVisibility(View.GONE);
            });
            player.setOnCompletionListener(mp -> {
                if (gen != generation) return;
                savePosition(currentPath(), 0);
                setPlayPill(false);
                showControls();
                statusText.setText("Finished. It is still only on your laptop.");
                statusText.setVisibility(View.VISIBLE);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (gen != generation) return true;
                // 100 = server died (laptop/connection); -1010/-1007/-1004 =
                // format/codec the phone cannot play (common with MKV).
                if (what == MediaPlayer.MEDIA_ERROR_SERVER_DIED) {
                    showConnectionError();
                } else {
                    showCodecError();
                }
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
            showConnectionError();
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
                savePosition(currentPath(), player.getCurrentPosition());
                setPlayPill(false);
                showControls(); // paused: controls stay
            } else {
                player.start();
                setPlayPill(true);
                statusText.setVisibility(View.GONE);
                scheduleHideControls();
            }
        } catch (IllegalStateException ignored) {}
    }

    private void setPlayPill(boolean playing) {
        Ui.setPillIcon(playPill, playing ? Icons.Kind.PAUSE : Icons.Kind.PLAY,
                android.graphics.Color.BLACK);
        Ui.setPillLabel(playPill, playing ? "Pause" : "Play");
    }

    private void toggleFullscreen() {
        int o = getResources().getConfiguration().orientation;
        setRequestedOrientation(
                o == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                        ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
    }

    // ---- true full screen -----------------------------------------------------
    // Asif 2027-01-01: player was not true full screen (status bar +
    // black bars + "Full screen" text). Now: immersive from the first
    // frame, video edge-to-edge at correct aspect, tap toggles overlay,
    // overlay auto-hides while playing, edge swipe shows bars briefly.

    private GradientDrawable scrim(boolean top) {
        GradientDrawable d = new GradientDrawable(
                top ? GradientDrawable.Orientation.TOP_BOTTOM
                        : GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{android.graphics.Color.argb(165, 0, 0, 0),
                        android.graphics.Color.TRANSPARENT});
        return d;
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
        scheduleHideControls();
    }

    private void scheduleHideControls() {
        main.removeCallbacks(hideControlsRunnable);
        boolean playing = false;
        try {
            playing = player != null && prepared && player.isPlaying();
        } catch (IllegalStateException ignored) {}
        // Auto-hide only while actually playing (or viewing a photo);
        // paused / loading / error keeps controls reachable.
        if (playing || !videoCurrent && controls.getVisibility() == View.GONE) {
            main.postDelayed(hideControlsRunnable, 3000);
        }
    }

    private void setControlsVisible(boolean visible) {
        controlsVisible = visible;
        if (!visible) main.removeCallbacks(hideControlsRunnable);
        View[] overlay = {topBar, controls, backButton};
        for (View v : overlay) {
            if (v == null) continue;
            v.animate().cancel();
            if (visible) {
                if (controls.getVisibility() == View.GONE && v == controls) continue;
                // Already up (swipe commit): keep alpha, no re-fade flicker.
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

    /** Fit surface inside the stage at the video's own aspect: fills the
     *  display edge-to-edge, letterbox only where aspect requires it. */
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

    // ---- photo streaming ------------------------------------------------------------

    private void showPhoto() {
        final int gen = generation;
        ZoomImageView image = new ZoomImageView(this);
        image.setBackgroundColor(Ui.BG);
        image.pager = pagerCallback();
        image.onTap = this::toggleControls;
        stage.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        final int at = index;
        Bitmap cached = bitmapCache.get(at);
        if (cached != null) {
            statusText.setVisibility(View.GONE);
            image.setImageBitmap(cached);
            return;
        }
        // Progressive (Asif): low quality instantly, original quality
        // sharpens in place ~1s later, same view, no black/flicker.
        Bitmap thumb = thumbCache.get(at);
        if (thumb != null) {
            statusText.setVisibility(View.GONE);
            image.setImageBitmap(thumb);
        } else {
            statusText.setText("Loading from laptop…");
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
                    // Thumb already up: keep it, no error over a picture.
                    if (image.getDrawable() == null) showConnectionError();
                } else {
                    statusText.setVisibility(View.GONE);
                    image.setImageBitmap(bmp); // sharpen in place
                }
            });
        });
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    /** Swipe to next/previous previewable file in this folder list. */
    private void step(int dir) {
        int next = index + dir;
        if (next < 0 || next >= paths.length) {
            Toast.makeText(this, dir > 0 ? "Last one here." : "First one here.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        index = next;
        showCurrent();
    }

    /** Pinch zoom + drag when zoomed + swipe when not. Plain, no library. */
    static final class ZoomImageView extends ImageView {
        PreviewSwipe.Callback pager;
        private PreviewSwipe swipe;
        Runnable onTap;
        private long lastTapAt;
        private final Runnable pendingTap = () -> { if (onTap != null) onTap.run(); };
        private final Matrix matrix = new Matrix();
        private float scale = 1f;
        private float lastX, lastY, downX, downY;
        private final ScaleGestureDetector pinch;

        ZoomImageView(android.content.Context ctx) {
            super(ctx);
            setScaleType(ScaleType.MATRIX);
            pinch = new ScaleGestureDetector(ctx,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override public boolean onScale(ScaleGestureDetector d) {
                            float next = Math.max(1f, Math.min(6f, scale * d.getScaleFactor()));
                            float factor = next / scale;
                            scale = next;
                            matrix.postScale(factor, factor, d.getFocusX(), d.getFocusY());
                            if (scale <= 1.01f) fit();
                            setImageMatrix(matrix);
                            return true;
                        }
                    });
        }

        @Override public void setImageBitmap(Bitmap bmp) {
            super.setImageBitmap(bmp);
            if (getDrawable() != null) getDrawable().setFilterBitmap(true);
            scale = 1f;
            // Fit NOW, not post(): the posted fit drew one frame at
            // intrinsic size first — that was the swipe flicker.
            fit();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (scale <= 1.01f) fit();
        }

        private void fit() {
            if (getDrawable() == null || getWidth() == 0) return;
            float iw = getDrawable().getIntrinsicWidth();
            float ih = getDrawable().getIntrinsicHeight();
            float s = Math.min(getWidth() / iw, getHeight() / ih);
            matrix.reset();
            matrix.postScale(s, s);
            matrix.postTranslate((getWidth() - iw * s) / 2f,
                    (getHeight() - ih * s) / 2f);
            scale = 1f;
            setImageMatrix(matrix);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            pinch.onTouchEvent(e);
            if (swipe == null && pager != null) swipe = new PreviewSwipe(this, pager);
            if (e.getPointerCount() > 1 && swipe != null) swipe.cancelDrag();
            // Finger-follow slide to neighbour when not zoomed; the
            // neighbour is preloaded so the slide is never blank.
            if (swipe != null && swipe.handle(e, scale <= 1.01f)) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = lastX = e.getX();
                    downY = lastY = e.getY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (scale > 1.01f && e.getPointerCount() == 1) {
                        matrix.postTranslate(e.getX() - lastX, e.getY() - lastY);
                        setImageMatrix(matrix);
                    }
                    lastX = e.getX();
                    lastY = e.getY();
                    return true;
                case MotionEvent.ACTION_UP:
                    float dx = e.getX() - downX;
                    if (Math.abs(dx) < 12
                            && Math.abs(e.getY() - downY) < 12
                            && e.getEventTime() - e.getDownTime() < 250) {
                        // Single tap toggles overlay; double tap zooms.
                        long now = e.getEventTime();
                        if (now - lastTapAt < 300) {
                            removeCallbacks(pendingTap);
                            lastTapAt = 0;
                            if (scale > 1.01f) {
                                fit();
                            } else {
                                scale = 2.5f;
                                matrix.postScale(2.5f, 2.5f, e.getX(), e.getY());
                                setImageMatrix(matrix);
                            }
                        } else {
                            lastTapAt = now;
                            postDelayed(pendingTap, 300);
                        }
                    }
                    return true;
                default:
                    return true;
            }
        }
    }

    // ---- open with another app (MX Player, VLC, viewer…) ---------------------------

    private void showMore() {
        java.util.List<Ui.SheetAction> actions = new java.util.ArrayList<>();
        // No proactive "open with another app" here (Asif): it appears
        // only when our player cannot play the file. This is the setting.
        if (HelperClient.isVideoName(currentName())) {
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
        actions.add(new Ui.SheetAction("Share",
                "WhatsApp or another app — not saved to gallery",
                Icons.Kind.SHARE, false, () -> {
                    HelperClient.RemoteFile f = new HelperClient.RemoteFile();
                    f.path = currentPath();
                    f.name = currentName();
                    f.size = index < sizes.length ? sizes[index] : -1;
                    ShareFiles.share(this, prefs, host, port,
                            java.util.Collections.singletonList(f));
                }));
        actions.add(new Ui.SheetAction("Save to phone", null,
                Icons.Kind.DOWNLOAD, false,
                this::saveCurrent));
        Ui.actionSheet(this, currentName(), null, actions);
    }

    /**
     * Hand the stream to another app. It gets only a loopback URL with a
     * random token path + the right MIME type; StreamService keeps the
     * proxy alive (notification: tap to stop) while it plays.
     */
    private void openExternal() {
        if (player != null && prepared) {
            try {
                if (player.isPlaying()) player.pause();
                savePosition(currentPath(), player.getCurrentPosition());
                setPlayPill(false);
            } catch (IllegalStateException ignored) {}
        }
        statusText.setText("Opening in another app…");
        statusText.setVisibility(View.VISIBLE);
        StreamService.streamExternal(this, host, port, currentPath(), currentName(),
                url -> {
                    statusText.setVisibility(View.GONE);
                    if (url == null) {
                        showConnectionError();
                        return;
                    }
                    Intent view = new Intent(Intent.ACTION_VIEW);
                    view.setDataAndType(android.net.Uri.parse(url),
                            HelperClient.mimeForName(currentName()));
                    view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        startActivity(Intent.createChooser(view,
                                "Open with another app"));
                        Toast.makeText(this,
                                "Streaming from your laptop. "
                                        + "Stop it anytime from the notification.",
                                Toast.LENGTH_LONG).show();
                    } catch (android.content.ActivityNotFoundException e) {
                        showError("No app on this phone can open this",
                                "Install a player like MX Player or VLC, or save "
                                        + "the file to the phone first.",
                                true);
                    }
                });
    }

    // ---- save / errors / lifecycle ---------------------------------------------------

    private void saveCurrent() {
        HelperClient.RemoteFile f = new HelperClient.RemoteFile();
        f.path = currentPath();
        f.name = currentName();
        f.size = index < sizes.length ? sizes[index] : -1;
        f.isVideo = HelperClient.isVideoName(f.name);
        TransferJob job = new TransferJob(TransferJob.Kind.GET);
        job.host = host;
        job.port = port;
        job.fingerprint = prefs.fingerprint();
        job.token = prefs.token();
        job.helperId = prefs.helperId();
        job.getItems.add(f);
        TransferService.startJob(this, job);
        Toast.makeText(this, "Saving to your gallery in the background.",
                Toast.LENGTH_LONG).show();
    }

    private void showConnectionError() {
        showError("Connection lost",
                "Check the laptop is on and on the same Wi-Fi — or turn on the "
                        + "phone hotspot, or plug in the USB cable and turn on "
                        + "USB tethering. Then try again.",
                true);
    }

    /** Our player cannot decode it (common with MKV): another app first. */
    private void showCodecError() {
        if (errorShown || isFinishing()) return;
        errorShown = true;
        statusText.setVisibility(View.GONE);
        Ui.resultSheet(this, "This app can't play this movie",
                "Open with another app? Like MX Player or VLC — it will stream "
                        + "straight from your laptop, nothing saved first.",
                "Nothing was downloaded. The file stays on your laptop.",
                "Open with another app",
                () -> { errorShown = false; openExternal(); },
                "Save to phone", this::saveCurrent,
                null);
    }

    /** Video plays but sound codec unsupported (e.g. AC3/DTS): never silent. */
    private void showNoAudioSheet() {
        if (noAudioShown || errorShown || isFinishing()) return;
        noAudioShown = true;
        Ui.resultSheet(this, "This movie's sound can't play here",
                "The picture works, but this app cannot play its sound. "
                        + "Open with another app? Like MX Player or VLC — "
                        + "it will stream straight from your laptop.",
                "Nothing was downloaded. The file stays on your laptop.",
                "Open with another app",
                () -> { noAudioShown = false; openExternal(); },
                "Watch without sound", () -> {},
                null, false);
    }

    private void showError(String title, String body, boolean offerSave) {
        if (errorShown || isFinishing()) return;
        errorShown = true;
        statusText.setVisibility(View.GONE);
        Ui.resultSheet(this, title, body,
                "Nothing was downloaded. The file stays on your laptop.",
                "Try again", () -> { errorShown = false; showCurrent(); },
                offerSave ? "Save to phone" : "Go back",
                offerSave ? this::saveCurrent : this::finish,
                null);
    }

    private SharedPreferences positions() {
        return getSharedPreferences("preview-positions", MODE_PRIVATE);
    }

    private long resumePosition(String path) {
        return positions().getLong(path, 0);
    }

    private void savePosition(String path, long posMs) {
        if (posMs <= 0) positions().edit().remove(path).apply();
        else positions().edit().putLong(path, posMs).apply();
    }

    private void releasePlayer() {
        main.removeCallbacks(ticker);
        if (player != null) {
            try {
                if (prepared) savePosition(currentPath(), player.getCurrentPosition());
            } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
        if (proxy != null) {
            proxy.stop();
            proxy = null;
        }
        PlayerAudio.abandonFocus(this, audioFocus);
        audioFocus = null;
        noAudioShown = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override protected void onResume() {
        super.onResume();
        Ui.refreshGlass(this);
        enterImmersive();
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

    @Override protected void onPause() {
        // Leaving pauses; position is kept for next time.
        if (player != null && prepared) {
            try {
                if (player.isPlaying()) player.pause();
                savePosition(currentPath(), player.getCurrentPosition());
                setPlayPill(false);
            } catch (IllegalStateException ignored) {}
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        main.removeCallbacks(hideControlsRunnable);
        generation++;
        releasePlayer();
        io.shutdownNow();
        super.onDestroy();
    }
}
