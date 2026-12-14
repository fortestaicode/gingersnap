package io.frankheat.gingersnap;

import java.net.*;
import java.util.*;

/** Project-owned target prefixes, shared by SQL paging and interception. Exclusions always win. */
final class ScopeRules {
    static final ScopeRules EMPTY = new ScopeRules(List.of(), List.of());
    final List<String> included, excluded;
    private final List<Target> include, exclude;

    ScopeRules(List<String> included, List<String> excluded) {
        include = parse(included);
        exclude = parse(excluded);
        this.included = include.stream().map(t -> t.value).toList();
        this.excluded = exclude.stream().map(t -> t.value).toList();
    }

    private static List<Target> parse(List<String> values) {
        if (values.size() > 100)
            throw new IllegalArgumentException("Use at most 100 targets per list");
        return values.stream().map(Target::new).distinct().toList();
    }

    boolean contains(URI uri) {
        return (include.isEmpty() || include.stream().anyMatch(t -> t.matches(uri)))
                && exclude.stream().noneMatch(t -> t.matches(uri));
    }

    void sql(StringBuilder sql, List<String> args) {
        if (!include.isEmpty()) {
            sql.append(" AND ");
            group(sql, args, include);
        }
        if (!exclude.isEmpty()) {
            sql.append(" AND NOT ");
            group(sql, args, exclude);
        }
    }

    private static void group(StringBuilder sql, List<String> args, List<Target> targets) {
        sql.append('(');
        for (int i = 0; i < targets.size(); i++) {
            if (i > 0) sql.append(" OR ");
            targets.get(i).sql(sql, args);
        }
        sql.append(')');
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ScopeRules s
                && included.equals(s.included)
                && excluded.equals(s.excluded);
    }

    @Override
    public int hashCode() {
        return Objects.hash(included, excluded);
    }

    private static final class Target {
        final String value, scheme, host, prefix;
        final int port;

        Target(String raw) {
            String value = raw.trim();
            if (value.isEmpty()
                    || value.length() > 2048
                    || value.chars().anyMatch(Character::isWhitespace)
                    || value.contains("#"))
                throw new IllegalArgumentException("Enter a domain or an HTTP(S) URL prefix");
            int separator = value.indexOf("://");
            scheme = separator < 0 ? "" : value.substring(0, separator).toLowerCase(Locale.ROOT);
            if (!scheme.isEmpty() && !Set.of("http", "https").contains(scheme))
                throw new IllegalArgumentException("Only HTTP and HTTPS targets are supported");
            String rest = separator < 0 ? value : value.substring(separator + 3);
            int slash = rest.indexOf('/');
            String authority = slash < 0 ? rest : rest.substring(0, slash);
            prefix = slash < 0 ? "" : rest.substring(slash);
            if (authority.contains("@"))
                throw new IllegalArgumentException("Targets cannot contain credentials");
            String name = authority;
            int parsedPort = -1;
            int colon =
                    authority.startsWith("[")
                            ? authority.indexOf(':', authority.indexOf(']'))
                            : authority.lastIndexOf(':');
            if (colon >= 0) {
                name = authority.substring(0, colon);
                try {
                    parsedPort = Integer.parseInt(authority.substring(colon + 1));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid target port");
                }
                if (parsedPort < 1 || parsedPort > 65535)
                    throw new IllegalArgumentException("Invalid target port");
            }
            if (name.startsWith("[")) {
                try {
                    if (URI.create("http://" + name).getHost() == null || !name.endsWith("]"))
                        throw new IllegalArgumentException();
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Invalid IPv6 target");
                }
            } else {
                try {
                    name = IDN.toASCII(name);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Invalid target domain");
                }
                if (!name.matches("[a-zA-Z0-9*?._-]+")
                        || name.startsWith(".")
                        || name.endsWith(".")
                        || name.contains(".."))
                    throw new IllegalArgumentException("Invalid target domain");
            }
            host = name.toLowerCase(Locale.ROOT);
            port = parsedPort;
            try {
                if (!prefix.isEmpty()) URI.create("http://scope.invalid" + prefix);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "Invalid URL path: encode spaces and special characters");
            }
            this.value =
                    (scheme.isEmpty() ? "" : scheme + "://")
                            + host
                            + (port < 0 ? "" : ":" + port)
                            + prefix;
        }

        boolean matches(URI uri) {
            String h = uri.getHost();
            if (h == null
                    || !HistorySearch.glob(h.toLowerCase(Locale.ROOT), host)
                    || !scheme.isEmpty() && !scheme.equalsIgnoreCase(uri.getScheme())) return false;
            int actual =
                    uri.getPort() < 0
                            ? ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80)
                            : uri.getPort();
            return (port < 0 || port == actual) && path(uri).startsWith(prefix);
        }

        private static String path(URI uri) {
            String p = uri.getRawPath();
            return (p == null || p.isEmpty() ? "/" : p)
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        }

        void sql(StringBuilder sql, List<String> args) {
            sql.append('(')
                    .append("host ")
                    .append(host.contains("*") || host.contains("?") ? "GLOB ?" : "=?");
            args.add(host.contains("*") || host.contains("?") ? host.replace("[", "[[]") : host);
            if (!scheme.isEmpty() || port >= 0) {
                sql.append(" AND (");
                List<String> schemes =
                        scheme.isEmpty() ? List.of("http", "https") : List.of(scheme);
                for (int i = 0; i < schemes.size(); i++) {
                    if (i > 0) sql.append(" OR ");
                    String s = schemes.get(i);
                    sql.append("origin GLOB ?");
                    String suffix =
                            port < 0
                                    ? "*"
                                    : port == (s.equals("https") ? 443 : 80) ? "" : ":" + port;
                    args.add(s + "://" + host.replace("[", "[[]") + suffix);
                }
                sql.append(')');
            }
            if (!prefix.isEmpty()) {
                sql.append(" AND instr(")
                        .append(
                                prefix.contains("?")
                                        ? "path || CASE WHEN instr(url,'?')>0 AND (instr(url,'#')=0 OR instr(url,'?')<instr(url,'#')) THEN '?' || query ELSE '' END"
                                        : "path")
                        .append(",?)=1");
                args.add(prefix);
            }
            sql.append(')');
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Target t && value.equals(t.value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }
}
