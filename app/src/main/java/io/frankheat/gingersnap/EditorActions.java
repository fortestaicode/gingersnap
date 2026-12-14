package io.frankheat.gingersnap;

import android.content.Context;
import androidx.appcompat.view.ContextThemeWrapper;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.floatingactionbutton.FloatingActionButton;

/** Official Expressive FAB styles shared by HTTP reading and editing workspaces. */
final class EditorActions {
    private EditorActions() {}

    /** A single elevation policy for every floating editor action, independent of its widget class. */
    static void floating(android.view.View view, boolean floating) {
        view.setStateListAnimator(null);
        view.setTranslationZ(0);
        view.setElevation(0);
        if (floating) {
            view.setStateListAnimator(
                    android.animation.AnimatorInflater.loadStateListAnimator(
                            view.getContext(), R.animator.editor_action_elevation));
            view.jumpDrawablesToCurrentState();
        }
    }

    static ExtendedFloatingActionButton primary(
            Context context, int id, int label, int icon, Runnable action) {
        var view =
                new ExtendedFloatingActionButton(
                        new ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_EditorAction),
                        null,
                        com.google.android.material.R.attr.extendedFloatingActionButtonSmallStyle);
        int[][] states = {new int[] {-android.R.attr.state_enabled}, new int[] {}};
        int onSurface =
                com.google.android.material.color.MaterialColors.getColor(
                        view, com.google.android.material.R.attr.colorOnSurface);
        var foreground =
                new android.content.res.ColorStateList(
                        states,
                        new int[] {
                            androidx.core.graphics.ColorUtils.setAlphaComponent(onSurface, 97),
                            com.google.android.material.color.MaterialColors.getColor(
                                    view, com.google.android.material.R.attr.colorOnPrimary)
                        });
        view.setBackgroundTintList(
                new android.content.res.ColorStateList(
                        states,
                        new int[] {
                            com.google.android.material.color.MaterialColors.getColor(
                                    view,
                                    com.google.android.material.R.attr
                                            .colorSurfaceContainerHighest),
                            com.google.android.material.color.MaterialColors.getColor(
                                    view, androidx.appcompat.R.attr.colorPrimary)
                        }));
        view.setTextColor(foreground);
        view.setIconTint(foreground);
        view.setId(id);
        view.setText(label);
        view.setAllCaps(false);
        view.setIconResource(icon);
        view.setSingleLine(true);
        view.setContentDescription(context.getString(label));
        view.setOnClickListener(v -> action.run());
        floating(view, true);
        return view;
    }

    static ExtendedFloatingActionButton secondary(
            Context context, int id, int label, int icon, Runnable action) {
        var view = primary(context, id, label, icon, action);
        ExpressiveUi.secondaryAction(
                view,
                com.google.android.material.R.attr.colorSurfaceContainerHighest,
                com.google.android.material.R.attr.colorOnSurface);
        view.setShapeAppearanceModel(
                view.getShapeAppearanceModel().toBuilder()
                        .setAllCornerSizes(
                                new com.google.android.material.shape.RelativeCornerSize(.5f))
                        .build());
        return view;
    }

    static FloatingActionButton options(Context context, int id, int label, Runnable action) {
        var view =
                new FloatingActionButton(
                        new ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_EditorOptions));
        view.setId(id);
        view.setImageResource(R.drawable.ic_more);
        view.setCustomSize(Math.round(48 * context.getResources().getDisplayMetrics().density));
        view.setContentDescription(context.getString(label));
        view.setTooltipText(context.getString(label));
        view.setOnClickListener(v -> action.run());
        floating(view, true);
        return view;
    }
}
