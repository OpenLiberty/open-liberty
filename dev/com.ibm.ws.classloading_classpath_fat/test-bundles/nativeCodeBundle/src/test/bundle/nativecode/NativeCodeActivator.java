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
package test.bundle.nativecode;

/**
 * Placeholder class so bnd has a Java source to compile.
 * The bundle's purpose is to declare Bundle-NativeCode in its manifest
 * so that Liberty's ClassLoadingServiceImpl detects the osgi.native
 * wiring requirement and logs CWWKL0086W when native access is not enabled.
 */
public final class NativeCodeActivator {
    private NativeCodeActivator() {}
}
