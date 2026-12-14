package io.frankheat.gingersnap;

import org.json.*;
import java.util.*;

/** Only user-facing options are persisted; the search field remains owned by its view. */
final class HistoryPreferences {
    static String encode(HistoryQuery q) {
        try {
            return new JSONObject()
                    .put("sort", q.sort.name())
                    .put("ascending", q.ascending)
                    .put("case", q.caseSensitive)
                    .put("negative", q.negative)
                    .put("scope", q.inScope)
                    .put("parts", new JSONArray(q.parts))
                    .put("statuses", new JSONArray(q.statusClasses))
                    .put("show", new JSONArray(q.showExtensions))
                    .put("hide", new JSONArray(q.hideExtensions))
                    .put("sources", new JSONArray(q.sources))
                    .toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static HistoryQuery decode(String value) {
        try {
            JSONObject j = new JSONObject(value);
            return HistoryQuery.builder()
                    .order(
                            HistoryQuery.Sort.valueOf(j.getString("sort")),
                            j.optBoolean("ascending"))
                    .searchOptions(
                            j.optBoolean("case"),
                            j.optBoolean("negative"),
                            numbers(j.getJSONArray("parts")))
                    .statusClasses(numbers(j.getJSONArray("statuses")))
                    .extensions(strings(j.getJSONArray("show")), strings(j.getJSONArray("hide")))
                    .sources(strings(j.getJSONArray("sources")))
                    .inScope(j.optBoolean("scope"))
                    .build();
        } catch (JSONException | IllegalArgumentException e) {
            return HistoryQuery.all();
        }
    }

    private static Set<String> strings(JSONArray array) throws JSONException {
        Set<String> result = new HashSet<>();
        for (int i = 0; i < array.length(); i++) result.add(array.getString(i));
        return result;
    }

    private static Set<Integer> numbers(JSONArray array) throws JSONException {
        Set<Integer> result = new HashSet<>();
        for (int i = 0; i < array.length(); i++) result.add(array.getInt(i));
        return result;
    }
}
