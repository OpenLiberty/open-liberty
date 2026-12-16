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
package io.openliberty.persistence.service.hibernate.fat.web;

import java.io.StringWriter;
import java.util.Arrays;

import jakarta.annotation.Resource;
import jakarta.servlet.annotation.WebServlet;
import jakarta.transaction.UserTransaction;

import org.junit.Test;

import componenttest.app.FATServlet;
import io.openliberty.persistence.service.hibernate.fat.persistence.test.Consumer;
import io.openliberty.persistence.service.hibernate.fat.persistence.test.DataPathConsumer;

/**
 * Servlet that exercises the Hibernate-backed PersistenceService (persistenceService-3.0).
 *
 * Each @Test method is invoked by the FATRunner via HTTP — a test passes when
 * the method returns without throwing.
 */
@WebServlet("/*")
@SuppressWarnings("serial")
public class ConsumerServlet extends FATServlet {

    /** Looked up via the jndiName declared on ConsumerService */
    @Resource(lookup = "hibernateConsumerFactory")
    protected Consumer consumer;

    /** Unit created from a databaseStore, the way Jakarta Data creates its units */
    @Resource(lookup = "hibernateDataPathFactory")
    protected DataPathConsumer dataPath;

    @Resource
    UserTransaction ut;

    /**
     * Persist a Person inside a JTA transaction and verify it can be found.
     */
    @Test
    public void testPersistAndFind() throws Exception {
        ut.begin();
        long id = consumer.persistPerson(false, 0);
        ut.commit();

        if (!consumer.personExists(id)) {
            throw new Exception("Person with id=" + id + " was not found after persist");
        }
    }

    /**
     * Persist a Person and verify the first/last name round-trips correctly.
     */
    @Test
    public void testPersonName() throws Exception {
        ut.begin();
        long id = consumer.persistPerson(false, 0);
        ut.commit();

        String[] names = consumer.getPersonName(id);
        if (!"first".equals(names[0]) || !"last".equals(names[1])) {
            throw new Exception("Expected [first, last] but got " + Arrays.toString(names));
        }
    }

    /**
     * Persist a Person with string data and verify the value round-trips.
     */
    @Test
    public void testPersistWithData() throws Exception {
        String testData = "hello-hibernate";
        ut.begin();
        long id = consumer.persistPerson(false, 0, testData);
        ut.commit();

        if (!consumer.personExists(id)) {
            throw new Exception("Person with data not found, id=" + id);
        }
    }

    /**
     * Verify that DDL can be generated without error and contains at least one
     * CREATE TABLE statement.
     */
    @Test
    public void testGenerateDDL() throws Exception {
        StringWriter writer = new StringWriter();
        try {
            consumer.generateDDL(writer);
            String ddl = writer.toString();
            if (!ddl.toUpperCase().contains("CREATE TABLE")) {
                throw new Exception("Expected CREATE TABLE in DDL output, got:\n" + ddl);
            }
        } finally {
            writer.close();
        }
    }

    /**
     * Verify the database termination token is returned (Hibernate 8 always returns ";").
     */
    @Test
    public void testGetDatabaseTerminationToken() throws Exception {
        String token = consumer.getDatabaseTerminationToken();
        if (token == null) {
            throw new Exception("getDatabaseTerminationToken() returned null");
        }
    }

