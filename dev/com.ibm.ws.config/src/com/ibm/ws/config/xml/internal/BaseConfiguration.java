/*******************************************************************************
 * Copyright (c) 2010, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 * 
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     IBM Corporation - initial API and implementation
 *******************************************************************************/

package com.ibm.ws.config.xml.internal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.websphere.ras.annotation.Sensitive;
import com.ibm.ws.config.admin.ConfigID;
import com.ibm.ws.config.xml.LibertyVariable;
import com.ibm.ws.config.xml.internal.XMLConfigParser.MergeBehavior;
import com.ibm.ws.config.xml.internal.variables.ConfigVariable;
import com.ibm.wsspi.kernel.service.location.WsResource;

class BaseConfiguration {

    private static final TraceComponent tc = Tr.register(BaseConfiguration.class, XMLConfigConstants.TR_GROUP, XMLConfigConstants.NLS_PROPS);
    
    /**
     * Default quiesce timeout value in milliseconds.
     * This is the timeout used when no quiesceTimeout attribute is specified in server.xml.
     */
    public static final long DEFAULT_QUIESCE_TIMEOUT_MILLIS = 30000L;

    /**
     * Minimum configurable quiesce timeout value in milliseconds. A value of 0 means the server does not wait for in-flight work during quiesce.
     */
    public static final long MINIMUM_QUIESCE_TIMEOUT_MILLIS = 0L;

    private String description;
    private long quiesceTimeout = DEFAULT_QUIESCE_TIMEOUT_MILLIS;
    
    /**
     * Tracks whether quiesceTimeout was explicitly configured in server.xml.
     * True if the user specified a quiesceTimeout attribute, false if using the default.
     */
    private boolean quiesceTimeoutExplicitlyConfigured = false;

    protected long lastModified = -1;

    private final List<WsResource> includes = new ArrayList<WsResource>();

    protected final Map<String, List<ConfigVariable>> variables = new HashMap<String, List<ConfigVariable>>();

    // Only SimpleElements (corresponding directly to server xml elements) are stored here
    protected final Map<String, ConfigurationList<SimpleElement>> configurationMap = new ConcurrentHashMap<String, ConfigurationList<SimpleElement>>();

    public BaseConfiguration() {
    }

    protected ConfigurationList<SimpleElement> getConfigurationList(String name) {
        ConfigurationList<SimpleElement> list = configurationMap.get(name);
        if (list == null) {
            list = new ConfigurationList<SimpleElement>();
            configurationMap.put(name, list);
        }
        return list;
    }

    public void addConfigElement(SimpleElement configElement) {
        ConfigurationList<SimpleElement> list = getConfigurationList(configElement.getNodeName());
        list.add(configElement);
    }

    public void append(BaseConfiguration in) {
        add(in);
    }

    public void add(BaseConfiguration in) {
        if (in != null) {
            for (Map.Entry<String, ConfigurationList<SimpleElement>> entry : in.configurationMap.entrySet()) {
                ConfigurationList<SimpleElement> list = getConfigurationList(entry.getKey());
                list.add(entry.getValue());
            }
            for (Map.Entry<String, List<ConfigVariable>> entry : in.variables.entrySet()) {
                getVariableEntry(entry.getKey()).addAll(entry.getValue());
            }
        }
    }

    public void remove(BaseConfiguration in) {
        if (in != null) {
            for (Map.Entry<String, ConfigurationList<SimpleElement>> entry : in.configurationMap.entrySet()) {
                ConfigurationList<SimpleElement> list = getConfigurationList(entry.getKey());
                list.remove(entry.getValue());
            }
            for (Map.Entry<String, List<ConfigVariable>> entry : in.variables.entrySet()) {
                getVariableEntry(entry.getKey()).removeAll(entry.getValue());
            }
        }
    }

    public boolean remove(String name, String id) {
        ConfigurationList<SimpleElement> list = getConfigurationList(name);
        return list.remove(id);
    }

    public Set<String> getConfigurationNames() {
        Set<String> names = new HashSet<String>();
        getConfigurationNames(names);
        getDefaultConfigurationNames(names);
        return names;
    }

    void getDefaultConfigurationNames(Set<String> names) {
        // no-op unless overridden in subclass
    }

