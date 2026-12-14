package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

/** Locks eligibility at touch-down: reaching the top mid-scroll must not reload. */
final class BrowserRefreshLayout extends SwipeRefreshLayout {
    private float x, y;
    private boolean blocked;
    private final int slop;

    BrowserRefreshLayout(Context context) {
        super(context);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                x = event.getX();
                y = event.getY();
                blocked = canChildScrollUp();
            }
            case MotionEvent.ACTION_POINTER_DOWN -> blocked = true;
            case MotionEvent.ACTION_MOVE -> {
                float dx = Math.abs(event.getX() - x), dy = Math.abs(event.getY() - y);
                if (dx > slop && dx > dy || event.getY() < y - slop) blocked = true;
            }
        }
        return !blocked && super.onInterceptTouchEvent(event);
    }
}
