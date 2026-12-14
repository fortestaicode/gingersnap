package io.frankheat.gingersnap;

import org.json.*;
import java.util.*;

final class InterceptFiltersCodec {
    static JSONObject encode(InterceptFilters f) throws JSONException {
        return new JSONObject()
                .put("scope", f.inScope)
                .put("hosts", new JSONArray(f.hosts))
                .put("excluded_hosts", new JSONArray(f.excludedHosts))
                .put("paths", new JSONArray(f.paths))
                .put("excluded_paths", new JSONArray(f.excludedPaths))
                .put("methods", new JSONArray(f.methods))
                .put("extensions", new JSONArray(f.extensions))
                .put("excluded_extensions", new JSONArray(f.excludedExtensions))
                .put("statuses", new JSONArray(f.statuses))
                .put("types", new JSONArray(f.types))
                .put("excluded_types", new JSONArray(f.excludedTypes));
    }

    static InterceptFilters decode(JSONObject j) throws JSONException {
        if (j == null) return InterceptFilters.ALL;
        return new InterceptFilters(
                j.optBoolean("scope"),
                list(j, "hosts"),
                list(j, "excluded_hosts"),
                list(j, "paths"),
                list(j, "excluded_paths"),
                set(j, "methods"),
                set(j, "extensions"),
                set(j, "excluded_extensions"),
                set(j, "statuses"),
                set(j, "types"),
                set(j, "excluded_types"));
    }

    private static List<String> list(JSONObject j, String key) throws JSONException {
        JSONArray a = j.optJSONArray(key);
        if (a == null) return List.of();
        if (a.length() > 100) throw new JSONException("Too many interception filter values");
        List<String> values = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) values.add(a.getString(i));
        return values;
    }

    private static Set<String> set(JSONObject j, String key) throws JSONException {
        return new HashSet<>(list(j, key));
    }
}
