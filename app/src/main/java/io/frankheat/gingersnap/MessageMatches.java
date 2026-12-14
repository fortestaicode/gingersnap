package io.frankheat.gingersnap;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.IntConsumer;

/** Literal, case-insensitive matches with sparse checkpoints instead of an offset per occurrence. */
final class MessageMatches {
    private static final int STEP = 128;
    private final CharSequence text;
    final String query;
    final int count;
    private final int[] checkpoints, ordinals, failure;
    private final char[] pattern;

    private MessageMatches(
            CharSequence text,
            String query,
            int count,
            int[] checkpoints,
            int[] ordinals,
            char[] pattern,
            int[] failure) {
        this.text = text;
        this.query = query;
        this.count = count;
        this.checkpoints = checkpoints;
        this.ordinals = ordinals;
        this.pattern = pattern;
        this.failure = failure;
    }

    static MessageMatches find(CharSequence text, String query) {
        char[] pattern = new char[query.length()];
        for (int i = 0; i < pattern.length; i++) pattern[i] = fold(query.charAt(i));
        int[] failure = new int[pattern.length];
        for (int i = 1, j = 0; i < pattern.length; i++) {
            while (j > 0 && pattern[i] != pattern[j]) j = failure[j - 1];
            if (pattern[i] == pattern[j]) j++;
            failure[i] = j;
        }
        int count = 0, used = 0;
        int[] marks = new int[16], numbers = new int[16];
        if (!query.isEmpty())
            for (int at = next(text, pattern, failure, 0);
                    at >= 0;
                    at = next(text, pattern, failure, at + query.length())) {
                if (count % STEP == 0 || used > 0 && at - marks[used - 1] > 16384) {
                    if (used == marks.length) {
                        marks = Arrays.copyOf(marks, used * 2);
                        numbers = Arrays.copyOf(numbers, used * 2);
                    }
                    marks[used] = at;
                    numbers[used++] = count;
                }
                count++;
            }
        return new MessageMatches(
                text,
                query,
                count,
                Arrays.copyOf(marks, used),
                Arrays.copyOf(numbers, used),
                pattern,
                failure);
    }

    int offset(int ordinal) {
        if (ordinal < 0 || ordinal >= count) throw new IndexOutOfBoundsException();
        int group = Arrays.binarySearch(ordinals, ordinal);
        if (group < 0) group = -group - 2;
        int at = checkpoints[group];
        for (int i = ordinals[group]; i < ordinal; i++)
            at = next(text, pattern, failure, at + query.length());
        return at;
    }

    void between(int start, int end, IntConsumer match) {
        if (count == 0) return;
        int from = Math.max(0, start - query.length() + 1),
                group = Arrays.binarySearch(checkpoints, from);
        if (group < 0) group = Math.max(0, -group - 2);
        int ordinal = ordinals[group], at = checkpoints[group];
        while (ordinal < count && at < end) {
            if (at + query.length() > start) match.accept(at);
            ordinal++;
            if (ordinal < count) {
                if (group + 1 < checkpoints.length && ordinals[group + 1] == ordinal)
                    at = checkpoints[++group];
                else at = next(text, pattern, failure, at + query.length());
            }
        }
    }

    private static int next(CharSequence text, char[] pattern, int[] failure, int from) {
        for (int at = from, j = 0; at < text.length(); at++) {
            if ((at & 1023) == 0 && Thread.currentThread().isInterrupted())
                throw new CancellationException();
            char value = fold(text.charAt(at));
            while (j > 0 && value != pattern[j]) j = failure[j - 1];
            if (value == pattern[j]) j++;
            if (j == pattern.length) return at - pattern.length + 1;
        }
        return -1;
    }

    private static char fold(char value) {
        return Character.toLowerCase(Character.toUpperCase(value));
    }

    static CharSequence join(String first, CharSequence second) {
        return new CharSequence() {
            public int length() {
                return first.length() + second.length();
            }

            public char charAt(int index) {
                return index < first.length()
                        ? first.charAt(index)
                        : second.charAt(index - first.length());
            }

            public CharSequence subSequence(int start, int end) {
                StringBuilder result = new StringBuilder(end - start);
                for (int i = start; i < end; i++) result.append(charAt(i));
                return result;
            }
        };
    }
}
