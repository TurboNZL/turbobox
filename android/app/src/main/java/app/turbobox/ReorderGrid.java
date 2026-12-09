package app.turbobox;

import android.content.Context;
import android.graphics.Rect;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.OvershootInterpolator;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tiles in two columns that are reordered by dragging: hold a tile, then move it; the others slide out of the way and the tile
 * settles into its place when it is let go. The last few children ({@code fixed}) are not part of the order (the "Pin a page" tile).
 * Holding a tile and letting go without moving is reported as a plain long press, so it can still open a menu.
 */
final class ReorderGrid extends ViewGroup {
    interface Listener {
        /** The tile that was at position {@code from} (among the movable ones) is now at {@code to}. */
        void moved(int from, int to);

        /** A tile was held and let go without moving. */
        void held(View tile);
    }

    private final int gap;
    private final int slop;
    private final List<View> slots = new ArrayList<>();   // every child in the order it is laid out
    private int movable;                                   // how many of them (from the first) can be dragged
    private Listener listener;

    private View dragged;
    private int dragStart;                                 // its position when the drag began
    private float rawX, rawY, grabX, grabY, downRawX, downRawY;
    private boolean movedFar;
    private final Runnable autoScroll = this::scrollStep;
    private int scrollDir;

    ReorderGrid(Context c) {
        super(c);
        gap = Ui.dp(c, 10);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        setClipChildren(false);
        setClipToPadding(false);
    }

    void setListener(Listener l) {
        listener = l;
    }

    /** The tiles in order: the first {@code movableCount} can be dragged, the rest stay at the end. */
    void setTiles(List<View> tiles, int movableCount) {
        removeAllViews();
        slots.clear();
        for (View v : tiles) {
            slots.add(v);
            addView(v);
        }
        movable = Math.max(0, Math.min(movableCount, tiles.size()));
    }

    // ---- layout ------------------------------------------------------------------------------------

    private int[] rowTops = new int[0];
    private int[] rowHeights = new int[0];

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int cw = (w - gap) / 2;
        int rows = (slots.size() + 1) / 2;
        rowTops = new int[rows];
        rowHeights = new int[rows];
        for (View v : slots) v.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int y = 0;
        for (int r = 0; r < rows; r++) {
            int h = 0;
            for (int k = r * 2; k < Math.min(slots.size(), r * 2 + 2); k++) h = Math.max(h, slots.get(k).getMeasuredHeight());
            rowTops[r] = y;
            rowHeights[r] = h;
            y += h + (r < rows - 1 ? gap : 0);
            for (int k = r * 2; k < Math.min(slots.size(), r * 2 + 2); k++) {
                slots.get(k).measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
        }
        setMeasuredDimension(w, y);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int cw = (r - l - gap) / 2;
        for (int i = 0; i < slots.size(); i++) {
            View v = slots.get(i);
            int row = i / 2, col = i % 2;
            int left = col * (cw + gap);
            v.layout(left, rowTops[row], left + cw, rowTops[row] + rowHeights[row]);
        }
    }

    // ---- dragging ----------------------------------------------------------------------------------

