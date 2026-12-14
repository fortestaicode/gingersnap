package io.frankheat.gingersnap;

import java.net.URI;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;

/** Validates Storage editor input; does not rewrite cookies or intercept Set-Cookie traffic. */
final class CookieSyntax {
    enum Field {
        NAME,
        VALUE,
        ATTRIBUTES
    }

    record Result(String nameError, String valueError, String attributesError, String hint) {
        boolean valid() {
            return nameError == null && valueError == null && attributesError == null;
        }

        void requireValid() {
            if (nameError != null) throw new Invalid(Field.NAME, nameError);
            if (valueError != null) throw new Invalid(Field.VALUE, valueError);
            if (attributesError != null) throw new Invalid(Field.ATTRIBUTES, attributesError);
        }
    }

    static final class Invalid extends IllegalArgumentException {
        final Field field;

        Invalid(Field field, String message) {
            super(message);
            this.field = field;
        }
    }

    private record Attributes(Map<String, String> values, String error, String hint) {}

    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    private static final Set<String> FLAGS = Set.of("secure", "httponly", "partitioned");
    private static final Set<String> VALUES =
            Set.of("domain", "path", "expires", "max-age", "samesite", "priority");
    private static final Pattern TIME =
            Pattern.compile("^([0-9]{1,2}):([0-9]{1,2}):([0-9]{1,2})(?:[^0-9].*)?$");
    private static final Pattern DAY = Pattern.compile("^([0-9]{1,2})(?:[^0-9].*)?$");
    private static final Pattern YEAR = Pattern.compile("^([0-9]{2,4})(?:[^0-9].*)?$");
    private static final List<String> MONTHS =
            List.of(
                    "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov",
                    "dec");

    private CookieSyntax() {}

    static Result check(String name, String value, String raw, boolean fromCookieInfo) {
        String nameError =
                !name.isEmpty() && !TOKEN.matcher(name).matches()
                        ? "Enter a valid cookie name."
                        : null;
        String valueError = null;
        int start = 0, end = value.length();
        if (end >= 2 && value.charAt(0) == '"' && value.charAt(end - 1) == '"') {
            start++;
            end--;
        }
        for (int i = start; i < end; i++) {
            char c = value.charAt(i);
            if (c < 0x21 || c > 0x7e || c == '"' || c == ',' || c == ';' || c == '\\') {
                valueError =
                        "Cookie values must use cookie-safe characters. Encode spaces and special characters first.";
                break;
            }
        }
        Attributes attributes = parse(raw);
        String error = attributes.error();
        var values = attributes.values();
        if (error == null) {
            boolean secure = values.containsKey("secure");
            String lower = name.toLowerCase(Locale.ROOT);
            if ("none".equalsIgnoreCase(values.get("samesite")) && !secure)
                error = "SameSite=None requires Secure.";
            else if (values.containsKey("partitioned") && !secure)
                error = "Partitioned requires Secure.";
            else if ((lower.startsWith("__secure-")
                            || lower.startsWith("__host-")
                            || lower.startsWith("__http-"))
                    && !secure) error = "Cookies with this name prefix require Secure.";
            else if (lower.startsWith("__host-")
                    && (!"/".equals(values.get("path"))
                            || values.containsKey("domain")
                                    && (!fromCookieInfo || values.get("domain").startsWith("."))))
                error = "__Host- cookies require Path=/ and no Domain attribute.";
            else if ((lower.startsWith("__http-") || lower.startsWith("__host-http-"))
                    && !values.containsKey("httponly"))
                error = "Cookies with this name prefix require HttpOnly.";
        }
        return new Result(nameError, valueError, error, attributes.hint());
    }

