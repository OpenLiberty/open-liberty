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
package com.ibm.ws.concurrent.persistent.db;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/**
 * A reduced copy of the Persistent Executor's property entity, which has an assigned
 * String id. It is a private class of the test bundle and is not the real entity.
 */
@Entity
public class Property {
    @Column(length = 254, nullable = false)
    @Id
    public String ID;

    @Column(length = 254)
    public String VAL;

    public Property() {
    }

    public Property(String id, String value) {
        ID = id;
        VAL = value;
    }
}