    void getConfigurationNames(Set<String> names) {
        for (Map.Entry<String, ConfigurationList<SimpleElement>> entry : configurationMap.entrySet()) {
            ConfigurationList<SimpleElement> list = entry.getValue();
            if (!list.isEmpty()) {
                names.add(entry.getKey());
            }
        }
    }

    public boolean hasId(String pid) {
        ConfigurationList<SimpleElement> list = configurationMap.get(pid);
        if (list == null || !list.hasId()) {
            return defaultConfigurationHasId(pid);
        }
        return true;
    }

    boolean defaultConfigurationHasId(String pid) {
        // no-op unless overridden in subclass
        return false;
    }

    // Depends on there not being an id specified on the singleton. There are no
    // guarantees here, so this should really go away.
    void getSingletonNames(Set<String> singletons) {
        for (Map.Entry<String, ConfigurationList<SimpleElement>> entry : configurationMap.entrySet()) {
            ConfigurationList<SimpleElement> list = entry.getValue();
            if (!list.isEmpty() && !list.hasId()) {
                singletons.add(entry.getKey());
            }
        }
    }

    void getFactoryNames(Set<String> singletons) {
        for (Map.Entry<String, ConfigurationList<SimpleElement>> entry : configurationMap.entrySet()) {
            ConfigurationList<SimpleElement> list = entry.getValue();
            if (!list.isEmpty() && list.hasId()) {
                singletons.add(entry.getKey());
            }
        }
    }

    List<SimpleElement> getSingletonElements(String pid, String alias) {
        if (pid == null) {
            throw new IllegalArgumentException("pid cannot be null");
        }

        List<SimpleElement> elements = null;

        ConfigurationList<SimpleElement> list = null;
        list = configurationMap.get(pid);
        if (list != null) {
            elements = list.collectElements(elements);
        }
        if (alias != null) {
            list = configurationMap.get(alias);
            if (list != null) {
                elements = list.collectElements(elements);
            }
        }

        return (elements == null) ? Collections.<SimpleElement> emptyList() : elements;
    }

    public SingletonElement getSingleton(String pid, String alias) throws ConfigMergeException {
        return getSingleton(pid, alias, true);
    }

    /**
     * @param pid
     * @param alias
     * @param includeOverrides - If false, do not include elements marked merge_when_exists
     * @return
     * @throws ConfigMergeException
     */
    public SingletonElement getSingleton(String pid, String alias, boolean includeOverrides) throws ConfigMergeException {
        List<SimpleElement> elements = getSingletonElements(pid, alias);
        if (elements.isEmpty()) {
            return null;
        } else {
            if (!includeOverrides) {
                // New behavior -- if we find *any* default instance that is not marked merge_when_exists, return everything
                boolean found = false;
                for (SimpleElement element : elements) {
                    if (element.mergeBehavior != MergeBehavior.MERGE_WHEN_EXISTS) {
                        found = true;
                        break;
                    }
                }
                if (!found)
                    return null;
            }

            return new SingletonElement(elements, pid);
        }
    }

    List<SimpleElement> getFactoryElements(String pid, String alias, String id) {
        if (pid == null) {
            throw new IllegalArgumentException("pid cannot be null");
        }
        if (id == null) {
            throw new IllegalArgumentException("id cannot be null");
        }

        List<SimpleElement> elements = null;

        ConfigurationList<SimpleElement> list = null;
        list = configurationMap.get(pid);
        if (list != null) {
            elements = list.collectElementsWithId(id, elements);
        }
        if (alias != null) {
            list = configurationMap.get(alias);
            if (list != null) {
                elements = list.collectElementsWithId(id, elements);
            }
        }

        return (elements == null) ? Collections.<SimpleElement> emptyList() : elements;
    }

    public FactoryElement getFactoryInstance(String pid, String alias, String id) throws ConfigMergeException {
        return getFactoryInstance(pid, alias, id, true);
    }

    /**
     * @param pid
     * @param alias
     * @param id
     * @param includeOverrides - If false, do not include elements marked merge_when_exists
     * @return
     */
    public FactoryElement getFactoryInstance(String pid, String alias, String id, boolean includeOverrides) throws ConfigMergeException {
        List<SimpleElement> elements = getFactoryElements(pid, alias, id);
        if (elements.isEmpty()) {
            return null;
        } else {
            if (!includeOverrides) {
                // New behavior -- if we find *any* default instance that is not marked merge_when_exists, return everything
                boolean found = false;
                for (SimpleElement element : elements) {
                    if (element.mergeBehavior != MergeBehavior.MERGE_WHEN_EXISTS) {
                        found = true;
                        break;
                    }
                }
                if (!found)
                    return null;
            }

            return new FactoryElement(elements, pid, id);
        }
    }

