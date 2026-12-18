/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.utils;

import java.util.Arrays;
import java.util.List;

import org.hamcrest.Description;
import org.hamcrest.TypeSafeDiagnosingMatcher;
import org.json.JSONObject;
import org.skyscreamer.jsonassert.JSONCompare;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.skyscreamer.jsonassert.JSONCompareResult;

/**
 * Hamcrest matcher for asserting on the result of a {@link DiscoverResponse} without spelling out
 * the whole JSON-RPC response. It also validates that the JSON-RPC envelope of the response is
 * valid, and that the result is a {@code complete} result, as a discover result always is.
 *
 * <p>Start with {@link #discoverResponse()} and chain the conditions the response must meet:
 *
 * <pre>{@code
 * assertThat(response, discoverResponse().withSupportedVersions("2026-07-28", "2025-11-25")
 *                                        .withCapabilities(new JSONObject("{\"tools\": {\"listChanged\": false}}"))
 *                                        .withServerInfo(new JSONObject("{\"name\": \"mcp-server\", \"version\": \"1.0.0\"}"))
 *                                        .withCaching(0, "public"));
 * }</pre>
 *
 * <p>To assert on a JSON-RPC error use {@link JsonRpcResponseMatcher#jsonRpcResponse()}.
 */
public class DiscoverResponseMatcher extends TypeSafeDiagnosingMatcher<DiscoverResponse> {

    private List<String> expectedSupportedVersions;
    private JSONObject expectedCapabilities;
    private JSONObject expectedServerInfo;
    private Long expectedTtlMs;
    private String expectedCacheScope;

    private DiscoverResponseMatcher() {}

    /** Returns a matcher with no conditions other than that the response has a complete discover result. */
    public static DiscoverResponseMatcher discoverResponse() {
        return new DiscoverResponseMatcher();
    }

    /** Requires the {@code supportedVersions} of the result to be exactly the given versions, in order. */
    public DiscoverResponseMatcher withSupportedVersions(String... versions) {
        this.expectedSupportedVersions = Arrays.asList(versions);
        return this;
    }

    /** Requires the {@code capabilities} of the result to equal the given object, comparing with {@link JSONCompareMode#STRICT}. */
    public DiscoverResponseMatcher withCapabilities(JSONObject capabilities) {
        this.expectedCapabilities = capabilities;
        return this;
    }

    /** Requires the server info in the result {@code _meta} to equal the given object, comparing with {@link JSONCompareMode#STRICT}. */
    public DiscoverResponseMatcher withServerInfo(JSONObject serverInfo) {
        this.expectedServerInfo = serverInfo;
        return this;
    }

    /** Requires the {@code ttlMs} and the {@code cacheScope} of the result to equal the given values. */
    public DiscoverResponseMatcher withCaching(long ttlMs, String cacheScope) {
        this.expectedTtlMs = ttlMs;
        this.expectedCacheScope = cacheScope;
        return this;
    }

    @Override
    public void describeTo(Description description) {
        description.appendText("a valid complete discover response");
        String joiner = " with ";
        if (expectedSupportedVersions != null) {
            description.appendText(joiner).appendText("supported versions ").appendValue(expectedSupportedVersions);
            joiner = " and ";
        }
        if (expectedCapabilities != null) {
            description.appendText(joiner).appendText("capabilities ").appendText(expectedCapabilities.toString());
            joiner = " and ";
        }
        if (expectedServerInfo != null) {
            description.appendText(joiner).appendText("server info ").appendText(expectedServerInfo.toString());
            joiner = " and ";
        }
        if (expectedTtlMs != null) {
            description.appendText(joiner).appendText("ttlMs ").appendValue(expectedTtlMs)
                       .appendText(" and cacheScope ").appendValue(expectedCacheScope);
        }
    }

    @Override
    protected boolean matchesSafely(DiscoverResponse response, Description mismatch) {
        String envelopeProblem = JsonRpcEnvelopeValidation.validate(response);
        if (envelopeProblem != null) {
            mismatch.appendText("had an invalid JSON-RPC envelope, it ").appendText(envelopeProblem)
                    .appendText(": ").appendText(response.toString());
            return false;
        }
        if (response.getResult() == null) {
            mismatch.appendText("was a JSON-RPC error rather than a discover result: ").appendText(response.toString());
            return false;
        }
        if (!"complete".equals(response.getResultType())) {
            mismatch.appendText("resultType was ").appendValue(response.getResultType()).appendText(": ").appendText(response.toString());
            return false;
        }
        if (expectedSupportedVersions != null && !expectedSupportedVersions.equals(response.getSupportedVersions())) {
            mismatch.appendText("supported versions were ").appendValue(response.getSupportedVersions()).appendText(": ").appendText(response.toString());
            return false;
        }
        if (expectedCapabilities != null && !matchesJson("capabilities", expectedCapabilities, response.getCapabilities(), response, mismatch)) {
            return false;
        }
        if (expectedServerInfo != null && !matchesJson("server info", expectedServerInfo, response.getServerInfo(), response, mismatch)) {
            return false;
        }
        if (expectedTtlMs != null && !expectedTtlMs.equals(response.getTtlMs())) {
            mismatch.appendText("ttlMs was ").appendValue(response.getTtlMs()).appendText(": ").appendText(response.toString());
            return false;
        }
        if (expectedCacheScope != null && !expectedCacheScope.equals(response.getCacheScope())) {
            mismatch.appendText("cacheScope was ").appendValue(response.getCacheScope()).appendText(": ").appendText(response.toString());
            return false;
        }
        return true;
    }

    private static boolean matchesJson(String name, JSONObject expected, JSONObject actual, DiscoverResponse response, Description mismatch) {
        if (actual == null) {
            mismatch.appendText("had no ").appendText(name).appendText(": ").appendText(response.toString());
            return false;
        }
        try {
            JSONCompareResult comparison = JSONCompare.compareJSON(expected.toString(), actual.toString(), JSONCompareMode.STRICT);
            if (comparison.failed()) {
                mismatch.appendText(name).appendText(" differed: ").appendText(comparison.getMessage());
                return false;
            }
        } catch (Exception e) {
            mismatch.appendText(name).appendText(" could not be compared: ").appendText(e.toString());
            return false;
        }
        return true;
    }
}
