package com.asif.phonetransfer;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Photo/video grid for the Send screen. Edge-to-edge, small gaps.
 * Selection = white ring + count badge (order picked). Video duration
 * marker inside the bottom-right corner. Framework views only.
 */
public final class AlbumAdapter extends BaseAdapter {
    private final Activity activity;
    private final List<TransferJob.MediaItem> items;
    private final Set<String> selected; // uri strings, insertion-ordered
    private final ExecutorService thumbs = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Bitmap> cache = Collections.synchronizedMap(new HashMap<>());
    /** First-screen entrance plays once per position; recycled views never replay. */
    private final boolean[] entered = new boolean[9];

    public AlbumAdapter(Activity activity, List<TransferJob.MediaItem> items,
                        Set<String> selected) {
        this.activity = activity;
        this.items = items;
        this.selected = selected;
    }

    @Override public int getCount() { return items.size(); }
    @Override public Object getItem(int position) { return items.get(position); }
    @Override public long getItemId(int position) { return position; }

    private int cellSize() {
        int w = activity.getResources().getDisplayMetrics().widthPixels;
        return w / 3;
    }

    @Override public View getView(int position, View convertView, ViewGroup parent) {
        TransferJob.MediaItem item = items.get(position);
        FrameLayout cell;
        ImageView image;
        TextView badge;
        TextView marker;
        if (convertView instanceof FrameLayout) {
            cell = (FrameLayout) convertView;
            image = (ImageView) cell.getChildAt(0);
            badge = (TextView) cell.getChildAt(1);
            marker = (TextView) cell.getChildAt(2);
        } else {
            int size = cellSize();
            cell = new FrameLayout(activity);
            cell.setLayoutParams(new android.widget.AbsListView.LayoutParams(size, size));
            image = new ImageView(activity);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackgroundColor(Ui.CELL);
            cell.addView(image, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            badge = Ui.countBadge(activity);
            FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                    Ui.dp(activity, 24), Ui.dp(activity, 24), Gravity.TOP | Gravity.END);
            badgeLp.topMargin = Ui.dp(activity, 6);
            badgeLp.rightMargin = Ui.dp(activity, 6);
            cell.addView(badge, badgeLp);
            marker = Ui.cellMarker(activity, "", 11);
            FrameLayout.LayoutParams markerLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            markerLp.bottomMargin = Ui.dp(activity, 6);
            markerLp.rightMargin = Ui.dp(activity, 6);
            cell.addView(marker, markerLp);
        }

        // Reset recycled animation state so nothing leaks between cells.
        cell.animate().cancel();
        cell.setAlpha(1f); cell.setScaleX(1f); cell.setScaleY(1f);
        cell.setTranslationY(0f);
        badge.animate().cancel();
        badge.setAlpha(1f); badge.setScaleX(1f); badge.setScaleY(1f);
        if (position < entered.length && !entered[position]) {
            entered[position] = true;
            Ui.fadeSlideIn(cell, 8, 220, position * 30L);
        }

        String key = item.uri.toString();
        int order = new ArrayList<>(selected).indexOf(key);
        boolean isSelected = order >= 0;
        cell.setForeground(isSelected ? Ui.selectionRing(activity) : null);
        badge.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        if (isSelected) badge.setText(String.valueOf(order + 1));

        String dur = item.isVideo ? Ui.humanDuration(item.durationMs) : "";
        marker.setText(dur.isEmpty() ? "Video" : dur);
        marker.setVisibility(item.isVideo ? View.VISIBLE : View.GONE);

        image.setTag(key);
        Bitmap cached = cache.get(key);
        if (cached != null) {
            image.setImageBitmap(cached);
        } else {
            image.setImageBitmap(null);
            thumbs.execute(() -> {
                try {
                    Bitmap bmp = activity.getContentResolver()
                            .loadThumbnail(item.uri, new Size(320, 320), null);
                    if (cache.size() > 300) cache.clear();
                    cache.put(key, bmp);
                    main.post(() -> {
                        if (key.equals(image.getTag())) image.setImageBitmap(bmp);
                    });
                } catch (Exception ignored) {
                    // Broken/odd media: dark cell stays, file can still be sent.
                }
            });
        }
        return cell;
    }

    public void shutdown() { thumbs.shutdownNow(); }
}
