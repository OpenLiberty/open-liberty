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
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * A reduced copy of the Persistent Executor's task entity. The persistence service
 * recognizes the Persistent Executor by the name of this class and its package, and
 * widens the byte[] columns that Hibernate would otherwise map to VARBINARY(255).
 * It is a private class of the test bundle and is not the real entity.
 */
@Entity
public class Task {
    @Column(nullable = false)
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Id
    public Long ID;

    @Column
    public byte[] RESLT;

    @Column
    public byte[] TASKB;

    @Column(nullable = false)
    public byte[] TASKINFO;

    @Column
    public byte[] TRIG;
}