    Map<ConfigID, List<SimpleElement>> getAllFactoryElements(String pid, String alias, String defaultId) {
        if (pid == null) {
            throw new IllegalArgumentException("pid cannot be null");
        }

        Map<ConfigID, List<SimpleElement>> map = null;

        ConfigurationList<SimpleElement> list = null;
        list = configurationMap.get(pid);
        if (list != null) {
            map = list.collectElementsById(map, defaultId, pid);
        }
        if (alias != null) {
            list = configurationMap.get(alias);
            if (list != null) {
                map = list.collectElementsById(map, defaultId, pid);
            }
        }

        return (map == null) ? Collections.<ConfigID, List<SimpleElement>> emptyMap() : map;
    }

    public Map<ConfigID, FactoryElement> getFactoryInstances(String pid, String alias) throws ConfigMergeException {
        return getFactoryInstancesUsingDefaultId(pid, alias, null);
    }

    /**
     * Get a Map of FactoryElements indexed by ConfigID
     *
     * @param pid       The full pid value (must not be null)
     * @param alias     The alias value (may be null)
     * @param defaultId If not null, elements in the configuration that don't have an ID will use this
     * @return a Map of FactoryElement instances indexed by ConfigID
     * @throws ConfigMergeException
     */
    public Map<ConfigID, FactoryElement> getFactoryInstancesUsingDefaultId(String pid, String alias, String defaultId) throws ConfigMergeException {
        Map<ConfigID, List<SimpleElement>> defaultFactories = defaultConfigurationFactories(pid, alias, defaultId);
        Map<ConfigID, List<SimpleElement>> factories = getAllFactoryElements(pid, alias, defaultId);

        // process factory instances
        Map<ConfigID, FactoryElement> mergedMap = new HashMap<ConfigID, FactoryElement>();
        for (Map.Entry<ConfigID, List<SimpleElement>> entry : factories.entrySet()) {
            ConfigID elementId = entry.getKey();

            // If there are defaults, create a FactoryElement using them and then override with the
            // specified values. Otherwise, create a FactoryElement from the configured values.
            List<SimpleElement> defaultElements = defaultFactories.remove(elementId);
            if (defaultElements == null) {
                FactoryElement merged = new FactoryElement(entry.getValue(), pid, elementId.getId());
                mergedMap.put(elementId, merged);
            } else {
                // We have factory elements, so first remove any default configuration that is marked "merge if doesn't exist".
                Iterator<SimpleElement> iter = defaultElements.iterator();
                while (iter.hasNext()) {
                    SimpleElement element = iter.next();
                    if (element.mergeBehavior == MergeBehavior.MERGE_WHEN_MISSING) {
                        iter.remove();
                    }
                }

                if (!defaultElements.isEmpty()) {
                    FactoryElement merged = new FactoryElement(defaultElements, pid, elementId.getId());
                    // Remove the ID from the list of attributes if its using the non-default ID and
                    // the element its merging with is using a default ID.
                    // If it's specified, it will be added back by the configured values.
                    if (defaultElements.get(0).isUsingNonDefaultId() == true && entry.getValue().get(0).isUsingNonDefaultId() == false) {
                        merged.attributes.remove(XMLConfigConstants.CFG_INSTANCE_ID);
                        if (tc.isDebugEnabled()) {
                            Tr.debug(tc, "Removing default id from list of attributes");
                        }
                    }
                    merged.merge(entry.getValue());
                    mergedMap.put(elementId, merged);
                } else {
                    FactoryElement merged = new FactoryElement(entry.getValue(), pid, elementId.getId());
                    mergedMap.put(elementId, merged);
                }

            }

        }
        // process remaining default factory instances. These instances do not match up to configurations, so don't
        // create them if the merge behavior is merge_when_exists
        for (Map.Entry<ConfigID, List<SimpleElement>> entry : defaultFactories.entrySet()) {
            ConfigID elementId = entry.getKey();
            List<SimpleElement> elements = entry.getValue();
            boolean found = false;
            for (SimpleElement element : elements) {
                if (element.mergeBehavior != MergeBehavior.MERGE_WHEN_EXISTS)
                    found = true;
            }

            if (found) {
                FactoryElement merged = new FactoryElement(elements, pid, elementId.getId());
                mergedMap.put(elementId, merged);
            }
        }

        return mergedMap;
    }

