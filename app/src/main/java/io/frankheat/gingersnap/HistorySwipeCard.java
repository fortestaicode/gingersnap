package io.frankheat.gingersnap;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.FrameLayout;
import androidx.core.content.ContextCompat;
import androidx.dynamicanimation.animation.*;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.motion.MotionUtils;

/** A non-destructive reveal gesture. The original card always stays in the history. */
@android.annotation.SuppressLint("ViewConstructor")
final class HistorySwipeCard extends FrameLayout {
    private final View card, action;
    private final SpringAnimation spring;
    private final int slop;
    private float downX, downY, origin;
    private boolean dragging, closeTap, blocked, armed, selectionMode;
    private Runnable send = () -> {};
    private OnLongClickListener longClick;

    HistorySwipeCard(Context context, View card) {
        super(context);
        this.card = card;
        card.setMinimumHeight(dp(48));
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClipChildren(true);
        int fill =
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorPrimaryContainer);
        var background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(
                card instanceof com.google.android.material.card.MaterialCardView material
                        ? material.getRadius()
                        : dp(16));
        setBackground(background);
        action =
                new View(context) {
                    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    final Drawable icon =
                            ContextCompat.getDrawable(context, R.drawable.ic_send).mutate();

                    {
                        paint.setTypeface(
                                AppFonts.load(context, new AppSettings(context).uiFont().resource));
                        paint.setTextSize(
                                android.util.TypedValue.applyDimension(
                                        android.util.TypedValue.COMPLEX_UNIT_SP,
                                        13,
                                        getResources().getDisplayMetrics()));
                        setContentDescription(context.getString(R.string.ui_send_to_repeater));
                        setTooltipText(getContentDescription());
                        setFocusable(true);
                        setOnClickListener(v -> send());
                    }

                    @Override
                    protected void onDraw(Canvas canvas) {
                        int ink =
                                MaterialColors.getColor(
                                        this,
                                        com.google.android.material.R.attr.colorOnPrimaryContainer);
                        icon.setTint(ink);
                        boolean label = getHeight() >= dp(72);
                        int y =
                                label
                                        ? (getHeight() - dp(24) - dp(8) - dp(18)) / 2
                                        : (getHeight() - dp(24)) / 2;
                        icon.setBounds(
                                (getWidth() - dp(24)) / 2,
                                y,
                                (getWidth() + dp(24)) / 2,
                                y + dp(24));
                        icon.draw(canvas);
                        if (label) {
                            paint.setColor(ink);
                            paint.setTextAlign(Paint.Align.CENTER);
                            canvas.drawText(
                                    context.getString(R.string.request_target_repeater),
                                    getWidth() / 2f,
                                    y + dp(24) + dp(8) - paint.ascent(),
                                    paint);
                        }
                    }

                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            android.view.accessibility.AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(info);
                        info.setClassName(android.widget.Button.class.getName());
                    }
                };
        addView(action, new LayoutParams(dp(144), -1));
        addView(card, new LayoutParams(-1, -2));
        // The visible card owns native sound/haptics. Forward only the action,
        // not another performClick/performLongClick with its own feedback.
        card.setOnClickListener(v -> callOnClick());
        card.setOnLongClickListener(v -> longClick != null && longClick.onLongClick(this));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        spring = new SpringAnimation(card, DynamicAnimation.TRANSLATION_X);
        spring.setSpring(
                MotionUtils.resolveThemeSpringForce(
                        context,
                        com.google.android.material.R.attr.motionSpringFastSpatial,
                        R.style.GingersnapSpringFastSpatial));
        spring.addUpdateListener((a, v, s) -> updateAction());
        reset();
        androidx.core.view.ViewCompat.addAccessibilityAction(
                card,
                context.getString(R.string.ui_send_to_repeater),
                (v, args) -> {
                    send();
                    return true;
                });
    }

    @Override
    public void setOnLongClickListener(OnLongClickListener listener) {
        longClick = listener;
        super.setOnLongClickListener(listener);
    }

    void selectionMode(boolean value) {
        selectionMode = value;
        if (value) reset();
    }

    void bind(Runnable send) {
        this.send = send;
        reset();
    }

    private float reveal() {
        return Math.min(dp(144), getWidth() * .45f);
    }

    private float threshold() {
        return Math.min(dp(240), getWidth() * .65f);
    }

    private void updateAction() {
        getBackground().setAlpha(card.getTranslationX() > 0.5f ? 255 : 0);
        boolean open = card.getTranslationX() > dp(8);
        action.setVisibility(open ? VISIBLE : INVISIBLE);
        action.setEnabled(open);
    }

    private void offset(float value) {
        card.setTranslationX(Math.max(0, Math.min(getWidth(), value)));
        updateAction();
    }

    private void settle(float value) {
        spring.cancel();
        if (!isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
            offset(value);
            return;
        }
        spring.setMinValue(0)
                .setMaxValue(Math.max(1, getWidth()))
                .setStartVelocity(0)
                .animateToFinalPosition(value);
    }

    void close() {
        settle(0);
    }

    private void reset() {
        if (spring != null) spring.cancel();
        offset(0);
        dragging = closeTap = blocked = armed = false;
    }

    private void send() {
        close();
        send.run();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (selectionMode) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            spring.cancel();
            downX = event.getX();
            downY = event.getY();
            origin = card.getTranslationX();
            dragging = blocked = armed = false;
            closeTap = origin > dp(8) && downX >= origin;
            return closeTap;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && !blocked) {
            float dx = event.getX() - downX, dy = event.getY() - downY;
            if (Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) {
                blocked = true;
                return false;
            }
            if (Math.abs(dx) > slop
                    && Math.abs(dx) > Math.abs(dy) * 1.5f
                    && (dx > 0 || origin > 0)) {
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                closeOthers();
                return true;
            }
        }
        return dragging;
    }

    private void closeOthers() {
        if (getParent() instanceof RecyclerView list)
            for (int i = 0; i < list.getChildCount(); i++)
                if (list.getChildAt(i) instanceof HistorySwipeCard other && other != this)
                    other.close();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int type = event.getActionMasked();
        float dx = event.getX() - downX;
        if (event.getPointerCount() > 1 || type == MotionEvent.ACTION_CANCEL) {
            settle(0);
            dragging = false;
            blocked = true;
            return true;
        }
        if (blocked) return true;
        if (type == MotionEvent.ACTION_MOVE) {
            if (!dragging
                    && Math.abs(dx) > slop
                    && Math.abs(dx) > Math.abs(event.getY() - downY) * 1.5f) {
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                closeOthers();
            }
            if (dragging) {
                offset(origin + dx);
                boolean ready = card.getTranslationX() >= threshold();
                if (ready && !armed)
                    performHapticFeedback(
                            android.os.Build.VERSION.SDK_INT >= 34
                                    ? HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                                    : HapticFeedbackConstants.CLOCK_TICK);
                armed = ready;
            }
            return true;
        }
        if (type == MotionEvent.ACTION_UP) {
            if (dragging && dx > 0 && card.getTranslationX() >= threshold()) send();
            else settle(dragging && card.getTranslationX() >= reveal() * .5f ? reveal() : 0);
            dragging = false;
            return true;
        }
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        reset();
        super.onDetachedFromWindow();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
