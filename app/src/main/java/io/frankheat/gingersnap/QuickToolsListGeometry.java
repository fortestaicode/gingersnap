package io.frankheat.gingersnap;

/** Window-bounded layout shared by painting and held-pointer hit testing. */
final class QuickToolsListGeometry {
    final float left, top, width, height, row, padding;
    final int count;
    private float scroll;

    QuickToolsListGeometry(
            float windowWidth,
            float visibleTop,
            float visibleBottom,
            float anchorX,
            float anchorY,
            boolean rail,
            int count,
            float density,
            float desiredRow) {
        this.count = count;
        padding = 8 * density;
        width = Math.max(0, Math.min(248 * density, windowWidth - 24 * density));
        row = count == 0 ? 0 : Math.max(44 * density, desiredRow);
        height =
                Math.max(
                        0,
                        Math.min(
                                count * row + 2 * padding,
                                visibleBottom - visibleTop - 24 * density));
        left =
                Math.max(
                        12 * density,
                        Math.min(
                                windowWidth - width - 12 * density,
                                rail ? anchorX + 44 * density : anchorX - width / 2));
        float preferredTop = rail ? anchorY - height / 2 : anchorY - 48 * density - height;
        top =
                Math.max(
                        visibleTop + 12 * density,
                        Math.min(visibleBottom - height - 12 * density, preferredTop));
    }

    float centerX() {
        return left + width / 2;
    }

    float centerY(int index) {
        return top + padding + row * (index + .5f) - scroll;
    }

    int pick(float x, float y, float horizontalTolerance) {
        if (count == 0
                || row <= 0
                || x < left - horizontalTolerance
                || x > left + width + horizontalTolerance
                || y < top + padding
                || y >= top + height - padding) return -1;
        int index = (int) ((y - top - padding + scroll) / row);
        return index >= 0 && index < count ? index : -1;
    }

    float maxScroll() {
        return Math.max(0, count * row + 2 * padding - height);
    }

    float scrollOffset() {
        return scroll;
    }

    boolean scrollBy(float delta) {
        float next = Math.max(0, Math.min(maxScroll(), scroll + delta));
        if (next == scroll) return false;
        scroll = next;
        return true;
    }

    boolean retains(int index, float x, float y, float margin) {
        return index >= 0 && Math.abs(y - centerY(index)) < row / 2 + margin;
    }
}
