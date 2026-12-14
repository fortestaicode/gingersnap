package io.frankheat.gingersnap;

import java.util.regex.Pattern;

/** Completes identifier paths only. Calls, computed properties, comments and strings are excluded. */
final class ConsoleCompletion {
    private static final Pattern PATH =
            Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*\\.?");

    record Query(String path, int start, int end) {
        String replace(String text, String name) {
            return text.substring(0, start) + name + text.substring(end);
        }
    }

    record Candidate(String name, boolean method) {}

    static Query query(String text, int cursor) {
        if (text == null
                || cursor < 0
                || cursor > text.length()
                || text.length() > BrowserConsoleStore.MAX_COMMAND) return null;
        char quote = 0;
        boolean escaped = false, line = false, block = false;
        for (int i = 0; i < cursor; i++) {
            char c = text.charAt(i), next = i + 1 < cursor ? text.charAt(i + 1) : 0;
            if (line) {
                if (c == '\n') line = false;
                continue;
            }
            if (block) {
                if (c == '*' && next == '/') {
                    block = false;
                    i++;
                }
                continue;
            }
            if (quote != 0) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') quote = c;
            else if (c == '/' && next == '/') {
                line = true;
                i++;
            } else if (c == '/' && next == '*') {
                block = true;
                i++;
            }
        }
        if (quote != 0 || line || block) return null;
        int start = cursor;
        while (start > 0) {
            char c = text.charAt(start - 1);
            if (c == '.'
                    || c == '_'
                    || c == '$'
                    || c >= 'A' && c <= 'Z'
                    || c >= 'a' && c <= 'z'
                    || c >= '0' && c <= '9') start--;
            else break;
        }
        String path = text.substring(start, cursor);
        if (path.length() > 256 || !PATH.matcher(path).matches()) return null;
        int end = cursor;
        while (end < text.length()) {
            char c = text.charAt(end);
            if (c == '_' || c == '$' || Character.isLetterOrDigit(c)) end++;
            else break;
        }
        int dot = path.lastIndexOf('.');
        return new Query(path, dot < 0 ? start : start + dot + 1, end);
    }
}
