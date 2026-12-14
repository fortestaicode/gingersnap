package io.frankheat.gingersnap;

import android.content.Context;
import android.view.View;
import java.util.function.Consumer;

/** Shared Original/Modified choices. Viewing an original never replaces the outgoing draft. */
final class MessageVersionPicker {
    static String label(Context context, boolean response, boolean original) {
        return context.getString(
                response
                        ? (original
                                ? R.string.message_original_response
                                : R.string.message_modified_response)
                        : (original
                                ? R.string.message_original_request
                                : R.string.message_modified_request));
    }

    static void show(View anchor, boolean response, boolean original, Consumer<Boolean> selected) {
        var menu = new androidx.appcompat.widget.PopupMenu(anchor.getContext(), anchor);
        menu.getMenu()
                .add(0, 1, 0, label(anchor.getContext(), response, true))
                .setCheckable(true)
                .setChecked(original);
        menu.getMenu()
                .add(0, 2, 1, label(anchor.getContext(), response, false))
                .setCheckable(true)
                .setChecked(!original);
        menu.getMenu().setGroupCheckable(0, true, true);
        menu.setOnMenuItemClickListener(
                item -> {
                    selected.accept(item.getItemId() == 1);
                    return true;
                });
        menu.show();
    }
}
