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
package io.openliberty.persistence.service.hibernate.fat.consumer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.ibm.ws.concurrent.persistent.db.Property;
import com.ibm.ws.concurrent.persistent.db.Task;
import com.ibm.wsspi.persistence.InMemoryMappingFile;
import com.ibm.wsspi.persistence.PersistenceServiceUnit;

import io.openliberty.persistence.service.hibernate.fat.consumer.internal.model.AnnotatedItem;
import io.openliberty.persistence.service.hibernate.fat.consumer.internal.model.Author;
import io.openliberty.persistence.service.hibernate.fat.consumer.internal.model.Book;
import io.openliberty.persistence.service.hibernate.fat.consumer.internal.model.CommercialAd;
import io.openliberty.persistence.service.hibernate.fat.consumer.internal.model.UnannotatedItem;
import io.openliberty.persistence.service.hibernate.fat.persistence.test.DataPathConsumer;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;

/**
 * Operations on the unit that {@link DataPathService} created from a DatabaseStore.
 */
public class DataPathConsumerImpl implements DataPathConsumer {

    private final PersistenceServiceUnit pu;
    private final DataPathService service;

    DataPathConsumerImpl(PersistenceServiceUnit pu, DataPathService service) {
        this.pu = pu;
        this.service = service;
    }

    @Override
    public String getTablePrefix() {
        return service.getTablePrefix();
    }

    @Override
    public void insertAnnotated(long id, String name) {
        EntityManager em = pu.createEntityManager();
        try {
            em.persist(new AnnotatedItem(id, name));
        } finally {
            em.close();
        }
    }

    @Override
    public String findAnnotatedName(long id) {
        EntityManager em = pu.createEntityManager();
        try {
            AnnotatedItem item = em.find(AnnotatedItem.class, id);
            return item == null ? null : item.getName();
        } finally {
            em.close();
        }
    }

    @Override
    public void insertUnannotated(long id, String name, boolean active, String... tags) {
        EntityManager em = pu.createEntityManager();
        try {
            UnannotatedItem item = new UnannotatedItem();
            item.id = id;
            item.name = name;
            item.active = active;
            item.tags.addAll(Arrays.asList(tags));
            em.persist(item);
        } finally {
            em.close();
        }
    }

    @Override
    public String findUnannotatedName(long id) {
        EntityManager em = pu.createEntityManager();
        try {
            UnannotatedItem item = em.find(UnannotatedItem.class, id);
            return item == null ? null : item.name;
        } finally {
            em.close();
        }
    }

    @Override
    public int findUnannotatedTagCount(long id) {
        EntityManager em = pu.createEntityManager();
        try {
            UnannotatedItem item = em.find(UnannotatedItem.class, id);
            return item == null ? -1 : item.tags.size();
        } finally {
            em.close();
        }
    }

    @Override
    public long countUnannotatedByActive(boolean active) {
        EntityManager em = pu.createEntityManager();
        try {
            return em.createQuery("SELECT COUNT(i) FROM UnannotatedItem i WHERE i.active = :a", Long.class)
                            .setParameter("a", active)
                            .getSingleResult();
        } finally {
            em.close();
        }
    }

    @Override
    public void insertBook(long id, String title, long authorId, String authorName) {
        EntityManager em = pu.createEntityManager();
        try {
            Author author = new Author(authorId, authorName);
            em.persist(author);
            em.persist(new Book(id, title, author));
        } finally {
            em.close();
        }
    }

    @Override
    public String readLazyAuthor(long id) {
        EntityManager em = pu.createEntityManager();
        try {
            Book book = em.find(Book.class, id);
            if (book == null)
                return "book not found";

            // Loading the book must not have loaded the lazy author.
            boolean loaded = em.getEntityManagerFactory().getPersistenceUnitUtil().isLoaded(book, "author");
            if (loaded)
                return "author was eagerly loaded";

            // Using the author through the proxy initializes it from the database.
            String name = book.getAuthor().getName();
            boolean loadedNow = em.getEntityManagerFactory().getPersistenceUnitUtil().isLoaded(book, "author");
            return loadedNow ? "lazy:" + name : "author not loaded after use";
        } finally {
            em.close();
        }
    }

    @Override
    public void insertCommercialAd(long id, String title, int seconds) {
        EntityManager em = pu.createEntityManager();
        try {
            em.persist(new CommercialAd(id, title, seconds));
        } finally {
            em.close();
        }
    }

    @Override
    public int findCommercialAdSeconds(long id) {
        EntityManager em = pu.createEntityManager();
        try {
            CommercialAd ad = em.find(CommercialAd.class, id);
            return ad == null ? -1 : ad.getSeconds();
        } finally {
            em.close();
        }
    }

    @Override
    public String useEntityAgent() throws Exception {
        // The agent is returned as AutoCloseable so callers need not compile
        // against Jakarta Persistence 4.0, as DBStoreEHFactory does.
        try (AutoCloseable agent = pu.createEntityAgent()) {
            return agent == null ? null : agent.getClass().getName();
        }
    }

    @Override
    public String generateDDL() {
        StringWriter out = new StringWriter();
        pu.generateDDL(out);
        return out.toString();
    }

