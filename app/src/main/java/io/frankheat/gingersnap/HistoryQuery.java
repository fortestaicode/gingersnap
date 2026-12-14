package io.frankheat.gingersnap;

import java.util.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** Immutable, bound-parameter query shared by SQLite paging and incremental live updates. */
final class HistoryQuery {
    enum Sort {
        TIME("time"),
        ID("sequence"),
        HOST("host"),
        STATUS("COALESCE(status,-1)"),
        RESPONSE_LENGTH("MAX(response_length,-1)"),
        RESPONSE_TIME("duration"),
        METHOD("method"),
        PATH("path"),
        QUERY("query"),
        EXTENSION("extension"),
        SOURCE("source");
        final String column;

        Sort(String column) {
            this.column = column;
        }
    }

    record Position(String value, long sequence) {}

    record Sql(String where, List<String> arguments, String order) {}

    final ScopeRules scope;
    final String text, host, method, source, extension, origin, nodePath;
    final boolean subtree, sitemapOnly;
    final Integer minStatus, maxStatus;
    final Long minLength, maxLength, minDuration, maxDuration;
    final Sort sort;
    final boolean ascending, caseSensitive, negative, inScope;
    final Set<Integer> statusClasses, parts;
    final Set<String> showExtensions, hideExtensions, sources;

    private HistoryQuery(Builder b) {
        scope = b.scope;
        caseSensitive = b.caseSensitive;
        negative = b.negative;
        inScope = b.inScope;
        origin = b.origin;
        nodePath = b.nodePath;
        subtree = b.subtree;
        sitemapOnly = b.sitemapOnly;
        text = b.text == null ? "" : b.text.trim();
        statusClasses = Set.copyOf(b.statusClasses);
        parts = Set.copyOf(b.parts);
        sources = Set.copyOf(b.sources);
        showExtensions = extensions(b.showExtensions);
        hideExtensions = extensions(b.hideExtensions);
        if (parts.isEmpty()
                || parts.stream().anyMatch(i -> i < 0 || i > 3)
                || statusClasses.stream().anyMatch(i -> i < 0 || i > 5))
            throw new IllegalArgumentException("Invalid history filter");
        host = normal(b.host);
        method = b.method == null ? "" : b.method.trim().toUpperCase(Locale.ROOT);
        source = b.source == null ? "" : b.source.trim();
        extension = normal(b.extension).replaceFirst("^\\.", "");
        minStatus = b.minStatus;
        maxStatus = b.maxStatus;
        minLength = b.minLength;
        maxLength = b.maxLength;
        minDuration = b.minDuration;
        maxDuration = b.maxDuration;
        range(minStatus, maxStatus);
        range(minLength, maxLength);
        range(minDuration, maxDuration);
        sort = Objects.requireNonNull(b.sort);
        ascending = b.ascending;
    }

    static Set<String> extensions(Collection<String> values) {
        Set<String> result = new TreeSet<>();
        for (String v : values) {
            String n = normal(v).replaceFirst("^\\.", "");
            if (!n.isEmpty()) result.add(n);
        }
        return Set.copyOf(result);
    }

    boolean contentSearch() {
        return !text.isEmpty();
    }

    static Builder builder() {
        return new Builder();
    }

    static HistoryQuery all() {
        return builder().build();
    }

    HistoryQuery withText(String text) {
        return new Builder(this).text(text).build();
    }

    boolean unfiltered() {
        return !inScope
                && !sitemapOnly
                && origin.isEmpty()
                && nodePath.isEmpty()
                && text.isEmpty()
                && host.isEmpty()
                && method.isEmpty()
                && source.isEmpty()
                && extension.isEmpty()
                && minStatus == null
                && maxStatus == null
                && minLength == null
                && maxLength == null
                && minDuration == null
                && maxDuration == null
                && statusClasses.isEmpty()
                && showExtensions.isEmpty()
                && hideExtensions.isEmpty()
                && sources.isEmpty();
    }

