package io.frankheat.gingersnap;

import androidx.appcompat.app.AppCompatActivity;
import java.util.Map;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.Request;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** One detail window and one pending lookup per Activity, with project/lifecycle cancellation. */
final class ExchangeDetailsController {
    private final AppCompatActivity activity;
    private final Session session;
    private final Supplier<String> displayedProject;
    private final Supplier<Map<RequestSendMenu.Target, Consumer<Request>>> destinations;
    private final Consumer<String> error;
    private ExchangeDetailsDialog dialog;
    private boolean loading, disposed;
    private long generation;

    ExchangeDetailsController(
            AppCompatActivity activity,
            Session session,
            Supplier<String> displayedProject,
            Supplier<Map<RequestSendMenu.Target, Consumer<Request>>> destinations,
            Consumer<String> error) {
        this.activity = activity;
        this.session = session;
        this.displayedProject = displayedProject;
        this.destinations = destinations;
        this.error = error;
    }

    private boolean unavailable() {
        return disposed || activity.isFinishing() || activity.isDestroyed();
    }

    ExchangeDetailsDialog current() {
        return dialog;
    }

    void open(Exchange row) {
        if (unavailable() || loading || dialog != null) return;
        loading = true;
        long ticket = ++generation;
        String owner = session.projectId();
        session.exchange(owner, row.id())
                .whenComplete(
                        (full, failure) ->
                                activity.runOnUiThread(
                                        () -> {
                                            // An obsolete completion must not clear the loading
                                            // state of a newer lookup.
                                            if (ticket != generation || unavailable()) return;
                                            loading = false;
                                            if (!owner.equals(session.projectId())
                                                    || !owner.equals(displayedProject.get()))
                                                return;
                                            if (failure != null) {
                                                Throwable cause = failure;
                                                while (cause.getCause() != null)
                                                    cause = cause.getCause();
                                                error.accept(
                                                        cause.getMessage() == null
                                                                ? "Project operation failed"
                                                                : cause.getMessage());
                                            } else show(full);
                                        }));
    }

    void show(Exchange exchange) {
        if (unavailable() || dialog != null) return;
        // Sitemap/Intruder may provide a complete exchange while a History lookup is pending.
        generation++;
        loading = false;
        ExchangeDetailsDialog opened =
                new ExchangeDetailsDialog(activity, exchange, destinations.get());
        dialog = opened;
        opened.onClosed(
                () -> {
                    if (dialog == opened) dialog = null;
                });
        opened.show();
    }

    void projectChanged() {
        generation++;
        loading = false;
        ExchangeDetailsDialog previous = dialog;
        dialog = null;
        if (previous != null) previous.dismiss();
    }

    void dispose() {
        disposed = true;
        projectChanged();
    }
}
