package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.URI;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

public class InterceptFiltersTest {
    private Request request(String method, String path) {
        return new Request(
                method, URI.create("https://api.example.com" + path), List.of(), new byte[0]);
    }

    private Response response(int status, String type) {
        return new Response(
                status,
                "OK",
                type.isEmpty() ? List.of() : List.of(new Header("Content-Type", type)),
                new byte[0]);
    }

    private InterceptFilters filters(
            List<String> paths,
            List<String> excluded,
            Set<String> methods,
            Set<String> extensions,
            Set<String> hidden,
            Set<String> statuses,
            Set<String> types,
            Set<String> hiddenTypes) {
        return new InterceptFilters(
                false,
                List.of("*.example.com"),
                List.of("admin.example.com"),
                paths,
                excluded,
                methods,
                extensions,
                hidden,
                statuses,
                types,
                hiddenTypes);
    }

    @Test
    public void emptyCriteriaKeepEveryMethodPathExtensionAndMediaType() {
        for (String method : List.of("GET", "POST", "CUSTOM"))
            assertTrue(
                    InterceptFilters.ALL.matches(
                            request(method, "/api"), null, ScopeRules.EMPTY, false));
        assertTrue(
                InterceptFilters.ALL.matches(
                        request("GET", "/file"), response(503, ""), ScopeRules.EMPTY, true));
        assertFalse(
                InterceptFilters.ALL.matches(
                        request("GET", "/file"), null, ScopeRules.EMPTY, true));
    }

    @Test
    public void fieldsCombineWithAndValuesCombineWithOrAndExclusionsWin() {
        var f =
                filters(
                        List.of("/api/", "/v2/"),
                        List.of("/api/private"),
                        Set.of("POST", "PUT"),
                        Set.of("json", "xml"),
                        Set.of("xml"),
                        Set.of(),
                        Set.of(),
                        Set.of());
        assertTrue(f.matches(request("POST", "/api/data.json"), null, ScopeRules.EMPTY, false));
        assertTrue(f.matches(request("PUT", "/v2/data.json"), null, ScopeRules.EMPTY, false));
        for (Request r :
                List.of(
                        request("GET", "/api/data.json"),
                        request("POST", "/other/data.json"),
                        request("POST", "/api/private/data.json"),
                        request("POST", "/api/data.xml"),
                        request("POST", "/api/data.css"),
                        new Request(
                                "POST",
                                URI.create("https://admin.example.com/api/data.json"),
                                List.of(),
                                new byte[0])))
            assertFalse(r.uri().toString(), f.matches(r, null, ScopeRules.EMPTY, false));
    }

    @Test
    public void pathPrefixesAreCaseSensitiveSupportWildcardsAndExcludeQueries() {
        var f =
                filters(
                        List.of("/api/?/items"),
                        List.of("/api/*/items/private"),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of());
        assertTrue(
                f.matches(request("GET", "/api/1/items.json?q=x"), null, ScopeRules.EMPTY, false));
        assertFalse(f.matches(request("GET", "/API/1/items"), null, ScopeRules.EMPTY, false));
        assertFalse(f.matches(request("GET", "/api/12/items"), null, ScopeRules.EMPTY, false));
        assertFalse(
                f.matches(request("GET", "/api/1/items/private"), null, ScopeRules.EMPTY, false));
        assertFalse(
                f.matches(
                        request("GET", "/other?path=/api/1/items"), null, ScopeRules.EMPTY, false));
    }

    @Test
    public void responseStatusClassesAndSpecificCodesAreAlternatives() {
        var f =
                filters(
                        List.of(),
                        List.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of("3XX", "401"),
                        Set.of(),
                        Set.of());
        for (int status : new int[] {301, 307, 399, 401})
            assertTrue(
                    f.matches(request("GET", "/"), response(status, ""), ScopeRules.EMPTY, true));
        for (int status : new int[] {200, 400, 403, 500})
            assertFalse(
                    f.matches(request("GET", "/"), response(status, ""), ScopeRules.EMPTY, true));
        assertTrue(f.matches(request("GET", "/"), null, ScopeRules.EMPTY, false));
    }

    @Test
    public void mediaTypesIgnoreParametersAndCaseAndApplyWildcardExclusions() {
        var f =
                filters(
                        List.of(),
                        List.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of("application/*", "TEXT/HTML"),
                        Set.of("application/octet-stream"));
        assertTrue(
                f.matches(
                        request("GET", "/"),
                        response(200, "Application/JSON; charset=UTF-8"),
                        ScopeRules.EMPTY,
                        true));
        assertTrue(
                f.matches(
                        request("GET", "/"),
                        response(200, "text/html; charset=utf-8"),
                        ScopeRules.EMPTY,
                        true));
        for (String type : List.of("image/png", "application/octet-stream", ""))
            assertFalse(
                    f.matches(request("GET", "/"), response(200, type), ScopeRules.EMPTY, true));
        var hide =
                filters(
                        List.of(),
                        List.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of("image/*", "font/*"));
        assertFalse(
                hide.matches(
                        request("GET", "/"),
                        response(200, "image/svg+xml"),
                        ScopeRules.EMPTY,
                        true));
        assertTrue(hide.matches(request("GET", "/"), response(200, ""), ScopeRules.EMPTY, true));
    }

    @Test
    public void stagesAndScopeFlagsAreIndependentAndLegacyScopeStillRestrictsBoth() {
        var req =
                filters(
                                List.of(),
                                List.of(),
                                Set.of(),
                                Set.of(),
                                Set.of("js"),
                                Set.of(),
                                Set.of(),
                                Set.of())
                        .withScope(true);
        var res =
                filters(
                        List.of(),
                        List.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of("2xx"),
                        Set.of("application/json"),
                        Set.of());
        var scope = new ScopeRules(List.of("api.example.com/private"), List.of());
        var policy = new InterceptPolicy(true, true, "", false, scope, req, res);
        Request outside = request("GET", "/outside.js");
        assertFalse(policy.matches(InterceptPolicy.Stage.REQUEST, outside, null));
        assertTrue(
                policy.matches(
                        InterceptPolicy.Stage.RESPONSE,
                        outside,
                        response(200, "application/json")));
        assertFalse(
                new InterceptPolicy(true, true, "", true, scope, req, res)
                        .matches(
                                InterceptPolicy.Stage.RESPONSE,
                                outside,
                                response(200, "application/json")));
    }

    @Test
    public void normalizationValidationAndDefensiveCopiesKeepPoliciesStable() {
        var mutable = new ArrayList<>(List.of("/api"));
        var f =
                filters(
                        mutable,
                        List.of(),
                        Set.of("post"),
                        Set.of(".JSON"),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of());
        mutable.clear();
        assertEquals(List.of("/api"), f.paths);
        assertEquals(Set.of("POST"), f.methods);
        assertEquals(Set.of("json"), f.extensions);
        assertThrows(UnsupportedOperationException.class, () -> f.paths.add("/x"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        filters(
                                List.of("api"),
                                List.of(),
                                Set.of(),
                                Set.of(),
                                Set.of(),
                                Set.of(),
                                Set.of(),
                                Set.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        filters(
                                List.of(),
                                List.of(),
                                Set.of(),
                                Set.of(),
                                Set.of(),
                                Set.of("999"),
                                Set.of(),
                                Set.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        filters(
                                List.of(),
                                List.of(),
                                Set.of(),
                                Set.of(),
                                Set.of(),
                                Set.of(),
                                Set.of("json"),
                                Set.of()));
    }
}
