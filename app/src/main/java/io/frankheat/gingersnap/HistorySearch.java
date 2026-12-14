package io.frankheat.gingersnap;

import java.io.IOException;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** Searchable representations are built once on capture, never read into the history card window. */
final class HistorySearch {
    private HistorySearch() {}

    static String part(Exchange x, int part) {
        return switch (part) {
            case 0 ->
                    x.request().method()
                            + " "
                            + x.request().uri()
                            + " "
                            + x.request().protocol().text
                            + "\r\n"
                            + headerText(x.request().headers())
                            + headerText(x.request().trailers());
            case 1 -> body(x.request().content(), x.request().headers());
            case 2 ->
                    x.response() == null
                            ? ""
                            : x.response().protocol().text
                                    + " "
                                    + x.response().status()
                                    + " "
                                    + x.response().reason()
                                    + "\r\n"
                                    + headerText(x.response().headers())
                                    + headerText(x.response().trailers());
            case 3 ->
                    x.response() == null
                            ? ""
                            : body(x.response().content(), x.response().headers());
            case 4 ->
                    x.request().method()
                            + " "
                            + x.request().uri()
                            + " "
                            + (x.response() == null ? "" : x.response().status())
                            + " "
                            + x.state()
                            + " "
                            + x.source();
            default -> throw new IllegalArgumentException("Invalid message part");
        };
    }

    private static String body(MessageBody captured, List<Header> headers) {
        byte[] display;
        try {
            display =
                    header(headers, "Content-Encoding").isBlank()
                            ? captured.preview(MAX_BODY)
                            : BodyContent.decode(captured, headers, MAX_BODY);
        } catch (IOException failure) {
            try {
                display = captured.preview(MAX_BODY);
            } catch (IOException missing) {
                return "";
            }
        }
        return HttpMessageDocument.readable(display, headers);
    }

    static boolean matches(HistoryQuery q, Exchange x) {
        String term = q.caseSensitive ? q.text : q.text.toLowerCase(Locale.ROOT);
        boolean found = false;
        for (int i = 0; i < 5 && !found; i++)
            if (q.parts.contains(i) || i == 4 && q.parts.size() == 4) {
                String value = part(x, i);
                if (!q.caseSensitive) value = value.toLowerCase(Locale.ROOT);
                found = glob(value, "*" + term + "*");
            }
        return q.negative ? !found : found;
    }

    /** Greedy wildcard matching, without a regex engine or executable query syntax. */
    static boolean glob(String value, String pattern) {
        int v = 0, p = 0, star = -1, retry = 0;
        while (v < value.length()) {
            if (p < pattern.length()
                    && pattern.charAt(p) != '*'
                    && (pattern.charAt(p) == '?'
                            || pattern.codePointAt(p) == value.codePointAt(v))) {
                p += Character.charCount(pattern.codePointAt(p));
                v += Character.charCount(value.codePointAt(v));
            } else if (p < pattern.length() && pattern.charAt(p) == '*') {
                star = p++;
                retry = v;
            } else if (star >= 0 && retry < value.length()) {
                retry += Character.charCount(value.codePointAt(retry));
                v = retry;
                p = star + 1;
            } else return false;
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') p++;
        return p == pattern.length();
    }
}