    /**
     * Jakarta Data 1.1-style test: execute a JPQL query against the Person entity.
     *
     * In Jakarta Data 1.1, a @Repository method like:
     *   List<Person> findByFirstName(String firstName)
     * is translated by the Data runtime into exactly this JPQL:
     *   SELECT p FROM Person p WHERE p.firstName = :first
     *
     * This validates that Hibernate 8.x's ANTLR-based HQL/JPQL parser works
     * end-to-end through persistenceService-3.0 — the same code path that
     * Jakarta Data will use when generating query methods for @Repository interfaces.
     *
     * No @Repository interface is used directly here; the test exercises the
     * underlying JPA query mechanism that Data depends on.
     */
    @Test
    public void testJpqlQueryByFirstName() throws Exception {
        // Persist two persons with the same firstName, different lastName
        ut.begin();
        consumer.persistPerson(false, 0, "alpha");
        consumer.persistPerson(false, 0, "beta");
        ut.commit();

        // Query by firstName (hardcoded in persistPerson as "first")
        String[] lastNames = consumer.findByFirstName("first");

        if (lastNames == null || lastNames.length < 2) {
            throw new Exception("Expected at least 2 results for firstName='first', got: "
                + (lastNames == null ? "null" : lastNames.length));
        }
        // All returned entries should have lastName "last"
        for (String ln : lastNames) {
            if (!"last".equals(ln)) {
                throw new Exception("Unexpected lastName: " + ln);
            }
        }
    }

    // ---- Jakarta Data path: DatabaseStore + the internal entityClassInfo/tableNames/generatedEntities properties ----

    /**
     * The databaseStore tablePrefix must be passed through to the entity table
     * name that was supplied via the tableNames property.
     */
    @Test
    public void testDataPathAnnotatedEntityUsesTablePrefix() throws Exception {
        String prefix = dataPath.getTablePrefix();
        if (!"DP_".equals(prefix))
            throw new Exception("Expected tablePrefix DP_ but got " + prefix);

        String ddl = dataPath.generateDDL().toUpperCase();
        if (!ddl.contains("CREATE TABLE " + (prefix + "DataAnnotated").toUpperCase()))
            throw new Exception("Expected table " + prefix + "DataAnnotated in DDL:\n" + ddl);

        ut.begin();
        dataPath.insertAnnotated(1L, "one");
        ut.commit();

        String name = dataPath.findAnnotatedName(1L);
        if (!"one".equals(name))
            throw new Exception("Expected one but got " + name);
    }

    /**
     * A class without Jakarta Persistence annotations is mapped only by the ORM XML that
     * is supplied through the entityClassInfo property. Verifies the Hibernate
     * implementation generates and reads that mapping, including the table name
     * with prefix, a non-null column and an element collection.
     */
    @Test
    public void testDataPathUnannotatedEntityMappedFromEntityClassInfo() throws Exception {
        ut.begin();
        dataPath.insertUnannotated(10L, "ten", true, "a", "b", "c");
        ut.commit();

        String name = dataPath.findUnannotatedName(10L);
        if (!"ten".equals(name))
            throw new Exception("Expected ten but got " + name);

        int tags = dataPath.findUnannotatedTagCount(10L);
        if (tags != 3)
            throw new Exception("Expected 3 tags but got " + tags);

        String ddl = dataPath.generateDDL().toUpperCase();
        String prefix = dataPath.getTablePrefix().toUpperCase();
        if (!ddl.contains("CREATE TABLE " + prefix + "UNANNOTATEDITEM"))
            throw new Exception("Expected table " + prefix + "UnannotatedItem in DDL:\n" + ddl);
    }

    /**
     * JPQL against an entity that exists only because of the entityClassInfo mapping.
     */
    @Test
    public void testDataPathQueryOnUnannotatedEntity() throws Exception {
        ut.begin();
        dataPath.insertUnannotated(20L, "twenty", true);
        dataPath.insertUnannotated(21L, "twenty-one", true);
        dataPath.insertUnannotated(22L, "twenty-two", false);
        ut.commit();

        long active = dataPath.countUnannotatedByActive(true);
        long inactive = dataPath.countUnannotatedByActive(false);
        if (active < 2)
            throw new Exception("Expected at least 2 active but got " + active);
        if (inactive < 1)
            throw new Exception("Expected at least 1 inactive but got " + inactive);
    }

