package io.frankheat.gingersnap;

import android.view.View;
import androidx.appcompat.widget.PopupMenu;
import com.google.android.material.color.MaterialColors;
import java.util.Map;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.HttpCodec.Request;

/** Shared destination picker; a destination becomes usable when its handler is registered. */
final class RequestSendMenu {
    enum Target {
        REPEATER(R.id.request_send_repeater, R.string.request_target_repeater, R.drawable.ic_send),
        INTRUDER(
                R.id.request_send_intruder, R.string.request_target_intruder, R.drawable.ic_target);
        final int id, title, icon;

        Target(int id, int title, int icon) {
            this.id = id;
            this.title = title;
            this.icon = icon;
        }
    }

    private RequestSendMenu() {}

    static void add(
            android.view.Menu menu,
            Request request,
            Map<Target, Consumer<Request>> handlers,
            Runnable beforeSend,
            Target primary,
            android.content.Context context) {
        for (Target target : Target.values())
            if (target != primary) {
                boolean enabled = handlers.containsKey(target);
                String title = context.getString(target.title);
                menu.add(
                                1,
                                target.id,
                                10 + target.ordinal(),
                                enabled
                                        ? title
                                        : context.getString(
                                                R.string.request_target_coming_soon, title))
                        .setEnabled(enabled)
                        .setOnMenuItemClickListener(
                                item -> {
                                    var handler = handlers.get(target);
                                    if (handler == null) return false;
                                    beforeSend.run();
                                    handler.accept(request);
                                    return true;
                                });
            }
    }

    static void show(
            View anchor,
            Request request,
            Map<Target, Consumer<Request>> handlers,
            Runnable beforeSend,
            Target primary) {
        var context = anchor.getContext();
        PopupMenu menu = EditorMenu.popup(anchor);
        menu.setForceShowIcon(true);
        for (Target target : Target.values()) {
            if (target == primary) continue;
            boolean enabled = handlers.containsKey(target);
            String title = context.getString(target.title);
            var item =
                    menu.getMenu()
                            .add(
                                    0,
                                    target.id,
                                    target.ordinal(),
                                    enabled
                                            ? title
                                            : context.getString(
                                                    R.string.request_target_coming_soon, title));
            item.setEnabled(enabled);
            item.setIcon(target.icon);
            var icon = item.getIcon().mutate();
            icon.setTint(
                    MaterialColors.getColor(
                            context,
                            com.google.android.material.R.attr.colorOnSurface,
                            "Material theme required"));
            if (!enabled) icon.setAlpha(97);
        }
        menu.setOnMenuItemClickListener(
                item -> {
                    for (Target target : Target.values())
                        if (target.id == item.getItemId()) {
                            var handler = handlers.get(target);
                            if (handler == null) return false;
                            beforeSend.run();
                            handler.accept(request);
                            return true;
                        }
                    return false;
                });
        menu.show();
    }
}
