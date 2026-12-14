package io.frankheat.gingersnap;

import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Immutable, bounded predicates. OR within a field; AND between fields; exclusions win. */
final class InterceptFilters {
    final boolean inScope;
    final List<String> hosts, excludedHosts, paths, excludedPaths;
    final Set<String> methods, extensions, excludedExtensions, statuses, types, excludedTypes;
    private final ScopeRules targets;
    static final InterceptFilters ALL =
            new InterceptFilters(
                    false, List.of(), List.of(), List.of(), List.of(), Set.of(), Set.of(), Set.of(),
                    Set.of(), Set.of(), Set.of());

    InterceptFilters(
            boolean inScope,
            List<String> hosts,
            List<String> excludedHosts,
            List<String> paths,
            List<String> excludedPaths,
            Set<String> methods,
            Set<String> extensions,
            Set<String> excludedExtensions,
            Set<String> statuses,
            Set<String> types,
            Set<String> excludedTypes) {
        targets = new ScopeRules(hosts, excludedHosts);
        hosts = targets.included;
        excludedHosts = targets.excluded;
        paths = paths(paths);
        excludedPaths = paths(excludedPaths);
        methods = tokens(methods, true, "[!#$%&'*+.^_`|~0-9A-Z-]+", "Invalid HTTP method");
        extensions = extensions(extensions);
        excludedExtensions = extensions(excludedExtensions);
        statuses =
                tokens(
                        statuses,
                        false,
                        "(?:[1-5][0-9]{2}|[1-5]xx)",
                        "Use status codes such as 200, 404 or 3xx");
        types =
                tokens(
                        types,
                        false,
                        "[a-z0-9!#$&^_.+*?-]+/[a-z0-9!#$&^_.+*?-]+",
                        "Use media types such as application/json or image/*");
        excludedTypes =
                tokens(
                        excludedTypes,
                        false,
                        "[a-z0-9!#$&^_.+*?-]+/[a-z0-9!#$&^_.+*?-]+",
                        "Use media types such as application/json or image/*");
        this.inScope = inScope;
        this.hosts = hosts;
        this.excludedHosts = excludedHosts;
        this.paths = paths;
        this.excludedPaths = excludedPaths;
        this.methods = methods;
        this.extensions = extensions;
        this.excludedExtensions = excludedExtensions;
        this.statuses = statuses;
        this.types = types;
        this.excludedTypes = excludedTypes;
    }

    private static List<String> paths(List<String> values) {
        if (values.size() > 100)
            throw new IllegalArgumentException("Use at most 100 path prefixes per list");
        List<String> result = new ArrayList<>();
        for (String raw : values) {
            String value = raw.trim();
            if (value.isEmpty()
                    || !value.startsWith("/")
                    || value.length() > 2048
                    || value.chars().anyMatch(Character::isWhitespace)
                    || value.contains("#"))
                throw new IllegalArgumentException(
                        "Path prefixes must start with / and contain no spaces or fragments");
            if (!result.contains(value)) result.add(value);
        }
        return List.copyOf(result);
    }

    private static Set<String> extensions(Set<String> values) {
        Set<String> normalized = new HashSet<>();
        for (String value : values) normalized.add(value.trim().replaceFirst("^\\.", ""));
        return tokens(
                normalized,
                false,
                "[a-z0-9][a-z0-9_+-]*",
                "Use extensions such as js, png or json");
    }

    private static Set<String> tokens(
            Set<String> values, boolean upper, String pattern, String error) {
        if (values.size() > 100)
            throw new IllegalArgumentException("Use at most 100 values per field");
        Set<String> result = new TreeSet<>();
        for (String raw : values) {
            String value =
                    upper
                            ? raw.trim().toUpperCase(Locale.ROOT)
                            : raw.trim().toLowerCase(Locale.ROOT);
            if (value.length() > 256 || !value.matches(pattern))
                throw new IllegalArgumentException(error);
            result.add(value);
        }
        return Collections.unmodifiableSet(result);
    }

    InterceptFilters withScope(boolean value) {
        return new InterceptFilters(
                value,
                hosts,
                excludedHosts,
                paths,
                excludedPaths,
                methods,
                extensions,
                excludedExtensions,
                statuses,
                types,
                excludedTypes);
    }

    boolean matches(Request request, Response response, ScopeRules scope, boolean responseStage) {
        if (inScope && !scope.contains(request.uri()) || !targets.contains(request.uri()))
            return false;
        String rawPath = request.uri().getRawPath();
        String path = rawPath == null || rawPath.isEmpty() ? "/" : rawPath;
        if (!paths.isEmpty() && paths.stream().noneMatch(p -> HistorySearch.glob(path, p + "*"))
                || excludedPaths.stream().anyMatch(p -> HistorySearch.glob(path, p + "*")))
            return false;
        if (!methods.isEmpty() && !methods.contains(request.method().toUpperCase(Locale.ROOT)))
            return false;
        if (!extensions.isEmpty() || !excludedExtensions.isEmpty()) {
            String extension = HistoryQuery.extension(request.uri());
            if (!extensions.isEmpty() && !extensions.contains(extension)
                    || excludedExtensions.contains(extension)) return false;
        }
        if (!responseStage) return true;
        if (response == null) return false;
        if (!statuses.isEmpty()
                && statuses.stream()
                        .noneMatch(
                                s ->
                                        s.endsWith("xx")
                                                ? response.status() / 100 == s.charAt(0) - '0'
                                                : Integer.toString(response.status()).equals(s)))
            return false;
        if (types.isEmpty() && excludedTypes.isEmpty()) return true;
        String type =
                header(response.headers(), "Content-Type")
                        .split(";", 2)[0]
                        .trim()
                        .toLowerCase(Locale.ROOT);
        return (types.isEmpty()
                        || !type.isEmpty()
                                && types.stream().anyMatch(t -> HistorySearch.glob(type, t)))
                && (type.isEmpty()
                        || excludedTypes.stream().noneMatch(t -> HistorySearch.glob(type, t)));
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof InterceptFilters f
                && inScope == f.inScope
                && hosts.equals(f.hosts)
                && excludedHosts.equals(f.excludedHosts)
                && paths.equals(f.paths)
                && excludedPaths.equals(f.excludedPaths)
                && methods.equals(f.methods)
                && extensions.equals(f.extensions)
                && excludedExtensions.equals(f.excludedExtensions)
                && statuses.equals(f.statuses)
                && types.equals(f.types)
                && excludedTypes.equals(f.excludedTypes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                inScope,
                hosts,
                excludedHosts,
                paths,
                excludedPaths,
                methods,
                extensions,
                excludedExtensions,
                statuses,
                types,
                excludedTypes);
    }
}