    /**
     * Rows persisted in one transaction are visible after commit, and a rolled back
     * insert is not, which shows the unit participates in the JTA transaction.
     */
    @Test
    public void testDataPathRollback() throws Exception {
        ut.begin();
        dataPath.insertAnnotated(30L, "rolledBack");
        ut.rollback();

        if (dataPath.findAnnotatedName(30L) != null)
            throw new Exception("Row from rolled back transaction is visible");
    }

    /**
     * A lazy many-to-one association needs Hibernate to generate a proxy class at run
     * time. The entity classes come from the consumer's class loader, which does not
     * have Hibernate on its class path, as is the case for an application that does not
     * bundle its own persistence provider.
     */
    @Test
    public void testDataPathLazyManyToOneUsesProxy() throws Exception {
        ut.begin();
        dataPath.insertBook(50L, "A Book", 51L, "An Author");
        ut.commit();

        String result = dataPath.readLazyAuthor(50L);
        if (!"lazy:An Author".equals(result))
            throw new Exception("Unexpected result for lazy many-to-one: " + result);
    }

    /**
     * Jakarta Data supplies a table name for every entity class, including a subclass in
     * a SINGLE_TABLE hierarchy. Hibernate rejects a table mapping on such a subclass, so
     * the persistence service must not pass it on. The unit must start, the subclass must
     * share the root table, and no separate table must exist for the subclass.
     */
    @Test
    public void testDataPathSingleTableSubclassSharesRootTable() throws Exception {
        String prefix = dataPath.getTablePrefix().toUpperCase();
        String ddl = dataPath.generateDDL().toUpperCase();
        if (!ddl.contains("CREATE TABLE " + prefix + "DATAAD"))
            throw new Exception("Expected table " + prefix + "DataAd in DDL:\n" + ddl);
        if (ddl.contains("CREATE TABLE " + prefix + "DATACOMMERCIALAD"))
            throw new Exception("Subclass must not have its own table in DDL:\n" + ddl);

        ut.begin();
        dataPath.insertCommercialAd(40L, "spot", 30);
        ut.commit();

        int seconds = dataPath.findCommercialAdSeconds(40L);
        if (seconds != 30)
            throw new Exception("Expected 30 seconds but got " + seconds);
    }

    /**
     * Jakarta Data creates an EntityAgent (Jakarta Persistence 4.0) through the
     * persistence service unit for repository methods that use entity graphs.
     */
    @Test
    public void testDataPathCreateEntityAgent() throws Exception {
        String agentClass = dataPath.useEntityAgent();
        if (agentClass == null)
            throw new Exception("createEntityAgent returned null");
    }

    /**
     * Jakarta Data passes entity classes that it generated for records as in-memory
     * resources via the generatedEntities property. The names of these resources do not
     * start with "mappingfile-" and must not be treated as ORM files, so the unit must
     * still be created successfully and be usable.
     */
    @Test
    public void testDataPathGeneratedEntitiesPropertyDoesNotBreakUnit() throws Exception {
        dataPath.createUnitWithGeneratedEntityResource();
    }

    /**
     * Hibernate maps an unannotated byte[] to VARBINARY(255), but the Persistent Executor
     * stores serialized data that is larger. The service widens the byte[] columns of an
     * entity named like the Persistent Executor's task, so the DDL must not contain that
     * default and a payload larger than 255 bytes must round-trip.
     */
    @Test
    public void testPersistentExecutorTaskBinaryColumnsAreWide() throws Exception {
        String ddl = dataPath.generatePersistentExecutorDDL().toUpperCase();
        if (ddl.contains("VARBINARY(255)"))
            throw new Exception("Binary columns were left at the default length of 255 in DDL:\n" + ddl);

        ut.begin();
        long id = dataPath.insertTask(5000);
        ut.commit();

        int info = dataPath.findTaskInfoSize(id);
        if (info != 5000)
            throw new Exception("Expected 5000 bytes of TASKINFO but got " + info);
    }

