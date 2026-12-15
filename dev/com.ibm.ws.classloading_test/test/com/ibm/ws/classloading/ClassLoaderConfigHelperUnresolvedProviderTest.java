/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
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
package com.ibm.ws.classloading;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Dictionary;
import java.util.Hashtable;

import org.jmock.Expectations;
import org.jmock.Mockery;
import org.junit.Rule;
import org.junit.Test;
import org.osgi.framework.Constants;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;

import com.ibm.ws.classloading.serializable.ClassLoaderIdentityImpl;
import com.ibm.ws.container.service.app.deploy.NestedConfigHelper;
import com.ibm.wsspi.classloading.ClassLoaderConfiguration;
import com.ibm.wsspi.classloading.ClassLoadingService;
import com.ibm.wsspi.classloading.GatewayConfiguration;

import test.common.SharedOutputManager;

/**
 * Verifies that an application class loader reports CWWKL0034W when its {@code classloader}
 * element references a class provider (resource adapter) that the configuration runtime could
 * not resolve because no connector feature is enabled. The configuration runtime drops such a
 * reference and passes the unresolved value in the {@code classProviderRef.unresolved} property.
 */
public class ClassLoaderConfigHelperUnresolvedProviderTest {

    @Rule
    public final SharedOutputManager outputManager = SharedOutputManager.getInstance();

    private final Mockery mockery = new Mockery();

    @SuppressWarnings("unchecked")
    private void createClassLoader(final Dictionary<String, Object> classLoaderProps) throws Exception {
        final NestedConfigHelper appConfig = mockery.mock(NestedConfigHelper.class);
        final ConfigurationAdmin configAdmin = mockery.mock(ConfigurationAdmin.class);
        final Configuration classLoaderConfig = mockery.mock(Configuration.class);
        final ClassLoadingService classLoadingService = mockery.mock(ClassLoadingService.class);
        final GatewayConfiguration gwConfig = mockery.mock(GatewayConfiguration.class);
        final ClassLoaderConfiguration clConfig = mockery.mock(ClassLoaderConfiguration.class);

        mockery.checking(new Expectations() {
            {
                allowing(appConfig).get(Constants.SERVICE_PID);
                will(returnValue("com.ibm.ws.app.pid"));
                allowing(appConfig).get("ibm.extends.source.pid");
                will(returnValue(null));
                allowing(configAdmin).listConfigurations(with(any(String.class)));
                will(returnValue(new Configuration[] { classLoaderConfig }));
                allowing(classLoaderConfig).getProperties();
                will(returnValue(classLoaderProps));
                allowing(clConfig).getId();
                will(returnValue(new ClassLoaderIdentityImpl("UnitTest", "appLoader")));
                ignoring(clConfig);
                ignoring(gwConfig);
                allowing(classLoadingService).createTopLevelClassLoader(with(any(java.util.List.class)), with(same(gwConfig)), with(same(clConfig)));
                will(returnValue(getClass().getClassLoader()));
            }
        });

        ClassLoaderConfigHelper helper = new ClassLoaderConfigHelper(appConfig, configAdmin, classLoadingService);
        helper.createTopLevelClassLoader(null, gwConfig, clConfig, classLoadingService, null);
    }

    private Dictionary<String, Object> classLoaderProps() {
        Dictionary<String, Object> props = new Hashtable<String, Object>();
        props.put("apiTypeVisibility", "spec,ibm-api,api,stable");
        return props;
    }

    @Test
    public void testWarningWhenClassProviderRefUnresolved() throws Exception {
        Dictionary<String, Object> props = classLoaderProps();
        props.put("classProviderRef.unresolved", new String[] { "myRA", "otherRA" });

        createClassLoader(props);

        assertTrue("Expected CWWKL0034W for myRA", outputManager.checkForMessages("CWWKL0034W: .*appLoader.*myRA"));
        assertTrue("Expected CWWKL0034W for otherRA", outputManager.checkForMessages("CWWKL0034W: .*appLoader.*otherRA"));
    }

    @Test
    public void testNoWarningWhenNothingUnresolved() throws Exception {
        createClassLoader(classLoaderProps());

        assertFalse("CWWKL0034W is not expected when every class provider reference was resolved",
                    outputManager.checkForMessages("CWWKL0034W"));
    }
}