    Map<ConfigID, List<SimpleElement>> defaultConfigurationFactories(String pid, String alias, String defaultId) {
        return Collections.emptyMap();
    }

    public void addVariable(@Sensitive ConfigVariable variable) {
        getVariableEntry(variable.getName()).add(variable);
    }

    private List<ConfigVariable> getVariableEntry(String name) {
        List<ConfigVariable> variableList = variables.get(name);
        if (variableList == null) {
            variableList = new ArrayList<ConfigVariable>(1);
            variables.put(name, variableList);
        }
        return variableList;
    }

    @Sensitive
    public Map<String, LibertyVariable> getVariables() {
        HashMap<String, LibertyVariable> variableMap = new HashMap<String, LibertyVariable>();
        for (Map.Entry<String, List<ConfigVariable>> entry : variables.entrySet()) {
            String variableName = entry.getKey();
            List<ConfigVariable> variableList = entry.getValue();

            if (!variableList.isEmpty()) {
                ConfigVariable toReturn = null;

                // Merge variables based on onConflict behavior

                for (ConfigVariable var : variableList) {
                    if (toReturn == null) {
                        if (var.getMergeBehavior() != MergeBehavior.MERGE_WHEN_EXISTS) {
                            // Leave the variable as null if behavior is MERGE_WHEN_EXISTS, otherwise set it.
                            toReturn = var;
                        }

                    } else {
                        switch (var.getMergeBehavior()) {

                            case REPLACE:
                            case MERGE:
                            case MERGE_WHEN_EXISTS:
                                toReturn = var;
                                break;
                            case IGNORE:
                            case MERGE_WHEN_MISSING:
                                break;

                        }
                    }
                }

                if (toReturn != null) {
                    variableMap.put(variableName, toReturn);
                }
            }
        }
        return variableMap;
    }

    void updateLastModified(long lastModified) {
        if (lastModified > this.lastModified) {
            this.lastModified = lastModified;
        }
    }

    public long getLastModified() {
        return lastModified;
    }

    public List<WsResource> getIncludes() {
        return includes;
    }

    void setDescription(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }

    /**
     * Set the quiesce timeout value in milliseconds.
     * This method is called when the user explicitly configures the quiesceTimeout attribute.
     *
     * @param timeoutMillis The timeout value in milliseconds (must be >= the minimum of 0 seconds).
     *                      If less than the minimum, it sets to the default.
     * @return true if the value was set successfully, false if the value was below the minimum
     */
    public boolean setQuiesceTimeoutMillis(long timeoutMillis) {
        if (timeoutMillis < MINIMUM_QUIESCE_TIMEOUT_MILLIS) {
            setDefaultQuiesceTimeout();
            return false;
        }
        this.quiesceTimeout = timeoutMillis;
        this.quiesceTimeoutExplicitlyConfigured = true;
        return true;
    }

    /**
     * Get the quiesce timeout value in milliseconds.
     *
     * @return The timeout value in milliseconds
     */
    public long getQuiesceTimeoutMillis() {
        return quiesceTimeout;
    }
    
    /**
     * Check if the quiesce timeout was explicitly configured in server.xml.
     *
     * @return true if the user specified a quiesceTimeout attribute, false if using the default
     */
    public boolean isQuiesceTimeoutExplicitlyConfigured() {
        return quiesceTimeoutExplicitlyConfigured;
    }

    /**
     * Reset the quiesce timeout to the default value.
     * This is called when using the metatype default or when an invalid value is provided.
     */
    public void setDefaultQuiesceTimeout() {
        this.quiesceTimeout = DEFAULT_QUIESCE_TIMEOUT_MILLIS;
        this.quiesceTimeoutExplicitlyConfigured = false;
    }

    @Override
    public String toString() {
        StringBuilder builder = new StringBuilder();
        builder.append("configurations: ").append(configurationMap);
        return builder.toString();
    }

}