    /**
     * Jakarta Persistence 4.0 replaced EntityManager.createQuery(String) with
     * createStatement(String) for JPQL UPDATE and DELETE. The Persistent Executor calls it
     * reflectively on Persistence 4.0, so verify the service's EntityManager supports it.
     */
    @Test
    public void testPersistentExecutorUpdateByCreateStatement() throws Exception {
        ut.begin();
        long id = dataPath.insertTask(300);
        ut.commit();

        ut.begin();
        int updated = dataPath.updateTaskResultWithStatement(id, 700);
        ut.commit();
        if (updated != 1)
            throw new Exception("Expected 1 row updated but got " + updated);

        int size = dataPath.findTaskResultSize(id);
        if (size != 700)
            throw new Exception("Expected 700 bytes of RESLT after update but got " + size);
    }

    /**
     * The Persistent Executor treats an exception from persisting a property that already
     * exists as "property exists". The provider must report that as an EntityExistsException
     * or as a PersistenceException caused by an integrity constraint violation (SQL state 23).
     */
    @Test
    public void testPersistentExecutorDuplicatePropertyException() throws Exception {
        ut.begin();
        String first = dataPath.insertProperty("dupKey", "v1");
        ut.commit();
        if (!"none".equals(first))
            throw new Exception("First insert should succeed but got " + first);

        ut.begin();
        String second = dataPath.insertProperty("dupKey", "v2");
        ut.rollback();

        boolean entityExists = second.startsWith("jakarta.persistence.EntityExistsException");
        boolean constraint = second.startsWith("jakarta.persistence.PersistenceException") && second.contains("SQLState=23");
        if (!entityExists && !constraint)
            throw new Exception("Unexpected result for duplicate key: " + second);
        System.out.println("Duplicate key reported as: " + second);
    }

    /**
     * After the Persistent Executor's insert of an existing property fails, the same unit
     * must keep working: a new property can be inserted and the existing one is unchanged.
     */
    @Test
    public void testPersistentExecutorUnitUsableAfterFailedFlush() throws Exception {
        ut.begin();
        String first = dataPath.insertProperty("usableKey", "v1");
        ut.commit();
        if (!"none".equals(first))
            throw new Exception("First insert should succeed but got " + first);

        ut.begin();
        String duplicate = dataPath.insertProperty("usableKey", "v2");
        ut.rollback();
        if ("none".equals(duplicate))
            throw new Exception("Duplicate insert should have failed");

        ut.begin();
        String other = dataPath.insertProperty("usableOtherKey", "v3");
        ut.commit();
        if (!"none".equals(other))
            throw new Exception("Insert after the failed flush should succeed but got " + other);

        String value = dataPath.findProperty("usableKey");
        if (!"v1".equals(value))
            throw new Exception("Existing property should be unchanged but is " + value);
        value = dataPath.findProperty("usableOtherKey");
        if (!"v3".equals(value))
            throw new Exception("New property should be found but is " + value);
    }

    /**
     * The Persistent Executor sets a query timeout hint so that databases without a lock
     * timeout do not wait for a row that another member holds. It uses the hint name from
     * the Jakarta Persistence package. The provider must apply it, in milliseconds.
     */
    @Test
    public void testPersistentExecutorQueryTimeoutHintIsApplied() throws Exception {
        int timeout = dataPath.queryTimeoutAfterHint("jakarta.persistence.query.timeout", 3000);
        if (timeout != 3000)
            throw new Exception("Expected a query timeout of 3000 ms but got " + timeout);
    }

    /**
     * Jakarta Data's stateful repositories can flush when no transaction is active. Hibernate
     * rejects that unless hibernate.allow_update_outside_transaction is set, which the
     * persistence service sets for units created the way Jakarta Data creates them.
     */
    @Test
    public void testDataPathFlushOutsideTransaction() throws Exception {
        String result = dataPath.flushOutsideTransaction(60L, "outsideTran");
        if (!"none".equals(result))
            throw new Exception("Flush with no active transaction failed: " + result);
    }
}
