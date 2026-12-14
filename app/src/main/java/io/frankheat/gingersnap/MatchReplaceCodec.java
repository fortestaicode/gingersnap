package io.frankheat.gingersnap;

import java.util.*;
import org.json.*;

final class MatchReplaceCodec {
    static JSONArray encode(List<MatchReplace.Rule> rules) throws JSONException {
        JSONArray array = new JSONArray();
        for (var r : rules) {
            JSONArray tools = new JSONArray();
            for (var tool : r.tools()) tools.put(tool.name());
            array.put(
                    new JSONObject()
                            .put("id", r.id())
                            .put("name", r.name())
                            .put("enabled", r.enabled())
                            .put("tools", tools)
                            .put("direction", r.direction().name())
                            .put("location", r.location().name())
                            .put("field", r.field().name())
                            .put("operation", r.operation().name())
                            .put("header", r.headerName())
                            .put("match", r.match())
                            .put("replacement", r.replacement())
                            .put("case", r.caseSensitive())
                            .put("scope", r.inScope())
                            .put("highlight", r.highlightChanges()));
        }
        return array;
    }

    static List<MatchReplace.Rule> decode(JSONArray array) throws JSONException {
        List<MatchReplace.Rule> rules = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            var r = array.getJSONObject(i);
            Set<MatchReplace.Tool> tools = EnumSet.noneOf(MatchReplace.Tool.class);
            var ts = r.getJSONArray("tools");
            for (int j = 0; j < ts.length(); j++)
                tools.add(MatchReplace.Tool.valueOf(ts.getString(j)));
            rules.add(
                    new MatchReplace.Rule(
                            r.getString("id"),
                            r.getString("name"),
                            r.getBoolean("enabled"),
                            tools,
                            MatchReplace.Direction.valueOf(r.getString("direction")),
                            MatchReplace.Location.valueOf(r.getString("location")),
                            MatchReplace.Field.valueOf(r.getString("field")),
                            MatchReplace.Operation.valueOf(r.getString("operation")),
                            r.getString("header"),
                            r.getString("match"),
                            r.getString("replacement"),
                            r.getBoolean("case"),
                            r.getBoolean("scope"),
                            r.optBoolean(
                                    "highlight",
                                    !r.getString("id").equals("privacy-requested-with"))));
        }
        return List.copyOf(rules);
    }
}
