package io.frankheat.gingersnap;

import org.json.*;
import java.nio.charset.StandardCharsets;
import java.io.File;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Persisted editor state; stored as a file to avoid CursorWindow/Binder size limits. */
public record Workspace(
        String address,
        String repeaterUrl,
        String repeaterRaw,
        String scope,
        Request original,
        String response,
        BrowserState browser,
        String responseId,
        RepeaterTabs.State repeater) {
    static final String DEFAULT_ADDRESS = "https://example.com";

    public Workspace(
            String address,
            String repeaterUrl,
            String repeaterRaw,
            String scope,
            Request original,
            String response,
            BrowserState browser,
            String responseId) {
        this(
                address,
                repeaterUrl,
                repeaterRaw,
                scope,
                original,
                response,
                browser,
                responseId,
                RepeaterTabs.legacy(repeaterUrl, repeaterRaw, original, response, responseId));
    }

    Workspace withRepeater(RepeaterTabs.State state) {
        var active =
                state.tabs().stream()
                        .filter(t -> t.id().equals(state.selected()))
                        .findFirst()
                        .orElse(state.tabs().get(0));
        return new Workspace(
                address,
                active.url(),
                active.raw(),
                scope,
                active.original(),
                active.response(),
                browser,
                active.responseId(),
                state);
    }

    public Workspace(
            String address,
            String repeaterUrl,
            String repeaterRaw,
            String scope,
            Request original,
            String response,
            BrowserState browser) {
        this(address, repeaterUrl, repeaterRaw, scope, original, response, browser, "");
    }

    public Workspace(
            String address,
            String repeaterUrl,
            String repeaterRaw,
            String scope,
            Request original,
            String response) {
        this(
                address,
                repeaterUrl,
                repeaterRaw,
                scope,
                original,
                response,
                BrowserState.legacy(address));
    }

    public static Workspace empty() {
        return new Workspace(
                DEFAULT_ADDRESS, RepeaterTabs.DEFAULT_URL, RepeaterTabs.DEFAULT_RAW, "", null, "");
    }

    public byte[] encode() throws JSONException {
        return encode(null, "");
    }

    byte[] encode(File root, String project) throws JSONException {
        JSONObject json =
                new JSONObject()
                        .put("address", address)
                        .put("url", repeaterUrl)
                        .put("raw", repeaterRaw)
                        .put("scope", scope)
                        .put("response", response)
                        .put("response_id", responseId);
        JSONArray tabs = new JSONArray();
        for (BrowserState.Tab tab : browser.tabs())
            tabs.put(
                    new JSONObject()
                            .put("id", tab.id())
                            .put("url", tab.url())
                            .put("title", tab.title())
                            .put("page", tab.hasPage())
                            .put("desktop", tab.desktop()));
        json.put("browser", new JSONObject().put("selected", browser.selected()).put("tabs", tabs));
        if (original != null)
            json.put("original", RequestFiles.encode(original, root, project + "-workspace-body-"));
        JSONArray drafts = new JSONArray();
        for (var d : repeater.tabs()) {
            JSONObject tab =
                    new JSONObject()
                            .put("id", d.id())
                            .put("number", d.number())
                            .put("name", d.name())
                            .put("url", d.url())
                            .put("raw", d.raw())
                            .put("response", d.response())
                            .put("response_id", d.responseId())
                            .put("response_selected", d.responseSelected())
                            .put("draft_mode", d.draftMode().name())
                            .put("response_error", d.error());
            JSONArray history = new JSONArray();
            for (var version : d.history()) history.put(versionJson(version, root, project));
            tab.put("history", history).put("history_cursor", d.cursor());
            if (d.live() != null) tab.put("history_live", versionJson(d.live(), root, project));
            if (d.original() != null)
                tab.put(
                        "original",
                        RequestFiles.encode(d.original(), root, project + "-workspace-body-"));
            drafts.put(tab);
        }
        json.put(
                "repeater",
                new JSONObject()
                        .put("tabs", drafts)
                        .put("selected", repeater.selected())
                        .put("next_number", repeater.nextNumber()));
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static Workspace decode(byte[] bytes) throws Exception {
        return decode(bytes, null, "");
    }

    static Workspace decode(byte[] bytes, File root, String project) throws Exception {
        JSONObject json = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        Request original = null;
        if (json.has("original")) {
            JSONObject r = json.getJSONObject("original");
            original = RequestFiles.decode(r, root, project + "-workspace-body-");
        }
        Workspace fallback = empty();
        String address = json.optString("address", fallback.address);
        BrowserState browser = BrowserState.legacy(address);
        if (json.has("browser")) {
            JSONObject b = json.getJSONObject("browser");
            JSONArray tabs = b.optJSONArray("tabs");
            java.util.List<BrowserState.Tab> list = new java.util.ArrayList<>();
            if (tabs != null)
                for (int i = 0; i < Math.min(tabs.length(), BrowserState.MAX_TABS); i++) {
                    JSONObject t = tabs.optJSONObject(i);
                    if (t != null)
                        list.add(
                                new BrowserState.Tab(
                                        t.optString("id"),
                                        t.optString("url"),
                                        t.optString("title"),
                                        t.optBoolean("page"),
                                        t.optBoolean("desktop", false)));
                }
            browser = new BrowserState(list, b.optString("selected"));
        }
        String url = json.optString("url", fallback.repeaterUrl),
                raw = json.optString("raw", fallback.repeaterRaw),
                response = json.optString("response", ""),
                responseId = json.optString("response_id", "");
        RepeaterTabs.State repeater = RepeaterTabs.legacy(url, raw, original, response, responseId);
        if (json.has("repeater")) {
            JSONObject r = json.getJSONObject("repeater");
            JSONArray array = r.optJSONArray("tabs");
            java.util.List<RepeaterTabs.Draft> drafts = new java.util.ArrayList<>();
            if (array != null)
                for (int i = 0; i < array.length(); i++) {
                    JSONObject t = array.getJSONObject(i);
                    Request request =
                            t.has("original")
                                    ? RequestFiles.decode(
                                            t.getJSONObject("original"),
                                            root,
                                            project + "-workspace-body-")
                                    : null;
                    java.util.List<RepeaterTabs.Version> history = new java.util.ArrayList<>();
                    JSONArray versions = t.optJSONArray("history");
                    if (versions != null)
                        for (int j = 0; j < versions.length(); j++)
                            history.add(readVersion(versions.getJSONObject(j), root, project));
                    drafts.add(
                            new RepeaterTabs.Draft(
                                    t.getString("id"),
                                    t.getLong("number"),
                                    t.optString("name", ""),
                                    t.optString("url", RepeaterTabs.DEFAULT_URL),
                                    t.optString("raw", RepeaterTabs.DEFAULT_RAW),
                                    request,
                                    t.optString("response", ""),
                                    t.optString("response_id", ""),
                                    t.optBoolean("response_selected", false),
                                    HttpMessageDocument.Mode.valueOf(
                                            t.optString("draft_mode", "RAW")),
                                    t.optString("response_error", ""),
                                    history,
                                    t.optInt("history_cursor", -1),
                                    t.has("history_live")
                                            ? readVersion(
                                                    t.getJSONObject("history_live"), root, project)
                                            : null));
                }
            repeater =
                    new RepeaterTabs(
                                    new RepeaterTabs.State(
                                            drafts,
                                            r.optString("selected"),
                                            r.optLong("next_number", 1)))
                            .snapshot();
        }
        return new Workspace(
                address,
                url,
                raw,
                json.optString("scope", ""),
                original,
                response,
                browser,
                responseId,
                repeater);
    }

    private static JSONObject versionJson(RepeaterTabs.Version v, File root, String project)
            throws JSONException {
        JSONObject json =
                new JSONObject()
                        .put("key", v.key())
                        .put("url", v.url())
                        .put("raw", v.raw())
                        .put("response", v.response())
                        .put("response_id", v.responseId())
                        .put("mode", v.mode().name())
                        .put("error", v.error());
        if (v.sentRequest() != null)
            json.put(
                    "sent_request",
                    RequestFiles.encode(v.sentRequest(), root, project + "-workspace-body-"));
        if (v.original() != null)
            json.put(
                    "original",
                    RequestFiles.encode(v.original(), root, project + "-workspace-body-"));
        return json;
    }

    private static RepeaterTabs.Version readVersion(JSONObject json, File root, String project)
            throws Exception {
        return new RepeaterTabs.Version(
                json.getString("key"),
                json.getString("url"),
                json.getString("raw"),
                json.has("original")
                        ? RequestFiles.decode(
                                json.getJSONObject("original"), root, project + "-workspace-body-")
                        : null,
                json.optString("response"),
                json.optString("response_id"),
                HttpMessageDocument.Mode.valueOf(json.optString("mode", "RAW")),
                json.optString("error"),
                json.has("sent_request")
                        ? RequestFiles.decode(
                                json.getJSONObject("sent_request"),
                                root,
                                project + "-workspace-body-")
                        : null);
    }
}
