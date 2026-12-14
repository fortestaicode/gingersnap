package io.frankheat.gingersnap;

import java.util.Locale;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Immutable interception criteria. New matchers belong here, independently of queue and UI code. */
public record InterceptPolicy(
        boolean requests,
        boolean responses,
        String hostContains,
        boolean inScope,
        ScopeRules scope,
        InterceptFilters requestFilters,
        InterceptFilters responseFilters) {
    public InterceptPolicy(
            boolean requests,
            boolean responses,
            String hostContains,
            boolean inScope,
            ScopeRules scope) {
        this(
                requests,
                responses,
                hostContains,
                inScope,
                scope,
                InterceptFilters.ALL,
                InterceptFilters.ALL);
    }

    public InterceptPolicy(boolean requests, boolean responses, String hostContains) {
        this(requests, responses, hostContains, false, ScopeRules.EMPTY);
    }

    public enum Stage {
        REQUEST,
        RESPONSE
    }

    public InterceptPolicy {
        java.util.Objects.requireNonNull(scope);
        java.util.Objects.requireNonNull(requestFilters);
        java.util.Objects.requireNonNull(responseFilters);
        hostContains = hostContains == null ? "" : hostContains.trim().toLowerCase(Locale.ROOT);
    }

    public static InterceptPolicy defaults() {
        return new InterceptPolicy(true, false, "");
    }

    public boolean matches(Stage stage, Request request, Response response) {
        InterceptFilters filters = stage == Stage.REQUEST ? requestFilters : responseFilters;
        return (stage == Stage.REQUEST ? requests : responses)
                && (!inScope || scope.contains(request.uri()))
                && request.uri().getHost().toLowerCase(Locale.ROOT).contains(hostContains)
                && filters.matches(request, response, scope, stage == Stage.RESPONSE);
    }
}
