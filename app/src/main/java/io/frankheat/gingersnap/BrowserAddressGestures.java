package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.FrameLayout;
import java.util.function.BooleanSupplier;

/** Keeps address taps separate from horizontal tab switching and downward tab overview gestures. */
final class BrowserAddressGestures extends FrameLayout {
    interface Listener {
        void drag(float distance);

        void release(boolean commit);

        boolean settling();
    }

    private final BooleanSupplier editing;
    private final Listener listener;
    private final Runnable openTabs;
    private final int slop;
    private MotionEvent down;
    private boolean horizontal, downward, blocked;
    private final Runnable longPress = () -> delegate(null);

    BrowserAddressGestures(
            Context context, BooleanSupplier editing, Listener listener, Runnable openTabs) {
        super(context);
        this.editing = editing;
        this.listener = listener;
        this.openTabs = openTabs;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            clear();
            blocked = listener.settling();
            if (blocked) return true;
            if (editing.getAsBoolean()) return super.dispatchTouchEvent(event);
            down = MotionEvent.obtain(event);
            horizontal = false;
            postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
            return true;
        }
        if (blocked) return true;
        if (down == null) return super.dispatchTouchEvent(event);
        float dx = event.getX() - down.getX(), dy = event.getY() - down.getY();
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (horizontal || downward) {
                if (horizontal) listener.release(false);
                clear();
                blocked = true;
            } else delegate(event);
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (!horizontal && !downward) {
                if (dy > slop && dy > 1.5f * Math.abs(dx)) downward = true;
                else if (Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) {
                    delegate(event);
                    return true;
                } else if (Math.abs(dx) > slop && Math.abs(dx) > 1.5f * Math.abs(dy))
                    horizontal = true;
                if (horizontal || downward) {
                    removeCallbacks(longPress);
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            }
            if (horizontal) listener.drag(dx);
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            if (horizontal) {
                boolean swipe =
                        Math.abs(dx) >= 48 * getResources().getDisplayMetrics().density
                                && Math.abs(dx) > 1.5f * Math.abs(dy);
                listener.drag(dx);
                clear();
                listener.release(swipe);
            } else if (downward) {
                boolean open =
                        dy >= 48 * getResources().getDisplayMetrics().density
                                && dy > 1.5f * Math.abs(dx);
                clear();
                if (open) openTabs.run();
            } else delegate(event);
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            if (horizontal) listener.release(false);
            clear();
            return true;
        }
        return true;
    }

    private void delegate(MotionEvent event) {
        if (down == null) return;
        MotionEvent first = down;
        down = null;
        removeCallbacks(longPress);
        try {
            super.dispatchTouchEvent(first);
            if (event != null) super.dispatchTouchEvent(event);
        } finally {
            first.recycle();
        }
    }

    private void clear() {
        removeCallbacks(longPress);
        if (down != null) {
            down.recycle();
            down = null;
        }
        horizontal = false;
        downward = false;
    }

    @Override
    protected void onDetachedFromWindow() {
        if (horizontal) listener.release(false);
        clear();
        super.onDetachedFromWindow();
    }
}