    private static String normal(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static void range(Number min, Number max) {
        if (min != null && min.longValue() < 0
                || max != null && max.longValue() < 0
                || min != null && max != null && min.longValue() > max.longValue())
            throw new IllegalArgumentException("Invalid history range");
    }

    static String host(Exchange x) {
        return normal(x.request().uri().getHost());
    }

    static String extension(Exchange x) {
        return extension(x.request().uri());
    }

    static String extension(java.net.URI uri) {
        String p = uri.getPath();
        if (p == null) return "";
        int slash = p.lastIndexOf('/'), dot = p.lastIndexOf('.');
        return dot > slash + 1 && dot < p.length() - 1
                ? p.substring(dot + 1).toLowerCase(Locale.ROOT)
                : "";
    }

    static String searchable(Exchange x) {
        return searchable(
                x.request().method(),
                x.request().uri().toString(),
                x.response() == null ? "" : Integer.toString(x.response().status()),
                x.state(),
                x.source());
    }

    static String searchable(
            String method, String url, String status, String state, String source) {
        return (method + " " + url + " " + status + " " + state + " " + source)
                .toLowerCase(Locale.ROOT);
    }

    boolean matches(Exchange x) {
        int status = x.response() == null ? -1 : x.response().status();
        return (!inScope || scope.contains(x.request().uri()))
                && (origin.isEmpty() || origin.equals(SitemapNode.origin(x.request().uri())))
                && (nodePath.isEmpty()
                        || (subtree ? path(x).startsWith(nodePath) : path(x).equals(nodePath)))
                && (text.isEmpty() || HistorySearch.matches(this, x))
                && (host.isEmpty() || host.equals(host(x)))
                && (method.isEmpty() || method.equals(x.request().method()))
                && (statusClasses.isEmpty()
                        || statusClasses.contains(status < 0 ? 0 : status / 100))
                && (sources.isEmpty() || sources.contains(x.source()))
                && (showExtensions.isEmpty() || showExtensions.contains(extension(x)))
                && !hideExtensions.contains(extension(x))
                && (source.isEmpty() || source.equals(x.source()))
                && (extension.isEmpty() || extension.equals(extension(x)))
                && (minStatus == null && maxStatus == null
                        || x.response() != null && within(status, minStatus, maxStatus))
                && (minLength == null && maxLength == null
                        || x.responseBytes() >= 0
                                && within(x.responseBytes(), minLength, maxLength))
                && within(x.durationMs(), minDuration, maxDuration);
    }

    private static boolean within(long value, Number min, Number max) {
        return (min == null || value >= min.longValue())
                && (max == null || value <= max.longValue());
    }

    static boolean textual(Sort sort) {
        return switch (sort) {
            case HOST, METHOD, PATH, QUERY, EXTENSION, SOURCE -> true;
            default -> false;
        };
    }

    static String path(Exchange x) {
        String v = x.request().uri().getRawPath();
        return v == null || v.isEmpty() ? "/" : v;
    }

    static String query(Exchange x) {
        String v = x.request().uri().getRawQuery();
        return v == null ? "" : v;
    }

    private String value(Exchange x) {
        return switch (sort) {
            case TIME -> Long.toString(x.time());
            case ID -> Long.toString(x.sequenceNumber());
            case HOST -> host(x);
            case STATUS -> Integer.toString(x.response() == null ? -1 : x.response().status());
            case RESPONSE_LENGTH -> Long.toString(x.responseBytes());
            case RESPONSE_TIME -> Long.toString(x.durationMs());
            case METHOD -> x.request().method();
            case PATH -> path(x);
            case QUERY -> query(x);
            case EXTENSION -> extension(x);
            case SOURCE -> x.source();
        };
    }

    private long number(Exchange x) {
        return switch (sort) {
            case TIME -> x.time();
            case ID -> x.sequenceNumber();
            case STATUS -> x.response() == null ? -1 : x.response().status();
            case RESPONSE_LENGTH -> x.responseBytes();
            case RESPONSE_TIME -> x.durationMs();
            default -> throw new IllegalStateException("Not a numeric sort");
        };
    }

    Position position(Exchange x) {
        return new Position(value(x), x.sequenceNumber());
    }

    int compare(Exchange a, Exchange b) {
        int result =
                textual(sort) ? binary(value(a), value(b)) : Long.compare(number(a), number(b));
        if (result == 0) result = Long.compare(a.sequenceNumber(), b.sequenceNumber());
        return ascending ? result : -result;
    }

    // SQLite BINARY uses UTF-8/code-point order, which differs from UTF-16 for supplementary
    // characters.
    private static int binary(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i), y = b.codePointAt(j);
            if (x != y) return Integer.compare(x, y);
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    Sql sql(String project, Position before) {
        StringBuilder where = new StringBuilder("project_id=?");
        List<String> args = new ArrayList<>();
        args.add(project);
        if (inScope) scope.sql(where, args);
        if (sitemapOnly) where.append(" AND sitemap_visible=1");
        exact(where, args, "origin", origin);
        if (!nodePath.isEmpty()) {
            if (subtree) {
                where.append(" AND path>=? AND path<?");
                args.add(nodePath);
                args.add(SitemapNode.afterPrefix(nodePath));
            } else {
                where.append(" AND path=?");
                args.add(nodePath);
            }
        }
        if (!text.isEmpty()) {
            String column = caseSensitive ? "hs.content" : "COALESCE(hs.folded,hs.content)";
            String term = caseSensitive ? text : text.toLowerCase(Locale.ROOT);
            boolean wildcard = term.indexOf('*') >= 0 || term.indexOf('?') >= 0;
            where.append(negative ? " AND NOT EXISTS (" : " AND EXISTS (")
                    .append(
                            "SELECT 1 FROM history_search hs WHERE hs.history_id=history.id AND hs.part IN (");
            List<Integer> selected = new ArrayList<>(parts);
            if (parts.size() == 4) selected.add(4);
            where.append(String.join(",", selected.stream().map(String::valueOf).toList()))
                    .append(") AND ");
            if (wildcard) {
                where.append(column).append(" GLOB ?)");
                args.add("*" + term.replace("[", "[[]") + "*");
            } else {
                where.append("instr(").append(column).append(",?)>0)");
                args.add(term);
            }
        }
        if (!statusClasses.isEmpty()) {
            where.append(" AND (");
            boolean first = true;
            for (int family : new TreeSet<>(statusClasses)) {
                if (!first) where.append(" OR ");
                first = false;
                if (family == 0) where.append("COALESCE(status,-1)=-1");
                else
                    where.append("COALESCE(status,-1) BETWEEN ")
                            .append(family * 100)
                            .append(" AND ")
                            .append(family * 100 + 99);
            }
            where.append(')');
        }
        member(where, args, "extension", showExtensions, false);
        member(where, args, "extension", hideExtensions, true);
        member(where, args, "source", sources, false);
        exact(where, args, "host", host);
        exact(where, args, "method", method);
        exact(where, args, "source", source);
        exact(where, args, "extension", extension);
        if (minLength != null || maxLength != null) where.append(" AND response_length>=0");
        bound(where, args, "status", minStatus, ">=");
        bound(where, args, "status", maxStatus, "<=");
        bound(where, args, "response_length", minLength, ">=");
        bound(where, args, "response_length", maxLength, "<=");
        bound(where, args, "duration", minDuration, ">=");
        bound(where, args, "duration", maxDuration, "<=");
        String direction = ascending ? " ASC" : " DESC", op = ascending ? ">" : "<";
        if (before != null) {
            if (sort == Sort.ID) {
                where.append(" AND sequence").append(op).append('?');
                args.add(Long.toString(before.sequence()));
            } else {
                where.append(" AND (")
                        .append(sort.column)
                        .append(",sequence)")
                        .append(op)
                        .append(
                                textual(sort)
                                        ? "(?,CAST(? AS INTEGER))"
                                        : "(CAST(? AS INTEGER),CAST(? AS INTEGER))");
                args.add(before.value());
                args.add(Long.toString(before.sequence()));
            }
        }
        return new Sql(
                where.toString(),
                List.copyOf(args),
                sort.column + direction + (sort == Sort.ID ? "" : ",sequence" + direction));
    }

    private static void member(
            StringBuilder sql,
            List<String> args,
            String column,
            Set<String> values,
            boolean exclude) {
        if (values.isEmpty()) return;
        sql.append(" AND ")
                .append(column)
                .append(exclude ? " NOT IN (" : " IN (")
                .append(String.join(",", Collections.nCopies(values.size(), "?")))
                .append(')');
        args.addAll(values);
    }

    private static void exact(StringBuilder sql, List<String> args, String column, String value) {
        if (!value.isEmpty()) {
            sql.append(" AND ").append(column).append("=?");
            args.add(value);
        }
    }

    private static void bound(
            StringBuilder sql, List<String> args, String column, Number value, String op) {
        if (value != null) {
            sql.append(" AND ").append(column).append(op).append('?');
            args.add(value.toString());
        }
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof HistoryQuery q)) return false;
        return scope.equals(q.scope)
                && sitemapOnly == q.sitemapOnly
                && origin.equals(q.origin)
                && nodePath.equals(q.nodePath)
                && subtree == q.subtree
                && caseSensitive == q.caseSensitive
                && negative == q.negative
                && inScope == q.inScope
                && parts.equals(q.parts)
                && statusClasses.equals(q.statusClasses)
                && showExtensions.equals(q.showExtensions)
                && hideExtensions.equals(q.hideExtensions)
                && sources.equals(q.sources)
                && ascending == q.ascending
                && sort == q.sort
                && text.equals(q.text)
                && host.equals(q.host)
                && method.equals(q.method)
                && source.equals(q.source)
                && extension.equals(q.extension)
                && Objects.equals(minStatus, q.minStatus)
                && Objects.equals(maxStatus, q.maxStatus)
                && Objects.equals(minLength, q.minLength)
                && Objects.equals(maxLength, q.maxLength)
                && Objects.equals(minDuration, q.minDuration)
                && Objects.equals(maxDuration, q.maxDuration);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                scope,
                origin,
                nodePath,
                subtree,
                sitemapOnly,
                caseSensitive,
                negative,
                inScope,
                parts,
                statusClasses,
                showExtensions,
                hideExtensions,
                sources,
                text,
                host,
                method,
                source,
                extension,
                minStatus,
                maxStatus,
                minLength,
                maxLength,
                minDuration,
                maxDuration,
                sort,
                ascending);
    }

    static final class Builder {
        ScopeRules scope = ScopeRules.EMPTY;
        String text = "",
                host = "",
                method = "",
                source = "",
                extension = "",
                origin = "",
                nodePath = "";
        boolean subtree, sitemapOnly;
        Integer minStatus, maxStatus;
        Long minLength, maxLength, minDuration, maxDuration;
        Sort sort = Sort.TIME;
        boolean ascending;
        boolean caseSensitive, negative, inScope;
        Set<Integer> statusClasses = Set.of(), parts = Set.of(0, 1, 2, 3);
        Set<String> showExtensions = Set.of(), hideExtensions = Set.of(), sources = Set.of();

        Builder() {}

        Builder(HistoryQuery q) {
            scope = q.scope;
            origin = q.origin;
            nodePath = q.nodePath;
            subtree = q.subtree;
            sitemapOnly = q.sitemapOnly;
            caseSensitive = q.caseSensitive;
            negative = q.negative;
            inScope = q.inScope;
            parts = q.parts;
            statusClasses = q.statusClasses;
            showExtensions = q.showExtensions;
            hideExtensions = q.hideExtensions;
            sources = q.sources;
            text = q.text;
            host = q.host;
            method = q.method;
            source = q.source;
            extension = q.extension;
            minStatus = q.minStatus;
            maxStatus = q.maxStatus;
            minLength = q.minLength;
            maxLength = q.maxLength;
            minDuration = q.minDuration;
            maxDuration = q.maxDuration;
            sort = q.sort;
            ascending = q.ascending;
        }

        Builder scope(ScopeRules value) {
            scope = value;
            return this;
        }

        Builder searchOptions(boolean sensitive, boolean negative, Set<Integer> parts) {
            caseSensitive = sensitive;
            this.negative = negative;
            this.parts = parts;
            return this;
        }

        Builder statusClasses(Set<Integer> values) {
            statusClasses = values;
            return this;
        }

        Builder extensions(Set<String> show, Set<String> hide) {
            showExtensions = show;
            hideExtensions = hide;
            return this;
        }

        Builder sources(Set<String> values) {
            sources = values;
            return this;
        }

        Builder inScope(boolean value) {
            inScope = value;
            return this;
        }

        Builder text(String v) {
            text = v;
            return this;
        }

        Builder host(String v) {
            host = v;
            return this;
        }

        Builder method(String v) {
            method = v;
            return this;
        }

        Builder source(String v) {
            source = v;
            return this;
        }

        Builder extension(String v) {
            extension = v;
            return this;
        }

        Builder status(Integer min, Integer max) {
            minStatus = min;
            maxStatus = max;
            return this;
        }

        Builder responseLength(Long min, Long max) {
            minLength = min;
            maxLength = max;
            return this;
        }

        Builder duration(Long min, Long max) {
            minDuration = min;
            maxDuration = max;
            return this;
        }

        Builder sitemapOnly() {
            sitemapOnly = true;
            return this;
        }

        Builder node(String origin, String path, boolean subtree) {
            this.origin = Objects.requireNonNull(origin);
            this.nodePath = Objects.requireNonNull(path);
            this.subtree = subtree;
            return this;
        }

        Builder order(Sort sort, boolean ascending) {
            this.sort = sort;
            this.ascending = ascending;
            return this;
        }

        HistoryQuery build() {
            return new HistoryQuery(this);
        }
    }
}
