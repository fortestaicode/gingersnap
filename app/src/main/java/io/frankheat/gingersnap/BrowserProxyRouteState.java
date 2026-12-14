package io.frankheat.gingersnap;

/** UI-thread route state. A platform acknowledgement is valid only for the latest settings. */
final class BrowserProxyRouteState {
    record Configuration(long version, int port, boolean enabled) {}

    record Status(boolean ready, boolean enabled, int port) {}

    private long version;
    private int requestedPort = -1, appliedPort = -1;
    private boolean requestedEnabled, appliedEnabled, ready, disposed;

    Configuration begin(int port, boolean enabled) {
        if (disposed) throw new IllegalStateException("Browser route has been disposed");
        requestedPort = port;
        requestedEnabled = enabled;
        ready = false;
        return new Configuration(++version, port, enabled);
    }

    boolean requested(int port, boolean enabled) {
        return !disposed && requestedPort == port && requestedEnabled == enabled;
    }

    boolean complete(Configuration configuration, int desiredPort, boolean desiredEnabled) {
        if (disposed
                || configuration.version() != version
                || !requested(configuration.port(), configuration.enabled())) return false;
        if (configuration.port() != desiredPort || configuration.enabled() != desiredEnabled) {
            // This callback was consumed. If the desired settings return to this same route,
            // it needs a new platform acknowledgement.
            requestedPort = -1;
            ready = false;
            return false;
        }
        appliedEnabled = configuration.enabled();
        appliedPort = appliedEnabled ? configuration.port() : 0;
        ready = true;
        return true;
    }

    Status status() {
        return new Status(ready, appliedEnabled, appliedPort);
    }

    void dispose() {
        disposed = true;
        ready = false;
        version++;
    }
}
