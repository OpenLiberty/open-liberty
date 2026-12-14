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
package io.openliberty.classloading.classpath.fat;

import static io.openliberty.classloading.classpath.fat.FATSuite.NATIVE_BUNDLE_ACCESS_TEST_SERVER;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import componenttest.annotation.MaximumJavaLevel;
import componenttest.annotation.MinimumJavaLevel;
import componenttest.annotation.Server;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.topology.impl.LibertyServer;

/**
 * Verifies CWWKL0086W behaviour when an OSGi bundle declares Bundle-NativeCode:
 * <ul>
 *   <li>On Java 24+ without the JVM flag: warning must appear, naming the bundle.</li>
 *   <li>On Java older than 24: warning must NOT appear (no restriction).</li>
 *   <li>On Java 24+ with --enable-native-access=ALL-UNNAMED: warning must NOT appear.</li>
 * </ul>
 *
 * <p>The test bundle (test.bundle.nativecode) is installed as a user feature.
 * When Equinox resolves it, ClassLoadingServiceImpl detects the osgi.native
 * wiring requirement.
 */
@RunWith(FATRunner.class)
public class NativeLibraryBundleAccessTest {

    @Server(NATIVE_BUNDLE_ACCESS_TEST_SERVER)
    public static LibertyServer server;

    private static final String NATIVE_CODE_BUNDLE = "test.bundle.nativecode";
    private static final String NATIVE_CODE_FEATURE = "nativeCodeBundle-1.0";

    @BeforeClass
    public static void setupTestServer() throws Exception {
        // installUserBundle copies the jar to usr/extension/lib/,
        // installUserFeature copies the .mf to usr/extension/lib/features/.
        server.installUserBundle(NATIVE_CODE_BUNDLE);
        server.installUserFeature(NATIVE_CODE_FEATURE);
        server.startServer();
    }

    @AfterClass
    public static void stopServer() throws Exception {
        try {
            server.stopServer("CWWKL0086W");
        } finally {
            server.uninstallUserFeature(NATIVE_CODE_FEATURE);
            server.uninstallUserBundle(NATIVE_CODE_BUNDLE);
        }
    }

    /**
     * On Java 24+, without --enable-native-access=ALL-UNNAMED, CWWKL0086W must
     * appear naming the bundle.
     */
    @Test
    @MinimumJavaLevel(javaLevel = 24)
    public void testWarningAppearsWhenBundleHasNativeCode() throws Exception {
        String found = server.waitForStringInLog("CWWKL0086W.*" + NATIVE_CODE_BUNDLE.replace(".", "\\."));
        assertNotNull("Expected CWWKL0086W warning naming bundle '" + NATIVE_CODE_BUNDLE
                      + "' but it was not found in messages.log", found);
    }

    /**
     * On Java older than 24, there is no native access restriction so CWWKL0086W
     * must NOT appear regardless of JVM options.
     */
    @Test
    @MaximumJavaLevel(javaLevel = 23)
    public void testNoWarningOnOlderJava() throws Exception {
        String found = server.waitForStringInLog("CWWKL0086W", 3000);
        assertNull("CWWKL0086W must NOT appear on Java older than 24, but was found: " + found, found);
    }

    /**
     * On Java 24+, when --enable-native-access=ALL-UNNAMED is set in jvm.options,
     * CWWKL0086W must NOT appear.
     */
    @Test
    @MinimumJavaLevel(javaLevel = 24)
    public void testNoWarningWhenNativeAccessEnabled() throws Exception {
        // Restart the server with the native access flag set.
        server.stopServer("CWWKL0086W");
        server.setJvmOptions(Arrays.asList("--enable-native-access=ALL-UNNAMED"));
        server.startServer();

        // Only search messages written after the restart, not the previous startup.
        server.resetLogMarks();

        String found = server.waitForStringInLog("CWWKL0086W", 3000);
        assertNull("CWWKL0086W must NOT appear when --enable-native-access=ALL-UNNAMED is set, "
                   + "but was found: " + found, found);

        // Clear jvm.options so the flag does not persist to subsequent test runs.
        server.stopServer();
        server.setJvmOptions(Collections.emptyList());
        server.startServer();
    }

    /**
     * The bundle with native code is never cached as "no native code", so the warning
     * must still appear when the server is restarted without --clean and the cache file
     * from the first start is reused.
     */
    @Test
    @MinimumJavaLevel(javaLevel = 24)
    public void testWarningAppearsOnWarmRestart() throws Exception {
        server.stopServer("CWWKL0086W");
        server.startServer(true); // clean start: writes the cache
        File cache = findCacheFile();
        assertTrue("native.access.cache should exist after a clean start", cache != null && cache.isFile());

        server.stopServer("CWWKL0086W");
        server.startServer(false); // warm start: reads the cache
        assertNotNull("CWWKL0086W must appear again on a warm restart",
                      server.waitForStringInLog("CWWKL0086W.*" + NATIVE_CODE_BUNDLE.replace(".", "\\.")));
        assertTrue("native.access.cache should still exist after a warm restart", findCacheFile() != null);
    }