    private static Attributes parse(String raw) {
        Map<String, String> values = new LinkedHashMap<>();
        String hint = null;
        for (int i = 0; i < raw.length(); i++)
            if (raw.charAt(i) < 0x20 || raw.charAt(i) > 0x7e)
                return new Attributes(
                        values, "Cookie attributes must be a single line of ASCII text.", null);
        for (String part : raw.split(";")) {
            String attribute = part.trim();
            if (attribute.isEmpty()) continue;
            int equal = attribute.indexOf('=');
            String name = (equal < 0 ? attribute : attribute.substring(0, equal)).trim(),
                    key = name.toLowerCase(Locale.ROOT),
                    value = equal < 0 ? "" : attribute.substring(equal + 1).trim();
            String label = name.length() > 48 ? name.substring(0, 48) + "…" : name;
            if (!TOKEN.matcher(name).matches())
                return new Attributes(
                        values,
                        "Invalid attribute name. Separate attributes with semicolons.",
                        hint);
            String error = null;
            if (FLAGS.contains(key) && equal >= 0)
                error = label + " is a flag. Use " + name + " without '=' or a value.";
            else if (VALUES.contains(key) && (equal < 0 || value.isEmpty()))
                error = label + " requires a value after '='.";
            else if (key.equals("domain") && !domain(value))
                error =
                        "Domain must be a hostname without a scheme, path or port. Use ASCII or punycode.";
            else if (key.equals("path") && !value.startsWith("/"))
                error = "Path must start with '/', for example Path=/.";
            else if (key.equals("max-age") && !value.matches("-?[0-9]+"))
                error = "Max-Age must be an integer number of seconds, for example 3600 or 0.";
            else if (key.equals("expires") && !date(value))
                error =
                        "Expires must be a valid cookie date, for example Wed, 21 Oct 2037 07:28:00 GMT.";
            else if (key.equals("samesite")
                    && !Set.of("lax", "strict", "none").contains(value.toLowerCase(Locale.ROOT)))
                error = "SameSite must be Lax, Strict or None.";
            else if (key.equals("priority")
                    && !Set.of("low", "medium", "high").contains(value.toLowerCase(Locale.ROOT)))
                error = "Priority must be Low, Medium or High.";
            if (error != null) return new Attributes(values, error, hint);
            if (hint == null) {
                if (values.containsKey(key))
                    hint = "Duplicate attribute: " + label + ". The last value is used.";
                else if (!FLAGS.contains(key) && !VALUES.contains(key))
                    hint = "Unknown attribute: " + label + ". WebView may ignore it.";
            }
            values.put(key, value);
        }
        return new Attributes(values, null, hint);
    }

    private static boolean domain(String raw) {
        String host = raw.startsWith(".") ? raw.substring(1) : raw;
        if (host.isEmpty() || host.length() > 253 || host.endsWith(".")) return false;
        // CookieInfo can include a host-only IPv6 literal; validation must not prevent editing it.
        if (host.indexOf(':') >= 0)
            try {
                if (host.startsWith("[") && !host.endsWith("]")) return false;
                String address = host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
                if (!address.matches("[0-9A-Fa-f:.]+")) return false;
                return new URI("http://[" + address + "]/").getHost() != null;
            } catch (Exception ignored) {
                return false;
            }
        for (String label : host.split("\\.", -1))
            if (label.length() > 63 || !label.matches("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"))
                return false;
        return true;
    }

    /** Cookie dates follow RFC 6265 section 5.1.1, including legacy separators and two-digit years. */
    private static boolean date(String value) {
        int hour = -1, minute = -1, second = -1, day = -1, month = -1, year = -1;
        for (String token : value.split("[\\x09\\x20-\\x2f\\x3b-\\x40\\x5b-\\x60\\x7b-\\x7e]+")) {
            var time = TIME.matcher(token);
            if (hour < 0 && time.matches()) {
                hour = Integer.parseInt(time.group(1));
                minute = Integer.parseInt(time.group(2));
                second = Integer.parseInt(time.group(3));
                continue;
            }
            var date = DAY.matcher(token);
            if (day < 0 && date.matches()) {
                day = Integer.parseInt(date.group(1));
                continue;
            }
            if (month < 0 && token.length() >= 3) {
                int index = MONTHS.indexOf(token.substring(0, 3).toLowerCase(Locale.ROOT));
                if (index >= 0) {
                    month = index + 1;
                    continue;
                }
            }
            var number = YEAR.matcher(token);
            if (year < 0 && number.matches()) year = Integer.parseInt(number.group(1));
        }
        if (year >= 70 && year <= 99) year += 1900;
        else if (year >= 0 && year <= 69) year += 2000;
        if (year < 1601
                || hour < 0
                || hour > 23
                || minute < 0
                || minute > 59
                || second < 0
                || second > 59) return false;
        try {
            LocalDate.of(year, month, day);
            return true;
        } catch (DateTimeException ignored) {
            return false;
        }
    }
}
