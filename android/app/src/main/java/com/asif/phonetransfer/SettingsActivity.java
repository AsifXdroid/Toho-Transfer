package com.asif.phonetransfer;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Settings (Asif, 2027-01-01): things changed rarely live here, not on
 * the Send screen. Send-into folder (default main folder), always open
 * videos in another app, disconnect. Plain words, minimal, no repetition.
 */
public final class SettingsActivity extends Activity {
    private Prefs prefs;
    private TextView destValue;
    private LinearLayout videoToggle;
    private LinearLayout autoUpdateToggle;
    private LinearLayout glassToggle;
    private TextView updateValue;
    private boolean checkingUpdate = false;
    private LinearLayout disconnectRow;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout root = Ui.column(this);
        Ui.insetPadding(this, root, 24, 76, 24, 24); // clears floating back + bars
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        frame.addView(scroll);

        root.addView(Ui.title(this, "Settings", 28));

        // ---- Sending ---------------------------------------------------
        LinearLayout destRow = cardRow(Icons.Kind.FOLDER, Ui.TEXT,
                "Default send folder", null, true);
        destValue = Ui.text(this, "", 14, Ui.MUTED, Ui.W_REGULAR);
        destValue.setPadding(0, Ui.dp(this, 3), 0, 0);
        destValue.setMaxLines(1);
        destValue.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ((LinearLayout) destRow.getChildAt(1)).addView(destValue);
        destRow.setContentDescription("Default send folder. Tap to change.");
        destRow.setOnClickListener(v -> FolderPicker.show(this, prefs,
                AppState.lastFound, "Send into which folder?",
                prefs.lastDestFolder(), picked -> {
                    prefs.setLastDestFolder(picked);
                    updateDest();
                }));
        root.addView(destRow, cardLp(32));

        // ---- Videos ------------------------------------------------------
        LinearLayout videoRow = cardRow(Icons.Kind.VIDEO, Ui.TEXT,
                "Always open videos in another app", null, false);
        videoToggle = Ui.topPill(this, null, "Off", false);
        videoRow.addView(videoToggle);
        videoRow.setContentDescription(
                "Always open videos in another app. Tap to switch on or off.");
        videoRow.setOnClickListener(v -> {
            prefs.setAlwaysExternalVideo(!prefs.alwaysExternalVideo());
            updateVideo();
            Ui.tick(videoToggle);
        });
        root.addView(videoRow, cardLp(12));

        // ---- Glass ---------------------------------------------------------
        // Default OFF: flat black. ON: corrected glass on floating
        // surfaces only. Applies immediately, app-wide (Ui.refreshGlass
        // here + onResume refresh on every other screen).
        LinearLayout glassRow = cardRow(Icons.Kind.IMAGE, Ui.TEXT,
                "Glass", null, false);
        glassToggle = Ui.topPill(this, null, "Off", false);
        glassRow.addView(glassToggle);
        glassRow.setContentDescription(
                "Glass. Floating pills and sheets. Tap to switch on or off.");
        glassRow.setOnClickListener(v -> {
            Ui.setGlassEnabled(this, !prefs.glassEnabled());
            updateGlass();
            Ui.tick(glassToggle);
        });
        root.addView(glassRow, cardLp(12));

        // ---- Updates (GitHub Releases) -----------------------------------
        LinearLayout autoRow = cardRow(Icons.Kind.REFRESH, Ui.TEXT,
                "Auto-update", null, false);
        autoUpdateToggle = Ui.topPill(this, null, "On", false);
        autoRow.addView(autoUpdateToggle);
        autoRow.setContentDescription(
                "Auto-update. Check GitHub for a new version. Tap to switch on or off.");
        autoRow.setOnClickListener(v -> {
            prefs.setAutoUpdate(!prefs.autoUpdate());
            updateAutoUpdate();
            Ui.tick(autoUpdateToggle);
        });
        root.addView(autoRow, cardLp(12));

