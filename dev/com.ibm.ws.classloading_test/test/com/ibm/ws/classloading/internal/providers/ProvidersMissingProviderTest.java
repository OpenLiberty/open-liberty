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
package com.ibm.ws.classloading.internal.providers;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

import org.jmock.Expectations;
import org.jmock.Mockery;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Filter;

import com.ibm.ws.classloading.ClassProvider;
import com.ibm.ws.classloading.internal.providers.Providers.LoaderInfo;
import com.ibm.ws.classloading.serializable.ClassLoaderIdentityImpl;
import com.ibm.wsspi.classloading.ApiType;
import com.ibm.wsspi.classloading.ClassLoaderConfiguration;

import test.common.SharedOutputManager;

/**
 * Verifies that a class loader whose {@code classProviderRef} cannot be resolved to a registered
 * {@link ClassProvider} reports CWWKL0034W (class provider missing) and not CWWKL0005E, which
 * is about shared libraries.
 *
 * <p>This is a unit test because the condition cannot be reached from a FAT: the application
 * does not start until the referenced resource adapter is available, and a reference to an ID
 * that is not configured is dropped before the class loader is created.
 */
public class ProvidersMissingProviderTest {

    @Rule
    public final SharedOutputManager outputManager = SharedOutputManager.getInstance();

    private static final String MISSING_PROVIDER_ID = "missingRAProvider";

    private final Mockery mockery = new Mockery();
    private BundleContext savedBundleContext;

    @Before
    public void setUp() throws Exception {
        savedBundleContext = Providers.bundleContext;

        final BundleContext bundleContext = mockery.mock(BundleContext.class);
        final Filter filter = mockery.mock(Filter.class);
        mockery.checking(new Expectations() {
            {
                // No ClassProvider service is ever registered, so lookups find nothing.
                allowing(bundleContext).getServiceReferences(with(ClassProvider.class), with(any(String.class)));
                will(returnValue(Collections.emptyList()));
                allowing(bundleContext).createFilter(with(any(String.class)));
                will(returnValue(filter));
                ignoring(filter);
            }
        });
        Providers.bundleContext = bundleContext;
    }

    @After
    public void tearDown() {
        Providers.bundleContext = savedBundleContext;
    }

    @Test
    public void testWarningWhenClassProviderMissing() {
        final ClassLoaderConfiguration config = mockery.mock(ClassLoaderConfiguration.class);
        mockery.checking(new Expectations() {
            {
                allowing(config).getClassProviders();
                will(returnValue(Collections.singletonList(MISSING_PROVIDER_ID)));
                allowing(config).getId();
                will(returnValue(new ClassLoaderIdentityImpl("UnitTest", "missingProviderLoader")));
            }
        });

        // The list waits for the provider and then gives up, logging the warning, on first use
        List<LoaderInfo> loaders = Providers.getProviderLoaders(config, () -> EnumSet.of(ApiType.SPEC));

        assertTrue("No provider loaders should be returned when the provider is missing", loaders.isEmpty());
        assertTrue("Expected CWWKL0034W for the missing class provider",
                   outputManager.checkForMessages("CWWKL0034W: .*missingProviderLoader.*" + MISSING_PROVIDER_ID));
        assertFalse("CWWKL0005E is about shared libraries and must not be reported for a class provider",
                    outputManager.checkForMessages("CWWKL0005E"));
    }
}