    @Override
    public void createUnitWithGeneratedEntityResource() throws Exception {
        // Jakarta Data registers the bytes of a class that it generated for a record
        // as an in-memory resource whose name is the class file path. The name does not
        // start with "mappingfile-", so it must be registered as a resource and must not
        // be treated as an ORM mapping file.
        byte[] classBytes;
        try (InputStream in = AnnotatedItem.class.getResourceAsStream("AnnotatedItem.class")) {
            classBytes = readAll(in);
        }
        List<InMemoryMappingFile> generated = new ArrayList<>();
        generated.add(new InMemoryMappingFile(classBytes, "generated/GeneratedForRecord.class"));

        Map<String, Object> extra = new HashMap<>();
        extra.put("io.openliberty.persistence.internal.generatedEntities", generated);

        PersistenceServiceUnit other = service.createUnit(extra);
        try {
            EntityManager em = other.createEntityManager();
            try {
                // The unit must be usable and see the same table as the first unit.
                em.find(AnnotatedItem.class, -1L);
                em.find(UnannotatedItem.class, -1L);
            } finally {
                em.close();
            }
        } finally {
            other.close();
        }
    }

    @Override
    public String generatePersistentExecutorDDL() {
        StringWriter out = new StringWriter();
        service.getPersistentExecutorUnit().generateDDL(out);
        return out.toString();
    }

    @Override
    public long insertTask(int payloadSize) {
        EntityManager em = service.getPersistentExecutorUnit().createEntityManager();
        try {
            Task task = new Task();
            task.RESLT = payload(payloadSize);
            task.TASKB = payload(payloadSize);
            task.TASKINFO = payload(payloadSize);
            task.TRIG = payload(payloadSize);
            em.persist(task);
            em.flush();
            return task.ID;
        } finally {
            em.close();
        }
    }

    @Override
    public int findTaskInfoSize(long id) {
        EntityManager em = service.getPersistentExecutorUnit().createEntityManager();
        try {
            Task task = em.find(Task.class, id);
            return task == null ? -1 : task.TASKINFO.length;
        } finally {
            em.close();
        }
    }

    @Override
    public int findTaskResultSize(long id) {
        EntityManager em = service.getPersistentExecutorUnit().createEntityManager();
        try {
            Task task = em.find(Task.class, id);
            return task == null ? -1 : task.RESLT == null ? 0 : task.RESLT.length;
        } finally {
            em.close();
        }
    }

    @Override
    public int updateTaskResultWithStatement(long id, int newSize) throws Exception {
        EntityManager em = service.getPersistentExecutorUnit().createEntityManager();
        try {
            // Jakarta Persistence 4.0 removed EntityManager.createQuery(String) and added
            // createStatement(String), so it is called reflectively as the Persistent
            // Executor does, because this class is compiled against the older API.
            Method createStatement = EntityManager.class.getMethod("createStatement", String.class);
            Query statement = (Query) createStatement.invoke(em, "UPDATE Task t SET t.RESLT=:r WHERE t.ID=:i");
            statement.setParameter("r", payload(newSize));
            statement.setParameter("i", id);
            return statement.executeUpdate();
        } finally {
            em.close();
        }
    }

    @Override
    public String insertProperty(String id, String value) {
        EntityManager em = service.getPersistentExecutorUnit().createEntityManager();
        String where = "persist";
        try {
            em.persist(new Property(id, value));
            where = "flush";
            em.flush();
            return "none";
        } catch (RuntimeException x) {
            StringBuilder s = new StringBuilder(x.getClass().getName()).append(" thrown by ").append(where);
            for (Throwable cause = x.getCause(); cause != null; cause = cause.getCause()) {
                s.append(" <- ").append(cause.getClass().getName());
                if (cause instanceof SQLException)
                    s.append(" SQLState=").append(((SQLException) cause).getSQLState());
            }
            return s.toString();
        } finally {
            em.close();
        }
    }

    @Override
    public String findProperty(String id) {
        EntityManager em = service.getPersistentExecutorUnit().createEntityManager();
        try {
            Property property = em.find(Property.class, id);
            return property == null ? null : property.VAL;
        } finally {
            em.close();
        }
    }

    @Override
    public int queryTimeoutAfterHint(String hintName, int value) throws Exception {
        EntityManager em = service.getPersistentExecutorUnit().createEntityManager();
        try {
            TypedQuery<Long> query = em.createQuery("SELECT t.ID FROM Task t WHERE t.ID=:i", Long.class);
            query.setHint(hintName, value);
            // Query.getTimeout is new in Jakarta Persistence 3.2 and this class is compiled
            // against an older API, so it is called reflectively.
            Object timeout = Query.class.getMethod("getTimeout").invoke(query);
            return timeout == null ? -1 : ((Number) timeout).intValue();
        } finally {
            em.close();
        }
    }

    @Override
    public String flushOutsideTransaction(long id, String name) {
        EntityManager em = pu.createEntityManager();
        try {
            em.persist(new AnnotatedItem(id, name));
            em.flush();
            return "none";
        } catch (RuntimeException x) {
            return x.getClass().getName() + ": " + x.getMessage();
        } finally {
            em.close();
        }
    }

    private static byte[] payload(int size) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < size; i++)
            bytes[i] = (byte) i;
        return bytes;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) != -1;)
            out.write(buf, 0, n);
        return out.toByteArray();
    }
}
