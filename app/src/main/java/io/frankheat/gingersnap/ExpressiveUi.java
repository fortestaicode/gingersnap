package io.frankheat.gingersnap;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.motion.MotionUtils;

/** Shared Expressive foundations for surfaces outside the native Material components. */
final class ExpressiveUi {
    private ExpressiveUi() {}

    static GradientDrawable rowSurface(View view, int color) {
        var shape = new GradientDrawable();
        shape.setCornerRadius(12 * view.getResources().getDisplayMetrics().density);
        shape.setColor(color);
        return shape;
    }

    static RippleDrawable rowRipple(View view) {
        return rowRipple(view, Color.TRANSPARENT);
    }

    static RippleDrawable rowRipple(View view, int color) {
        var highlight =
                ColorStateList.valueOf(
                        MaterialColors.getColor(
                                view, androidx.appcompat.R.attr.colorControlHighlight));
        // Transparent rows need an opaque mask to bound the ripple without adding a fill.
        if (color == Color.TRANSPARENT)
            return new RippleDrawable(highlight, null, rowSurface(view, Color.WHITE));
        return new RippleDrawable(highlight, rowSurface(view, color), null);
    }

    // Theme tokens carry the official Expressive stiffness and damping values.
    // Keep one pair per surface so rapid navigation cancels, rather than stacks, motion.
    static void enter(View view, boolean forward) {
        Motion motion = (Motion) view.getTag(R.id.expressive_motion);
        if (motion == null) {
            motion = new Motion(view);
            view.setTag(R.id.expressive_motion, motion);
        }
        motion.enter(forward);
    }

    private static final class Motion implements View.OnAttachStateChangeListener {
        final View view;
        final SpringAnimation spatial, effects;

        Motion(View view) {
            this.view = view;
            spatial = new SpringAnimation(view, DynamicAnimation.TRANSLATION_Y);
            spatial.setSpring(
                    MotionUtils.resolveThemeSpringForce(
                            view.getContext(),
                            com.google.android.material.R.attr.motionSpringSlowSpatial,
                            R.style.GingersnapSpringSlowSpatial));
            effects = new SpringAnimation(view, DynamicAnimation.ALPHA);
            effects.setSpring(
                    MotionUtils.resolveThemeSpringForce(
                            view.getContext(),
                            com.google.android.material.R.attr.motionSpringSlowEffects,
                            R.style.GingersnapSpringSlowEffects));
            effects.setMinValue(0).setMaxValue(1);
            view.addOnAttachStateChangeListener(this);
        }

        void enter(boolean forward) {
            spatial.cancel();
            effects.cancel();
            // Honor the system's Remove animations / animator scale preference.
            if (!view.isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
                reset();
                return;
            }
            view.setTranslationY(
                    (forward ? 24 : -16) * view.getResources().getDisplayMetrics().density);
            view.setAlpha(0);
            spatial.setStartVelocity(0).animateToFinalPosition(0);
            effects.setStartVelocity(0).animateToFinalPosition(1);
        }

        void reset() {
            view.setTranslationY(0);
            view.setAlpha(1);
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            spatial.cancel();
            effects.cancel();
            reset();
        }

        @Override
        public void onViewAttachedToWindow(View v) {}
    }

    /** A contained selector: color identifies selection without competing with message content. */
    static void selector(com.google.android.material.tabs.TabLayout tabs) {
        selector(tabs, true);
    }

    static void selector(com.google.android.material.tabs.TabLayout tabs, boolean prominent) {
        selector(tabs, prominent, 16);
    }

