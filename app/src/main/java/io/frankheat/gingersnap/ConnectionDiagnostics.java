package io.frankheat.gingersnap;

import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** Presentation only: never erase transport diagnostics or infer a navigation cancellation. */
final class ConnectionDiagnostics {
    private static final String CAPTURED_DISCONNECT =
            "Response captured; browser connection closed before delivery finished: ";

    static boolean detailsOnly(Exchange exchange) {
        return exchange.source().equals("Browser")
                && exchange.state().equals("Client disconnected")
                && exchange.response() != null
                && exchange.response().content().omission().isEmpty()
                && exchange.error().startsWith(CAPTURED_DISCONNECT)
                && exchange.error().length() > CAPTURED_DISCONNECT.length()
                && exchange.error().indexOf('\n') < 0
                && exchange.error().indexOf('\r') < 0;
    }

    static String text(Exchange exchange) {
        return detailsOnly(exchange)
                ? "Response capture: Complete\nDelivery to browser: Interrupted — browser disconnected\n\nTechnical details\n"
                        + exchange.error()
                : exchange.error();
    }

    private ConnectionDiagnostics() {}
}
