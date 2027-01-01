package com.asif.phonetransfer;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Photo/video grid for the Send screen. Edge-to-edge, small gaps.
 * Selection = white ring + count badge (order picked). Video duration
 * marker inside the bottom-right corner. Framework views only.
 *
 * Perf (Asif image lag): thumbnails deduped in-flight (was: every
 * rebind queued another loadThumbnail), byte-bounded LRU (was:
 * HashMap cleared wholesale at 300), selection order map (was:
 * new ArrayList + indexOf per bind), cached ring drawable, stale
 * off-screen thumb tasks skipped, visible+next-row prefetch.
 */
public final class AlbumAdapter extends BaseAdapter {
    private final Activity activity;
    private final List<TransferJob.MediaItem> items;
    private final Set<String> selected; // uri strings, insertion-ordered
    private final ExecutorService thumbs = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache =
            new LruCache<String, Bitmap>(24 * 1024 * 1024) {
                @Override protected int sizeOf(String key, Bitmap bmp) {
                    return bmp.getByteCount();
                }
            };
    private final Set<String> inFlight =
            Collections.synchronizedSet(new HashSet<>());
    private final Set<String> failed =
            Collections.synchronizedSet(new HashSet<>());
    private Map<String, Integer> selectedOrder;
    private Drawable ring;
    private GridView grid;
    private final int cellPx;
    private final int thumbPx;

    public AlbumAdapter(Activity activity, List<TransferJob.MediaItem> items,
                        Set<String> selected) {
        this.activity = activity;
        this.items = items;
        this.selected = selected;
        cellPx = activity.getResources().getDisplayMetrics().widthPixels / 3;
        // Grid-size thumbs only: 256px covers a ~120dp cell at 2x.
        thumbPx = Math.max(192, Math.min(256, cellPx));
    }

    public void attachGrid(GridView grid) { this.grid = grid; }

    @Override public int getCount() { return items.size(); }
    @Override public Object getItem(int position) { return items.get(position); }
    @Override public long getItemId(int position) { return position; }

    /** Prefetch thumbs for a position range (visible + next row). */
    public void prefetchRange(int from, int toExclusive) {
        for (int pos = Math.max(0, from);
                pos < Math.min(items.size(), toExclusive); pos++) {
            requestThumb(items.get(pos), null, pos, true);
        }
    }

    private void requestThumb(TransferJob.MediaItem item, ImageView image,
            int position, boolean prefetch) {
        String key = item.uri.toString();
        if (cache.get(key) != null || failed.contains(key)
                || !inFlight.add(key)) {
            return;
        }
        thumbs.execute(() -> {
            try {
                if (!prefetch && grid != null) {
                    int first = grid.getFirstVisiblePosition();
                    int last = grid.getLastVisiblePosition();
                    if (last >= first && (position < first - 6
                            || position > last + 12)) {
                        return; // stale: scrolled past, skip decode
                    }
                }
                Bitmap bmp = activity.getContentResolver().loadThumbnail(
                        item.uri, new Size(thumbPx, thumbPx), null);
                if (bmp == null) {
                    failed.add(key);
                    return;
                }
                cache.put(key, bmp);
                if (image != null) {
                    main.post(() -> {
                        if (key.equals(image.getTag())) {
                            image.setImageBitmap(bmp);
                        }
                    });
                }
            } catch (Exception ignored) {
                failed.add(key);
                // Broken/odd media: dark cell stays, file can still be sent.
            } finally {
                inFlight.remove(key);
            }
        });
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
            cell = new FrameLayout(activity);
            cell.setLayoutParams(
                    new android.widget.AbsListView.LayoutParams(cellPx, cellPx));
            image = new ImageView(activity);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackgroundColor(Ui.CELL);
            cell.addView(image, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            badge = Ui.countBadge(activity);
            FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                    Ui.dp(activity, 24), Ui.dp(activity, 24),
                    Gravity.TOP | Gravity.END);
            badgeLp.topMargin = Ui.dp(activity, 6);
            badgeLp.rightMargin = Ui.dp(activity, 6);
            cell.addView(badge, badgeLp);
            marker = Ui.cellMarker(activity, "", 11);
            FrameLayout.LayoutParams markerLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            markerLp.bottomMargin = Ui.dp(activity, 6);
            markerLp.rightMargin = Ui.dp(activity, 6);
            cell.addView(marker, markerLp);
        }

        // No per-cell entrance stagger (read as lag); reset only.
        if (cell.getAlpha() != 1f) cell.setAlpha(1f);
        if (cell.getTranslationY() != 0f) cell.setTranslationY(0f);

        String key = item.uri.toString();
        if (selectedOrder == null || !selectedOrder.keySet().equals(selected)) {
            selectedOrder = new HashMap<>();
            int i = 1;
            for (String k : selected) selectedOrder.put(k, i++);
        }
        Integer orderBox = selectedOrder.get(key);
        boolean isSelected = orderBox != null;
        if (ring == null) ring = Ui.selectionRing(activity);
        cell.setForeground(isSelected ? ring : null);
        badge.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        if (isSelected) {
            String text = String.valueOf(orderBox);
            if (!text.contentEquals(badge.getText())) badge.setText(text);
        }

        if (item.isVideo) {
            String dur = Ui.humanDuration(item.durationMs);
            String text = dur.isEmpty() ? "Video" : dur;
            if (!text.contentEquals(marker.getText())) marker.setText(text);
            marker.setVisibility(View.VISIBLE);
        } else {
            marker.setVisibility(View.GONE);
        }

        boolean sameCell = key.equals(image.getTag());
        image.setTag(key);
        Bitmap cached = cache.get(key);
        if (cached != null) {
            if (!sameCell) image.setImageBitmap(cached);
        } else {
            if (!sameCell) image.setImageBitmap(null);
            requestThumb(item, image, position, false);
        }
        return cell;
    }

    public void shutdown() { thumbs.shutdownNow(); }
}
