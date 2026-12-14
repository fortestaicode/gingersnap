package io.frankheat.gingersnap;

/** Bounded inactivity settings. Zero never means an unbounded network operation. */
record NetworkTimeouts(int connect, int read) {
    static final NetworkTimeouts DEFAULT = new NetworkTimeouts(20, 30);
    static volatile NetworkTimeouts proxy = DEFAULT, tools = DEFAULT;

    NetworkTimeouts {
        if (connect < 5 || connect > 120 || read < 5 || read > 300)
            throw new IllegalArgumentException("Connection: 5–120 seconds. Read: 5–300 seconds.");
    }

    static NetworkTimeouts current(boolean tool) {
        return tool ? tools : proxy;
    }
}
