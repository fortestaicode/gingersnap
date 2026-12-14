package io.frankheat.gingersnap;

import java.util.*;

/** Display/reset semantics stay separate from the query engine and its persisted schema. */
final class HistoryQueryPresentation {
    enum Filter {
        STATUS,
        TOOLS,
        SHOW,
        HIDE,
        SCOPE,
        CASE,
        NEGATIVE,
        LOCATION,
        HOST,
        METHOD,
        SOURCE,
        EXTENSION,
        STATUS_RANGE,
        LENGTH,
        TIME,
        NODE
    }

    static List<Filter> active(HistoryQuery q) {
        List<Filter> result = new ArrayList<>();
        if (!q.statusClasses.isEmpty()) result.add(Filter.STATUS);
        if (!q.sources.isEmpty()) result.add(Filter.TOOLS);
        if (!q.showExtensions.isEmpty()) result.add(Filter.SHOW);
        if (!q.hideExtensions.isEmpty()) result.add(Filter.HIDE);
        if (q.inScope) result.add(Filter.SCOPE);
        if (q.caseSensitive) result.add(Filter.CASE);
        if (q.negative) result.add(Filter.NEGATIVE);
        if (!q.parts.equals(Set.of(0, 1, 2, 3))) result.add(Filter.LOCATION);
        if (!q.host.isEmpty()) result.add(Filter.HOST);
        if (!q.method.isEmpty()) result.add(Filter.METHOD);
        if (!q.source.isEmpty()) result.add(Filter.SOURCE);
        if (!q.extension.isEmpty()) result.add(Filter.EXTENSION);
        if (q.minStatus != null || q.maxStatus != null) result.add(Filter.STATUS_RANGE);
        if (q.minLength != null || q.maxLength != null) result.add(Filter.LENGTH);
        if (q.minDuration != null || q.maxDuration != null) result.add(Filter.TIME);
        if (q.sitemapOnly || !q.origin.isEmpty() || !q.nodePath.isEmpty()) result.add(Filter.NODE);
        return List.copyOf(result);
    }

    static HistoryQuery remove(HistoryQuery q, Filter filter) {
        var b = new HistoryQuery.Builder(q);
        switch (filter) {
            case STATUS -> b.statusClasses(Set.of());
            case TOOLS -> b.sources(Set.of());
            case SHOW -> b.extensions(Set.of(), q.hideExtensions);
            case HIDE -> b.extensions(q.showExtensions, Set.of());
            case SCOPE -> b.inScope(false);
            case CASE -> b.searchOptions(false, q.negative, q.parts);
            case NEGATIVE -> b.searchOptions(q.caseSensitive, false, q.parts);
            case LOCATION -> b.searchOptions(q.caseSensitive, q.negative, Set.of(0, 1, 2, 3));
            case HOST -> b.host("");
            case METHOD -> b.method("");
            case SOURCE -> b.source("");
            case EXTENSION -> b.extension("");
            case STATUS_RANGE -> b.status(null, null);
            case LENGTH -> b.responseLength(null, null);
            case TIME -> b.duration(null, null);
            case NODE -> {
                b.origin = "";
                b.nodePath = "";
                b.subtree = false;
                b.sitemapOnly = false;
            }
        }
        return b.build();
    }

    static HistoryQuery clear(HistoryQuery q) {
        return new HistoryQuery.Builder()
                .scope(q.scope)
                .text(q.text)
                .order(q.sort, q.ascending)
                .build();
    }
}
