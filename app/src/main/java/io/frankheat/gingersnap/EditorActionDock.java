package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import com.google.android.material.button.MaterialButton;
import java.util.function.*;

/** Floating actions reserve scroll space; very short windows use the existing reading toolbar. */
@android.annotation.SuppressLint("ViewConstructor")
final class EditorActionDock extends FrameLayout {
    private final LinearLayout actions;
    private final MaterialButton send;
    private final View options, auxiliary;
    private final LinearLayout secondary;
    private final MessagePaneLayout panels;
    private final IntSupplier findHeight;
    private final IntConsumer inset;
    private boolean collapseAuxiliary;

    void collapseAuxiliary() {
        collapseAuxiliary = true;
        refresh();
    }

    private boolean posted;
    private int lastLayout = -1, lastInset = -1, lastBottom = -1;

    EditorActionDock(
            Context context,
            MessagePaneLayout panels,
            MaterialButton send,
            View options,
            View auxiliary,
            IntSupplier findHeight,
            IntConsumer inset) {
        super(context);
        setId(R.id.repeater_editor_surface);
        this.panels = panels;
        this.send = send;
        this.options = options;
        this.auxiliary = auxiliary;
        this.findHeight = findHeight;
        this.inset = inset;
        addView(panels, new LayoutParams(-1, -1));
        actions = new LinearLayout(context);
        actions.setId(R.id.repeater_floating_actions);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setClipToPadding(false);
        actions.setClipChildren(false);
        if (send.getParent() instanceof ViewGroup parent) parent.removeView(send);
        if (options.getParent() instanceof ViewGroup parent) parent.removeView(options);
        send.setMinWidth(dp(96));
        send.setMinimumWidth(dp(96));
        secondary = new LinearLayout(context);
        secondary.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        secondary.setClipChildren(false);
        secondary.setClipToPadding(false);
        if (auxiliary != null) {
            if (auxiliary.getParent() instanceof ViewGroup parent) parent.removeView(auxiliary);
            var params = new LinearLayout.LayoutParams(-2, dp(48));
            params.setMarginEnd(dp(8));
            secondary.addView(auxiliary, params);
        }
        secondary.addView(options, new LinearLayout.LayoutParams(dp(48), dp(48)));
        actions.addView(secondary);
        actions.addView(send);
        addView(actions, new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END));
        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> refresh());
    }

    void primaryAvailable(boolean available) {
        int visibility = available ? VISIBLE : GONE;
        if (send.getVisibility() != visibility) {
            send.setVisibility(visibility);
            if (auxiliary != null) auxiliary.setVisibility(visibility);
            refresh();
        }
    }

    void ids(int surface, int actionsId) {
        setId(surface);
        actions.setId(actionsId);
    }

    void refresh() {
        if (posted) return;
        posted = true;
        post(
                () -> {
                    posted = false;
                    layoutActions();
                });
    }

    private void layoutActions() {
        if (getWidth() == 0 || getHeight() == 0) return;
        int find = findHeight.getAsInt(),
                available = getHeight() - panels.readingChromeHeight() - find;
        int mode = available < dp(160) ? 0 : available < dp(260) ? 1 : 2;
        boolean inline = mode == 0;
        if (collapseAuxiliary
                && auxiliary
                        instanceof
                        com.google.android.material.floatingactionbutton
                                        .ExtendedFloatingActionButton
                                button) {
            if (mode == 2) button.extend();
            else button.shrink();
        }
        if (mode != lastLayout) {
            lastLayout = mode;
            actions.setOrientation(mode == 2 ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            var optionParams = new LinearLayout.LayoutParams(-2, dp(48));
            var sendParams = new LinearLayout.LayoutParams(-2, dp(inline ? 48 : 56));
            if (mode == 2) optionParams.bottomMargin = dp(8);
            else optionParams.setMarginEnd(dp(8));
            secondary.setLayoutParams(optionParams);
            send.setLayoutParams(sendParams);
            if (inline) {
                actions.setPadding(dp(4), 0, 0, 0);
                panels.inlineActions(actions, true);
            } else {
                panels.inlineActions(actions, false);
                if (actions.getParent() instanceof ViewGroup parent) parent.removeView(actions);
                addView(actions, new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END));
                actions.setPadding(dp(8), dp(8), dp(8), dp(8));
            }
            EditorActions.floating(send, !inline);
            EditorActions.floating(options, !inline);
            if (auxiliary != null) EditorActions.floating(auxiliary, !inline);
        }
        if (!inline) {
            int bottom = dp(8) + find;
            if (bottom != lastBottom
                    || actions.getLayoutParams() instanceof FrameLayout.LayoutParams p
                            && p.getMarginEnd() != dp(8)) {
                lastBottom = bottom;
                var p = (FrameLayout.LayoutParams) actions.getLayoutParams();
                p.bottomMargin = bottom;
                p.leftMargin = dp(8);
                p.rightMargin = dp(8);
                p.setMarginStart(dp(8));
                p.setMarginEnd(dp(8));
                actions.setLayoutParams(p);
            }
        }
        int extra =
                inline ? 0 : Math.min(dp(mode == 2 ? 144 : 88), Math.max(0, available - dp(48)));
        if (extra != lastInset) {
            lastInset = extra;
            inset.accept(extra);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
