package com.asif.phonetransfer;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Folder chooser sheet (Asif, 2027-01-01): opened from the folder
 * button beside Send — Send itself sends straight to the auto
 * default, no popup every time. The right folder is already picked
 * (photos/videos remembered default, mixed = Settings default);
 * tapping another folder changes the pick; "+ New folder" creates
 * and selects; confirm sets the destination. A suggested folder is
 * created only on confirm — never silently. Cancel keeps the picks.
 */
public final class SendFolderSheet {
    public interface Callback { void onPick(String path); }

    private final Activity activity;
    private final Prefs prefs;
    private final String subtitle;
    private final String confirmLabel;
    private final Callback callback;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Dialog dialog;
    private LinearLayout list;
    private TextView status;
    private String selectedPath;
    private Discovery.Found endpoint;
    /** Paths known to exist on the laptop; "" (main) always does. */
    private final Set<String> existing = new LinkedHashSet<>();
    private final List<String> folderPaths = new ArrayList<>();
    private boolean busy;

    private SendFolderSheet(Activity a, Prefs prefs, Discovery.Found endpoint,
                            String subtitle, String defaultPath,
                            String confirmLabel, Callback cb) {
        this.activity = a;
        this.prefs = prefs;
        this.endpoint = endpoint;
        this.subtitle = subtitle;
        this.confirmLabel = confirmLabel;
        this.selectedPath = defaultPath == null ? "" : defaultPath;
        this.callback = cb;
        existing.add("");
    }

    public static void show(Activity a, Prefs prefs, Discovery.Found endpoint,
                            String subtitle, String defaultPath,
                            String confirmLabel, Callback cb) {
        new SendFolderSheet(a, prefs, endpoint, subtitle, defaultPath,
                confirmLabel, cb).open();
    }

    private void open() {
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.55f;
            w.setAttributes(lp);
            Ui.applySheetWindowAnimation(activity, w);
        }

