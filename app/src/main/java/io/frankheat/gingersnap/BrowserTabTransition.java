package io.frankheat.gingersnap;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import androidx.dynamicanimation.animation.*;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.motion.MotionUtils;
import com.google.android.material.textview.MaterialTextView;

/** Moves the live viewport with the finger; the adjacent preview never loads a page. */
final class BrowserTabTransition implements BrowserAddressGestures.Listener {
    private final FrameLayout viewport;
    private final View page;
    private final BrowserTabs tabs;
    private View incoming;
    private BrowserTabs.Tab source, target;
    private int direction;
    private float offset;
    private SpringAnimation spring;

    BrowserTabTransition(FrameLayout viewport, View page, BrowserTabs tabs) {
        this.viewport = viewport;
        this.page = page;
        this.tabs = tabs;
        viewport.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    public void onViewAttachedToWindow(View view) {}

                    public void onViewDetachedFromWindow(View view) {
                        cancel();
                    }
                });
    }

    public boolean settling() {
        return spring != null;
    }

    public void drag(float distance) {
        if (settling() || viewport.getWidth() == 0) return;
        if (source == null) source = tabs.active();
        if (source == null) return;
        if (source != tabs.active()) {
            cancel();
            return;
        }
        int nextDirection = distance < 0 ? -1 : 1;
        if (nextDirection != direction) {
            direction = nextDirection;
            if (incoming != null) {
                viewport.removeView(incoming);
                incoming = null;
            }
            var all = tabs.tabs();
            int index = all.indexOf(source) - direction;
            target = index >= 0 && index < all.size() ? all.get(index) : null;
            if (target != null) {
                incoming = preview(target);
                incoming.setImportantForAccessibility(
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                viewport.addView(incoming, new FrameLayout.LayoutParams(-1, -1));
            }
        }
        float density = viewport.getResources().getDisplayMetrics().density;
        move(
                target == null
                        ? Math.copySign(Math.min(32 * density, Math.abs(distance) * .18f), distance)
                        : Math.copySign(
                                Math.min(viewport.getWidth(), Math.abs(distance)), distance));
    }

    public void release(boolean commit) {
        if (source == null || settling()) return;
        boolean accepted = commit && target != null && tabs.active() == source;
        float end = accepted ? direction * viewport.getWidth() : 0;
        if (!ValueAnimator.areAnimatorsEnabled() || Math.abs(offset - end) < .5f) {
            complete(accepted);
            return;
        }
        SpringAnimation animation = new SpringAnimation(new FloatValueHolder(offset));
        spring = animation;
        animation.setSpring(
                MotionUtils.resolveThemeSpringForce(
                        viewport.getContext(),
                        com.google.android.material.R.attr.motionSpringSlowSpatial,
                        R.style.GingersnapSpringSlowSpatial));
        animation.setMinimumVisibleChange(.5f);
        animation.addUpdateListener((a, value, velocity) -> move(value));
        animation.addEndListener(
                (a, canceled, value, velocity) -> {
                    if (spring == animation) {
                        spring = null;
                        if (!canceled) complete(accepted);
                    }
                });
        animation.animateToFinalPosition(end);
    }

    private void move(float value) {
        offset = value;
        page.setTranslationX(value);
        if (incoming != null) incoming.setTranslationX(value - direction * viewport.getWidth());
    }

    private void complete(boolean commit) {
        BrowserTabs.Tab destination = target;
        boolean valid =
                commit
                        && tabs.active() == source
                        && destination != null
                        && tabs.find(destination.id) == destination;
        cancel();
        if (valid) {
            tabs.select(destination.id);
            viewport.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    void sync() {
        if (source != null && tabs.active() != source) cancel();
    }

    void cancel() {
        SpringAnimation old = spring;
        spring = null;
        if (old != null) old.cancel();
        page.setTranslationX(0);
        offset = 0;
        direction = 0;
        source = null;
        target = null;
        if (incoming != null) {
            viewport.removeView(incoming);
            incoming = null;
        }
    }

    private View preview(BrowserTabs.Tab tab) {
        int surface =
                MaterialColors.getColor(viewport, com.google.android.material.R.attr.colorSurface);
        if (tab.preview != null) {
            Bitmap bitmap = tab.preview;
            View image =
                    new View(viewport.getContext()) {
                        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

                        @Override
                        protected void onDraw(Canvas canvas) {
                            super.onDraw(canvas);
                            float scale = getWidth() / (float) bitmap.getWidth();
                            canvas.save();
                            canvas.scale(scale, scale);
                            canvas.drawBitmap(bitmap, 0, 0, paint);
                            canvas.restore();
                        }
                    };
            image.setBackgroundColor(surface);
            return image;
        }
        LinearLayout placeholder = new LinearLayout(viewport.getContext());
        placeholder.setOrientation(LinearLayout.VERTICAL);
        placeholder.setGravity(Gravity.CENTER);
        int padding = Math.round(32 * viewport.getResources().getDisplayMetrics().density);
        placeholder.setPadding(padding, padding, padding, padding);
        placeholder.setBackgroundColor(surface);
        MaterialTextView title = new MaterialTextView(viewport.getContext());
        title.setText(
                tab.title.isBlank()
                        ? (tab.hasPage
                                ? tab.url
                                : viewport.getContext().getString(R.string.tabs_new))
                        : tab.title);
        title.setTextSize(24);
        title.setMaxLines(3);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER);
        title.setTextColor(
                MaterialColors.getColor(
                        viewport, com.google.android.material.R.attr.colorOnSurface));
        placeholder.addView(title);
        return placeholder;
    }
}
