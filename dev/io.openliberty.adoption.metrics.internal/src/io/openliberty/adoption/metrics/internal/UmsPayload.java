/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.adoption.metrics.internal;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Builds the JSON body for <code>POST /api/v1/event</code> of the IBM Usage Metering Service.
 * Always <code>metricType</code> <code>ADOPTION</code>; the flat legacy format is not used because
 * UMS converts it to CONTRACTUAL.
 */
final class UmsPayload {

    /** ReadyTool Cloud Annotations productID. A hash or any other value is rejected by Software Central. */
    static final String PRODUCT_ID_OPEN_LIBERTY = "faee6552d7104cc49c4cc1222ff6ea32";
    static final String PRODUCT_ID_WEBSPHERE_LIBERTY = "63a2a4dfc91f4485994c7aab94c55ab1";

    private UmsPayload() {
    }

    /**
     * Payload that refers to an <code>IBMServiceMeterDefinition</code> by <code>mappingId</code>.
     * Product, metric and type come from the CR; every collected attribute is sent as a plain field
     * and is reported when the CR lists it in <code>breakdownDefs.groupBy</code>.
     */
    static String mapped(String mappingId, Map<String, Object> attributes, long timestampMillis) {
        StringBuilder sb = new StringBuilder();
        sb.append("[{\"mappingId\":").append(PayloadWriter.quote(mappingId));
        sb.append(",\"instances\":[{\"metrics\":[{");
        sb.append("\"measurementTimestamp\":").append(PayloadWriter.quote(timestamp(timestampMillis)));
        sb.append(",\"metricQuantity\":1");
        for (Map.Entry<String, Object> e : attributes.entrySet()) {
            sb.append(',').append(PayloadWriter.quote(e.getKey())).append(':');
            Object v = e.getValue();
            sb.append(v instanceof Number ? v.toString() : PayloadWriter.quote(String.valueOf(v)));
        }
        return sb.append("}]}]}]").toString();
    }

    /** Payload that needs no CR: everything UMS needs travels in the request. */
    static String standalone(String productId, String productName, String instanceId, long timestampMillis) {
        StringBuilder sb = new StringBuilder();
        sb.append("[{\"instances\":[{\"instanceId\":").append(PayloadWriter.quote(instanceId));
        sb.append(",\"metrics\":[{\"productId\":").append(PayloadWriter.quote(productId));
        sb.append(",\"productName\":").append(PayloadWriter.quote(productName));
        sb.append(",\"metricName\":").append(PayloadWriter.quote(PayloadWriter.METRIC_NAME));
        sb.append(",\"metricQuantity\":1,\"metricType\":\"ADOPTION\"");
        sb.append(",\"measurementTimestamp\":").append(PayloadWriter.quote(timestamp(timestampMillis)));
        return sb.append("}]}]}]").toString();
    }

    /** UTC, whole seconds, as accepted in the UMS tests: 2026-11-12T00:00:00Z. */
    static String timestamp(long millis) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        return fmt.format(new Date(millis));
    }
}
