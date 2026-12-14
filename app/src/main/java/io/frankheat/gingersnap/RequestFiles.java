package io.frankheat.gingersnap;

import org.json.*;
import android.util.Base64;
import java.io.*;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Bounded JSON metadata with project-owned immutable sidecars for large request bodies. */
final class RequestFiles {
    static JSONObject encode(Request request, File root, String prefix) throws JSONException {
        JSONObject json =
                new JSONObject()
                        .put("protocol", request.protocol().text)
                        .put("trailers", headerText(request.trailers()))
                        .put("method", request.method())
                        .put("url", request.uri())
                        .put("headers", headerText(request.headers()));
        if (request.content().length() <= MessageBody.MEMORY_LIMIT)
            json.put("body", Base64.encodeToString(request.body(), Base64.NO_WRAP));
        else {
            if (root == null)
                throw new JSONException("Large request requires project body storage");
            try {
                json.put("body_file", request.content().sidecar(root, prefix));
            } catch (IOException error) {
                throw new JSONException("Cannot save request body: " + error.getMessage());
            }
        }
        return json;
    }

    static Request decode(JSONObject json, File root, String prefix) throws Exception {
        MessageBody body;
        if (json.has("body_file")) {
            String name = json.getString("body_file");
            if (root == null || !name.matches("[a-zA-Z0-9-]+") || !name.startsWith(prefix))
                throw new IOException("Invalid saved request body reference");
            body = MessageBody.file(new File(root, name));
        } else body = MessageBody.of(Base64.decode(json.getString("body"), Base64.NO_WRAP));
        return new Request(
                json.getString("method"),
                uri(json.getString("url")),
                HistoryStore.headers(json.getString("headers")),
                body,
                Protocol.parse(json.optString("protocol", "HTTP/1.1")),
                HistoryStore.headers(json.optString("trailers", "")));
    }

    static Set<String> references(byte[] bytes) throws JSONException {
        JSONObject json =
                new JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        Set<String> names = new HashSet<>();
        original(json, names);
        JSONObject repeater = json.optJSONObject("repeater");
        if (repeater != null) {
            JSONArray tabs = repeater.optJSONArray("tabs");
            if (tabs != null)
                for (int i = 0; i < tabs.length(); i++) {
                    JSONObject tab = tabs.getJSONObject(i);
                    original(tab, names);
                    JSONObject live = tab.optJSONObject("history_live");
                    if (live != null) original(live, names);
                    JSONArray history = tab.optJSONArray("history");
                    if (history != null)
                        for (int j = 0; j < history.length(); j++)
                            original(history.getJSONObject(j), names);
                }
        }
        return names;
    }

    private static void original(JSONObject json, Set<String> names) {
        for (String key : List.of("original", "sent_request")) {
            JSONObject request = json.optJSONObject(key);
            if (request != null && request.has("body_file"))
                names.add(request.optString("body_file"));
        }
    }

    static void cleanup(File root, String prefix, Set<String> retained) {
        File[] files = root.listFiles();
        if (files != null)
            for (File file : files)
                if (file.isFile()
                        && file.getName().startsWith(prefix)
                        && !retained.contains(file.getName())) file.delete();
    }
}