    /** Called by a tile's long press: the tile lifts and follows the finger from now on. */
    void beginDrag(View tile) {
        int at = slots.indexOf(tile);
        if (at < 0 || at >= movable || dragged != null) return;
        dragged = tile;
        dragStart = at;
        movedFar = false;
        downRawX = rawX;
        downRawY = rawY;
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        grabX = rawX - loc[0] - tile.getLeft();
        grabY = rawY - loc[1] - tile.getTop();
        tile.animate().cancel();
        tile.setElevation(Ui.dpf(getContext(), 12));
        tile.animate().scaleX(1.06f).scaleY(1.06f).alpha(0.94f).setDuration(160).start();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        rawX = e.getRawX();
        rawY = e.getRawY();
        return super.dispatchTouchEvent(e);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        return dragged != null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (dragged == null) return false;
        rawX = e.getRawX();
        rawY = e.getRawY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (Math.hypot(rawX - downRawX, rawY - downRawY) > slop) movedFar = true;
                follow();
                edgeScroll();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                drop(e.getActionMasked() == MotionEvent.ACTION_UP);
                break;
            default:
        }
        return true;
    }

    /** Puts the lifted tile under the finger and swaps places with whatever tile the finger is over. */
    private void follow() {
        if (dragged == null) return;
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        float fx = rawX - loc[0], fy = rawY - loc[1];
        dragged.setTranslationX(fx - grabX - dragged.getLeft());
        dragged.setTranslationY(fy - grabY - dragged.getTop());
        int to = indexAt(fx, fy);
        int from = slots.indexOf(dragged);
        if (to >= 0 && to != from) swap(from, to);
    }

    private int indexAt(float x, float y) {
        if (rowTops.length == 0) return -1;
        int row = rowTops.length - 1;
        for (int r = 0; r < rowTops.length; r++) {
            if (y < rowTops[r] + rowHeights[r] + gap / 2f) {
                row = r;
                break;
            }
        }
        int col = x < getWidth() / 2f ? 0 : 1;
        return Math.max(0, Math.min(movable - 1, row * 2 + col));
    }

    /** Moves the dragged tile to a new place in the order; the other tiles slide to their new places. */
    private void swap(int from, int to) {
        final Map<View, float[]> before = new HashMap<>();
        for (View v : slots) before.put(v, new float[]{v.getLeft() + v.getTranslationX(), v.getTop() + v.getTranslationY()});
        slots.remove(from);
        slots.add(to, dragged);
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        requestLayout();
        getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                getViewTreeObserver().removeOnPreDrawListener(this);
                int[] loc = new int[2];
                getLocationOnScreen(loc);
                for (View v : slots) {
                    float[] was = before.get(v);
                    if (v == dragged) {
                        v.setTranslationX(rawX - loc[0] - grabX - v.getLeft());
                        v.setTranslationY(rawY - loc[1] - grabY - v.getTop());
                        continue;
                    }
                    v.animate().cancel();
                    v.setTranslationX(was[0] - v.getLeft());
                    v.setTranslationY(was[1] - v.getTop());
                    v.animate().translationX(0f).translationY(0f).setDuration(260).setInterpolator(new OvershootInterpolator(1.2f)).start();
                }
                return true;
            }
        });
    }

    private void drop(boolean up) {
        final View tile = dragged;
        dragged = null;
        removeCallbacks(autoScroll);
        scrollDir = 0;
        int to = slots.indexOf(tile);
        tile.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(300)
                .setInterpolator(new OvershootInterpolator(1.4f)).withEndAction(() -> tile.setElevation(0f)).start();
        if (!up) return;
        if (!movedFar && to == dragStart) {
            if (listener != null) listener.held(tile);
        } else if (to != dragStart && listener != null) {
            listener.moved(dragStart, to);
        }
    }

    // ---- scrolling while dragging near the top or bottom of the screen -------------------------------

    private ScrollView scroller() {
        for (android.view.ViewParent p = getParent(); p != null; p = p.getParent()) if (p instanceof ScrollView) return (ScrollView) p;
        return null;
    }

    private void edgeScroll() {
        ScrollView sv = scroller();
        if (sv == null) return;
        Rect r = new Rect();
        int[] loc = new int[2];
        sv.getLocationOnScreen(loc);
        int edge = Ui.dp(getContext(), 90);
        float top = loc[1], bottom = loc[1] + sv.getHeight();
        int dir = rawY < top + edge ? -1 : rawY > bottom - edge ? 1 : 0;
        if (dir != scrollDir) {
            scrollDir = dir;
            removeCallbacks(autoScroll);
            if (dir != 0) post(autoScroll);
        }
    }

    private void scrollStep() {
        ScrollView sv = scroller();
        if (sv == null || dragged == null || scrollDir == 0) return;
        sv.scrollBy(0, scrollDir * Ui.dp(getContext(), 9));
        follow();
        postDelayed(autoScroll, 16);
    }
}
