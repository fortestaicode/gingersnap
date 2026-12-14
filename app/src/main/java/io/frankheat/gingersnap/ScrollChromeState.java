package io.frankheat.gingersnap;

/** Pixel travel maps to a bounded, shared fraction for differently sized navigation bars. */
final class ScrollChromeState {
    private float hidden;

    float hidden() {
        return hidden;
    }

    void hidden(float value) {
        if (Float.isFinite(value)) hidden = Math.max(0, Math.min(1, value));
    }

    void scroll(float pixels, float travel) {
        if (Float.isFinite(pixels) && Float.isFinite(travel) && travel > 0)
            hidden(hidden + pixels / travel);
    }
}