    /**
     * A damaged cache file must not stop the server starting or hide the warning.
     */
    @Test
    @MinimumJavaLevel(javaLevel = 24)
    public void testWarningAppearsWithCorruptCache() throws Exception {
        server.stopServer("CWWKL0086W");
        server.startServer(true);
        File cache = findCacheFile();
        assertTrue("native.access.cache should exist after a clean start", cache != null && cache.isFile());
        server.stopServer("CWWKL0086W");

        Files.write(cache.toPath(), new byte[] { 1, 2, 3 });
        server.startServer(false);
        assertNotNull("CWWKL0086W must appear even when the cache file is corrupt",
                      server.waitForStringInLog("CWWKL0086W.*" + NATIVE_CODE_BUNDLE.replace(".", "\\.")));
    }

    /**
     * A bundle that was cached as having no native code must be checked again when it
     * is re-installed with native code. Liberty does not pick up a replaced jar on a
     * restart, so this uses the flow that does re-install a bundle: remove the feature,
     * then add it back with a jar that declares Bundle-NativeCode.
     */
    @Test
    @MinimumJavaLevel(javaLevel = 24)
    public void testWarningAppearsWhenBundleIsReinstalledWithNativeCode() throws Exception {
        File installedJar = new File(server.getInstallRoot(), "usr/extension/lib/" + NATIVE_CODE_BUNDLE + ".jar");
        File serverXml = new File(server.getServerRoot(), "server.xml");
        byte[] nativeJar = Files.readAllBytes(installedJar.toPath());
        String originalXml = new String(Files.readAllBytes(serverXml.toPath()), StandardCharsets.UTF_8);
        String featureElement = "<feature>usr:" + NATIVE_CODE_FEATURE + "</feature>";
        assertTrue("server.xml should contain " + featureElement, originalXml.contains(featureElement));
        String warning = "CWWKL0086W.*" + NATIVE_CODE_BUNDLE.replace(".", "\\.");

        try {
            // 1. Clean start with a bundle that has no native code: no warning, and the
            //    bundle is recorded in native.access.cache as having no native code.
            server.stopServer("CWWKL0086W");
            Files.write(installedJar.toPath(), withoutNativeCode(nativeJar));
            server.startServer(true);
            assertNull("No warning expected while the bundle has no native code",
                       server.waitForStringInLog(warning, 3000));

            // 2. Warm start with the feature removed: the bundle is uninstalled.
            server.stopServer("CWWKL0086W");
            Files.write(serverXml.toPath(), originalXml.replace(featureElement, "").getBytes(StandardCharsets.UTF_8));
            server.startServer(false);

            // 3. Warm start with the feature back and a jar that declares native code:
            //    the bundle is re-installed, so it must be checked and warned about.
            server.stopServer("CWWKL0086W");
            Files.write(installedJar.toPath(), nativeJar);
            Files.write(serverXml.toPath(), originalXml.getBytes(StandardCharsets.UTF_8));
            server.startServer(false);
            assertNotNull("CWWKL0086W must appear for a bundle re-installed with native code",
                          server.waitForStringInLog(warning));
        } finally {
            // Leave the server as the other tests expect it: native jar, feature present, started.
            if (server.isStarted()) {
                server.stopServer("CWWKL0086W");
            }
            Files.write(installedJar.toPath(), nativeJar);
            Files.write(serverXml.toPath(), originalXml.getBytes(StandardCharsets.UTF_8));
            server.startServer(true);
        }
    }

    /** @return a copy of the jar with the Bundle-NativeCode header removed */
    private static byte[] withoutNativeCode(byte[] jar) throws Exception {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try (JarInputStream in = new JarInputStream(new ByteArrayInputStream(jar))) {
            Manifest manifest = new Manifest(in.getManifest());
            manifest.getMainAttributes().remove(new Attributes.Name("Bundle-NativeCode"));
            try (JarOutputStream out = new JarOutputStream(result, manifest)) {
                for (JarEntry entry = in.getNextJarEntry(); entry != null; entry = in.getNextJarEntry()) {
                    out.putNextEntry(new JarEntry(entry.getName()));
                    byte[] buffer = new byte[4096];
                    for (int n = in.read(buffer); n > 0; n = in.read(buffer)) {
                        out.write(buffer, 0, n);
                    }
                    out.closeEntry();
                }
            }
        }
        return result.toByteArray();
    }

    private static File findCacheFile() throws Exception {
        try (Stream<java.nio.file.Path> files = Files.walk(new File(server.getServerRoot(), "workarea").toPath())) {
            Optional<java.nio.file.Path> found = files.filter(p -> p.getFileName().toString().equals("native.access.cache")).findFirst();
            return found.map(java.nio.file.Path::toFile).orElse(null);
        }
    }
}
