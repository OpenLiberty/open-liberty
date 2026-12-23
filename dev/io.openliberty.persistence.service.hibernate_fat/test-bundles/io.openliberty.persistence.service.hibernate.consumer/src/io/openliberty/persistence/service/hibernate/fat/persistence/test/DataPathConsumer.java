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
package io.openliberty.persistence.service.hibernate.fat.persistence.test;

/**
 * Shared interface between the OSGi consumer bundle and the test web application
 * for the Jakarta Data path, which obtains persistence service units from a
 * DatabaseStore and passes it the internal entityClassInfo, tableNames and
 * generatedEntities properties.
 */
public interface DataPathConsumer {

    String getTablePrefix();

    void insertAnnotated(long id, String name);

    String findAnnotatedName(long id);

    void insertUnannotated(long id, String name, boolean active, String... tags);

    String findUnannotatedName(long id);

    int findUnannotatedTagCount(long id);

    long countUnannotatedByActive(boolean active);

    void insertBook(long id, String title, long authorId, String authorName);

    /**
     * Loads a Book and verifies its lazy many-to-one Author is not loaded until used.
     *
     * @return "lazy:" followed by the author name, or a message describing the problem.
     */
    String readLazyAuthor(long id);

    void insertCommercialAd(long id, String title, int seconds);

    int findCommercialAdSeconds(long id);

    /**
     * Creates an EntityAgent from the unit and closes it.
     *
     * @return the class name of the agent.
     */
    String useEntityAgent() throws Exception;

    String generateDDL();

    /**
     * Creates and closes a second persistence service unit that is given a
     * generatedEntities property, as Jakarta Data does for Java records.
     */
    void createUnitWithGeneratedEntityResource() throws Exception;

    // The following operate on a unit whose entities are named like the Persistent
    // Executor's, which the persistence service recognizes by package name.

    String generatePersistentExecutorDDL();

    /** Persists a task whose byte[] columns each hold the given number of bytes. */
    long insertTask(int payloadSize);

    int findTaskInfoSize(long id);

    int findTaskResultSize(long id);

    /**
     * Updates the result column of a task using the JPQL UPDATE that the Persistent
     * Executor runs, by way of EntityManager.createStatement.
     *
     * @return the number of rows updated.
     */
    int updateTaskResultWithStatement(long id, int newSize) throws Exception;

    /**
     * Persists and flushes a property with an assigned id.
     *
     * @return "none" if it succeeded, or a description of the exception, which names
     *         the exception class and the call that threw it.
     */
    String insertProperty(String id, String value);

    /** @return the value of the property with the given id, or null if there is none. */
    String findProperty(String id);

    /**
     * Sets a timeout hint with the given name on a JPQL query against the Persistent
     * Executor's task entity, and reads the timeout back from the query.
     *
     * @return the query timeout, in milliseconds, or -1 if the provider ignored the hint.
     */
    int queryTimeoutAfterHint(String hintName, int value) throws Exception;

    /**
     * Persists and flushes an entity of the Jakarta Data unit when no transaction is active.
     *
     * @return "none" if it succeeded, or the exception class name and message.
     */
    String flushOutsideTransaction(long id, String name);
}
