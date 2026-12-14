package io.frankheat.gingersnap;

import org.json.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.io.File;
import static io.frankheat.gingersnap.IntruderSpec.*;

final class IntruderCodec {
    static byte[] encode(IntruderSpec spec) throws JSONException {
        return encode(spec, null);
    }

    static byte[] encode(IntruderSpec spec, File root) throws JSONException {
        JSONObject json =
                new JSONObject()
                        .put("url", spec.url())
                        .put("template", spec.template())
                        .put("strategy", spec.strategy().name())
                        .put("workers", spec.workers())
                        .put("delay", spec.delayMs())
                        .put("close", spec.closeConnection());
        if (spec.original() != null)
            json.put("original", RequestFiles.encode(spec.original(), root, "body-"));
        JSONArray payloads = new JSONArray();
        for (Payload p : spec.payloads()) {
            JSONArray steps = new JSONArray();
            for (Processor step : p.processors())
                steps.put(
                        new JSONObject()
                                .put("operation", step.operation().name())
                                .put("value", step.value())
                                .put("non_ascii", step.nonAscii()));
            payloads.put(
                    new JSONObject()
                            .put("kind", p.kind().name())
                            .put("text", p.text())
                            .put("file", p.file())
                            .put("start", p.start())
                            .put("end", p.end())
                            .put("step", p.step())
                            .put("digits", p.digits())
                            .put("count", p.count())
                            .put("processors", steps));
        }
        JSONArray extractors = new JSONArray();
        for (Extractor e : spec.extractors())
            extractors.put(
                    new JSONObject()
                            .put("name", e.name())
                            .put("regex", e.regex())
                            .put("group", e.group())
                            .put("body", e.bodyOnly())
                            .put("insensitive", e.insensitive())
                            .put("transform", e.transform() == null ? "" : e.transform().name()));
        return json.put("payloads", payloads)
                .put("extractors", extractors)
                .toString()
                .getBytes(StandardCharsets.UTF_8);
    }

    static IntruderSpec decode(byte[] data) throws Exception {
        return decode(data, null);
    }

    static IntruderSpec decode(byte[] data, File root) throws Exception {
        JSONObject json = new JSONObject(new String(data, StandardCharsets.UTF_8));
        List<Payload> payloads = new ArrayList<>();
        JSONArray array = json.getJSONArray("payloads");
        for (int i = 0; i < Math.min(array.length(), IntruderPlan.MAX_POSITIONS); i++) {
            JSONObject p = array.getJSONObject(i);
            List<Processor> steps = new ArrayList<>();
            JSONArray processors = p.getJSONArray("processors");
            for (int j = 0; j < Math.min(processors.length(), 32); j++) {
                JSONObject step = processors.getJSONObject(j);
                steps.add(
                        new Processor(
                                Operation.valueOf(step.getString("operation")),
                                step.optString("value"),
                                step.optBoolean("non_ascii", true)));
            }
            payloads.add(
                    new Payload(
                            Kind.valueOf(p.getString("kind")),
                            p.optString("text"),
                            p.optString("file"),
                            p.optString("start", "1"),
                            p.optString("end", "10"),
                            p.optString("step", "1"),
                            p.optInt("digits", 1),
                            p.optLong("count", 10),
                            steps));
        }
        List<Extractor> extractors = new ArrayList<>();
        array = json.getJSONArray("extractors");
        for (int i = 0; i < Math.min(array.length(), 8); i++) {
            JSONObject e = array.getJSONObject(i);
            String transform = e.optString("transform");
            extractors.add(
                    new Extractor(
                            e.getString("name"),
                            e.getString("regex"),
                            e.optInt("group"),
                            e.optBoolean("body", true),
                            e.optBoolean("insensitive"),
                            transform.isEmpty() ? null : Operation.valueOf(transform)));
        }
        return new IntruderSpec(
                json.getString("url"),
                json.getString("template"),
                json.has("original")
                        ? RequestFiles.decode(json.getJSONObject("original"), root, "body-")
                        : null,
                Strategy.valueOf(json.getString("strategy")),
                payloads.isEmpty() ? List.of(Payload.defaults()) : payloads,
                extractors,
                json.optInt("workers", 2),
                json.optLong("delay"),
                json.optBoolean("close"));
    }

    static String strings(List<String> values) {
        JSONArray array = new JSONArray();
        for (String value : values)
            array.put(value.length() > 2048 ? value.substring(0, 2048) + "…" : value);
        return array.toString();
    }

    static List<String> strings(String json) {
        try {
            JSONArray array = new JSONArray(json);
            List<String> values = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) values.add(array.getString(i));
            return List.copyOf(values);
        } catch (JSONException e) {
            return List.of();
        }
    }
}