        LinearLayout shell = new LinearLayout(activity);
        shell.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.SURFACE);
        bg.setStroke(1, Ui.BORDER);
        float r = Ui.dp(activity, 20);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        shell.setBackground(bg);
        shell.setPadding(Ui.dp(activity, 24), Ui.dp(activity, 12),
                Ui.dp(activity, 24), Ui.dp(activity, 24));

        View handle = new View(activity);
        handle.setBackground(Ui.rounded(activity, Ui.GLASS_BORDER, 0, 0, 999));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                Ui.dp(activity, 36), Ui.dp(activity, 4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = Ui.dp(activity, 20);
        shell.addView(handle, hLp);

        shell.addView(Ui.title(activity, "Send to which folder?", 20),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.hint(activity, subtitle);
            sub.setPadding(0, Ui.dp(activity, 6), 0, 0);
            shell.addView(sub, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        status = Ui.hint(activity, "Loading folders…");
        status.setPadding(0, Ui.dp(activity, 10), 0, 0);
        shell.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, Ui.dp(activity, 8), 0, 0);
        scroll.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        int maxH = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.40f);
        shell.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        LinearLayout sendPill = Ui.primaryPill(activity, Icons.Kind.CHECK, confirmLabel);
        sendPill.setContentDescription(confirmLabel);
        sendPill.setOnClickListener(v -> confirm());
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 52));
        sLp.topMargin = Ui.dp(activity, 16);
        shell.addView(sendPill, sLp);

        TextView cancel = Ui.quietAction(activity, "Cancel", Ui.MUTED);
        cancel.setOnClickListener(v -> dialog.dismiss());
        shell.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setOnDismissListener(d -> io.shutdownNow());
        renderRows(); // main + picked folder usable before the list loads
        Ui.showSheet(activity, dialog, shell);
        load();
    }

    private HelperClient client() throws Exception {
        if (endpoint == null) {
            endpoint = Discovery.best(Discovery.discover(), prefs.helperId());
            if (endpoint == null) throw new java.io.IOException("laptop not found");
            AppState.remember(endpoint);
        }
        return new HelperClient(endpoint.host, endpoint.port,
                prefs.fingerprint(), prefs.token());
    }

    private void load() {
        io.execute(() -> {
            try {
                List<HelperClient.RemoteFile> entries =
                        client().listFiles("", "name", "asc", "");
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    folderPaths.clear();
                    for (HelperClient.RemoteFile f : entries) {
                        if (f.isDir) {
                            folderPaths.add(f.path);
                            existing.add(f.path);
                        }
                    }
                    status.setText("");
                    status.setVisibility(View.GONE);
                    renderRows();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    // Still sendable: the picked folder row stays.
                    status.setText("Could not load folders. "
                            + TransferEngine.plainMessage(e));
                    renderRows();
                });
            }
        });
    }

    private void renderRows() {
        list.removeAllViews();
        list.addView(folderRow("", "Main folder"));
        for (String path : folderPaths) {
            list.addView(folderRow(path, FolderPicker.displayName(path)));
        }
        // Picked folder not in the root list (suggested "Photos"/"Videos"
        // not created yet, or a remembered nested folder): show it too.
        if (!selectedPath.isEmpty() && !folderPaths.contains(selectedPath)) {
            list.addView(folderRow(selectedPath,
                    selectedPath.replace("/", "  /  ")));
        }
        list.addView(newFolderRow());
    }

    private View folderRow(String path, String label) {
        boolean picked = path.equals(selectedPath);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 14),
                Ui.dp(activity, 14), Ui.dp(activity, 14));
        row.setBackground(Ui.buttonBackground(activity,
                picked ? Ui.HIGHLIGHT_FILL : Color.TRANSPARENT,
                Ui.BUTTON_PRESSED_FILL,
                picked ? Ui.BUTTON_BORDER : 0, 14));
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(label + (picked ? ", picked" : ""));
        View iv = Icons.view(activity, Icons.Kind.FOLDER, 24,
                picked ? Ui.TEXT : Ui.MUTED);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(activity, 24), Ui.dp(activity, 24));
        lp.rightMargin = Ui.dp(activity, 14);
        row.addView(iv, lp);
        TextView name = Ui.text(activity, label, 16, Ui.TEXT,
                picked ? Ui.W_SEMIBOLD : Ui.W_MEDIUM);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (picked) {
            row.addView(Icons.view(activity, Icons.Kind.CHECK, 20, Ui.ACCENT),
                    new LinearLayout.LayoutParams(
                            Ui.dp(activity, 20), Ui.dp(activity, 20)));
        }
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = Ui.dp(activity, 4);
        row.setLayoutParams(rowLp);
        Ui.pressScale(row, 0.99f);
        row.setOnClickListener(v -> {
            if (busy) return;
            selectedPath = path;
            renderRows();
        });
        return row;
    }

    private View newFolderRow() {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 14),
                Ui.dp(activity, 14), Ui.dp(activity, 14));
        row.setBackground(Ui.buttonBackground(activity, Color.TRANSPARENT,
                Ui.BUTTON_PRESSED_FILL, 0, 14));
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription("New folder");
        View plus = Icons.view(activity, Icons.Kind.PLUS, 22, Ui.TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(activity, 22), Ui.dp(activity, 22));
        lp.rightMargin = Ui.dp(activity, 14);
        row.addView(plus, lp);
        row.addView(Ui.text(activity, "New folder", 16, Ui.TEXT, Ui.W_MEDIUM),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Ui.pressScale(row, 0.99f);
        row.setOnClickListener(v -> {
            if (!busy) createFolder();
        });
        return row;
    }

    /** Explicit add: create on the laptop, then it is the picked folder. */
    private void createFolder() {
        Ui.textInputSheet(activity, "New folder", null, "", "Create folder", name -> {
            String clean = name.trim().replace("/", " ").replace("\\", " ");
            if (clean.isEmpty()) {
                Toast.makeText(activity, "Give the folder a name first.",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            busy = true;
            status.setVisibility(View.VISIBLE);
            status.setText("Creating folder…");
            io.execute(() -> {
                try {
                    client().mkdir(clean);
                    activity.runOnUiThread(() -> {
                        busy = false;
                        if (!dialog.isShowing()) return;
                        existing.add(clean);
                        if (!folderPaths.contains(clean)) folderPaths.add(clean);
                        selectedPath = clean;
                        status.setText("");
                        status.setVisibility(View.GONE);
                        renderRows();
                    });
                } catch (Exception e) {
                    activity.runOnUiThread(() -> {
                        busy = false;
                        if (!dialog.isShowing()) return;
                        status.setVisibility(View.VISIBLE);
                        status.setText("Could not create the folder. "
                                + TransferEngine.plainMessage(e));
                    });
                }
            });
        });
    }

    /** Confirm: create the picked folder first if it does not exist
     *  yet (suggested Photos/Videos), then set it as destination. */
    private void confirm() {
        if (busy) return;
        String picked = selectedPath;
        if (existing.contains(picked)) {
            dialog.dismiss();
            callback.onPick(picked);
            return;
        }
        busy = true;
        status.setVisibility(View.VISIBLE);
        status.setText("Creating “" + FolderPicker.displayName(picked) + "”…");
        io.execute(() -> {
            try {
                client().mkdir(picked);
                activity.runOnUiThread(() -> {
                    busy = false;
                    if (!dialog.isShowing()) return;
                    dialog.dismiss();
                    callback.onPick(picked);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    busy = false;
                    if (!dialog.isShowing()) return;
                    status.setText("Could not create the folder. "
                            + TransferEngine.plainMessage(e)
                            + " Pick another folder, or try again.");
                });
            }
        });
    }
}