    static void selector(
            com.google.android.material.tabs.TabLayout tabs,
            boolean prominent,
            int horizontalPaddingDp) {
        int primary =
                MaterialColors.getColor(
                        tabs,
                        prominent
                                ? androidx.appcompat.R.attr.colorPrimary
                                : com.google.android.material.R.attr.colorPrimaryContainer);
        int on =
                MaterialColors.getColor(
                        tabs,
                        prominent
                                ? com.google.android.material.R.attr.colorOnPrimary
                                : com.google.android.material.R.attr.colorOnPrimaryContainer);
        int idle =
                MaterialColors.getColor(
                        tabs, com.google.android.material.R.attr.colorOnSurfaceVariant);
        int surface =
                MaterialColors.getColor(
                        tabs, com.google.android.material.R.attr.colorSurfaceContainerHigh);
        float density = tabs.getResources().getDisplayMetrics().density;
        android.graphics.drawable.GradientDrawable track =
                new android.graphics.drawable.GradientDrawable();
        track.setColor(surface);
        track.setCornerRadius(28 * density);
        tabs.setBackground(track);
        // Scrolled tabs can extend beyond the track. Keep their pressed/hover layers
        // inside its rounded outline and avoid a second edge effect over that feedback.
        tabs.setClipToOutline(true);
        tabs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        android.graphics.drawable.GradientDrawable indicator =
                new android.graphics.drawable.GradientDrawable();
        indicator.setColor(primary);
        indicator.setCornerRadius(1000 * density);
        tabs.setSelectedTabIndicator(
                new android.graphics.drawable.InsetDrawable(indicator, Math.round(2 * density)));
        tabs.setSelectedTabIndicatorColor(primary);
        tabs.setTabIndicatorFullWidth(true);
        tabs.setSelectedTabIndicatorGravity(
                com.google.android.material.tabs.TabLayout.INDICATOR_GRAVITY_STRETCH);
        // Use a pill-shaped pressed/focus layer instead of the default rectangular ripple.
        tabs.setTabTextColors(idle, on);
        tabs.setTabRippleColor(null);
        tabs.setPadding(0, 0, 0, 0);
        tabs.setTabIndicatorAnimationMode(
                com.google.android.material.tabs.TabLayout.INDICATOR_ANIMATION_MODE_LINEAR);
        tabs.getViewTreeObserver()
                .addOnPreDrawListener(
                        new android.view.ViewTreeObserver.OnPreDrawListener() {
                            public boolean onPreDraw() {
                                if (tabs.getWidth() == 0 || !tabs.isShown()) return true;
                                int mode = tabs.getTabMode(), gravity = tabs.getTabGravity();
                                fitSelector(tabs, horizontalPaddingDp);
                                if (mode != tabs.getTabMode() || gravity != tabs.getTabGravity())
                                    return false;
                                int selected = tabs.getSelectedTabPosition();
                                if (selected >= 0) tabs.setScrollPosition(selected, 0, true);
                                tabs.jumpDrawablesToCurrentState();
                                tabs.getViewTreeObserver().removeOnPreDrawListener(this);
                                return true;
                            }
                        });
        tabs.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (r - l != or - ol) {
                        fitSelector(tabs, horizontalPaddingDp);
                        int selected = tabs.getSelectedTabPosition();
                        if (selected >= 0) tabs.setScrollPosition(selected, 0, true);
                        tabs.jumpDrawablesToCurrentState();
                    }
                });
    }

    /** TabLayout's built-in label shrinks on a wrapped first measurement and can retain that
     * size after switching modes. A single-line custom label keeps the UI typography stable. */
    static void selectorLabel(
            com.google.android.material.tabs.TabLayout tabs,
            com.google.android.material.tabs.TabLayout.Tab tab) {
        var label = new com.google.android.material.textview.MaterialTextView(tabs.getContext());
        label.setTextAppearance(R.style.TextAppearance_Gingersnap_LabelLarge);
        label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
        label.setSingleLine(true);
        label.setGravity(android.view.Gravity.CENTER);
        label.setTextColor(tabs.getTabTextColors());
        label.setText(tab.getText());
        tab.setCustomView(label);
    }

    /** Preserve whole labels at large font sizes; scroll only when equal tabs cannot fit. */
    static void fitSelector(com.google.android.material.tabs.TabLayout tabs) {
        fitSelector(tabs, 16);
    }

    private static void fitSelector(
            com.google.android.material.tabs.TabLayout tabs, int horizontalPaddingDp) {
        if (tabs.getWidth() == 0 || tabs.getTabCount() == 0) return;
        var paint = new android.text.TextPaint();
        paint.setTypeface(
                AppFonts.load(
                        tabs.getContext(), new AppSettings(tabs.getContext()).uiFont().resource));
        paint.setTextSize(
                android.util.TypedValue.applyDimension(
                        android.util.TypedValue.COMPLEX_UNIT_SP,
                        14,
                        tabs.getResources().getDisplayMetrics()));
        float widest = 0;
        for (int i = 0; i < tabs.getTabCount(); i++) {
            var tab = tabs.getTabAt(i);
            var label = tab.getCustomView();
            android.text.TextPaint labelPaint =
                    label instanceof android.widget.TextView text ? text.getPaint() : paint;
            widest = Math.max(widest, labelPaint.measureText(String.valueOf(tab.getText())));
        }
        int mode =
                (widest + 2 * horizontalPaddingDp * tabs.getResources().getDisplayMetrics().density)
                                        * tabs.getTabCount()
                                > tabs.getWidth()
                        ? com.google.android.material.tabs.TabLayout.MODE_SCROLLABLE
                        : com.google.android.material.tabs.TabLayout.MODE_FIXED;
        if (tabs.getTabMode() != mode) tabs.setTabMode(mode);
        int gravity =
                mode == com.google.android.material.tabs.TabLayout.MODE_FIXED
                        ? com.google.android.material.tabs.TabLayout.GRAVITY_FILL
                        : com.google.android.material.tabs.TabLayout.GRAVITY_START;
        if (tabs.getTabGravity() != gravity) tabs.setTabGravity(gravity);
    }

    static void secondaryAction(
            com.google.android.material.button.MaterialButton button, int fillRole, int inkRole) {
        int ink = MaterialColors.getColor(button, inkRole);
        int fill = MaterialColors.getColor(button, fillRole);
        int disabled =
                MaterialColors.getColor(button, com.google.android.material.R.attr.colorOnSurface);
        int[][] states = {new int[] {android.R.attr.state_enabled}, new int[] {}};
        button.setBackgroundTintList(
                new ColorStateList(
                        states,
                        new int[] {
                            fill, androidx.core.graphics.ColorUtils.setAlphaComponent(disabled, 31)
                        }));
        ColorStateList foreground =
                new ColorStateList(
                        states,
                        new int[] {
                            ink, androidx.core.graphics.ColorUtils.setAlphaComponent(disabled, 97)
                        });
        button.setTextColor(foreground);
        button.setIconTint(foreground);
    }

    /** Selected work items are filled squares; inactive ones are quiet rounded containers. */
    static void workItem(
            com.google.android.material.button.MaterialButton button, boolean selected) {
        int fill =
                MaterialColors.getColor(
                        button,
                        selected
                                ? com.google.android.material.R.attr.colorSecondaryContainer
                                : com.google.android.material.R.attr.colorSurfaceContainerHigh);
        int ink =
                MaterialColors.getColor(
                        button,
                        selected
                                ? com.google.android.material.R.attr.colorOnSecondaryContainer
                                : com.google.android.material.R.attr.colorOnSurfaceVariant);
        button.setSelected(selected);
        button.setTextAppearance(R.style.TextAppearance_Gingersnap_LabelLarge_Emphasized);
        button.setBackgroundTintList(ColorStateList.valueOf(fill));
        button.setTextColor(ink);
        button.setIconTint(ColorStateList.valueOf(ink));
        button.setCornerRadius(
                Math.round(
                        (selected ? 14 : 24) * button.getResources().getDisplayMetrics().density));
        button.setInsetTop(0);
        button.setInsetBottom(0);
    }
}
