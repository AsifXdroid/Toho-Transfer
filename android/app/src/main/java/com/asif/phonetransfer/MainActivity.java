package com.asif.phonetransfer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Home screen (Mimi's design): quiet status line at top, Send is the hero,
 * Get from Laptop a smaller row beneath. First time: full-screen pairing
 * with 8 big character boxes. Plain words, no connection-type choices.
 */
public final class MainActivity extends Activity implements TransferService.UiListener {
    private static final int REQ_PERMISSIONS = 41;

    private Prefs prefs;
    private View homeLogo;
    private View statusDot;
    private TextView statusText;
    private TextView nameText;
    private TextView linkText;
    private TextView detailText;
    private LinearLayout heroCard;
    private LinearLayout getRow;
    private View topRow;
    private View statusRow;
    private LinearLayout homeSection;
    private LinearLayout pairSection;
    private final EditText[] codeBoxes = new EditText[8];
    private LinearLayout codeBoxesRow;
    private final int[] prevBoxLen = new int[8];
    private boolean fillingPaste = false;
    private boolean continueWasFull = false;
    private boolean wasFound = false;
    private Boolean lastPairedShown = null;
    private android.animation.ValueAnimator searchingPulse;
    private boolean pairSweeping = false;
    private TextView pairError;
    private TextView continueButton;
    private TextView checkAgainButton;
    private TextView disconnectButton;
    private LinearLayout repairButton;
    private volatile boolean needsRepair = false;
    private volatile boolean repairMode = false;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean checking = false;
    private volatile boolean connected = false;
    private TransferUi transferUi;
    // Opening splash (Asif: logo loading screen like Instagram/YouTube).
    // Pure black, mark draws itself; discovery runs behind it. Exits when
    // animation done AND first status check back, capped — never a wait.
    private Logo.SplashView splash;
    private boolean splashAnimDone = false;
    private boolean firstCheckDone = false;
    private boolean splashDismissed = false;
    private boolean permissionsExplainedOnce = false;
    private static boolean updateCheckedThisProcess = false;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Defensive startup (v1.3.8, splash freeze/crash on Asif's
        // phone): home must render even if any dressing, splash, or
        // discovery step fails. Fallback is plain framework views.
        try {
            buildHome(savedInstanceState);
        } catch (Throwable t) {
            showFallbackHome();
        }
    }

    /** Plainest possible home: Send / Get still work, nothing fancy. */
    private void showFallbackHome() {
        splashDismissed = true;
        splash = null;
        try {
            if (prefs == null) prefs = new Prefs(this);
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(android.graphics.Color.BLACK);
            root.setPadding(64, 96, 64, 64);
            Ui.initFonts(this);
            TextView title = new TextView(this);
            title.setTypeface(Ui.weight(Ui.W_SEMIBOLD));
            title.setText("Toho Transfer");
            title.setTextSize(28);
            title.setTextColor(android.graphics.Color.WHITE);
            root.addView(title);
            TextView note = new TextView(this);
            note.setTypeface(Ui.weight(Ui.W_REGULAR));
            note.setText("Laptop check runs when you open Send or Get.");
            note.setTextSize(15);
            note.setTextColor(android.graphics.Color.rgb(154, 154, 154));
            note.setPadding(0, 24, 0, 48);
            root.addView(note);
            android.widget.Button send = new android.widget.Button(this);
            send.setTypeface(Ui.weight(Ui.W_MEDIUM));
            send.setAllCaps(false);
            send.setText("Send to Laptop");
            send.setOnClickListener(v -> {
                connected = true;
                onSendTap();
            });
            root.addView(send);
            android.widget.Button get = new android.widget.Button(this);
            get.setTypeface(Ui.weight(Ui.W_MEDIUM));
            get.setAllCaps(false);
            get.setText("Get from Laptop");
            get.setOnClickListener(v -> {
                connected = true;
                onGetTap();
            });
            root.addView(get);
            setContentView(root);
        } catch (Throwable ignored) {
            // Last resort: black window from the theme, no crash loop.
            try {
                android.widget.FrameLayout f = new android.widget.FrameLayout(this);
                f.setBackgroundColor(android.graphics.Color.BLACK);
                setContentView(f);
            } catch (Throwable ignored2) {
            }
        }
    }

    private void buildHome(Bundle savedInstanceState) {
        Ui.applyTheme(this);
        prefs = new Prefs(this);

        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        frame.setBackgroundColor(Ui.BG);
        LinearLayout root = Ui.column(this);
        Ui.insetPadding(this, root, 24, 16, 24, 16); // edge-to-edge + insets
        frame.addView(root);

        // Small logo, top-left corner (Asif, 2027-01-01): drawn mark only,
        // no tile/glow, flush with the 24dp margin above the laptop name.
        // Home only — pairing already carries its own larger mark below,
        // and Send/Get keep that corner for the floating back button.
        homeLogo = Logo.markView(this, 32);
        homeLogo.setVisibility(prefs.isPaired() ? View.VISIBLE : View.GONE);
        // Top row: small logo left, Settings pill right — clear, tappable,
        // minimal (folder choice etc. live in Settings now, Asif 2027-01-01).
        LinearLayout topRow = new LinearLayout(this);
        this.topRow = topRow;
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.addView(homeLogo, new LinearLayout.LayoutParams(
                Ui.dp(this, 32), Ui.dp(this, 32)));
        topRow.addView(new View(this), new LinearLayout.LayoutParams(
                0, Ui.dp(this, 1), 1f));
        LinearLayout settingsPill = Ui.iconPill(this, Icons.Kind.GEAR);
        settingsPill.setContentDescription("Settings");
        settingsPill.setOnClickListener(v -> {
            startActivity(new Intent(this, SettingsActivity.class));
            Ui.transitionForward(this);
        });
        topRow.addView(settingsPill);
        LinearLayout.LayoutParams topRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        topRowLp.bottomMargin = Ui.dp(this, 14);
        root.addView(topRow, topRowLp);

        // Laptop name prominent, status clear at a glance, link small right.
        nameText = Ui.title(this, "Laptop", 28);
        root.addView(nameText);
        LinearLayout statusRow = new LinearLayout(this);
        this.statusRow = statusRow;
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(0, Ui.dp(this, 8), 0, 0);
        statusDot = new View(this);
        statusDot.setBackground(Ui.rounded(this, Ui.FAINT, 0, 0, 999));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 9), Ui.dp(this, 9));
        dotLp.rightMargin = Ui.dp(this, 9);
        statusRow.addView(statusDot, dotLp);
        statusText = Ui.text(this, "Checking for laptop", 15, Ui.TEXT, Ui.W_SEMIBOLD);
        statusRow.addView(statusText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        linkText = Ui.text(this, "", 13, Ui.FAINT, Ui.W_REGULAR);
        // No link word (Wi-Fi/USB): not needed at this moment.
        root.addView(statusRow);

        detailText = Ui.hint(this, "");
        detailText.setPadding(Ui.dp(this, 18), Ui.dp(this, 6), 0, 0);
        root.addView(detailText);

        // ---- home (paired): Send hero + Get row -------------------------------
        homeSection = new LinearLayout(this);
        homeSection.setOrientation(LinearLayout.VERTICAL);

        // Send = one unmistakable big button (Asif, 2027-01-01: hero text
        // on black did not read as a button, "no ending"). Filled surface,
        // strong border, rounded 20dp, chevron, visible pressed state.
        heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setGravity(Gravity.CENTER_VERTICAL);
        heroCard.setBackground(Ui.buttonBackground(this, Ui.BUTTON_FILL,
                Ui.BUTTON_PRESSED_FILL, Ui.BUTTON_BORDER, 20));
        heroCard.setPadding(Ui.dp(this, 24), Ui.dp(this, 24),
                Ui.dp(this, 24), Ui.dp(this, 24));
        heroCard.setClickable(true);
        heroCard.setFocusable(true);
        heroCard.setContentDescription("Send to laptop. Photos and videos.");
        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        View heroIcon = Icons.view(this, Icons.Kind.UPLOAD, 34, Ui.TEXT);
        heroTop.addView(heroIcon, new LinearLayout.LayoutParams(
                Ui.dp(this, 34), Ui.dp(this, 34)));
        heroTop.addView(new View(this), new LinearLayout.LayoutParams(
                0, Ui.dp(this, 1), 1f));
        heroTop.addView(Icons.view(this, Icons.Kind.CHEVRON_RIGHT, 26, Ui.MUTED),
                new LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 26)));
        LinearLayout.LayoutParams heroTopLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        heroTopLp.bottomMargin = Ui.dp(this, 24);
        heroCard.addView(heroTop, heroTopLp);
        heroCard.addView(Ui.hero(this, "Send to\nLaptop"));
        heroCard.setOnClickListener(v -> onSendTap());
        Ui.pressScale(heroCard, 0.985f);
        // Hero takes the flexible space left after Get + the restored
        // Check again / Disconnect row, so everything fits on one
        // screen like the earlier home (Asif, 2027-01-01) — the card
        // shrinks, nothing scrolls or gets pushed off.
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        heroLp.topMargin = Ui.dp(this, 24);
        homeSection.addView(heroCard, heroLp);

        getRow = new LinearLayout(this);
        getRow.setOrientation(LinearLayout.HORIZONTAL);
        getRow.setGravity(Gravity.CENTER_VERTICAL);
        // Same button language as Send, quieter fill: clear border,
        // chevron, visible pressed state.
        getRow.setBackground(Ui.buttonBackground(this, Ui.CONTAINER_FILL,
                Ui.BUTTON_PRESSED_FILL, Ui.BUTTON_BORDER, 20));
        getRow.setContentDescription("Get from laptop. Bring files back to this phone.");
        getRow.setPadding(Ui.dp(this, 24), Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20));
        View getIcon = Icons.view(this, Icons.Kind.DOWNLOAD, 26, Ui.TEXT);
        LinearLayout.LayoutParams getIconLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 26), Ui.dp(this, 26));
        getIconLp.rightMargin = Ui.dp(this, 16);
        getRow.addView(getIcon, getIconLp);
        getRow.setClickable(true);
        getRow.setFocusable(true);
        LinearLayout getTexts = new LinearLayout(this);
        getTexts.setOrientation(LinearLayout.VERTICAL);
        getTexts.addView(Ui.title(this, "Get from Laptop", 18));
        getRow.addView(getTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        getRow.addView(Icons.view(this, Icons.Kind.CHEVRON_RIGHT, 22, Ui.MUTED),
                new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        getRow.setOnClickListener(v -> onGetTap());
        Ui.pressScale(getRow, 0.985f);
        LinearLayout.LayoutParams getLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        getLp.topMargin = Ui.dp(this, 16);
        homeSection.addView(getRow, getLp);

        // Restored (Asif, 2027-01-01): Check again + Disconnect side by
        // side beneath Get, always visible on home like the earlier
        // version — the declutter pass had mistakenly removed them.
        // Disconnect also remains in Settings.
        LinearLayout homeActions = new LinearLayout(this);
        homeActions.setOrientation(LinearLayout.HORIZONTAL);
        checkAgainButton = Ui.quietAction(this, "Check again", Ui.TEXT);
        checkAgainButton.setTextSize(14);
        checkAgainButton.setBackground(Ui.buttonBackground(this, Ui.CONTAINER_FILL,
                Ui.BUTTON_PRESSED_FILL, Ui.BUTTON_BORDER, 999));
        checkAgainButton.setContentDescription("Check again for the laptop");
        checkAgainButton.setOnClickListener(v -> refresh());
        Ui.pressScale(checkAgainButton, 0.97f);
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(
                0, Ui.dp(this, 52), 1f);
        checkLp.rightMargin = Ui.dp(this, 6);
        homeActions.addView(checkAgainButton, checkLp);
        disconnectButton = Ui.quietAction(this, "Disconnect", Ui.MUTED);
        disconnectButton.setTextSize(14);
        disconnectButton.setBackground(Ui.buttonBackground(this, Ui.CONTAINER_FILL,
                Ui.BUTTON_PRESSED_FILL, Ui.BUTTON_BORDER, 999));
        disconnectButton.setContentDescription("Disconnect and forget this laptop");
        disconnectButton.setOnClickListener(v -> confirmForget());
        Ui.pressScale(disconnectButton, 0.97f);
        LinearLayout.LayoutParams disconnectLp = new LinearLayout.LayoutParams(
                0, Ui.dp(this, 52), 1f);
        disconnectLp.leftMargin = Ui.dp(this, 6);
        homeActions.addView(disconnectButton, disconnectLp);
        LinearLayout.LayoutParams homeActionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        homeActionsLp.topMargin = Ui.dp(this, 14);
        homeSection.addView(homeActions, homeActionsLp);

        repairButton = Ui.primaryPill(this, null, "Pair again");
        repairButton.setVisibility(View.GONE);
        repairButton.setOnClickListener(v -> {
            repairMode = true;
            updateSections();
            codeBoxes[0].requestFocus();
        });
        LinearLayout.LayoutParams repairLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52));
        repairLp.topMargin = Ui.dp(this, 16);
        homeSection.addView(repairButton, repairLp);

        root.addView(homeSection, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- pairing (first time / after forget): full-screen ------------------
        pairSection = new LinearLayout(this);
        pairSection.setOrientation(LinearLayout.VERTICAL);
        View logo = Icons.view(this, Icons.Kind.LOGO, 64, Ui.TEXT);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 64), Ui.dp(this, 64));
        logoLp.topMargin = Ui.dp(this, 48);
        pairSection.addView(logo, logoLp);
        TextView pairTitle = Ui.hero(this, "Connect to\nyour laptop");
        pairTitle.setPadding(0, Ui.dp(this, 24), 0, 0);
        pairSection.addView(pairTitle);
        TextView pairSub = Ui.body(this,
                "Type the code shown on your laptop. Only once — after this, "
                        + "the phone connects by itself.");
        pairSub.setPadding(0, Ui.dp(this, 12), 0, 0);
        pairSection.addView(pairSub);

        LinearLayout boxes = new LinearLayout(this);
        codeBoxesRow = boxes;
        boxes.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams boxesLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        boxesLp.topMargin = Ui.dp(this, 38);
        for (int i = 0; i < 8; i++) {
            EditText box = new EditText(this);
            box.setTextSize(24);
            box.setTypeface(Ui.weight(Ui.W_SEMIBOLD));
            Ui.tabular(box);
            box.setTextColor(Ui.TEXT);
            box.setGravity(Gravity.CENTER);
            box.setBackground(Ui.hairline(this, Ui.SURFACE, 14));
            box.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            box.setSelectAllOnFocus(true);
            final int idx = i;
            box.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void afterTextChanged(Editable s) {
                    String v = s.toString().toUpperCase(java.util.Locale.US)
                            .replaceAll("[^A-Z0-9]", "");
                    if (v.length() > 1) {
                        // Paste (or fast typing): spread across boxes from here.
                        fillBoxes(idx, v);
                        return;
                    }
                    if (!v.equals(s.toString())) {
                        box.setText(v);
                        box.setSelection(v.length());
                        return;
                    }
                    if (v.length() == 1 && prevBoxLen[idx] == 0 && !fillingPaste) {
                        Ui.popIn(box, 0);          // digit lands: 0.8 -> 1 + fade
                        flashBoxBorder(box);
                    } else if (v.length() == 0 && prevBoxLen[idx] == 1) {
                        Ui.tick(box);              // backspace shrink settle
                    }
                    prevBoxLen[idx] = v.length();
                    if (v.length() == 1 && idx < 7) {
                        codeBoxes[idx + 1].requestFocus(); // focus advance
                        Ui.tick(codeBoxes[idx + 1]);
                    }
                    updateContinue();
                }
            });
            box.setOnKeyListener((v, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_DEL
                        && event.getAction() == KeyEvent.ACTION_DOWN
                        && box.getText().length() == 0 && idx > 0) {
                    codeBoxes[idx - 1].requestFocus();
                    codeBoxes[idx - 1].setSelection(codeBoxes[idx - 1].getText().length());
                    Ui.tick(codeBoxes[idx - 1]); // backspace shrink settle
                    return true;
                }
                return false;
            });
            box.setOnFocusChangeListener((v, hasFocus) -> box.setBackground(
                    hasFocus
                            ? Ui.rounded(this, Ui.SURFACE, Ui.ACCENT, 1, 14)
                            : Ui.hairline(this,
                                    box.getText().length() > 0 ? Ui.SURFACE : Ui.SURFACE_2,
                                    14)));
            codeBoxes[i] = box;
            LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                    0, Ui.dp(this, 68), 1f);
            if (i > 0) boxLp.leftMargin = Ui.dp(this, 7);
            boxes.addView(box, boxLp);
        }
        pairSection.addView(boxes, boxesLp);

        pairError = Ui.text(this, "", 14, Ui.DANGER, Ui.W_REGULAR);
        pairError.setLineSpacing(0, 1.35f);
        pairError.setPadding(0, Ui.dp(this, 16), 0, 0);
        pairSection.addView(pairError);

        // Flexible space: composition fills the screen, Continue anchors
        // near the bottom instead of leaving a huge empty lower half.
        View pairSpacer = new View(this);
        pairSection.addView(pairSpacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        continueButton = new TextView(this);
        continueButton.setText("Continue");
        continueButton.setTextSize(16);
        continueButton.setTypeface(Ui.weight(Ui.W_SEMIBOLD));
        continueButton.setTextColor(android.graphics.Color.BLACK);
        continueButton.setGravity(Gravity.CENTER);
        continueButton.setBackground(Ui.rounded(this, android.graphics.Color.WHITE, 0, 0, 999));
        continueButton.setPadding(0, Ui.dp(this, 15), 0, Ui.dp(this, 15));
        continueButton.setClickable(true);
        continueButton.setFocusable(true);
        continueButton.setOnClickListener(v -> doPair());
        Ui.pressScale(continueButton);
        LinearLayout.LayoutParams contLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        contLp.topMargin = Ui.dp(this, 24);
        contLp.bottomMargin = Ui.dp(this, 8);
        pairSection.addView(continueButton, contLp);

        root.addView(pairSection, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        transferUi = new TransferUi(this, frame);
        // Version counter, bottom-right corner, always visible (Asif).
        TextView verCorner = Ui.text(this, "v" + UpdateChecker.currentVersion(this),
                12, Ui.FAINT, Ui.W_REGULAR);
        android.widget.FrameLayout.LayoutParams verLp =
                new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.END);
        verLp.rightMargin = Ui.dp(this, 16);
        verLp.bottomMargin = Ui.dp(this, 10);
        frame.addView(verCorner, verLp);
        setContentView(frame);

        if (savedInstanceState == null) {
            // Splash is decoration only: any failure here skips straight
            // to home, and the hard cap below always removes it.
            try {
                splash = new Logo.SplashView(this);
                frame.addView(splash, new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                splash.setOnAnimationDone(() -> {
                    splashAnimDone = true;
                    maybeDismissSplash();
                });
                splash.start();
            } catch (Throwable t) {
                splash = null;
                splashDismissed = true;
                explainAndRequestPermissions();
            }
            // Hard cap: splash never holds the user, whatever discovery
            // or animation does (v1.3.8 frozen-splash fix).
            main.postDelayed(this::dismissSplash, 1200);
            // Permission explanation waits its turn behind the splash.
        } else {
            splashDismissed = true;
            explainAndRequestPermissions();
        }
    }

    private void maybeDismissSplash() {
        if (splashAnimDone && firstCheckDone) dismissSplash();
    }

    private void dismissSplash() {
        if (splashDismissed) return;
        splashDismissed = true;
        Logo.SplashView s = splash;
        splash = null;
        if (s == null) {
            explainAndRequestPermissions();
            return;
        }
        // Removal is guaranteed by a timed backstop, not only by the
        // fade animation finishing (frozen splash, v1.3.8).
        Runnable remove = () -> {
            try {
                ViewGroup parent = (ViewGroup) s.getParent();
                if (parent != null) parent.removeView(s);
            } catch (Throwable ignored) {
            }
            explainAndRequestPermissions();
        };
        try {
            s.animate().alpha(0f).setDuration(220)
                    .withEndAction(remove).start();
            main.postDelayed(remove, 350);
        } catch (Throwable t) {
            remove.run();
        }
    }

    private void fillBoxes(int from, String v) {
        fillingPaste = true;
        for (int i = 0; i < v.length() && from + i < 8; i++) {
            EditText b = codeBoxes[from + i];
            // Setting text re-fires watchers; single chars are handled there.
            if (!String.valueOf(v.charAt(i)).equals(b.getText().toString())) {
                b.setText(String.valueOf(v.charAt(i)));
            }
            prevBoxLen[from + i] = 1;
            Ui.popIn(b, i * 40L); // paste fills staggered, typing stays live
            flashBoxBorder(b);
        }
        fillingPaste = false;
        int next = Math.min(7, from + v.length());
        codeBoxes[next].requestFocus();
        codeBoxes[next].setSelection(codeBoxes[next].getText().length());
        updateContinue();
    }

    /** Brief green hairline glow on a box that just received a digit. */
    private void flashBoxBorder(final EditText box) {
        box.setBackground(Ui.rounded(this, Ui.SURFACE, Ui.ACCENT, 1, 14));
        box.postDelayed(() -> {
            if (!box.hasFocus()) {
                box.setBackground(Ui.hairline(this,
                        box.getText().length() > 0 ? Ui.SURFACE : Ui.SURFACE_2, 14));
            }
        }, 240);
    }

    private String enteredCode() {
        StringBuilder sb = new StringBuilder();
        for (EditText b : codeBoxes) {
            if (b != null && b.getText() != null) sb.append(b.getText().toString());
        }
        return sb.toString().trim().toUpperCase(java.util.Locale.US);
    }

    private void updateContinue() {
        if (continueButton == null) return;
        boolean full = enteredCode().length() == 8;
        // Disabled still looks designed: highlighted translucent pill with
        // hairline + muted words. Enabled = white filled, black words.
        // Never a dull grey slab (alpha over white).
        if (full) {
            continueButton.setBackground(Ui.rounded(
                    this, android.graphics.Color.WHITE, 0, 0, 999));
            continueButton.setTextColor(android.graphics.Color.BLACK);
        } else {
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(Ui.HIGHLIGHT_FILL);
            bg.setCornerRadius(Ui.dp(this, 999));
            bg.setStroke(1, Ui.GLASS_BORDER);
            continueButton.setBackground(bg);
            continueButton.setTextColor(Ui.MUTED);
        }
        continueButton.setAlpha(1f);
        if (full != continueWasFull) {
            continueWasFull = full;
            // Disabled <-> enabled crossfade settle (background swapped above).
            continueButton.setAlpha(0.55f);
            Ui.fadeTo(continueButton, 1f, 200);
            if (full) Ui.tick(continueButton);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        Ui.refreshGlass(this);
        try {
            TransferService.setUiListener(this);
            updateSections();
            refresh();
            if (transferUi != null) transferUi.refresh();
            UpdateChecker.resumePendingInstall(this);
            maybeAutoCheckUpdate();
        } catch (Throwable ignored) {
            // Home stays up even if a status step fails.
            checking = false;
            firstCheckDone = true;
            dismissSplash();
        }
    }

    @Override protected void onPause() {
        TransferService.setUiListener(null);
        super.onPause();
    }

    @Override public void onProgress(TransferJob.Progress p) {
        if (transferUi != null) transferUi.onProgress(p);
    }

    @Override public void onFinished(java.util.List<TransferJob.Result> results,
                                     TransferJob.Kind kind) {
        if (transferUi != null) transferUi.onFinished();
        refresh();
    }

    @Override protected void onDestroy() {
        Ui.stopPulse(statusDot, searchingPulse);
        searchingPulse = null;
        if (splash != null) splash.cancel();
        io.shutdownNow();
        super.onDestroy();
    }

    /**
     * Auto-update (Asif, 2027-01-01): on app open, background-check
     * GitHub Releases after home shows — never blocks startup. Newer
     * version -> sheet Update + Not now only (Not now = don't nag
     * that version again; Update downloads in-app, opens installer). Toggle off = no check.
     * Once per process; Settings manual check always available.
     */
    private void maybeAutoCheckUpdate() {
        if (updateCheckedThisProcess || prefs == null || !prefs.autoUpdate()) {
            return;
        }
        // Once only per app open (static flag: rotation/resume while
        // using the app never re-scans; a fresh open scans again).
        updateCheckedThisProcess = true;
        main.postDelayed(() -> {
            if (isFinishing() || prefs == null || !prefs.autoUpdate()) return;
            // No internet: silently skip, no error popup.
            if (!UpdateChecker.hasInternet(this)) return;
            new Thread(() -> {
                UpdateChecker.Result res = null;
                try {
                    res = UpdateChecker.check(this);
                } catch (Exception ignored) {
                    // Offline / no release yet: stay quiet on open.
                }
                if (res == null || !res.updateAvailable) return;
                if (res.latestVersion.equals(prefs.ignoredUpdateVersion())) {
                    return;
                }
                UpdateChecker.Result finalRes = res;
                main.post(() -> {
                    if (isFinishing() || splash != null) return;
                    UpdateChecker.showUpdateSheet(this, finalRes,
                            () -> UpdateChecker.downloadAndOpen(this, finalRes),
                            () -> prefs.setIgnoredUpdateVersion(
                                    finalRes.latestVersion));
                });
            }, "toho-update-check").start();
        }, 1800);
    }

    private void updateSections() {
        if (prefs == null || homeSection == null || pairSection == null) return;
        boolean paired = prefs.isPaired() && !repairMode && !pairSweeping;
        if (lastPairedShown != null && lastPairedShown != paired) {
            // Pairing <-> home: fade/slide the incoming section in.
            Ui.fadeSlideIn(paired ? homeSection : pairSection, 14, 280, 0);
        }
        lastPairedShown = paired;
        // Small top-left logo is home-only; pairing has its own mark.
        if (homeLogo != null) {
            homeLogo.setVisibility(paired ? View.VISIBLE : View.GONE);
        }
        pairSection.setVisibility(paired ? View.GONE : View.VISIBLE);
        homeSection.setVisibility(paired ? View.VISIBLE : View.GONE);
        // Pairing stays uncluttered (Asif screenshot): no Settings pill,
        // laptop name or detail line competing with the code entry.
        // Only the small found/searching status stays.
        if (topRow != null) topRow.setVisibility(paired ? View.VISIBLE : View.GONE);
        if (nameText != null) nameText.setVisibility(paired ? View.VISIBLE : View.GONE);
        if (detailText != null) detailText.setVisibility(paired ? View.VISIBLE : View.GONE);
        updateContinue();
        updateDim();
    }

    /** Not found: Send/Get dim, but tapping still explains — never a dead button. */
    private void updateDim() {
        float alpha = connected ? 1f : 0.45f;
        if (heroCard != null) Ui.fadeTo(heroCard, alpha, 260);
        if (getRow != null) Ui.fadeTo(getRow, alpha, 260);
    }

    private void onSendTap() {
        if (!connected) { explainNotFound(); return; }
        startActivity(new Intent(this, SendActivity.class));
        Ui.transitionForward(this);
    }

    private void onGetTap() {
        if (!connected) { explainNotFound(); return; }
        startActivity(new Intent(this, GetActivity.class));
        Ui.transitionForward(this);
    }

    private void explainNotFound() {
        Ui.resultSheet(this, "Laptop not found",
                "Make sure the laptop is on, and this phone is on the same "
                        + "Wi-Fi — or turn on the phone hotspot, or plug in the "
                        + "USB cable and turn on USB tethering.",
                null, "Check again", this::refresh, null);
    }

    // ---- status check ----------------------------------------------------------

    private void refresh() {
        if (checking || statusText == null || prefs == null) return;
        checking = true;
        try {
            statusText.setText("Checking for laptop");
            Ui.colorFade(statusText, Ui.TEXT, 200);
            if (searchingPulse == null) searchingPulse = Ui.startPulse(statusDot);
            if (linkText != null) linkText.setText("");
        } catch (Throwable ignored) {
        }
        try {
        io.execute(() -> {
          try {
            List<Discovery.Found> found = Discovery.discover();
            Discovery.Found best = Discovery.best(found, prefs.helperId());
            String status;
            String detail = "";
            String link = "";
            String laptopName = prefs.helperName();
            boolean nowConnected = false;
            boolean laptopFound = false;
            boolean repair = false;
            if (best == null && prefs.isPaired() && !found.isEmpty()) {
                // A helper answered, but not the paired one: the laptop was
                // set up again / its state was reset. Say so plainly and
                // offer re-pairing directly — never "not found".
                Discovery.Found other = found.get(0);
                status = "Laptop identity changed";
                link = other.linkWord;
                laptopName = other.name;
                laptopFound = true;
                repair = true;
                detail = "This laptop does not match the one paired before. "
                        + "Pair again to connect.";
            } else if (best == null) {
                status = "Laptop not found";
                detail = "Make sure the laptop is on, and this phone is on the same "
                        + "Wi-Fi — or turn on the phone hotspot, or plug in the USB "
                        + "cable and turn on USB tethering.";
            } else if (!prefs.isPaired()) {
                status = "Laptop found";
                link = best.linkWord;
                laptopName = best.name;
                laptopFound = true;
                detail = ""; // pairing section already says it, once
                AppState.remember(best);
            } else if (fingerprintMismatch(best)) {
                status = "Laptop identity changed";
                laptopFound = true;
                repair = true;
                detail = "This laptop does not match the one paired before. "
                        + "Pair again to connect.";
            } else {
                try {
                    HelperClient client = new HelperClient(
                            best.host, best.port, prefs.fingerprint(), prefs.token());
                    JSONObject st = client.status();
                    AppState.remember(best);
                    status = "Laptop connected";
                    laptopFound = true;
                    link = best.linkWord;
                    laptopName = best.name;
                    nowConnected = true;
                    st.optString("folderName", prefs.folderName());
                    detail = ""; // connected: status word says it all
                } catch (HelperClient.HttpError e) {
                    boolean auth = e.code == 401 || e.code == 403;
                    status = auth ? "Pairing expired"
                            : "Laptop found, but not answering properly";
                    laptopFound = true;
                    repair = auth;
                    detail = auth
                            ? "The laptop does not recognise this phone any more. "
                                    + "Pair again to connect."
                            : "Tap \"Check again\".";
                } catch (Throwable e) {
                    status = "Laptop not found";
                    detail = "It answered once, then stopped. Tap \"Check again\".";
                }
            }
            String finalStatus = status;
            String finalDetail = detail;
            String finalLink = link;
            boolean finalConnected = nowConnected;
            boolean finalFound = laptopFound;
            boolean finalRepair = repair;
            String finalName = laptopName;
            main.post(() -> {
                checking = false;
                firstCheckDone = true;
                maybeDismissSplash();
                if (isFinishing() || statusText == null) return;
              try {
                connected = finalConnected;
                needsRepair = finalRepair;
                // Check again + Disconnect stay visible, connected or not.
                if (repairButton != null) repairButton.setVisibility(finalRepair ? View.VISIBLE : View.GONE);
                if (nameText != null) nameText.setText(
                        finalName == null || finalName.isEmpty()
                                ? "Laptop" : finalName);
                statusText.setText(finalStatus);
                Ui.stopPulse(statusDot, searchingPulse);
                searchingPulse = null;
                // Green small + rare: dot and status word only, when the
                // laptop is found/connected. Grey only while searching/gone.
                Ui.colorFade(statusText, finalFound ? Ui.ACCENT : Ui.TEXT, 260);
                if (finalFound && !wasFound) Ui.pulseOnce(statusDot);
                wasFound = finalFound;
                if (detailText != null) {
                    detailText.setText(finalDetail);
                    detailText.setVisibility(
                            finalDetail == null || finalDetail.isEmpty()
                                    ? View.GONE : View.VISIBLE);
                }
                if (linkText != null) linkText.setText(finalLink);
                if (statusDot != null) {
                    statusDot.setBackground(Ui.rounded(this,
                            finalFound ? Ui.ACCENT : Ui.FAINT, 0, 0, 999));
                }
                updateSections();
              } catch (Throwable ignored) {
                // Status dressing must never take home down.
              }
            });
          } catch (Throwable t) {
            // Discovery/status failure: home still opens, splash exits.
            main.post(() -> {
                checking = false;
                firstCheckDone = true;
                dismissSplash();
                try {
                    if (statusText != null) statusText.setText("Laptop not found");
                    Ui.stopPulse(statusDot, searchingPulse);
                    searchingPulse = null;
                } catch (Throwable ignored) {
                }
            });
          }
        });
        } catch (Throwable t) {
            checking = false;
            firstCheckDone = true;
            dismissSplash();
        }
    }

    private boolean fingerprintMismatch(Discovery.Found f) {
        String stored = HashUtil.normalizeFingerprint(prefs.fingerprint());
        String seen = HashUtil.normalizeFingerprint(f.tlsFingerprint);
        return !stored.isEmpty() && !seen.isEmpty() && !stored.equals(seen);
    }

    // ---- pairing -----------------------------------------------------------------

    private void doPair() {
        String code = enteredCode();
        if (code.length() != 8) {
            pairError.setText("The code has 8 letters/numbers — fill every box.");
            Ui.shake(codeBoxesRow);
            Ui.fadeSlideIn(pairError, 6, 200, 0);
            return;
        }
        pairError.setText("");
        statusText.setText("Pairing");
        continueButton.setEnabled(false);
        continueButton.setText("Connecting…");
        io.execute(() -> {
            List<Discovery.Found> found = Discovery.discover();
            Discovery.Found best = Discovery.best(found, prefs.helperId());
            if (best == null && !found.isEmpty()) best = found.get(0);
            String error = null;
            boolean ok = false;
            if (best == null) {
                error = "Laptop not found. Check the laptop is on and this phone is "
                        + "on the same Wi-Fi, hotspot, or USB cable with USB "
                        + "tethering — then try again.";
            } else {
                try {
                    // TOFU: trust the fingerprint discovery just gave us, once,
                    // while the setup is being guided (SPEC security model).
                    HelperClient client = new HelperClient(
                            best.host, best.port, best.tlsFingerprint, null);
                    JSONObject res = client.pair(code, Build.MODEL);
                    String token = res.optString("token", "");
                    if (token.isEmpty()) throw new java.io.IOException("no token in reply");
                    String helperId = res.optString("helperId", best.helperId);
                    prefs.savePairing(token, helperId, best.tlsFingerprint,
                            best.name, res.optString("folderName", ""));
                    AppState.remember(best);
                    ok = true;
                } catch (HelperClient.HttpError e) {
                    error = (e.code == 401 || e.code == 403)
                            ? "That code is wrong, or it was already used. "
                              + "Check the code on the laptop screen."
                            : "The laptop could not pair just now. Try again.";
                } catch (Exception e) {
                    error = TransferEngine.plainMessage(e);
                }
            }
            String finalError = error;
            boolean finalOk = ok;
            main.post(() -> {
                if (isFinishing()) return;
                continueButton.setEnabled(true);
                continueButton.setText("Continue");
                if (finalOk) {
                    repairMode = false;
                    pairSweeping = true; // refresh must not hide boxes mid-sweep
                    pairError.setText("");
                    refresh(); // runs behind the sweep, no added wait
                    // Correct code: boxes sweep green L -> R, then home.
                    for (int i = 0; i < codeBoxes.length; i++) {
                        final EditText b = codeBoxes[i];
                        b.postDelayed(() -> {
                            b.setBackground(Ui.rounded(
                                    this, Ui.ACCENT, 0, 0, 14));
                            b.setTextColor(android.graphics.Color.BLACK);
                            Ui.popIn(b, 0);
                        }, Ui.dur(this, i * 50L));
                    }
                    main.postDelayed(() -> {
                        pairSweeping = false;
                        for (int i = 0; i < codeBoxes.length; i++) {
                            codeBoxes[i].setText("");
                            codeBoxes[i].setTextColor(Ui.TEXT);
                            prevBoxLen[i] = 0;
                        }
                        updateSections(); // home fades/slides in
                    }, Ui.dur(this, 8 * 50L + 200));
                } else {
                    if (finalError != null) {
                        pairError.setText(finalError);
                        Ui.shake(codeBoxesRow); // gentle, no red flash
                        Ui.fadeSlideIn(pairError, 6, 200, 0);
                    }
                    updateSections();
                    refresh();
                }
            });
        });
    }

    private void confirmForget() {
        java.util.List<Ui.SheetAction> actions = new ArrayList<>();
        actions.add(new Ui.SheetAction("Disconnect and forget",
                "The laptop will forget this phone and show a new pairing "
                        + "code. Files already on the laptop stay there.",
                Icons.Kind.TRASH, true, this::disconnectAndForget));
        Ui.actionSheet(this, "Disconnect from this laptop?", null, actions);
    }

    /** Tell the laptop to forget this phone (so it shows a fresh code),
     *  then forget locally. If the laptop cannot be reached, disconnect
     *  on this phone anyway and say plainly what to tap on the laptop. */
    private void disconnectAndForget() {
        final String token = prefs.token();
        final String fingerprint = prefs.fingerprint();
        final String helperId = prefs.helperId();
        statusText.setText("Disconnecting…");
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
                // Laptop off / other network / old helper: local disconnect
                // still happens below; the note explains the laptop tap.
            }
            boolean finalTold = toldLaptop;
            main.post(() -> {
                if (isFinishing()) return;
                repairMode = false;
                prefs.clearPairing();
                AppState.lastFound = null;
                connected = false;
                updateSections();
                refresh();
                if (finalTold) {
                    Ui.resultSheet(this, "Disconnected",
                            "The laptop forgot this phone and is showing a "
                                    + "new pairing code. Type that code here "
                                    + "to connect again.",
                            null, "Got it", () -> {}, null, false);
                } else {
                    Ui.resultSheet(this, "Disconnected on this phone",
                            "The laptop could not be reached, so it may "
                                    + "still remember this phone. On the "
                                    + "laptop page, tap \"Pair a phone\" to "
                                    + "get a new code — or \"Forget paired "
                                    + "phone\" to remove this phone there.",
                            "Files already on the laptop stay there.",
                            "Got it", () -> {}, null, false);
                }
            });
        });
    }

    // ---- permissions, explained first --------------------------------------------

    private List<String> neededPermissions() {
        List<String> perms = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.READ_MEDIA_IMAGES);
            perms.add(Manifest.permission.READ_MEDIA_VIDEO);
            perms.add(Manifest.permission.POST_NOTIFICATIONS);
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        return perms;
    }

    private boolean hasMediaPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                    == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void explainAndRequestPermissions() {
        if (permissionsExplainedOnce || isFinishing() || isDestroyed()) return;
        permissionsExplainedOnce = true;
        try {
        if (prefs == null) prefs = new Prefs(this);
        List<String> missing = new ArrayList<>();
        for (String p : neededPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (missing.isEmpty()) return;
        String[] toAsk = missing.toArray(new String[0]);
        if (!prefs.explainedPermissions()) {
            Ui.bulletSheet(this, "Two permissions", new String[]{
                    "Photos & videos \u2014 show album, send your picks",
                    "Notifications \u2014 show transfer progress",
                    "Only your laptop. No account."},
                    "Continue", () -> {
                        prefs.setExplainedPermissions();
                        requestPermissions(toAsk, REQ_PERMISSIONS);
                    });
        } else {
            requestPermissions(toAsk, REQ_PERMISSIONS);
        }
        } catch (Throwable ignored) {
            // Permission sheet must never take home down with it.
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode,
                                                     String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSIONS) return;
        if (!hasMediaPermission()) {
            Ui.resultSheet(this, "Album is hidden",
                    "Without photo and video permission the app cannot show your "
                            + "album, so there is nothing to send. You can allow it "
                            + "in Settings, under Apps, Toho Transfer, Permissions.",
                    null, "Open Settings", () -> {
                        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    }, null);
        }
    }
}
