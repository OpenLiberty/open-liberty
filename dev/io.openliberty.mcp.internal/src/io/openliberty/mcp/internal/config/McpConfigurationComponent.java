/*******************************************************************************
 * Copyright (c) 2025, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.config;

import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.stream.Collectors;

import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.ffdc.annotation.FFDCIgnore;
import com.ibm.ws.kernel.productinfo.ProductInfo;

import io.openliberty.mcp.internal.McpProtocolVersion;
import io.openliberty.mcp.internal.responses.McpInitializeResult.ServerInfo;

/**
 * Configuration for the MCP Server feature.
 * This component stores its configuration and publishes itself as a service.
 * The McpServerApplicationTracker compares this with Application services to
 * determine which application this configuration belongs to.
 */
@Component(service = McpConfigurationComponent.class,
           configurationPid = "io.openliberty.mcp.internal.config.McpConfigurationComponent",
           configurationPolicy = org.osgi.service.component.annotations.ConfigurationPolicy.REQUIRE)
public class McpConfigurationComponent {

    private static final TraceComponent tc = Tr.register(McpConfigurationComponent.class);

    private volatile McpServerConfigProps config;
    private volatile String servicePid;

    private static final String CFG_TOOL_LIST_TTL = "toolListTtl";
    private static final String CFG_ENABLE_ENDPOINT = "enableEndpoint";
    private static final String CFG_MINIMUM_PROTOCOL_VERSION = "minProtocolVersion";
    private static final String CFG_MAXIMUM_PROTOCOL_VERSION = "maxProtocolVersion";

    @Activate
    protected void activate(Map<String, Object> properties) {
        processConfig(properties);
    }

    @Modified
    protected void modified(Map<String, Object> properties) {
        processConfig(properties);
    }

    @Deactivate
    protected void deactivate() {
        this.servicePid = null;
        this.config = null;
    }

    private void processConfig(Map<String, Object> properties) {
        this.servicePid = (String) properties.get("service.pid");
        String moduleName = (String) properties.get("moduleName");
        String path = (String) properties.get("path");
        boolean stateless = (boolean) properties.get("stateless");
        long asyncTimeout = (long) properties.get("asyncTimeout");
        long toolListTtl = (long) properties.get(CFG_TOOL_LIST_TTL);
        Duration sessionTimeout = Duration.ofSeconds((Long) properties.get("sessionTimeout"));
        McpConfig.EnableEndpoint enableEndpoint = parseEnableEndpoint(properties);

        // Parse flattened serverInfo properties (ibm:flat="true" in metatype.xml)
        ServerInfo serverInfo = parseServerInfo(properties);

        // minProtocolVersion and maxProtocolVersion are beta. Because the metatype provides
        // defaults, the properties are always present, so they are only read when running a beta runtime.
        // Otherwise the defaults are used (minimum 2025-03-26, maximum 2025-11-25).
        McpProtocolVersion minProtocolVersion = null;
        McpProtocolVersion maxProtocolVersion = null;
        if (ProductInfo.getBetaEdition()) {
            minProtocolVersion = parseProtocolVersion(properties, CFG_MINIMUM_PROTOCOL_VERSION);
            maxProtocolVersion = parseProtocolVersion(properties, CFG_MAXIMUM_PROTOCOL_VERSION);

            McpProtocolVersion effectiveMinimum = minProtocolVersion != null ? minProtocolVersion : McpServerConfigProps.defaultMinimum();
            McpProtocolVersion effectiveMaximum = maxProtocolVersion != null ? maxProtocolVersion : McpServerConfigProps.defaultMaximum();
            if (!effectiveMinimum.isBetween(McpServerConfigProps.defaultMinimum(), effectiveMaximum)) {
                Tr.error(tc, "CWMCM0046E.protocol.version.range.invalid", effectiveMinimum.getVersion(), effectiveMaximum.getVersion());
                minProtocolVersion = null;
                maxProtocolVersion = null;
            }
        }

        this.config = new McpServerConfigProps(stateless, moduleName, path, servicePid, sessionTimeout, serverInfo, asyncTimeout,
                                               toolListTtl, minProtocolVersion, maxProtocolVersion, enableEndpoint);
    }

    /**
     * Parse the enableEndpoint attribute, which is one of "true", "auto" or "false".
     * An attribute which is missing, empty or only whitespace is treated as not set.
     * Logs a warning and returns {@code auto} if the value is not valid.
     *
     * @param properties the configuration properties
     * @return the configured value, or {@code auto} if the attribute is not set or not valid
     */
    @FFDCIgnore(NoSuchElementException.class)
    private McpConfig.EnableEndpoint parseEnableEndpoint(Map<String, Object> properties) {
        String value = (String) properties.get(CFG_ENABLE_ENDPOINT);
        if (value == null || value.isBlank()) {
            return McpConfig.EnableEndpoint.AUTO;
        }
        try {
            return McpConfig.EnableEndpoint.fromString(value);
        } catch (NoSuchElementException e) {
            String validValues = Arrays.stream(McpConfig.EnableEndpoint.values())
                                       .map(v -> v.name().toLowerCase())
                                       .collect(Collectors.joining(", "));
            Tr.warning(tc, "CWMCM0047W.enable.endpoint.invalid", value, validValues);
            return McpConfig.EnableEndpoint.AUTO;
        }
    }

    /**
     * Parse a protocol version attribute, which is either "latest" or a supported protocol version.
     * An attribute which is missing, empty or only whitespace is treated as not set.
     * Logs an error and returns null if the value is not valid. The caller then uses the default for that attribute.
     *
     * @param properties the configuration properties
     * @param attributeName the name of the attribute to read
     * @return the protocol version, or null if the attribute is not set or not valid
     */
    @FFDCIgnore(NoSuchElementException.class)
    private McpProtocolVersion parseProtocolVersion(Map<String, Object> properties, String attributeName) {
        String value = (String) properties.get(attributeName);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return McpServerConfigProps.parseProtocolVersion(value.trim());
        } catch (NoSuchElementException e) {
            String supportedValues = McpServerConfigProps.LATEST + ", "
                                     + Arrays.stream(McpProtocolVersion.availableValues())
                                             .map(McpProtocolVersion::getVersion)
                                             .collect(Collectors.joining(", "));
            Tr.error(tc, "CWMCM0045E.protocol.version.invalid", attributeName, value, supportedValues);
            return null;
        }
    }

    /**
     * Parse the server info configuration from flattened properties.
     * With ibm:flat="true", nested properties arrive as "info.0.name", "info.0.version", etc...
     *
     * @param properties the configuration properties
     * @return the ServerInfo object with configured or default values
     */
    private ServerInfo parseServerInfo(Map<String, Object> properties) {
        String name = (String) properties.get("info.0.name");
        String title = (String) properties.get("info.0.title");
        String version = (String) properties.get("info.0.version");
        String description = (String) properties.get("info.0.description");

        return new ServerInfo(name, title, version, description);
    }

    public McpServerConfigProps getConfigProps() {
        return config;
    }

    public String getServicePid() {
        return servicePid;
    }

}