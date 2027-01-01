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
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Choose a folder on the laptop — full independence, plain words.
 * Browse in/out with a breadcrumb, create folders (nested too), then
 * "Use this folder". Default stays the main PhoneTransfer folder, so
 * ignoring this entirely keeps the one-tap path.
 */
public final class FolderPicker {
    public interface Callback { void onPick(String path); }

    private final Activity activity;
    private final Prefs prefs;
    private final String title;
    private final Callback callback;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Dialog dialog;
    private LinearLayout breadcrumb;
    private LinearLayout list;
    private TextView status;
    private LinearLayout usePill;
    private String currentPath;
    private Discovery.Found endpoint;

    private FolderPicker(Activity a, Prefs prefs, Discovery.Found endpoint,
                         String title, String initialPath, Callback cb) {
        this.activity = a;
        this.prefs = prefs;
        this.endpoint = endpoint;
        this.title = title;
        this.currentPath = initialPath == null ? "" : initialPath;
        this.callback = cb;
    }

    public static void show(Activity a, Prefs prefs, Discovery.Found endpoint,
                            String title, String initialPath, Callback cb) {
        new FolderPicker(a, prefs, endpoint, title, initialPath, cb).open();
    }

    public static String displayName(String path) {
        if (path == null || path.isEmpty()) return "PhoneTransfer (main folder)";
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    public static String join(String parent, String name) {
        return parent == null || parent.isEmpty() ? name : parent + "/" + name;
    }

    public static String parentOf(String path) {
        if (path == null) return "";
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(0, slash) : "";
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
            Ui.applySheetWindowAnimation(activity, w); // slide up + dim fade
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

        shell.addView(Ui.title(activity, title, 20), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        breadcrumb = new LinearLayout(activity);
        breadcrumb.setOrientation(LinearLayout.HORIZONTAL);
        breadcrumb.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.HorizontalScrollView crumbScroll =
                new android.widget.HorizontalScrollView(activity);
        crumbScroll.setHorizontalScrollBarEnabled(false);
        crumbScroll.addView(breadcrumb, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = Ui.dp(activity, 12);
        shell.addView(crumbScroll, bLp);

        status = Ui.hint(activity, "");
        status.setPadding(0, Ui.dp(activity, 8), 0, 0);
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
        int maxH = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.42f);
        shell.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        LinearLayout newFolder = new LinearLayout(activity);
        newFolder.setOrientation(LinearLayout.HORIZONTAL);
        newFolder.setGravity(Gravity.CENTER_VERTICAL);
        newFolder.setPadding(Ui.dp(activity, 4), Ui.dp(activity, 14),
                Ui.dp(activity, 4), Ui.dp(activity, 14));
        newFolder.setClickable(true);
        newFolder.setFocusable(true);
        View plus = Icons.view(activity, Icons.Kind.PLUS, 22, Ui.TEXT);
        LinearLayout.LayoutParams plusLp = new LinearLayout.LayoutParams(
                Ui.dp(activity, 22), Ui.dp(activity, 22));
        plusLp.rightMargin = Ui.dp(activity, 14);
        newFolder.addView(plus, plusLp);
        newFolder.addView(Ui.text(activity, "New folder here", 16, Ui.TEXT, Ui.W_MEDIUM),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        shell.addView(newFolder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        Ui.pressScale(newFolder, 0.99f);
        newFolder.setOnClickListener(v -> createFolder());

        usePill = Ui.primaryPill(activity, null, useLabel());
        usePill.setOnClickListener(v -> {
            String picked = currentPath;
            dialog.dismiss();
            callback.onPick(picked);
        });
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 52));
        uLp.topMargin = Ui.dp(activity, 12);
        shell.addView(usePill, uLp);

        TextView cancel = Ui.quietAction(activity, "Cancel", Ui.MUTED);
        cancel.setOnClickListener(v -> dialog.dismiss());
        shell.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setOnDismissListener(d -> io.shutdownNow());
        Ui.showSheet(activity, dialog, shell); // full width, forced after show
        load();
    }

    private String useLabel() {
        return currentPath.isEmpty()
                ? "Use main folder"
                : "Use “" + displayName(currentPath) + "”";
    }

    private void renderBreadcrumb() {
        breadcrumb.removeAllViews();
        List<String> crumbs = new ArrayList<>();
        crumbs.add(""); // main folder
        if (!currentPath.isEmpty()) {
            String[] parts = currentPath.split("/");
            StringBuilder acc = new StringBuilder();
            for (String part : parts) {
                if (acc.length() > 0) acc.append('/');
                acc.append(part);
                crumbs.add(acc.toString());
            }
        }
        for (int i = 0; i < crumbs.size(); i++) {
            String path = crumbs.get(i);
            boolean last = i == crumbs.size() - 1;
            TextView crumb = Ui.text(activity,
                    path.isEmpty() ? "PhoneTransfer" : displayName(path),
                    14.5f, last ? Ui.TEXT : Ui.MUTED,
                    last ? Ui.W_SEMIBOLD : Ui.W_MEDIUM);
            crumb.setPadding(Ui.dp(activity, 2), Ui.dp(activity, 8),
                    Ui.dp(activity, 2), Ui.dp(activity, 8));
            crumb.setMaxLines(1);
            crumb.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (!last) {
                crumb.setClickable(true);
                crumb.setOnClickListener(v -> {
                    currentPath = path;
                    load();
                });
            }
            breadcrumb.addView(crumb);
            if (!last) {
                View chev = Icons.view(activity, Icons.Kind.CHEVRON_RIGHT, 16, Ui.FAINT);
                breadcrumb.addView(chev, new LinearLayout.LayoutParams(
                        Ui.dp(activity, 16), Ui.dp(activity, 16)));
            }
        }
        Ui.setPillLabel(usePill, useLabel());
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
        renderBreadcrumb();
        status.setText("Loading folders…");
        list.removeAllViews();
        final String path = currentPath;
        io.execute(() -> {
            try {
                List<HelperClient.RemoteFile> entries =
                        client().listFiles(path, "name", "asc", "");
                List<HelperClient.RemoteFile> folders = new ArrayList<>();
                for (HelperClient.RemoteFile f : entries) if (f.isDir) folders.add(f);
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || !path.equals(currentPath)) return;
                    status.setText(folders.isEmpty()
                            ? "No folders inside this one yet."
                            : "");
                    list.removeAllViews();
                    for (HelperClient.RemoteFile f : folders) {
                        list.addView(folderRow(f));
                    }
                    Ui.staggerChildren(list, 8); // folder open entrance
                    Ui.fadeSlideIn(breadcrumb, 6, 200, 0);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    status.setText(TransferEngine.plainMessage(e)
                            + " You can still use this folder.");
                });
            }
        });
    }

    private View folderRow(HelperClient.RemoteFile f) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(activity, 4), Ui.dp(activity, 14),
                Ui.dp(activity, 4), Ui.dp(activity, 14));
        row.setClickable(true);
        row.setFocusable(true);
        View iv = Icons.view(activity, Icons.Kind.FOLDER, 26, Ui.TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(activity, 26), Ui.dp(activity, 26));
        lp.rightMargin = Ui.dp(activity, 16);
        row.addView(iv, lp);
        TextView name = Ui.text(activity, f.name, 16, Ui.TEXT, Ui.W_MEDIUM);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(Icons.view(activity, Icons.Kind.CHEVRON_RIGHT, 20, Ui.FAINT),
                new LinearLayout.LayoutParams(Ui.dp(activity, 20), Ui.dp(activity, 20)));
        Ui.pressScale(row, 0.99f);
        row.setOnClickListener(v -> {
            currentPath = f.path;
            load();
        });
        return row;
    }

    private void createFolder() {
        Ui.textInputSheet(activity, "New folder",
                "Inside " + displayName(currentPath) + ".",
                "", "Create folder", name -> {
            String clean = name.trim().replace("/", " ").replace("\\", " ");
            if (clean.isEmpty()) {
                Toast.makeText(activity, "Give the folder a name first.",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            String target = join(currentPath, clean);
            status.setText("Creating folder…");
            io.execute(() -> {
                try {
                    client().mkdir(target);
                    activity.runOnUiThread(() -> {
                        if (!dialog.isShowing()) return;
                        currentPath = target;
                        load();
                    });
                } catch (Exception e) {
                    activity.runOnUiThread(() -> {
                        if (!dialog.isShowing()) return;
                        status.setText("Could not create the folder. "
                                + TransferEngine.plainMessage(e));
                    });
                }
            });
        });
    }
}
