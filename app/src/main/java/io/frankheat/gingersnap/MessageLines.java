package io.frankheat.gingersnap;

import java.util.Arrays;

/** Offsets of logical lines in displayed text, independent of screen width and soft wrapping. */
final class MessageLines {
    private int[] starts = new int[] {0};
    private int length;

    void update(CharSequence text) {
        int[] offsets = new int[16];
        int count = 1;
        offsets[0] = 0;
        length = text.length();
        for (int i = 0; i < length; i++)
            if (text.charAt(i) == '\n') {
                if (count == offsets.length) offsets = Arrays.copyOf(offsets, count * 2);
                offsets[count++] = i + 1;
            }
        starts = Arrays.copyOf(offsets, count);
    }

    int count() {
        return starts.length;
    }

    int length() {
        return length;
    }

    /** Zero for a continuation created by wrapping, otherwise the one-based logical line. */
    int numberAtStart(int offset) {
        int index = Arrays.binarySearch(starts, offset);
        return index < 0 ? 0 : index + 1;
    }
}
