/*******************************************************************************
 * Copyright (c) 2014, 2025 IBM Corporation and others.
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

import static java.util.concurrent.TimeUnit.SECONDS;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.classloading.configuration.GlobalClassloadingConfiguration.LibraryPrecedence;
import com.ibm.ws.classloading.internal.ClassLoaderConfigurationExtended;
import com.ibm.ws.classloading.internal.DeclaredApiAccess;
import com.ibm.ws.classloading.internal.LibertyLoader;
import com.ibm.ws.classloading.internal.util.BlockingList;
import com.ibm.ws.classloading.internal.util.BlockingList.Logger;
import com.ibm.ws.classloading.internal.util.BlockingListMaker;
import com.ibm.ws.classloading.internal.util.CompositeIterable;
import com.ibm.ws.library.internal.SharedLibraryFactory;
import com.ibm.wsspi.classloading.ApiType;
import com.ibm.wsspi.classloading.ClassLoaderConfiguration;
import com.ibm.wsspi.kernel.service.utils.FilterUtils;
import com.ibm.wsspi.library.Library;

public class Providers {
    public static final class LoaderInfo {
        public final LibertyLoader loader;
        public final LibraryPrecedence precedence;
        LoaderInfo(LibertyLoader loader, LibraryPrecedence precedence) {
            this.loader = loader;
            this.precedence = precedence;
        }
    }

    static final TraceComponent tc = Tr.register(Providers.class);
    static BundleContext bundleContext;

    static {
        Bundle ourBundle = FrameworkUtil.getBundle(SharedLibraryFactory.class);
        bundleContext = (ourBundle != null) ? ourBundle.getBundleContext() : null;
    }

    public static List<Library> getPrivateLibraries(ClassLoaderConfiguration config) {
        return getLibraries(config.getId().getId(), config.getSharedLibraries());
    }

    public static List<Library> getOverrideLibraries(ClassLoaderConfiguration config) {
        List<String> overrideLibraries = (config instanceof ClassLoaderConfigurationExtended) ? ((ClassLoaderConfigurationExtended) config).getOverrideLibraries() : Collections.emptyList();
        return getLibraries(config.getId().getId(), overrideLibraries);
    }

    private static List<Library> getLibraries(String ownerId, List<String> libraryIds) {
        if (libraryIds == null || libraryIds.isEmpty()) {
            if (tc.isDebugEnabled())
                Tr.debug(tc, "RETURN (libraryIds == null || libraryIds.isEmpty())");
            return Collections.emptyList();
        }

        // Make sure we have a bundleContext.
        if (checkBundleContext() == null) {
            if (tc.isDebugEnabled())
                Tr.debug(tc, "RETURN --> checkBundleContext() == null");
            return Collections.emptyList();
        }

        GetLibraries getLibraries = new GetLibraries(ownerId);
        return BlockingListMaker.defineList().waitFor(10, SECONDS).fetchElements(getLibraries).listenForElements(getLibraries).log(LOGGER).useKeys(libraryIds).make();
    }

    public static List<Providers.LoaderInfo> getCommonLibraryLoaders(ClassLoaderConfiguration config, DeclaredApiAccess apiAccess, LibraryPrecedence precedence) {
        List<String> commonLibIds = config.getCommonLibraries();
        if (commonLibIds == null || commonLibIds.isEmpty()) {
            if (tc.isDebugEnabled())
                Tr.debug(tc, "RETURN (commonLibIds == null || commonLibIds.isEmpty())");
            return Collections.emptyList();
        }

        final EnumSet<ApiType> gwApis = apiAccess.getApiTypeVisibility();
        if (gwApis == null) {
            if (tc.isDebugEnabled())
                Tr.debug(tc, "RETURN  -->  gwApis == null !!!!");
            return Collections.emptyList();
        }

        checkBundleContext();

        // this list will try to retrieve the libraries on demand
        // and it will block until they are available
        GetLibraryLoaders getLibraryLoaders = new GetLibraryLoaders(config.getId().getId(), gwApis, precedence);
        return BlockingListMaker.defineList().waitFor(10, SECONDS).fetchElements(getLibraryLoaders).listenForElements(getLibraryLoaders).log(LOGGER).useKeys(commonLibIds).make();
    }

    public static List<Providers.LoaderInfo> getProviderLoaders(ClassLoaderConfiguration config, DeclaredApiAccess apiAccess) {
        final String methodName = "getProviderLoaders(): ";
        List<String> providerIds = config.getClassProviders();
        if (providerIds == null || providerIds.isEmpty()) {
            if (tc.isDebugEnabled())
                Tr.debug(tc, methodName + "EARLY RETURN: provider ids = " + providerIds);
            return Collections.emptyList();
        }

        final EnumSet<ApiType> gwApis = apiAccess.getApiTypeVisibility();
        if (gwApis == null) {
            if (tc.isDebugEnabled())
                Tr.debug(tc, methodName + "EARLY RETURN: gwApis == null");
            return Collections.emptyList();
        }

        checkBundleContext();

        final String ownerId = config.getId().getId();
        Logger providerLogger = new Logger() {
            @Override
            public void logTimeoutEvent(BlockingList<?, ?> list) {
                if (tc.isWarningEnabled()) {
                    for (Object id : list.getUnmatchedKeys()) {
                        Tr.warning(tc, "cls.provider.missing", ownerId, id);
                    }
                }
            }
        };

        // this list will try to retrieve the providers on demand
        // and it will block until they are available
        GetProviderLoaders getProviderLoaders = new GetProviderLoaders(ownerId, gwApis);
        return BlockingListMaker.defineList().waitFor(10, SECONDS).fetchElements(getProviderLoaders).listenForElements(getProviderLoaders).log(providerLogger).useKeys(providerIds).make();
    }

    @SuppressWarnings("unchecked")
    public static Iterable<Providers.LoaderInfo> getDelegateLoaders(ClassLoaderConfiguration config, DeclaredApiAccess apiAccess, LibraryPrecedence precedence) {
        return new CompositeIterable<Providers.LoaderInfo>(getCommonLibraryLoaders(config, apiAccess, precedence), getProviderLoaders(config, apiAccess));
    }

    /**
     * Retrieve a library from the service registry.
     *
     * @return A library with the given id or <code>null</code> if no match was found
     */
    static Library getSharedLibrary(String id) {

        if (bundleContext == null) {
            return null;
        }

        // Filter the SharedLibrary service references by ID.
        String filter = FilterUtils.createPropertyFilter("id", id);
        Collection<ServiceReference<Library>> refs = null;
        try {
            refs = bundleContext.getServiceReferences(Library.class, filter);
        } catch (InvalidSyntaxException e) {
            if (tc.isErrorEnabled()) {
                Tr.error(tc, "cls.library.id.invalid", id, e.toString());
            }
            return null;
        }

        if (refs.isEmpty())
            return null;

        return bundleContext.getService(getHighestRankedService(refs));
    }

    private static ServiceReference<Library> getHighestRankedService(Collection<ServiceReference<Library>> refs) {
        ServiceReference<Library> ref = null;
        if (refs != null) {
            int curHighRanking = -1;
            for (ServiceReference<Library> r : refs) {
                Object o = r.getProperty("service.ranking");
                if (o != null && o instanceof Integer) {
                    int ranking = (Integer) o;
                    if (ref == null) {
                        ref = r;
                        curHighRanking = ranking;
                    } else if (ranking > curHighRanking) {
                        ref = r;
                        curHighRanking = ranking;
                    }
                }
            }
        }
        return ref;
    }

    static boolean checkAPITypesMatch(Library sharedLibrary, String loaderID, EnumSet<ApiType> loaderAPIs) {
        final String methodName = "checkAPITypesMatch(for library): ";
        Object libAPIs = sharedLibrary.getApiTypeVisibility();
        if (libAPIs == null ? loaderAPIs == null : libAPIs.equals(loaderAPIs)) {
            if (tc.isDebugEnabled())
                Tr.debug(tc, methodName + "Loader " + loaderID + " was allowed to use library " + sharedLibrary.id()
                             + " because their allowed API types were consistent",
                         loaderAPIs, libAPIs);
            return true;
        }
        if (tc.isWarningEnabled())
            Tr.warning(tc, "cls.class.space.conflict", loaderID, loaderAPIs, sharedLibrary.id(), libAPIs);

        return true;
    }

    static boolean checkAPITypesMatch(String cid, EnumSet<ApiType> consumerApiTypes, String pid, EnumSet<ApiType> providerApiTypes) {
        final String methodName = "checkAPITypesMatch(for provider): ";
        if (consumerApiTypes == null ? providerApiTypes == null : consumerApiTypes.equals(providerApiTypes)) {
            if (tc.isDebugEnabled())
                Tr.debug(tc, methodName + "Loader " + cid + " was allowed to use provider " + pid
                             + " because their allowed API types were consistent",
                         consumerApiTypes, providerApiTypes);
            return true;
        }
        if (tc.isWarningEnabled())
            Tr.warning(tc, "cls.provider.class.space.conflict", cid, consumerApiTypes, pid, providerApiTypes);
        return true;
    }

    /**
     * Check to make sure the bundleContext has been set.
     *
     * @return The BundleContext, or null if it could not be retrieved.
     */
    private static BundleContext checkBundleContext() {
        if (bundleContext == null) {
            if (tc.isDebugEnabled()) {
                Tr.debug(tc, "BundleContext is null and should not be");
            }
        }
        return bundleContext;
    }

    static final Logger LOGGER = new Logger() {
        @Override
        public void logTimeoutEvent(BlockingList<?, ?> list) {
            if (tc.isAuditEnabled() && tc.isWarningEnabled())
                for (Object id : list.getUnmatchedKeys())
                    Tr.warning(tc, "cls.library.missing", id);
        }
    };

}
