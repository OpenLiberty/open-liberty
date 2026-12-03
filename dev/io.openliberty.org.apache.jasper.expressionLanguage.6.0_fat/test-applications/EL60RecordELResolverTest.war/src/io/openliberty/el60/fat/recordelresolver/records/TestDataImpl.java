/*******************************************************************************
 * Copyright (c) 2024 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.el60.fat.recordelresolver.records;

/**
 * A Java record that implements a bean style interface. The "good" property is not a record
 * component, so it must be resolved by the BeanELResolver rather than the RecordELResolver.
 */
public record TestDataImpl(int status) implements TestData {

    @Override
    public boolean isGood() {
        return status == 1;
    }
}