        LinearLayout updateRow = cardRow(Icons.Kind.DOWNLOAD, Ui.TEXT,
                "Check for updates", null, true);
        updateValue = Ui.text(this, "", 14, Ui.MUTED, Ui.W_REGULAR);
        updateValue.setPadding(0, Ui.dp(this, 3), 0, 0);
        ((LinearLayout) updateRow.getChildAt(1)).addView(updateValue);
        updateRow.setContentDescription("Check for updates on GitHub.");
        updateRow.setOnClickListener(v -> checkForUpdates(true));
        root.addView(updateRow, cardLp(12));

        // ---- Laptop --------------------------------------------------------
        disconnectRow = cardRow(Icons.Kind.TRASH, Ui.DANGER,
                "Disconnect", null, true);
        ((TextView) ((LinearLayout) disconnectRow.getChildAt(1)).getChildAt(0))
                .setTextColor(Ui.DANGER);
        disconnectRow.setContentDescription("Disconnect and forget this laptop");
        disconnectRow.setOnClickListener(v -> confirmForget());
        root.addView(disconnectRow, cardLp(12));

        android.view.View settingsBack = Ui.floatingBack(this, this::finish);
        frame.addView(settingsBack, Ui.floatingBackParams(this));
        Ui.insetMargins(this, settingsBack, 16, 12, 0, 0);
        setContentView(frame);
        updateDest();
        updateVideo();
        updateGlass();
        updateAutoUpdate();
        updateDisconnect();
        if (prefs.autoUpdate()) checkForUpdates(false);
    }

    @Override protected void onResume() {
        super.onResume();
        UpdateChecker.resumePendingInstall(this);
        Ui.refreshGlass(this);
        updateDest();
        updateVideo();
        updateGlass();
        updateAutoUpdate();
        updateDisconnect();
    }

    @Override protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    @Override public void finish() {
        super.finish();
        Ui.transitionBack(this);
    }

    private LinearLayout.LayoutParams cardLp(int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topMarginDp);
        return lp;
    }

    /** One settings card: icon, label (+ optional sub), chevron if it opens. */
    private LinearLayout cardRow(Icons.Kind icon, int iconColor, String label,
                                 String sub, boolean chevron) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.buttonBackground(this, Ui.CONTAINER_FILL,
                Ui.BUTTON_PRESSED_FILL, Ui.BUTTON_BORDER, 20));
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                Ui.dp(this, 16), Ui.dp(this, 18));
        row.setClickable(true);
        row.setFocusable(true);
        View iv = Icons.view(this, icon, 24, iconColor);
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 24), Ui.dp(this, 24));
        ivLp.rightMargin = Ui.dp(this, 16);
        row.addView(iv, ivLp);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Ui.text(this, label, 16, Ui.TEXT, Ui.W_MEDIUM));
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(this, sub, 14, Ui.MUTED, Ui.W_REGULAR);
            s.setPadding(0, Ui.dp(this, 3), 0, 0);
            texts.addView(s);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (chevron) {
            row.addView(Icons.view(this, Icons.Kind.CHEVRON_RIGHT, 22, Ui.MUTED),
                    new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        }
        Ui.pressScale(row, 0.99f);
        return row;
    }

    private void updateDest() {
        String path = prefs.lastDestFolder();
        destValue.setText(path == null || path.isEmpty()
                ? "PhoneTransfer (main folder)"
                : path.replace("/", "  /  "));
    }

    private void updateVideo() {
        boolean on = prefs.alwaysExternalVideo();
        Ui.setTopPillLabel(videoToggle, on ? "On" : "Off");
    }

    private void updateGlass() {
        Ui.setTopPillLabel(glassToggle, prefs.glassEnabled() ? "On" : "Off");
    }

    private void updateAutoUpdate() {
        Ui.setTopPillLabel(autoUpdateToggle, prefs.autoUpdate() ? "On" : "Off");
        if (!checkingUpdate) {
            updateValue.setText("Version " + UpdateChecker.currentVersion(this));
        }
    }

    /** GitHub Releases latest. Manual tap always answers plainly;
     *  the automatic check only speaks when an update exists. */
    private void checkForUpdates(boolean manual) {
        if (checkingUpdate) return;
        checkingUpdate = true;
        updateValue.setText("Checking…");
        io.execute(() -> {
            UpdateChecker.Result res = null;
            String error = null;
            try {
                res = UpdateChecker.check(this);
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
            }
            UpdateChecker.Result finalRes = res;
            String finalError = error;
            main.post(() -> {
                checkingUpdate = false;
                if (isFinishing()) return;
                updateAutoUpdate();
                if (finalRes != null && finalRes.updateAvailable
                        && (manual || !finalRes.latestVersion
                                .equals(prefs.ignoredUpdateVersion()))) {
                    UpdateChecker.showUpdateSheet(this, finalRes,
                            () -> downloadUpdate(finalRes),
                            () -> prefs.setIgnoredUpdateVersion(
                                    finalRes.latestVersion));
                } else if (manual && finalRes != null) {
                    Ui.resultSheet(this, "You are up to date",
                            "Toho Transfer " + finalRes.currentVersion
                                    + " is the latest version.",
                            null, "OK", () -> {}, null, false);
                } else if (manual) {
                    Ui.resultSheet(this, "Could not check for updates",
                            "no-release".equals(finalError)
                                    ? "No release is published on GitHub yet."
                                    : "Check the internet connection, then try again.",
                            "The app keeps working as it is.",
                            "Try again", () -> checkForUpdates(true), finalError);
                }
            });
        });
    }

    private void downloadUpdate(UpdateChecker.Result res) {
        UpdateChecker.downloadAndOpen(this, res);
    }

    private void updateDisconnect() {
        disconnectRow.setVisibility(prefs.isPaired() ? View.VISIBLE : View.GONE);
    }

    // ---- disconnect (same behaviour as home: laptop forgets this phone) ----

    private void confirmForget() {
        List<Ui.SheetAction> actions = new ArrayList<>();
        actions.add(new Ui.SheetAction("Disconnect and forget",
                "The laptop will forget this phone and show a new pairing "
                        + "code. Files already on the laptop stay there.",
                Icons.Kind.TRASH, true, this::disconnectAndForget));
        Ui.actionSheet(this, "Disconnect from this laptop?", null, actions);
    }

    private void disconnectAndForget() {
        final String token = prefs.token();
        final String fingerprint = prefs.fingerprint();
        final String helperId = prefs.helperId();
        io.execute(() -> {
            boolean toldLaptop = false;
            try {
                Discovery.Found best = AppState.lastFound;
                if (best == null || (helperId != null && !helperId.isEmpty()
                        && !helperId.equals(best.helperId))) {
                    best = Discovery.best(Discovery.discover(), helperId);
                }
                if (best != null && token != null && !token.isEmpty()) {
                    new HelperClient(best.host, best.port, fingerprint, token).unpair();
                    toldLaptop = true;
                }
            } catch (Exception ignored) {
                // Laptop unreachable: disconnect here anyway, note explains.
            }
            boolean finalTold = toldLaptop;
            main.post(() -> {
                if (isFinishing()) return;
                prefs.clearPairing();
                AppState.lastFound = null;
                updateDisconnect();
                Ui.resultSheet(this, finalTold
                                ? "Disconnected" : "Disconnected on this phone",
                        finalTold
                                ? "The laptop forgot this phone and is showing a "
                                        + "new pairing code. Type that code on "
                                        + "the home screen to connect again."
                                : "The laptop could not be reached, so it may "
                                        + "still remember this phone. On the "
                                        + "laptop page, tap \"Pair a phone\" to "
                                        + "get a new code — or \"Forget paired "
                                        + "phone\" to remove this phone there.",
                        finalTold ? null
                                : "Files already on the laptop stay there.",
                        "Go to home screen", this::goHome, null);
            });
        });
    }

    private void goHome() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }
}
