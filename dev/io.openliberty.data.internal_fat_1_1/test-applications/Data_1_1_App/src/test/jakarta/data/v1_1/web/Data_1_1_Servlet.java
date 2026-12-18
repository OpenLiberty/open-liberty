/*******************************************************************************
 * Copyright (c) 2025, 2026 IBM Corporation and others.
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
package test.jakarta.data.v1_1.web;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.annotation.Resource;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.data.Limit;
import jakarta.data.Order;
import jakarta.data.Sort;
import jakarta.data.constraint.AtLeast;
import jakarta.data.constraint.AtMost;
import jakarta.data.constraint.Between;
import jakarta.data.constraint.In;
import jakarta.data.constraint.Like;
import jakarta.data.constraint.NotBetween;
import jakarta.data.constraint.NotNull;
import jakarta.data.exceptions.DataException;
import jakarta.data.expression.NumericExpression;
import jakarta.data.expression.TextExpression;
import jakarta.data.page.CursoredPage;
import jakarta.data.page.Page;
import jakarta.data.page.PageRequest;
import jakarta.data.page.PageRequest.Cursor;
import jakarta.data.restrict.Restrict;
import jakarta.data.restrict.Restriction;
import jakarta.data.spi.expression.literal.NumericLiteral;
import jakarta.inject.Inject;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.Persistence;
import jakarta.persistence.PersistenceException;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.transaction.NotSupportedException;
import jakarta.transaction.Status;
import jakarta.transaction.SystemException;
import jakarta.transaction.UserTransaction;

import org.junit.Test;

import componenttest.annotation.AllowedFFDC;
import componenttest.annotation.SkipIfSysProp;
import componenttest.app.FATServlet;
import test.jakarta.data.v1_1.web.Fraction.Decimal;
import test.jakarta.data.v1_1.web.Fraction.Decimal.Type;
import test.jakarta.data.v1_1.web.Giver.Category;
import test.jakarta.data.v1_1.web.Grantee.Focus;
import test.jakarta.data.v1_1.web.Mail.RecipientAddress;
import test.jakarta.data.v1_1.web.Mail.SenderAddress;

@SuppressWarnings("serial")
@WebServlet(loadOnStartup = 1, // ensure data from init is available to other servlets
            value = "/*")
public class Data_1_1_Servlet extends FATServlet {

    /**
     * Maximum number of seconds that a test waits for an asynchronous
     * operation to complete.
     */
    static final long TIMEOUT_S = TimeUnit.MINUTES.toSeconds(2);

    @Inject
    Advertisements ads;

    // Do not use this until after the init method.
    static boolean atLeastJPA4;

    @Inject
    Fractions fractions;

    @Inject
    Grants grants;

    @Inject
    Mailbox mailbox;

    @Inject
    Sectors sectors; // has security roles that will eventually be enforced

    @Inject
    StatefulFractionRepository statefulFractionRepo;

    @Inject
    StatefulFractions statefulFractions;

    @Resource
    UserTransaction tx;

    /**
     * Initialize read-only data that is prepopulated for tests
     */
    @Override
    public void init(ServletConfig config) throws ServletException {
        // TODO look into whether a transaction ought to be required here
        try {
            tx.begin();
            atLeastJPA4 = statefulFractions.atLeastJPA4();
            tx.commit();
        } catch (Exception x) {
            throw new ServletException(x);
        }

        System.out.println("Persistence provider supports JPA 4.0+? " + atLeastJPA4);

        // Fractions including 1/2, 1/3, 2/3, ... 19/20
        Set<Fraction> fractionsToAdd = new HashSet<Fraction>();
        for (int d = 2; d <= 20; d++)
            for (int n = 1; n < d; n++) {
                Fraction f = Fraction.of(n, d);
                System.out.println(f);
                fractionsToAdd.add(f);
            }
        fractions.supply(fractionsToAdd);

        // TODO enable once EclipseLink issue tracked by #34901 is fixed
        if (!isHibernatePersistence())
            return;
        Giver nih = Giver.of("National Institutes of Health", Category.GOVERNMENT);
        Giver raf = Giver.of("Rochester Area Foundation", Category.FOUNDATION);
        Giver mhs = Giver.of("Minnesota Historial Society", Category.FOUNDATION);
        grants.registerGiver(nih);
        grants.registerGiver(raf);
        grants.registerGiver(mhs);

        Grantee rctc = Grantee.of("Rochester Community and Technical College",
                                  Focus.EDUCATION);
        Grantee qhnc = Grantee.of("Quarry Hill Nature Center",
                                  Focus.ENVIRONMENT);
        Grantee fpr = Grantee.of("Family Promise Rochester",
                                 Focus.HOUSING);
        Grantee ochc = Grantee.of("History Center of Olmsted County",
                                  Focus.EDUCATION);
        Grantee mayo = Grantee.of("Mayo Clinic",
                                  Focus.HEALTH);
        grants.registerRecipient(rctc);
        grants.registerRecipient(qhnc);
        grants.registerRecipient(fpr);
        grants.registerRecipient(ochc);
        grants.registerRecipient(mayo);

        grants.issue(Grant.of(1001L, "Workforce Development Scholarships",
                              175000, true, nih, rctc,
                              List.of(LocalDate.of(2026, 6, 30),
                                      LocalDate.of(2026, 12, 31))));
        grants.issue(Grant.of(1002L, "Oak Savanna Restoration",
                              1200, false, raf, qhnc,
                              List.of(LocalDate.of(2026, 9, 30))));
        grants.issue(Grant.of(1003L, "Stoppel Farmstead Restoration Project",
                              14500, false, mhs, ochc,
                              List.of(LocalDate.of(2026, 9, 30),
                                      LocalDate.of(2026, 12, 31))));
        grants.issue(Grant.of(1004L, "Rural Health Initiative",
                              95000, true, raf, mayo,
                              List.of(LocalDate.of(2026, 6, 30),
                                      LocalDate.of(2026, 12, 31))));
        grants.issue(Grant.of(1005L, "Clinical and Translational Science Award",
                              48200000, true, nih, mayo,
                              List.of(LocalDate.of(2026, 3, 31),
                                      LocalDate.of(2026, 9, 30),
                                      LocalDate.of(2026, 12, 31))));
    }

    /**
     * Indicates if testing with the DB2 database.
     *
     * @return true if testing with the DB2 database.
     */
    static final boolean isDB2() {
        String jdbcJarName = System.getenv().getOrDefault("DB_DRIVER", "UNKNOWN");
        return jdbcJarName.startsWith("jcc");
    }

    /**
     * Indicates if testing with the Derby database.
     *
     * @return true if testing with the Derby database.
     */
    static final boolean isDerby() {
        String jdbcJarName = System.getenv().getOrDefault("DB_DRIVER", "UNKNOWN");
        return jdbcJarName.startsWith("derby");
    }

    /**
     * Indicates if testing with the Oracle database.
     *
     * @return true if testing with the Oracle database.
     */
    static final boolean isOracle() {
        String jdbcJarName = System.getenv().getOrDefault("DB_DRIVER", "UNKNOWN");
        return jdbcJarName.startsWith("ojdbc");
    }

    /**
     * Indicates if testing with the PostgreSQL database.
     *
     * @return true if testing with the PostgreSQL database.
     */
    static final boolean isPostgres() {
        String jdbcJarName = System.getenv().getOrDefault("DB_DRIVER", "UNKNOWN");
        return jdbcJarName.startsWith("postgre");
    }

    /**
     * Indicates if testing with the SQL Server database.
     *
     * @return true if testing with the SQL Server database.
     */
    static final boolean isSQLServer() {
        String jdbcJarName = System.getenv().getOrDefault("DB_DRIVER", "UNKNOWN");
        return jdbcJarName.startsWith("mssql");
    }

    /**
     * Indicates if testing with the Hibernate Persistence provider
     * rather than EclipseLink.
     *
     * @return true if testing with the Hibernate Persistence provider.
     */
    static final boolean isHibernatePersistence() {
        return Boolean.valueOf(System.getenv("TEST_HIBERNATE"));
    }

    /**
     * Tests that the Between and NotBetween constraint types can be assigned to
     * repository method parameters to enforce that matching entity attributes
     * are either within or not within a range of non-Literal expressions.
     */
    @Test
    public void testBetweenAndNotBetweenConstraintsWithExpressions() {
        Between<Integer> denominator2to10LessThanNumerator = //
                        Between.bounds(_Fraction.numerator.plus(2),
                                       _Fraction.numerator.plus(10));

        NotBetween<Integer> numeratorNot8to12LessThanDenominator = //
                        NotBetween.bounds(_Fraction.denominator.minus(12),
                                          _Fraction.denominator.minus(8));

        assertEquals(List.of("One Fifth",
                             "Four Sevenths",
                             "Five Sevenths",
                             "One Eighth",
                             "Five Eighths",
                             "Four Ninths",
                             "Five Ninths",
                             "Four Elevenths",
                             "Five Elevenths",
                             "Eight Elevenths",
                             "Nine Elevenths",
                             "Five Twelfths",
                             "Eight Thirteenths",
                             "Nine Thirteenths",
                             "Eleven Thirteenths",
                             "Nine Fourteenths",
                             "Eleven Fourteenths",
                             "Eight Fifteenths",
                             "Eleven Fifteenths",
                             "Nine Sixteenths",
                             "Eleven Sixteenths",
                             "Eleven Seventeenths",
                             "Fourteen Seventeenths",
                             "Fifteen Seventeenths",
                             "Eleven Eighteenths",
                             "Fourteen Nineteenths",
                             "Fifteen Nineteenths"),
                     fractions.withDenominatorBetweenNamedBeforeAndNumeratorNotBetween //
                     (denominator2to10LessThanNumerator,
                      "One Fourth",
                      numeratorNot8to12LessThanDenominator,
                      true) // must be reduced
                                     .map(f -> f.name)
                                     .toList());
    }

    /**
     * Tests that the Between and NotBetween constraint types can be assigned to
     * repository method parameters to enforce that matching entity attributes
     * are either within or not within a range of Literal values.
     */
    @Test
    public void testBetweenAndNotBetweenConstraintsWithLiterals() {

        assertEquals(List.of("One Fourteenth",
                             "Eleven Fourteenths",
                             "One Fifteenth",
                             "Four Fifteenths",
                             "Eleven Fifteenths",
                             "Fourteen Fifteenths",
                             "One Sixteenth",
                             "Eleven Sixteenths",
                             "Fifteen Sixteenths"),
                     fractions.withDenominatorBetweenNamedBeforeAndNumeratorNotBetween //
                     (Between.bounds(14, 16),
                      "Thirteen",
                      NotBetween.bounds(5, 10),
                      true)
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Tests that the Between and NotBetween constraint types can be assigned to
     * repository method parameters to enforce that matching entity attributes
     * are either within or not within a range of mostly Literals, but with one
     * non-Literal expression.
     */
    @Test
    public void testBetweenAndNotBetweenConstraintsWithOneExpression() {

        assertEquals(List.of("One Sixth",
                             "One Seventh",
                             "One Eighth",
                             "One Ninth",
                             "Two Ninths",
                             "Eight Ninths",
                             "One Tenth",
                             "Nine Tenths",
                             "One Eleventh",
                             "Two Elevenths",
                             "Ten Elevenths",
                             "One Twelfth",
                             "Eleven Twelfths"),
                     fractions.withDenominatorBetweenNamedBeforeAndNumeratorNotBetween //
                     (Between.bounds(6, 12),
                      "Two Sevenths",
                      NotBetween.bounds(3, _Fraction.name.length().minus(5)),
                      true) // must be reduced
                                     .map(f -> f.name)
                                     .toList());
    }

    /**
     * Supply restrictions to a repository method where one of the restrictions
     * is a restriction on a boolean attribute.
     */
    @Test
    public void testBooleanAttributeRestrictions() {

        assertEquals(List.of(11, 7, 5, 1),
                     fractions.where(Restrict.all(_Fraction.denominator.equalTo(12),
                                                  _Fraction.reduced.isTrue()))
                                     .map(f -> f.numerator)
                                     .toList());

        assertEquals(List.of(2, 3, 4),
                     fractions.withNameLike("%ixths",
                                            _Fraction.reduced.isFalse(),
                                            Order.by(_Fraction.numerator.asc()))
                                     .map(f -> f.numerator)
                                     .toList());
    }

    /**
     * Supply restrictions to a repository method where one of the restrictions
     * casts BigDecimal values to BigInteger in order to compare as whole numbers.
     */
    @Test
    public void testCastBigDecimalToBigInteger() {

        // EclipseLink does not have
        // CAST (value AS BIGINTEGER)
        if (!isHibernatePersistence())
            return;

        Restriction<Fraction> roundsUpTo2223 = _Fraction.decimal_ceiling
                        .times(BigDecimal.valueOf(10000L))
                        .asBigInteger()
                        .equalTo(BigInteger.valueOf(2223));

        assertEquals(List.of("2/9",
                             "4/18"),
                     fractions.where(roundsUpTo2223)
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());
    }

    /**
     * Supply restrictions to a repository method where one of the restrictions
     * casts BigDecimal values to Long in order to compare as whole numbers.
     */
    @Test
    public void testCastBigDecimalToLong() {

        // EclipseLink does not have
        // CAST (value AS LONG)
        if (!isHibernatePersistence())
            return;

        Restriction<Fraction> roundsDownTo5555 = _Fraction.decimal_truncated
                        .times(BigDecimal.valueOf(10000L))
                        .asLong()
                        .equalTo(5555L);

        assertEquals(List.of("5/9",
                             "10/18"),
                     fractions.where(roundsDownTo5555)
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());
    }

    /**
     * Supply restrictions to a repository method where one of the restrictions
     * casts double values to BigDecimal to compare with another BigDecimal value.
     */
    @Test
    public void testCastDoubleToBigDecimal() {
        // EclipseLink does not have
        // CAST (value AS BIGDECIMAL)
        if (!isHibernatePersistence())
            return;

        Restriction<Fraction> value_x_4_is_1pt5 = _Fraction.decimal_value
                        .times(4.0)
                        .asBigDecimal()
                        .equalTo(BigDecimal.valueOf(15, 1));

        assertEquals(List.of("3/8",
                             "6/16"),
                     fractions.where(value_x_4_is_1pt5)
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());

    }

    /**
     * Supply restrictions to a repository method where one of the restrictions
     * casts integer values to double in order to perform division that results
     * in a decimal value.
     */
    @Test
    public void testCastIntegerToDouble() {

        // EclipseLink does not have
        // CAST (value AS DOUBLE) for postgres and oracle and sqlserver
        // https://github.com/eclipse-ee4j/eclipselink/issues/2776
        if (!isHibernatePersistence() && (isPostgres() || isOracle() || isSQLServer()))
            return;

        Restriction<Fraction> within22to34Hundreths = _Fraction.numerator
                        .asDouble()
                        .dividedBy(_Fraction.denominator.asDouble())
                        .between(0.22, 0.34);

        assertEquals(List.of("1/3",
                             "1/4",
                             "2/6",
                             "2/7",
                             "2/8",
                             "3/9", "2/9",
                             "3/10",
                             "3/11",
                             "4/12", "3/12",
                             "4/13", "3/13",
                             "4/14",
                             "5/15", "4/15",
                             "5/16", "4/16",
                             "5/17", "4/17",
                             "6/18", "5/18", "4/18",
                             "6/19", "5/19",
                             "6/20", "5/20"),
                     fractions.where(within22to34Hundreths)
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());
    }

    /**
     * A repository method that returns CompletableFuture runs asynchronously,
     * even if not annotated Asynchronous, because as of Data 1.1, the Data
     * provider is required to do so for CompletionStage and Liberty's Data
     * provider chooses to also apply this to CompletableFuture, which inherits
     * from CompletionStage.
     */
    @Test
    public void testCompletableFutureWithoutAsyncAnno() //
                    throws ExecutionException, InterruptedException, //
                    TimeoutException {
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        CountDownLatch fractionUpdated = new CountDownLatch(1);
        CountDownLatch readyToRollBack = new CountDownLatch(1);

        CompletableFuture<Boolean> thread2 = CompletableFuture.supplyAsync(() -> {
            boolean reduced;
            try {
                tx.begin();
                reduced = fractions.reduce("Twelve Eighteenths", 2, 3);
                fractionUpdated.countDown();

                if (!readyToRollBack.await(TIMEOUT_S, TimeUnit.SECONDS))
                    throw new CompletionException(new TimeoutException());
            } catch (InterruptedException | //
                            NotSupportedException | //
                            SystemException x) {
                throw new CompletionException(x);
            } finally {
                try {
                    tx.rollback();
                } catch (SystemException x) {
                    throw new CompletionException(x);
                }
            }
            return reduced;
        });

        assertEquals(true,
                     fractionUpdated.await(TIMEOUT_S, TimeUnit.SECONDS));

        CompletableFuture<Optional<Fraction>> futureWriteLock = //
                        fractions.futureWriteLock("Twelve Eighteenths");

        try {
            Optional<Fraction> found = futureWriteLock.get(1, TimeUnit.SECONDS);
            fail("Should not be able to lock this entity: " + found);
        } catch (TimeoutException x) {
            // expected because the entity is locked
        } catch (ExecutionException x) {
            // can happen if the database times out the lock first
            boolean lockTimedOut = false;
            for (Throwable cause = x; cause != null; cause = cause.getCause())
                if (cause instanceof LockTimeoutException)
                    lockTimedOut = true;
            if (!lockTimedOut)
                throw x;
        }

        readyToRollBack.countDown();

        Fraction fraction = futureWriteLock.get(TIMEOUT_S, TimeUnit.SECONDS)
                        .orElseThrow();
        assertEquals("Twelve Eighteenths",
                     fraction.name);
        assertEquals(12,
                     fraction.numerator);
        assertEquals(18,
                     fraction.denominator);
        assertEquals(false,
                     fraction.reduced);

        assertEquals(true,
                     thread2.get(TIMEOUT_S, TimeUnit.SECONDS));
    }

    /**
     * A repository method that returns CompletionStage runs asynchronously,
     * even when not annotated Asynchronous, because as of Data 1.1, the Data
     * provider is required to do so for CompletionStage.
     */
    @Test
    public void testCompletionStageWithoutAsyncAnno() //
                    throws ExecutionException, InterruptedException, //
                    TimeoutException {
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        CountDownLatch fractionUpdated = new CountDownLatch(1);
        CountDownLatch readyToRollBack = new CountDownLatch(1);

        CompletableFuture<Boolean> thread2 = CompletableFuture.supplyAsync(() -> {
            boolean reduced;
            try {
                tx.begin();
                reduced = fractions.reduce("Two Eighteenths", 1, 9);
                fractionUpdated.countDown();

                if (!readyToRollBack.await(TIMEOUT_S, TimeUnit.SECONDS))
                    throw new CompletionException(new TimeoutException());
            } catch (InterruptedException | //
                            NotSupportedException | //
                            SystemException x) {
                throw new CompletionException(x);
            } finally {
                try {
                    tx.rollback();
                } catch (SystemException x) {
                    throw new CompletionException(x);
                }
            }
            return reduced;
        });

        assertEquals(true,
                     fractionUpdated.await(TIMEOUT_S, TimeUnit.SECONDS));

        CompletionStage<Fraction> pessimisticReadStage = //
                        fractions.futurePessimisticRead("Two Eighteenths");

        try {
            Fraction fraction = pessimisticReadStage
                            .toCompletableFuture()
                            .get(1, TimeUnit.SECONDS);
            fail("Should not be able to lock this entity: " + fraction);
        } catch (TimeoutException x) {
            // expected because the entity is locked
        } catch (ExecutionException x) {
            // can happen if the database times out the lock first
            boolean lockTimedOut = false;
            for (Throwable cause = x; cause != null; cause = cause.getCause())
                if (cause instanceof LockTimeoutException)
                    lockTimedOut = true;
            if (!lockTimedOut)
                throw x;
        }

        readyToRollBack.countDown();

        Fraction fraction = pessimisticReadStage
                        .toCompletableFuture()
                        .get(TIMEOUT_S, TimeUnit.SECONDS);
        assertEquals("Two Eighteenths",
                     fraction.name);
        assertEquals(2,
                     fraction.numerator);
        assertEquals(18,
                     fraction.denominator);
        assertEquals(false,
                     fraction.reduced);

        assertEquals(true,
                     thread2.get(TIMEOUT_S, TimeUnit.SECONDS));
    }

    /**
     * Use a repository method that has the Is annotation on one method
     * argument and another method argument is a composite All restriction.
     */
    @Test
    public void testCompositeAllRestrictionAndIsAnno() {

        assertEquals(List.of("Three Twelfths",
                             "Five Twelfths",
                             "Six Twelfths",
                             "Ten Twelfths"),
                     fractions.withNameLike("% Twelfths",
                                            Restrict.all(_Fraction.numerator.greaterThan(2),
                                                         _Fraction.name.notBetween("Four",
                                                                                   "Several"),
                                                         _Fraction.name.notStartsWith("E")),
                                            Order.by(_Fraction.numerator.asc())) //
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Use a repository method that has the Is annotation on one method
     * argument and another method argument is a composite Any restriction.
     */
    @Test
    public void testCompositeAnyRestrictionAndIsAnno() {

        assertEquals(List.of("Five Elevenths",
                             "Five Sevenths",
                             "Nine Elevenths",
                             "Ten Elevenths",
                             "Two Elevenths",
                             "Two Sevenths"),
                     fractions.withNameLike("%evenths",
                                            Restrict.any(_Fraction.name.like("T__ %"),
                                                         _Fraction.name.like("_i_e %")),
                                            Order.by(_Fraction.name.asc())) //
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Use a repository method that has the Is annotation on one method
     * argument and another method argument is a composite restriction
     * that has another composite restriction within it.
     */
    @Test
    public void testCompositeRestrictionsDepth2() {

        Restriction<Fraction> restriction = //
                        Restrict.all(_Fraction.numerator.notEqualTo(6),
                                     Restrict.any(_Fraction.numerator.lessThan(4),
                                                  _Fraction.numerator.greaterThanEqual(5)));

        assertEquals(List.of("Eight Ninths",
                             "Seven Ninths",
                             "Five Ninths",
                             "Three Ninths",
                             "Two Ninths"),
                     fractions.withNameLike("% Ninths",
                                            restriction,
                                            Order.by(_Fraction.numerator.desc())) //
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Supply a concatenation expression to a repository method.
     */
    @Test
    public void testConcatExpression() {

        assertEquals(List.of("One Seventh",
                             "One Ninth",
                             "One Tenth",
                             "One Eleventh",
                             "One Thirteenth",
                             "One Fourteenth",
                             "One Fifteenth",
                             "One Sixteenth",
                             "One Seventeenth",
                             "One Eighteenth",
                             "One Nineteenth"),
                     fractions.withNameLike("___ %",
                                            _Fraction.name.append("s").endsWith("nths"),
                                            Order.by(_Fraction.denominator.asc()))
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Uses a Delete method with a constraint parameter. The method is provided
     * by a stateful repository.
     */
    @Test
    public void testConstraintDeleteStateful() {
        // Populate with 1/24, 2/24, and 3/24.
        // Ensure deletion in the finally block.
        statefulFractionRepo.persistAll(List.of(Fraction.of(1, 24),
                                                Fraction.of(2, 24),
                                                Fraction.of(3, 24)));
        boolean removed = false;
        try {
            assertEquals(2,
                         statefulFractionRepo //
                                         .omit(Between.bounds(2, 10), // numerator
                                               _Fraction.denominator.equalTo(24)));

            Fraction f1_24 = statefulFractions.fetch(1, 24).orElseThrow();

            statefulFractionRepo.remove(f1_24);
            removed = true;
        } finally {
            // Ensure no fractions with denominator of 24 or more are left around
            if (!removed)
                fractions.discard(AtLeast.min(24),
                                  AtMost.max(Integer.MAX_VALUE),
                                  Restrict.unrestricted());
        }

        assertEquals(false,
                     statefulFractions.fetch(2, 24).isPresent());

        assertEquals(false,
                     statefulFractions.fetch(3, 24).isPresent());

        // Ensure we did not delete a non-matching entity:
        assertEquals(true,
                     statefulFractions.fetch(3, 20).isPresent());
    }

    /**
     * A repository method can declare a Constraint on a supertype of an
     * entity attribute that is convertible to the attribute type. This
     * behavior works without being explicitly required by Jakarta Data.
     * This test guards against regression. Applies scaling due to Oracle
     * stripping trailing 0s.
     */
    @Test
    public void testConstraintOnSupertypeOfAttribute() {
        List<BigDecimal> expected = List.of(BigDecimal.valueOf(3333, 4),
                                            BigDecimal.valueOf(3333, 4),
                                            BigDecimal.valueOf(3333, 4),
                                            BigDecimal.valueOf(3333, 4),
                                            BigDecimal.valueOf(3333, 4),
                                            BigDecimal.valueOf(3333, 4),
                                            BigDecimal.valueOf(3500, 4),
                                            BigDecimal.valueOf(3529, 4),
                                            BigDecimal.valueOf(3571, 4),
                                            BigDecimal.valueOf(3636, 4),
                                            BigDecimal.valueOf(3684, 4),
                                            BigDecimal.valueOf(3750, 4),
                                            BigDecimal.valueOf(3750, 4));

        Stream<BigDecimal> actual = fractions.whereTruncated(Between.bounds(0.333, 0.377))
                        .stream()
                        .map(f -> f.decimal.truncated());

        // Oracle strips trailing zeros from NUMBER values (0.3500 -> 0.35),
        // so restore the declared column scale before comparing.
        if (isOracle())
            actual = actual.map(bd -> bd.setScale(4));

        assertEquals(expected, actual.toList());
    }

    /**
     * Request cursor pagination from a repository method that accepts a
     * Restriction parameter, but specify the unrestricted restriction.
     * Verify the total count of elements and pages is computed correctly.
     */
    @Test
    public void testCursoredPageCountWithEmptyRestriction() {

        Between<Integer> denominators5to10 = Between.bounds(5, 10);

        Order<Fraction> order = Order.by(_Fraction.denominator.asc(),
                                         _Fraction.numerator.asc());

        Cursor fourSeventhsCursor = Cursor.forKey(7, 4);
        PageRequest page3Req = PageRequest.ofSize(5)
                        .pageNumber(3)
                        .afterCursor(fourSeventhsCursor);

        CursoredPage<Fraction> page3 = fractions
                        .fetchCursored(denominators5to10,
                                       true, // reduced
                                       Restrict.unrestricted(),
                                       order,
                                       page3Req);

        assertEquals(26L,
                     page3.totalElements());

        assertEquals(List.of("5/7",
                             "6/7",
                             "1/8",
                             "3/8",
                             "5/8"),
                     page3.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());
    }

    /**
     * Use a stateful repository to find an entity. Use a detach operation to
     * make the entity unmanaged. Make updates to the entity. After committing,
     * verify that updates made after the detach operation are not written to
     * the database.
     */
    @Test
    public void testDetach() throws Exception {

        boolean removed = false;
        try {
            // Populate with 5/23.
            // Ensure deletion in the finally block.
            tx.begin();
            statefulFractionRepo.write(Fraction.of(5, 23));
            tx.commit();

            System.out.println("Fetch 5/23 to detach, modify, and commit");

            tx.begin();
            Fraction f = statefulFractions.fetch(5, 23).orElseThrow();
            statefulFractions.detach(f);
            f.reduced = false;
            f.decimal = Decimal.of(4, 23);
            tx.commit();

            f = statefulFractions.fetch(5, 23).orElseThrow();

            // modifications from after detach should not be persisted
            assertEquals(true,
                         f.reduced);

            assertEquals(BigDecimal.valueOf(2173, 4), // first 4 decimals of 5/23
                         f.decimal.truncated());

            statefulFractionRepo.remove(f);
            removed = true;
        } finally {
            if (tx.getStatus() != Status.STATUS_NO_TRANSACTION)
                tx.rollback();

            // Ensure no fractions with denominator of 23 or more are left around
            if (!removed)
                fractions.discard(AtLeast.min(23),
                                  AtMost.max(Integer.MAX_VALUE),
                                  Restrict.unrestricted());
        }
    }

    /**
     * Use the QueryOptions annotation on a Find method to supply a load graph
     * that overrides loading of an ElementCollection to make it eager rather
     * than lazily loaded.
     *
     * Applies scaling due to Oracle stripping trailing 0s
     */
    @Test
    public void testEntityGraphAsQueryOption() {
        assertEquals(List.of(BigDecimal.valueOf(300, 3), // nearest tenth
                             BigDecimal.valueOf(310, 3), // nearest hundreth
                             BigDecimal.valueOf(313, 3)), // nearest thousandth
                     fractions.of(5, 16).orElseThrow().rounded
                                     .stream()
                                     .map(bd -> bd.setScale(3))
                                     .toList());

        assertEquals(List.of(BigDecimal.valueOf(900, 3), // nearest tenth
                             BigDecimal.valueOf(860, 3), // nearest hundreth
                             BigDecimal.valueOf(857, 3)), // nearest thousandth
                     fractions.of(6, 7).orElseThrow().rounded
                                     .stream()
                                     .map(bd -> bd.setScale(3))
                                     .toList());

        assertEquals(List.of(BigDecimal.valueOf(600, 3), // nearest tenth
                             BigDecimal.valueOf(620, 3), // nearest hundreth
                             BigDecimal.valueOf(615, 3)), // nearest thousandth
                     fractions.of(8, 13).orElseThrow().rounded
                                     .stream()
                                     .map(bd -> bd.setScale(3))
                                     .toList());
    }

    /**
     * Obtain cursored pages for queries with sort criteria that includes
     * expressions.
     */
    @Test
    public void testExpressionAsCursorElement() {
        // pages | # | denominator | proximity to 10 | 2nd char | name
        // 1       1            18                 0          e   Ten Eighteenths
        // 1       2            18                 1          l   Eleven Eighteenths
        // 1       3            18                 1          i   Nine Eighteenths
        // 1       4            18                 2          w   Twelve Eighteenths
        // 1       5            18                 2          i   Eight Eighteenths
        // 1       6            18                 3          h   Thirteen Eighteenths
        // 1       7            18                 3          e   Seven Eighteenths
        // 1       8            18                 4          o   Fourteen Eighteenths
        // 1       9            18                 4          i   Six Eighteenths
        // 1      10            18                 5          i   Fifteen Eighteenths
        // 2      11            18                 5          i   Five Eighteenths
        // 2      12            18                 6          o   Four Eighteenths
        // 2      13            18                 6          i   Sixteen Eighteenths
        // 2      14            18                 7          h   Three Eighteenths
        // 2      15            18                 7          e   Seventeen Eighteenths
        // 2      16            18                 8          w   Two Eighteenths
        // 2      17            18                 9          n   One Eighteenth
        // 2 3    18            19                 0          e   Ten Nineteenths
        // 2 3    19            19                 1          l   Eleven Nineteenths
        // 2 3    20            19                 1          i   Nine Nineteenths
        //   3    21            19                 2          w   Twelve Nineteenths
        //   3    22            19                 2          i   Eight Nineteenths
        //   3    23            19                 3          h   Thirteen Nineteenths
        //        24            19                 3          e   Seven Nineteenths
        //        25            19                 4          o   Fourteen Nineteenths
        //        26            19                 4          i   Six Nineteenths
        //        27            19                 5          i   Fifteen Nineteenths
        //        28            19                 5          i   Five Nineteenths
        //        29            19                 6          o   Four Nineteenths
        //        30            19                 6          i   Sixteen Nineteenths
        //        31            19                 7          h   Three Eighteenths
        //        32            19                 7          e   Seventeen Nineteenths
        //        33            19                 8          w   Two Nineteenths
        //        34            19                 8          i   Eighteen Nineteenths
        //        35            19                 9          n   One Nineteenths

        Order<Fraction> order = Order // also @OrderBy(_Fraction.DENOMINATOR) on method
                        .by(_Fraction.numerator.subtractedFrom(10).abs().asc(),
                            _Fraction.name.left(2).right(1).desc(), // 2nd char of name
                            _Fraction.name.asc());

        String pattern = "% _i__teenth%"; // Eighteenth(s), Nineteenth(s)

        CursoredPage<Fraction> page1 = fractions.namedLike(pattern,
                                                           order,
                                                           PageRequest.ofSize(10));

        assertEquals(List.of("Ten Eighteenths",
                             "Eleven Eighteenths",
                             "Nine Eighteenths",
                             "Twelve Eighteenths",
                             "Eight Eighteenths",
                             "Thirteen Eighteenths",
                             "Seven Eighteenths",
                             "Fourteen Eighteenths",
                             "Six Eighteenths",
                             "Fifteen Eighteenths"),
                     page1.stream()
                                     .map(f -> f.name)
                                     .toList());

        assertEquals(true,
                     page1.hasNext());
        assertEquals(true,
                     page1.hasTotals());
        assertEquals(35L,
                     page1.totalElements());
        assertEquals(4L,
                     page1.totalPages());

        Fraction lastOnPage = page1.content().get(page1.numberOfElements() - 1);
        Cursor lastOnPageCursor = Cursor.forKey(lastOnPage.denominator,
                                                Math.abs(10 - lastOnPage.numerator),
                                                lastOnPage.name.substring(1, 2),
                                                lastOnPage.name);
        PageRequest page2Req = PageRequest.ofSize(10).afterCursor(lastOnPageCursor);

        CursoredPage<Fraction> page2 = fractions.namedLike(pattern,
                                                           order,
                                                           page2Req);

        assertEquals(List.of("Five Eighteenths",
                             "Four Eighteenths",
                             "Sixteen Eighteenths",
                             "Three Eighteenths",
                             "Seventeen Eighteenths",
                             "Two Eighteenths",
                             "One Eighteenth",
                             "Ten Nineteenths",
                             "Eleven Nineteenths",
                             "Nine Nineteenths"),
                     page2.stream()
                                     .map(f -> f.name)
                                     .toList());

        assertEquals(true,
                     page2.hasNext());
        assertEquals(true,
                     page2.hasPrevious());
        assertEquals(true,
                     page2.hasTotals());
        assertEquals(35L,
                     page2.totalElements());
        assertEquals(4L,
                     page2.totalPages());

        Cursor sevenNineteenthsCursor = Cursor //
                        .forKey(19, 3, "e", "Seven Nineteenths");
        PageRequest page3Req = PageRequest.ofSize(6)
                        .beforeCursor(sevenNineteenthsCursor);

        CursoredPage<Fraction> page3 = fractions.namedLike(pattern,
                                                           order,
                                                           page3Req);

        assertEquals(true,
                     page3.hasNext());
        assertEquals(true,
                     page3.hasPrevious());
        assertEquals(true,
                     page3.hasTotals());
        assertEquals(35L,
                     page3.totalElements());

        assertEquals(List.of("Ten Nineteenths",
                             "Eleven Nineteenths",
                             "Nine Nineteenths",
                             "Twelve Nineteenths",
                             "Eight Nineteenths",
                             "Thirteen Nineteenths"),
                     page3.stream()
                                     .map(f -> f.name)
                                     .toList());
    }

    /**
     * Obtain cursored pages for queries with sort criteria that includes
     * expressions. The repository method also includes a Restriction
     * with expressions of its own.
     */
    @Test
    public void testExpressionsInCursorElementAndRestrictions() {
        //             desc     asc      desc   asc
        // pages | # | type | n * (d-1) | num / denom
        // 1       1      T           3     1 /  4
        // 1       2      T           4     1 /  5
        // 1       3      T           7     1 /  8
        // 1       4      T           8     2 /  5
        // 1       5      T           9     1 / 10
        // 1       6      T          21     3 /  8
        // 1       7      T          27     3 / 10
        // 1       8      T          35     5 /  8
        // 1       9      T          63     7 / 10
        // 1      10      T         105     7 / 16
        // 1      11      T         135     9 / 16
        // 2      12      R           5     1 /  6
        // 2      13      R           6     1 /  7
        // 2      14      R           8     1 /  9
        // 2      15      R          10     1 / 11
        // 2      16      R          12     2 /  7
        // 2      17      R          16     2 /  9
        // 2      18      R          18     3 /  7
        // 2      19      R          20     2 / 11
        //        20      R          24     4 /  7
        //        21      R          30     3 / 11
        //        22      R          32     4 /  9
        //        23      R          40     5 /  9
        // 3      24      R          40     4 / 11
        // 3      25      R          48     4 / 13
        // 3      26      R          50     5 / 11
        // 3      27      R          55     5 / 12
        // 3      28      R          60     6 / 11
        // 4      29      R          60     5 / 13
        // 4      30      R          65     5 / 14
        // 4      31      R          70     7 / 11
        // 4      32      R          72     6 / 13
        // 4      33      R          77     7 / 12
        // 4      34      R          80     8 / 11
        // 4      35      R          98     7 / 15
        // 4      36      R         108     9 / 13
        // 4      37      R         112     8 / 15
        //        38      R         112     7 / 17
        //        39      R         117     9 / 14
        //        40      R         128     8 / 17
        //        41      R         162     9 / 19

        Between<Integer> denominator3to10MoreThanNumerator = Between
                        .bounds(_Fraction.numerator.plus(3),
                                _Fraction.numerator.plus(10));

        Restriction<Fraction> filter = Restrict
                        .all(_Fraction.numerator.lessThanEqual(9),
                             _Fraction.name.length().notEqualTo(17));

        Order<Fraction> order = Order //
                        .by(_Fraction.decimal_type.desc(),
                            _Fraction.numerator
                                            .times(_Fraction.denominator.minus(1))
                                            .asc(),
                            _Fraction.numerator.desc());

        Cursor sevenSeventeenthsCursor = Cursor.forKey(Decimal.Type.REPEATING,
                                                       7 * (17 - 1),
                                                       7);
        PageRequest page4Req = PageRequest.beforeCursor(sevenSeventeenthsCursor,
                                                        4,
                                                        9,
                                                        true);

        CursoredPage<Fraction> page4 = fractions
                        .fetchCursored(denominator3to10MoreThanNumerator,
                                       true, // reduced
                                       filter,
                                       order,
                                       page4Req);

        assertEquals(List.of("5/13",
                             "5/14",
                             "7/11",
                             "6/13",
                             "7/12",
                             "8/11",
                             "7/15",
                             "9/13",
                             "8/15"),
                     page4.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());

        assertEquals(true,
                     page4.hasNext());
        assertEquals(true,
                     page4.hasPrevious());
        assertEquals(true,
                     page4.hasTotals());
        assertEquals(41L,
                     page4.totalElements());

        Fraction firstOnPage = page4.content().get(0);
        Cursor firstOnPageCursor = Cursor
                        .forKey(firstOnPage.decimal.type(),
                                firstOnPage.numerator * (firstOnPage.denominator - 1),
                                firstOnPage.numerator);
        PageRequest page3Req = PageRequest.ofSize(5).beforeCursor(firstOnPageCursor);

        CursoredPage<Fraction> page3 = fractions
                        .fetchCursored(denominator3to10MoreThanNumerator,
                                       true, // reduced
                                       filter,
                                       order,
                                       page3Req);

        assertEquals(List.of("4/11",
                             "4/13",
                             "5/11",
                             "5/12",
                             "6/11"),
                     page3.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());

        assertEquals(true,
                     page3.hasNext());
        assertEquals(true,
                     page3.hasPrevious());
        assertEquals(true,
                     page3.hasTotals());
        assertEquals(41L,
                     page3.totalElements());

        CursoredPage<Fraction> page1 = fractions
                        .fetchCursored(denominator3to10MoreThanNumerator,
                                       true, // reduced
                                       filter,
                                       order,
                                       PageRequest.ofSize(11));

        assertEquals(true,
                     page1.hasNext());
        assertEquals(true,
                     page1.hasTotals());
        assertEquals(41L,
                     page1.totalElements());
        assertEquals(4L,
                     page1.totalPages());

        assertEquals(List.of("1/4",
                             "1/5",
                             "1/8",
                             "2/5",
                             "1/10",
                             "3/8",
                             "3/10",
                             "5/8",
                             "7/10",
                             "7/16",
                             "9/16"),
                     page1.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());

        Fraction lastOnPage = page1.content().get(page1.numberOfElements() - 1);
        Cursor lastOnPageCursor = Cursor
                        .forKey(lastOnPage.decimal.type(),
                                lastOnPage.numerator * (lastOnPage.denominator - 1),
                                lastOnPage.numerator);
        PageRequest page2Req = PageRequest.afterCursor(lastOnPageCursor, 2, 8, false);

        CursoredPage<Fraction> page2 = fractions
                        .fetchCursored(denominator3to10MoreThanNumerator,
                                       true, // reduced
                                       filter,
                                       order,
                                       page2Req);

        assertEquals(List.of("1/6",
                             "1/7",
                             "1/9",
                             "1/11",
                             "2/7",
                             "2/9",
                             "3/7",
                             "2/11"),
                     page2.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());

        assertEquals(8,
                     page2.numberOfElements());
        assertEquals(false,
                     page2.hasTotals());
    }

    /**
     * The Fetching annotation requests eager loading of a value that would
     * normally be loaded lazily. Applies scaling due to Oracle stripping
     * trailing 0s.
     */
    @Test
    public void testFetching1() {

        Fraction f5_8 = fractions.withRoundedValues(5, 8)
                        .orElseThrow();
        BigDecimal rounded = f5_8.rounded.get(1);
        if (isOracle()) // Oracle strips trailing zeros: 0.630 -> 0.63
            rounded = rounded.setScale(3);
        assertEquals(BigDecimal.valueOf(630, 3), rounded);

        // EclipseLink eagerly loads the collection regardless, so we can only
        // test for an exception on Hibernate
        if (isHibernatePersistence()) {
            Fraction f3_8 = fractions.withoutRoundedValues(3, 8)
                            .orElseThrow();
            try {
                assertEquals(BigDecimal.valueOf(380, 3),
                             f3_8.rounded.get(1));
            } catch (PersistenceException x) {
                if ("org.hibernate.LazyInitializationException" //
                                .equals(x.getClass().getName()))
                    ; // expected
                else
                    throw x;
            }
        }
    }

    /**
     * A repository find method has two Fetching annotations: one requesting
     * eager loading of an association and another requesting eager fetching
     * of an element collection, both of which would normally be loaded lazily,
     * while another association that does not have a Fetching annotation
     * remains lazy and is not available outside of a persistence context.
     */
    @Test
    public void testFetching2() {
        // TODO enable once EclipseLink issue tracked by #34901 is fixed
        if (!isHibernatePersistence())
            return;

        Grant g = grants.withGiverAndReportingDates(1002L)
                        .orElseThrow();

        assertEquals(1002L,
                     g.id);
        assertEquals("Oak Savanna Restoration",
                     g.title);
        assertEquals(1200,
                     g.amount);
        assertEquals(false,
                     g.renewable);

        // giver was eagerly loaded by @Fetching
        assertEquals(true,
                     Persistence.getPersistenceUtil().isLoaded(g, "giver"));
        assertEquals("Rochester Area Foundation",
                     g.giver.name);
        assertEquals(Giver.Category.FOUNDATION,
                     g.giver.category);

        // reportingDates was eagerly loaded by @Fetching
        assertEquals(true,
                     Persistence.getPersistenceUtil().isLoaded(g, "reportingDates"));
        assertEquals(List.of(LocalDate.of(2026, 9, 30)),
                     g.reportingDates);

        // recipient was not requested by @Fetching
        // PersistenceUtil.isLoaded is the reliable way to check this because
        // accessing a public field on a lazy @ManyToOne proxy returns null
        // rather than raising LazyInitializationException (Hibernate only
        // intercepts initialization through bytecode-enhanced getters, not
        // direct public field reads)
        assertEquals(false,
                     Persistence.getPersistenceUtil().isLoaded(g, "recipient"));
    }

    /**
     * Use a repository method annotated with both {@code @Fetching} and
     * {@code @QueryOptions(entityGraph=...)} to verify that the two mechanisms
     * combine: the {@code @Fetching} annotation eagerly loads one association
     * and the entity graph eagerly loads an element collection, while
     * another association remains lazy because neither mechanism requests it.
     */
    @Test
    public void testFetchingAddedToQueryOptionEntityGraph() {
        // TODO enable once EclipseLink issue tracked by #34901 is fixed
        if (!isHibernatePersistence())
            return;

        // Grant 1003: MHS -> History Center of Olmsted County
        Grant g = grants.withRecipientAndReportingDates(1003L)
                        .orElseThrow();

        assertEquals(1003L,
                     g.id);
        assertEquals("Stoppel Farmstead Restoration Project",
                     g.title);
        assertEquals(14500,
                     g.amount);
        assertEquals(false,
                     g.renewable);

        // recipient was eagerly loaded by the entity graph
        assertEquals(true,
                     Persistence.getPersistenceUtil().isLoaded(g, "recipient"));
        assertEquals("History Center of Olmsted County",
                     g.recipient.name);
        assertEquals(Grantee.Focus.EDUCATION,
                     g.recipient.focus);

        // reportingDates was eagerly loaded by @Fetching
        assertEquals(true,
                     Persistence.getPersistenceUtil().isLoaded(g, "reportingDates"));
        assertEquals(List.of(LocalDate.of(2026, 9, 30),
                             LocalDate.of(2026, 12, 31)),
                     g.reportingDates);

        // giver was not requested by @Fetching or the entity graph;
        // PersistenceUtil.isLoaded is the reliable way to check this because
        // accessing a public field on a lazy @ManyToOne proxy returns null
        // rather than raising LazyInitializationException (Hibernate only
        // intercepts initialization through bytecode-enhanced getters, not
        // direct public field reads)
        assertEquals(false,
                     Persistence.getPersistenceUtil().isLoaded(g, "giver"));
    }

    /**
     * Use a repository method annotated with both {@code @Fetching} and
     * {@code @QueryOptions} where the latter includes a query hint that
     * specifies a jakarta.persistence.loadgraph. Verify that the two
     * mechanisms combine: the load graph loads one association and the
     * {@code @Fetching} annotation eagerly loads the other association,
     * while the element collection remains lazy because neither mechanism
     * requests it.
     */
    @Test
    public void testFetchingAddedToQueryOptionHintsLoadGraph() {
        // TODO enable once EclipseLink issue tracked by #34901 is fixed
        if (!isHibernatePersistence())
            return;

        // Grant 1005: NIH -> Mayo Clinic
        Grant g = grants.withGiverAndRecipient(1005L)
                        .orElseThrow();

        assertEquals(1005L,
                     g.id);
        assertEquals("Clinical and Translational Science Award",
                     g.title);
        assertEquals(48200000,
                     g.amount);
        assertEquals(true,
                     g.renewable);

        // giver was eagerly loaded by @Fetching
        assertEquals(true,
                     Persistence.getPersistenceUtil().isLoaded(g, "giver"));
        assertEquals("National Institutes of Health",
                     g.giver.name);
        assertEquals(Giver.Category.GOVERNMENT,
                     g.giver.category);

        // recipient was eagerly loaded by the load graph
        assertEquals(true,
                     Persistence.getPersistenceUtil().isLoaded(g, "recipient"));
        assertEquals("Mayo Clinic",
                     g.recipient.name);
        assertEquals(Grantee.Focus.HEALTH,
                     g.recipient.focus);

        // reportingDates was not requested by @Fetching or the entity graph;
        assertEquals(false,
                     Persistence.getPersistenceUtil().isLoaded(g, "reportingDates"));
    }

    /**
     * Use a repostitory method annotated Fetching to eagerly load the value of
     * an ElementCollection attribute of an embeddable. This verifies that a dot
     * can be used to navigate from attributes to subattributes and so on.
     */
    @Test
    public void testFetchingAttributeOfEmbeddable() throws Exception {
        mailbox.empty();

        tx.begin();
        Mail mail = Mail.of(101L, 82, 0.42f,
                            RecipientAddress.of("Rochester", "MN", 55901, List //
                                            .of("Jack Karta",
                                                "H115",
                                                "Building 50, Floor 2",
                                                "IBM Rochester Campus")),
                            SenderAddress.of("Rochester", "MN", 55901, List //
                                            .of("Jay Karta",
                                                "C220",
                                                "Building 30, Floor 2",
                                                "IBM Rochester Campus")));
        mailbox.send(mail);
        tx.commit();

        // evict the persisted instance so the query must reload it
        mailbox.detach(mail);

        mail = mailbox.withRecipientLines(101L)
                        .orElseThrow();

        // detach the freshly loaded instance so lazy loading can't happen
        mailbox.detach(mail);

        assertEquals(101L,
                     mail.id);

        assertEquals(82,
                     mail.postage);

        assertEquals(0.42f,
                     mail.weight,
                     0.001f);

        assertNotNull(mail.recipient);
        assertNotNull(mail.recipient.address);
        assertEquals("Rochester",
                     mail.recipient.address.city);
        assertEquals("MN",
                     mail.recipient.address.stateCode);
        assertEquals(Integer.valueOf(55901),
                     mail.recipient.address.zip);
        // should have been eagerly fetched:
        assertEquals(List.of("Jack Karta",
                             "H115",
                             "Building 50, Floor 2",
                             "IBM Rochester Campus"),
                     mail.recipient.address.lines);

        assertNotNull(mail.sender);
        assertNotNull(mail.sender.address);
        assertEquals("Rochester",
                     mail.sender.address.city);
        assertEquals("MN",
                     mail.sender.address.stateCode);
        assertEquals(Integer.valueOf(55901),
                     mail.sender.address.zip);
        // sender.address.lines was not requested by the Fetching annotation,
        // but we cannot assert that it is unloaded: Hibernate 8.0.0 Beta 3
        // loads collection attributes under a nested embeddable eagerly even
        // with a fetch graph that excludes them, EclipseLink loads them eagerly
        // regardless, and PersistenceUtil.isLoaded raises an exception for them
        // on EclipseLink.

        mailbox.empty();
    }

    /**
     * Use a repostitory method annotated Fetching to eagerly load the values of
     * two ElementCollection attributes of an embeddable. This verifies that a dot
     * can be used to navigate from attributes to subattributes and so on.
     */
    @Test
    public void testFetchingAttributesOfEmbeddable() throws Exception {
        mailbox.empty();

        tx.begin();
        Mail mail = Mail.of(102L, 140, 1.81f,
                            RecipientAddress.of("Rochester", "MN", 55901, List //
                                            .of("Jake Arta",
                                                "E206",
                                                "Building 30, Floor 3",
                                                "IBM Rochester Campus")),
                            SenderAddress.of("Rochester", "MN", 55901, List //
                                            .of("Jack Karta",
                                                "A215",
                                                "Building 50, Floor 3",
                                                "IBM Rochester Campus")));
        mailbox.send(mail);
        tx.commit();

        // evict the persisted instance so the query must reload it
        mailbox.detach(mail);

        mail = mailbox.withBothLines(102L)
                        .orElseThrow();

        // detach the freshly loaded instance so lazy loading can't happen
        mailbox.detach(mail);

        assertEquals(102L,
                     mail.id);

        assertEquals(140,
                     mail.postage);

        assertEquals(1.81f,
                     mail.weight,
                     0.001f);

        assertNotNull(mail.recipient);
        assertNotNull(mail.recipient.address);
        assertEquals("Rochester",
                     mail.recipient.address.city);
        assertEquals("MN",
                     mail.recipient.address.stateCode);
        assertEquals(Integer.valueOf(55901),
                     mail.recipient.address.zip);
        // should have been eagerly fetched:
        assertEquals(List.of("Jake Arta",
                             "E206",
                             "Building 30, Floor 3",
                             "IBM Rochester Campus"),
                     mail.recipient.address.lines);

        assertNotNull(mail.sender);
        assertNotNull(mail.sender.address);
        assertEquals("Rochester",
                     mail.sender.address.city);
        assertEquals("MN",
                     mail.sender.address.stateCode);
        assertEquals(Integer.valueOf(55901),
                     mail.sender.address.zip);
        // should have been eagerly fetched:
        assertEquals(List.of("Jack Karta",
                             "A215",
                             "Building 50, Floor 3",
                             "IBM Rochester Campus"),
                     mail.sender.address.lines);

        mailbox.empty();
    }

    /**
     * Use a repostitory method annotated Fetching to eagerly load the value of
     * an ElementCollection attribute of an embeddable. The method is also
     * annotated Select to retrieve only the value of the ElementCollection
     * attribute.
     */
    @Test
    public void testFetchingSelected() throws Exception {
        mailbox.empty();

        tx.begin();
        Mail mail = Mail.of(103L, 82, 0.36f,
                            RecipientAddress.of("Rochester", "MN", 55901, List //
                                            .of("Jie Karta",
                                                "G124",
                                                "Building 25, Floor 3",
                                                "IBM Rochester Campus")),
                            SenderAddress.of("Rochester", "MN", 55901, List //
                                            .of("Jack Karta",
                                                "B115",
                                                "Building 50, Floor 2",
                                                "IBM Rochester Campus")));
        mailbox.send(mail);
        tx.commit();

        // evict the persisted instance so the query must reload it
        mailbox.detach(mail);

        List<String> lines = mailbox.senderLines(103L)
                        .orElseThrow();

        // should have been eagerly fetched:
        assertEquals(List.of("Jack Karta",
                             "B115",
                             "Building 50, Floor 2",
                             "IBM Rochester Campus"),
                     lines);

        mailbox.empty();
    }

    /**
     * Tests a Find method with the First annotation specifying a value
     * larger than 1.
     */
    @Test
    public void testFindFirst10() {

        Restriction<Fraction> notReduced = _Fraction.reduced.isFalse();

        Order<Fraction> alphabetized = Order.by(_Fraction.name.ascIgnoreCase());

        assertEquals(List.of(8, // Eight
                             18, // Eighteen
                             15, // Fifteen
                             5, // Five
                             4, // Four
                             14, // Fourteen
                             6, // Six
                             16, // Sixteen
                             10, // Ten
                             12), // Twelve
                     fractions.atMost10Numerators(20,
                                                  notReduced,
                                                  alphabetized));
    }

    /**
     * Tests a Find method with the First annotation specifying a value
     * but where there are less results available than requested.
     */
    @Test
    public void testFindFirstReturnsLesserAmount() {

        Restriction<Fraction> firstLetterIsF = _Fraction.name.startsWith("F");

        Order<Fraction> reverseAlphabetized = Order.by(_Fraction.name.desc());

        assertEquals(List.of(14, // Fourteen
                             4, // Four
                             5, // Five
                             15), // Fifteen
                     fractions.atMost10Numerators(18,
                                                  firstLetterIsF,
                                                  reverseAlphabetized));
    }

    /**
     * Tests interoperability with Jakarta Persistence's Inheritance
     * and DiscriminatorColumn by defining entities that inherit from
     * a common abstract ancestor entity, for which a repository is defined.
     */
    @Test
    public void testInheritanceFromAbstractEntity() {
        ads.removeBySponsorIn(List.of("Open Liberty",
                                      "Eclipse Foundation",
                                      "IBM"));

        LocalDate today = LocalDate.now();

        Advertisement ad1 = ads
                        .add(Billboard.create(1,
                                              "IBM",
                                              today.plusDays(4),
                                              today.plusDays(8),
                                              "3605 Highway 52 North, Rochester, MN 55901"));
        assertEquals(ad1.toString(),
                     true,
                     ad1 instanceof Billboard);

        Advertisement ad2 = ads
                        .add(Billboard.create(2,
                                              "Open Liberty",
                                              today.plusDays(2),
                                              today.plusDays(3),
                                              "3605 Highway 52 North, Rochester, MN 55901"));
        assertEquals(ad2.toString(),
                     true,
                     ad2 instanceof Billboard);

        Advertisement ad3 = ads
                        .add(Billboard.create(3,
                                              "Open Liberty",
                                              today.plusDays(9),
                                              today.plusDays(12),
                                              // test case later switches this to
                                              // 111 Broadway Ave S, Rochester, MN 55904
                                              "3605 Highway 52 North, Rochester, MN 55901"));
        assertEquals(ad3.toString(),
                     true,
                     ad3 instanceof Billboard);

        Advertisement ad4 = ads
                        .add(Commercial.create(4,
                                               "Eclipse Foundation",
                                               "NBC",
                                               40,
                                               LocalDateTime.of(today,
                                                                LocalTime.of(16, 44, 4))));
        assertEquals(ad4.toString(),
                     true,
                     ad4 instanceof Commercial);

        Advertisement ad5 = ads
                        .add(Billboard.create(5,
                                              "Eclipse Foundation",
                                              today.plusDays(15),
                                              today.plusDays(25),
                                              "3605 Highway 52 North, Rochester, MN 55901"));
        assertEquals(ad5.toString(),
                     true,
                     ad5 instanceof Billboard);

        Advertisement ad6 = ads
                        .add(Commercial.create(6,
                                               "Open Liberty",
                                               "ABC",
                                               60,
                                               // test case later switches to
                                               // today @19:20:21
                                               LocalDateTime.of(today,
                                                                LocalTime.of(18, 6, 0))));
        assertEquals(ad6.toString(),
                     true,
                     ad6 instanceof Commercial);

        // @Find method

        List<Advertisement> list = ads.sponsoredBy("Eclipse Foundation");
        assertEquals(list.toString(),
                     2,
                     list.size());

        Advertisement ad;
        Commercial c;
        Billboard b;

        assertNotNull(ad = list.get(0));
        assertEquals(4,
                     ad.id);
        assertEquals("Eclipse Foundation",
                     ad.sponsor);
        assertEquals(ad.toString(),
                     true,
                     ad instanceof Commercial);
        c = (Commercial) ad;
        assertEquals("NBC",
                     c.network);
        assertEquals(40,
                     c.numSeconds);
        assertEquals(LocalDateTime.of(today,
                                      LocalTime.of(16, 44, 4)),
                     c.showAt);

        assertNotNull(ad = list.get(1));
        assertEquals(5,
                     ad.id);
        assertEquals("Eclipse Foundation",
                     ad.sponsor);
        assertEquals(ad.toString(),
                     true,
                     ad instanceof Billboard);
        b = (Billboard) ad;
        assertEquals(today.plusDays(15),
                     b.firstDay);
        assertEquals(today.plusDays(25),
                     b.lastDay);
        assertEquals("3605 Highway 52 North, Rochester, MN 55901",
                     b.location);

        // @Update method

        Billboard b3 = (Billboard) ad3;
        b3.location = "111 Broadway Ave S, Rochester, MN 55904";
        ads.redeploy(b3);

        // UPDATE query

        assertEquals(true,
                     ads.changeTimeShown(6,
                                         LocalDateTime.of(today,
                                                          LocalTime.of(19, 20, 21))));

        // @Find again to confirm updates

        list = ads.sponsoredBy("Open Liberty");
        assertEquals(list.toString(),
                     3,
                     list.size());

        assertNotNull(ad = list.get(0));
        assertEquals(2,
                     ad.id);
        assertEquals("Open Liberty",
                     ad.sponsor);
        assertEquals(ad.toString(),
                     true,
                     ad instanceof Billboard);
        b = (Billboard) ad;
        assertEquals(today.plusDays(2),
                     b.firstDay);
        assertEquals(today.plusDays(3),
                     b.lastDay);
        assertEquals("3605 Highway 52 North, Rochester, MN 55901",
                     b.location);

        assertNotNull(ad = list.get(1));
        assertEquals(3,
                     ad.id);
        assertEquals("Open Liberty",
                     ad.sponsor);
        assertEquals(ad.toString(),
                     true,
                     ad instanceof Billboard);
        b = (Billboard) ad;
        assertEquals(today.plusDays(9),
                     b.firstDay);
        assertEquals(today.plusDays(12),
                     b.lastDay);
        assertEquals("111 Broadway Ave S, Rochester, MN 55904", // changed
                     b.location);

        assertNotNull(ad = list.get(2));
        assertEquals(6,
                     ad.id);
        assertEquals("Open Liberty",
                     ad.sponsor);
        assertEquals(ad.toString(),
                     true,
                     ad instanceof Commercial);
        c = (Commercial) ad;
        assertEquals("ABC",
                     c.network);
        assertEquals(60,
                     c.numSeconds);
        assertEquals(LocalDateTime.of(today,
                                      LocalTime.of(19, 20, 21)), // changed
                     c.showAt);

        // delete method:

        assertEquals(6L,
                     ads.removeBySponsorIn(List.of("Open Liberty",
                                                   "Eclipse Foundation",
                                                   "IBM")));
    }

    /**
     * Tests that the Is annotation can be applied to repository method parameters
     * to enforce constraints on minimum and maximum values.
     */
    @Test
    public void testIsAnnoAtLeastAndAtMost() {

        assertEquals(List.of("One Third",
                             "One Fourth",
                             "One Fifth",
                             "Two Thirds",
                             "Two Fourths",
                             "Two Fifths",
                             "Three Fourths",
                             "Three Fifths",
                             "Four Fifths"),
                     fractions.havingDenominatorWithin(3, 5)
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Tests that the Is annotation can be applied to repository method parameters
     * to enforce constraints on equality and inequality.
     */
    @Test
    public void testIsAnnoEqualityAndInequality() {
        Order<Fraction> order = Order.by(Sort.desc(_Fraction.DECIMAL_VALUE));

        assertEquals(List.of("Four Fifths",
                             "Two Fifths",
                             "One Fifth"),
                     fractions.withDenominatorButNotNumerator(5,
                                                              3,
                                                              order)
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Tests that the Is annotation can be applied to repository method parameters
     * to enforce matching a pattern. Use cursor-based pagination to obtain results.
     */
    @Test
    public void testIsAnnoLike() {

        Order<Fraction> descendingNumerator = //
                        Order.by(Sort.desc(_Fraction.NUMERATOR));

        Cursor threeFifths = Cursor.forKey(5, 3);

        PageRequest page2Req = PageRequest.ofSize(5)
                        .afterCursor(threeFifths)
                        .pageNumber(2)
                        .withoutTotal();

        CursoredPage<Fraction> page2 = fractions.namedLike("%fths",
                                                           descendingNumerator,
                                                           page2Req);
        assertEquals(List.of("Two Fifths",
                             "Eleven Twelfths",
                             "Ten Twelfths",
                             "Nine Twelfths",
                             "Eight Twelfths"),
                     page2.stream()
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));

        assertEquals(2L, page2.pageRequest().page());
        assertEquals(5L, page2.numberOfElements());
        assertEquals(true, page2.hasPrevious());
        assertEquals(true, page2.hasNext());

        CursoredPage<Fraction> page1 = fractions.namedLike("%fths",
                                                           descendingNumerator,
                                                           page2.previousPageRequest());

        assertEquals(List.of("Four Fifths",
                             "Three Fifths"),
                     page1.stream()
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));

        assertEquals(1L, page1.pageRequest().page());
        assertEquals(2L, page1.numberOfElements());
        assertEquals(false, page1.hasPrevious());
        assertEquals(true, page1.hasNext());

        CursoredPage<Fraction> page3 = fractions.namedLike("%fths",
                                                           descendingNumerator,
                                                           page2.nextPageRequest());

        assertEquals(List.of("Seven Twelfths",
                             "Six Twelfths",
                             "Five Twelfths",
                             "Four Twelfths",
                             "Three Twelfths"),
                     page3.stream()
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));

        assertEquals(3L, page3.pageRequest().page());
        assertEquals(5L, page3.numberOfElements());
        assertEquals(true, page3.hasPrevious());
        assertEquals(true, page3.hasNext());

        CursoredPage<Fraction> page4 = fractions.namedLike("%fths",
                                                           descendingNumerator,
                                                           page3.nextPageRequest());

        assertEquals(List.of("Two Twelfths"),
                     page4.stream()
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));

        assertEquals(4L, page4.pageRequest().page());
        assertEquals(1L, page4.numberOfElements());
        assertEquals(true, page4.hasPrevious());
        assertEquals(false, page4.hasNext());
    }

    /**
     * A repository method is annotated JakartaQuery and Select and returns
     * a Java record. The Select annotations on the method determine the
     * order of and which entity attributes are chosen to construct an
     * instance of the Java record.
     */
    @Test
    public void testJakartaQueryAndSelectAnnosOnMethod() {
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        assertArrayEquals(new Ratio[] { new Ratio(7, 8),
                                        new Ratio(5, 8),
                                        new Ratio(3, 8) },
                          fractions.toRatiosIfReduced("% Eighths", true));
    }

    /**
     * A repository method is annotated JakartaQuery and returns a
     * Java record with record components that are annotated Select.
     * The Select annotations on the record components determine the
     * order of and which entity attributes are chosen to construct
     * instances of the Java record.
     */
    @Test
    public void testJakartaQueryAnnoOnMethodAndSelectOnRecordComponent() {
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        Slope slope = fractions.toSlope("Four Sevenths");

        assertEquals(4,
                     slope.rise());
        assertEquals(7,
                     slope.run());
    }

    /**
     * Use a repository method that is annotated JakartaQuery that has
     * both Restriction and Order parameters.
     */
    @Test
    public void testJakartaQueryWithRestrictionAndOrder() {
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        Restriction<Fraction> ninthsAndTenths = //
                        Restrict.any(_Fraction.denominator.equalTo(9),
                                     _Fraction.denominator.equalTo(10));

        assertEquals(List.of("One Ninth",
                             "Two Ninths",
                             "Two Tenths",
                             "Three Ninths",
                             "Three Tenths",
                             "Four Ninths",
                             "Four Tenths"),
                     fractions.squareRootBetween(0.33,
                                                 0.67,
                                                 ninthsAndTenths,
                                                 Order.by(_Fraction.numerator.asc(),
                                                          _Fraction.denominator.asc()))
                                     .stream()
                                     .map(f -> f.name)
                                     .toList());
    }

    /**
     * Supply LEFT and RIGHT expressions to a repository method.
     */
    @Test
    public void testLeftAndRightExpressions() {

        Restriction<Fraction> restriction = //
                        Restrict.all(_Fraction.name.left(4).right(1).equalTo(" "),
                                     Restrict.any(_Fraction.name.right(3).equalTo("fth"),
                                                  _Fraction.name.right(4).equalTo("fths")));

        assertEquals(List.of("Ten Twelfths",
                             "Six Twelfths",
                             "Two Twelfths",
                             "One Twelfth",
                             "Two Fifths",
                             "One Fifth"),
                     fractions.withNameLike("%",
                                            restriction,
                                            Order.by(_Fraction.denominator.desc(),
                                                     _Fraction.numerator.desc()))
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Supply a LENGTH expression to a repository method.
     */
    @Test
    public void testLengthExpression() {

        assertEquals(List.of("One Tenth",
                             "One Ninth",
                             "One Sixth",
                             "One Fifth",
                             "One Third",
                             "One Half"),
                     fractions.withNameLike("%",
                                            _Fraction.name.length().lessThan(10),
                                            Order.by(_Fraction.denominator.desc()))
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Tests that the Like constraint type can be assigned to a repository
     * method parameter to enforce that an entity attributes is matched
     * according to a computed expression.
     */
    @Test
    public void testLikeConstraintWithExpression() {

        Like first3CharsAlsoAppearLaterInName = //
                        Like.pattern(_Fraction.name
                                        .left(3)
                                        .append("%")
                                        .prepend("___%"),
                                     '^');

        assertEquals(List.of("Eight Eighteenths",
                             "Four Fourteenths",
                             "Nine Nineteenths",
                             "Seven Seventeenths",
                             "Six Sixteenths",
                             "Twelve Twentieths"),
                     fractions.named(first3CharsAlsoAppearLaterInName,
                                     Order.by(_Fraction.name.asc()),
                                     Limit.of(10)));

    }

    /**
     * Tests that the Like constraint type can be assigned to a repository
     * method parameter to enforce that an entity attributes is matched
     * according to a literal value.
     */
    @Test
    public void testLikeConstraintWithLiteral() {

        assertEquals(List.of("Seven Eighths"),
                     fractions.named(Like.literal("Seven Eighths"),
                                     Order.by(),
                                     Limit.of(7)));

        assertEquals(List.of(),
                     fractions.named(Like.literal("Seven %"),
                                     Order.by(),
                                     Limit.of(8)));
    }

    /**
     * Tests that the Like constraint types can be assigned to a repository
     * method parameter to enforce that an entity attributes is matched
     * according to an escaped pattern.
     */
    @Test
    public void testLikeConstraintWithCustomEscapedPattern() {

        assertEquals(List.of("Five Sixteenths",
                             "Five Sixths",
                             "Four Sixteenths",
                             "Four Sixths"),
                     fractions.named(Like.pattern("Fccc Sixxsthxs",
                                                  'c', // char wildcard, normally _
                                                  's', // string wildcard, normally %
                                                  'x'), // escape char, normally \
                                     Order.by(Sort.asc(_Fraction.NAME)),
                                     Limit.of(6)));
    }

    /**
     * Tests that the Like constraint types can be assigned to a repository
     * method parameter to enforce that an entity attributes is matched
     * according to a simple pattern with wildcards. Also use a Limit parameter
     * to restrict the number of results returned.
     */
    @Test
    public void testLikeConstraintWithPatternAndLimit() {

        assertEquals(List.of("Three Fifths",
                             "Three Ninths",
                             "Three Sixths",
                             "Two Fifths",
                             "Two Ninths",
                             "Two Sixths"),
                     fractions.named(Like.pattern("T% _i_ths"),
                                     Order.by(Sort.asc(_Fraction.NAME)),
                                     Limit.of(10)));

        // reversing the order and limiting to 4 results:
        assertEquals(List.of("Two Sixths",
                             "Two Ninths",
                             "Two Fifths",
                             "Three Sixths"),
                     fractions.named(Like.pattern("T% _i_ths"),
                                     Order.by(Sort.desc(_Fraction.NAME)),
                                     Limit.of(4)));
    }

    /**
     * Tests a Limit that has an offset from the first result.
     */
    @Test
    public void testLimitAfterOffset() {

        assertEquals(List.of("Thirteen Sixteenths",
                             "Thirteen Twentieths",
                             "Three Eighteenths",
                             "Three Eighths",
                             "Three Elevenths"),
                     fractions.named(Like.pattern("T%"),
                                     Order.by(Sort.asc(_Fraction.NAME)),
                                     Limit.of(5, 15))); // results 16..20

        assertEquals(List.of("Three Fifteenths",
                             "Three Fifths",
                             "Three Fourteenths",
                             "Three Fourths",
                             "Three Nineteenths"),
                     fractions.named(Like.pattern("T%"),
                                     Order.by(Sort.asc(_Fraction.NAME)),
                                     Limit.of(5, 20))); // results 21..25

        assertEquals(List.of("Ten Eighteenths"),
                     fractions.named(Like.pattern("T%"),
                                     Order.by(Sort.asc(_Fraction.NAME)),
                                     Limit.of(1, 0))); // first result

        assertEquals(List.of("Two Thirds",
                             "Two Thirteenths",
                             "Two Twelfths",
                             "Two Twentieths"),
                     fractions.named(Like.pattern("T%"),
                                     Order.by(Sort.asc(_Fraction.NAME)),
                                     Limit.of(5, 56))); // results 57..61
    }

    /**
     * Use the QueryOptions annotation to establish pessimistic locking and
     * a query timeout on a repository method annotated JakartaQuery.
     */
    // Oracle does not support a query timeout on a statement that is blocked waiting
    // for a lock. Hibernate only passes accidentally because ORA-02049 fires on its
    // connections after Oracle's distributed_lock_timeout (default 60s), which
    // surfaces as a DataException. EclipseLink connections are not classified as
    // distributed transactions, so ORA-02049 never fires and no DataException is raised.
    // SQL Server ignores ATTENTION tokens while waiting for a lock, so the query timeout
    // never fires and the test hangs indefinitely.
    @SkipIfSysProp({ SkipIfSysProp.DB_Oracle, SkipIfSysProp.DB_SQLServer })
    @AllowedFFDC({ "javax.transaction.xa.XAException", // due to query timeout
                   "jakarta.transaction.RollbackException", // Postgres logs warnings; Hibernate reads them after timeout rolls back the transaction
                   "jakarta.resource.ResourceException" }) // caused by the above during connection re-association
    @Test
    public void testLockModeAndQueryTimeoutAsQueryOptions() throws Exception {
        // Hibernate does not honor the query timeout on native queries with DB2.
        if (isDB2() && isHibernatePersistence())
            return;
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        // Populate with 18/23.
        // Ensure deletion in the finally block.
        fractions.supply(List.of(Fraction.of(18, 23)));

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch blocked = new CountDownLatch(1);
        CompletableFuture<Fraction> lockDB = CompletableFuture.supplyAsync(() -> {
            try {
                tx.setTransactionTimeout((int) TIMEOUT_S * 3);
                tx.begin();
                Optional<Fraction> found = //
                                fractions.withWriteLock("Eighteen Twenty-thirds");
                System.out.println("Obtained lock on 18/23");
                locked.countDown();
                blocked.await(TIMEOUT_S * 2, TimeUnit.SECONDS);
                System.out.println("Release lock on 18/23");
                tx.commit();
                return found.orElseThrow();
            } catch (RuntimeException x) {
                throw x;
            } catch (Exception x) {
                throw new CompletionException(x);
            }
        });
        try {
            assertEquals(true, locked.await(TIMEOUT_S, TimeUnit.SECONDS));
            // Derby ignores query timeout and the lock timeout ends up applying
            // instead. Work around this by also setting the lock timeout when
            // running on Derby:
            if (isDerby())
                if (isHibernatePersistence())
                    statefulFractions.setLockTimeout(5);
                else
                    fractions.setLockTimeout(5);
            tx.begin();
            try {
                Optional<Fraction> found = //
                                fractions.withWriteLock("Eighteen Twenty-thirds");
                fail("Query timeout on QueryOptions should have caused the" +
                     " query to time out. Instead found " + found);
            } catch (DataException x) {
                // expected for query timeout
            } finally {
                tx.rollback();
            }

            blocked.countDown();
            tx.begin();
            Fraction f18_23 = fractions.withWriteLock("Eighteen Twenty-thirds")
                            .orElseThrow();
            assertEquals(0.7826,
                         f18_23.decimal.value(),
                         0.0001);
            tx.commit();

            // allow error to be raised if any
            lockDB.get(TIMEOUT_S, TimeUnit.SECONDS);
        } finally {
            locked.countDown();
            blocked.countDown();
            // Ensure no fractions with denominator of 23 or more are left around
            fractions.discard(AtLeast.min(23),
                              AtMost.max(Integer.MAX_VALUE),
                              Restrict.unrestricted());
            if (isDerby())
                if (isHibernatePersistence())
                    statefulFractions.setLockTimeout(60);
                else
                    fractions.setLockTimeout(60);
        }
    }

    /**
     * Supply a LOWER expression to a repository method.
     */
    @Test
    public void testLowerExpression() {

        assertEquals(List.of("Two Eighteenths",
                             "Two Elevenths",
                             "Two Fifteenths",
                             "Two Fourteenths",
                             "Two Nineteenths",
                             "Two Seventeenths",
                             "Two Sevenths",
                             "Two Sixteenths",
                             "Two Tenths",
                             "Two Thirteenths"),
                     fractions.withNameLike("%enths",
                                            _Fraction.name.lower().startsWith("two "),
                                            Order.by(_Fraction.name.asc()))
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Use a merge operation on a stateful repository to make an unmanaged
     * entity into a managed entity.
     */
    @Test
    public void testMerge() throws Exception {

        // Populate with 15/23.
        // Ensure deletion in the finally block.
        statefulFractionRepo.write(Fraction.of(15, 23));

        boolean removed = false;
        try {
            System.out.println("Update an unmanaged instance and merge");
            Fraction f = Fraction.of(15, 23);
            f.denominator = 21;
            f.reduced = false;
            f = statefulFractionRepo.manage(f);

            assertEquals(21,
                         f.denominator);
            assertEquals(false,
                         f.reduced);
            assertEquals("Fifteen Twenty-thirds",
                         f.name);
            assertEquals(BigDecimal.valueOf(6521, 4), // first 4 decimals of 15/23
                         f.decimal.truncated());

            f.decimal = Decimal.of(15, 21);

            if (isHibernatePersistence()) {
                statefulFractions.manager().flush();
            } else {
                tx.begin();
                statefulFractions.manager().flush();
                tx.commit();
            }

            assertEquals(true,
                         statefulFractions.fetch(15, 23).isEmpty());

            tx.begin();
            f = statefulFractions.fetch(15, 21).orElseThrow();
            statefulFractions.detach(f);
            f.reduced = true;
            f = statefulFractionRepo.manage(f);
            f.denominator = 23;
            tx.commit();

            f = statefulFractions.fetch(15, 23).orElseThrow();

            assertEquals(23,
                         f.denominator);
            assertEquals(true,
                         f.reduced);
            assertEquals("Fifteen Twenty-thirds",
                         f.name);
            assertEquals(BigDecimal.valueOf(7142, 4), // first 4 decimals of 15/21
                         f.decimal.truncated());
            assertEquals(true,
                         statefulFractions.fetch(15, 21).isEmpty());

            statefulFractionRepo.remove(f);
            removed = true;
        } finally {
            if (tx.getStatus() != Status.STATUS_NO_TRANSACTION)
                tx.rollback();

            // Ensure no fractions with denominator of 21 or more are left around
            if (!removed)
                fractions.discard(AtLeast.min(21),
                                  AtMost.max(Integer.MAX_VALUE),
                                  Restrict.unrestricted());
        }
    }

    /**
     * Use a multiple merge operation on a stateful repository to make multiple
     * unmanaged enities into managed entities.
     */
    @Test
    public void testMergeMultiple() throws Exception {

        // Populate with 16/23 and 17/23.
        // Ensure deletion in the finally block.
        statefulFractionRepo.persistAll(List.of(Fraction.of(16, 23),
                                                Fraction.of(17, 23)));

        boolean removed = false;
        try {
            // unmanaged due to detach:
            Fraction f16 = statefulFractions.fetch(16, 23).orElseThrow();
            statefulFractions.detach(f16);
            f16.reduced = false;

            // unmanaged due to creating instance:
            Fraction f17 = Fraction.of(17, 23);
            f17.reduced = false;

            Fraction[] managed = statefulFractionRepo.multiMerge(f16, f17);

            assertEquals(16,
                         managed[0].numerator);
            assertEquals(23,
                         managed[0].denominator);
            assertEquals(false,
                         managed[0].reduced);
            assertEquals("Sixteen Twenty-thirds",
                         managed[0].name);
            assertEquals(BigDecimal.valueOf(6956, 4), // first 4 decimals of 16/23
                         managed[0].decimal.truncated());

            assertEquals(17,
                         managed[1].numerator);
            assertEquals(23,
                         managed[1].denominator);
            assertEquals(false,
                         managed[1].reduced);
            assertEquals("Seventeen Twenty-thirds",
                         managed[1].name);
            assertEquals(BigDecimal.valueOf(7391, 4), // first 4 decimals of 17/23
                         managed[1].decimal.truncated());

            if (isHibernatePersistence()) {
                statefulFractions.manager().flush();
            } else {
                tx.begin();
                statefulFractions.manager().flush();
                tx.commit();
            }

            f16 = managed[0];
            f17 = managed[1];
            statefulFractions.detach(f16);

            tx.begin();
            statefulFractions.detach(f17);

            f16.decimal = Decimal.of(16, 22);
            f17.reduced = true;

            managed = statefulFractionRepo.multiMerge(f16, f17);

            f17 = managed[1];
            f17.decimal = Decimal.of(17, 22);
            tx.commit();

            f16 = statefulFractions.fetch(16, 23).orElseThrow();

            assertEquals(16,
                         f16.numerator);
            assertEquals(23,
                         f16.denominator);
            assertEquals(false,
                         f16.reduced);
            assertEquals("Sixteen Twenty-thirds",
                         f16.name);
            assertEquals(BigDecimal.valueOf(7272, 4), // first 4 decimals of 16/22
                         f16.decimal.truncated());

            f17 = statefulFractions.fetch(17, 23).orElseThrow();

            assertEquals(17,
                         f17.numerator);
            assertEquals(23,
                         f17.denominator);
            assertEquals(true,
                         f17.reduced);
            assertEquals("Seventeen Twenty-thirds",
                         f17.name);
            assertEquals(BigDecimal.valueOf(7727, 4), // first 4 decimals of 17/22
                         f17.decimal.truncated());

            statefulFractionRepo.remove(f16, f17);
            removed = true;
        } finally {
            if (tx.getStatus() != Status.STATUS_NO_TRANSACTION)
                tx.rollback();

            // Ensure no fractions with denominator of 23 or more are left around
            if (!removed)
                fractions.discard(AtLeast.min(23),
                                  AtMost.max(Integer.MAX_VALUE),
                                  Restrict.unrestricted());
        }
    }

    /**
     * Attempt to use the static metamodel to create an expression for a
     * negative length prefix of an entity attribute value. Verify that
     * IllegalArgumentException is raised for the negative length and that
     * the message includes a message argument, which in this case is
     * "length", which is the name of the parameter that is received by the
     * left method.
     */
    @Test
    public void testMessageIncludesArg() {
        try {
            TextExpression<Fraction> negativeLengthPrefix = //
                            _Fraction.name.left(-2);

            fail("Created an expression for a negative length prefix: " +
                 negativeLengthPrefix);
        } catch (IllegalArgumentException x) {
            if (x.getMessage() != null &&
                x.getMessage().contains("length"))
                ; // pass
            else
                throw x;
        }
    }

    /**
     * Uses a Query by Method Name pattern deleteBy method that is provided
     * by a stateful repository.
     */
    @Test
    public void testMethodNameDeleteStateful() {
        // Populate with 19/23 and 20/23.
        statefulFractionRepo.persistAll(List.of(Fraction.of(19, 23),
                                                Fraction.of(20, 23)));

        assertEquals(2,
                     statefulFractions.deleteByDenominator(23));

        // Ensure we did not delete a number with other denominator
        fractions.exists(Restrict.all(_Fraction.numerator.equalTo(19),
                                      _Fraction.denominator.equalTo(20)));

        assertEquals(0,
                     statefulFractions.deleteByDenominator(23));
    }

    /**
     * Supply minus and times expressions to a restriction that is
     * supplied to a repository method.
     */
    @Test
    public void testMinusAndTimes() {

        Restriction<Fraction> restriction = //
                        _Fraction.numerator.times(3)
                                        .equalTo(_Fraction.denominator.minus(1));

        assertEquals(List.of("One Fourth",
                             "Two Sevenths",
                             "Three Tenths",
                             "Four Thirteenths",
                             "Five Sixteenths",
                             "Six Nineteenths"),
                     fractions.where(restriction)
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Use a repository method that has the Is annotation on one method
     * argument and another method argument is a Between restriction.
     */
    @Test
    public void testMixBetweenRestrictionAndIsAnno() {

        assertEquals(List.of("Three Tenths",
                             "Four Tenths",
                             "Five Tenths",
                             "Six Tenths"),
                     fractions.withNameLike("% Tenths",
                                            _Fraction.numerator.between(3, 6),
                                            Order.by(_Fraction.numerator.asc())) //
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Tests that a Constraint parameter and Is annotation parameter can be
     * intermixed on a single repository method. Both Literal and non-Literal
     * expressions are supplied to the Constraint.
     */
    @Test
    public void testMixConstraintAndIsAnno() {
        In<Integer> numeratorConstraint = In
                        .expressions(NumericLiteral.of(1),
                                     NumericLiteral.of(2),
                                     _Fraction.denominator.minus(_Fraction.numerator).times(3));

        Sort<Fraction> alphabetizedByName = Sort.asc(_Fraction.NAME);

        assertEquals(List.of("One Eighth",
                             "Six Eighths", // (8 - 6) * 3 = 6
                             "Two Eighths"),
                     fractions.withNumeratorsAndDenominator(numeratorConstraint,
                                                            8,
                                                            alphabetizedByName));
    }

    /**
     * Tests that a Constraint parameter and Is annotation parameter can be
     * intermixed on a single repository method. Only non-Literal expressions
     * are supplied to the Constraint.
     */
    @Test
    public void testMixExpressionConstraintAndIsAnno() {
        In<Integer> numeratorConstraint = In
                        .expressions(_Fraction.name.length().minus(_Fraction.numerator),
                                     _Fraction.denominator.minus(1),
                                     _Fraction.denominator.minus(_Fraction.numerator.times(2)));

        Sort<Fraction> reverseAlphabetizedByName = Sort.desc(_Fraction.NAME);

        assertEquals(List.of(// length(name) - numerator     = 12 - 6      = 6
                             "Six Twelfths",

                             // length(name) - numerator     = 14 - 7      = 7
                             "Seven Twelfths",

                             // denominator - numerator * 2  = 12 - 4 * 2  = 4
                             "Four Twelfths",

                             // denominator - 1              = 12 - 1      = 11
                             "Eleven Twelfths"),
                     fractions.withNumeratorsAndDenominator(numeratorConstraint,
                                                            12,
                                                            reverseAlphabetizedByName));
    }

    /**
     * Tests that a Constraint parameter and Is annotation parameter can be
     * intermixed on a single repository method. Only Literal expressions
     * are supplied to the Constraint.
     */
    @Test
    public void testMixLiteralConstraintAndIsAnno() {
        Sort<Fraction> alphabetizedByName = Sort.asc(_Fraction.NAME);

        assertEquals(List.of("Eight Ninths",
                             "Five Ninths",
                             "Three Ninths"),
                     fractions.withNumeratorsAndDenominator(In.values(3, 5, 8, -12),
                                                            9,
                                                            alphabetizedByName));
    }

    /**
     * Use a repository method that has the Is annotation on one method
     * argument and another method argument is a lessThanEqual restriction.
     */
    @Test
    public void testMixLTERestrictionAndIsAnno() {

        assertEquals(List.of("Five Eighths",
                             "Four Eighths",
                             "Three Eighths",
                             "Two Eighths"),
                     fractions.withNameLike("% Eighths",
                                            _Fraction.numerator.lessThanEqual(5),
                                            Order.by(_Fraction.numerator.desc())) //
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Use a repository method that has the Is annotation on one method
     * argument and another method argument is a notLike restriction.
     */
    @Test
    public void testMixNotLikeRestrictionAndIsAnno() {

        assertEquals(List.of("Five Sevenths",
                             "Four Sevenths",
                             "Three Sevenths"),
                     fractions.withNameLike("% Sevenths",
                                            _Fraction.name.notLike("--- *", '-', '*', '!'),
                                            Order.by(_Fraction.numerator.desc())) //
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Use a NativeQuery method that performs SQL INSERT, UPDATE, and DELETE
     * statements.
     */
    @Test
    public void testNativeQueryExecutesStatements() {
        // Native query uses lowercase column names; EclipseLink creates them uppercase and SQL Server binary collation is case-sensitive
        if (!isHibernatePersistence() && isSQLServer())
            return;
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        // Populate with 14/23.
        // Ensure deletion in the finally block.
        fractions.create(14,
                         23,
                         "Fourteen Twenty-Thirds",
                         true,
                         14.0 / 23.0,
                         23.0 / 14.0,
                         BigDecimal.valueOf(6090L, 4),
                         BigDecimal.valueOf(6080L, 4),
                         Type.REPEATING.ordinal(),
                         "",
                         "60869565");
        try {
            assertEquals(BigDecimal.valueOf(6090L, 4),
                         fractions.roundedUp(14, 23)
                                         .orElseThrow()
                                         .setScale(4));

            System.out.println("Update 14/23");

            assertEquals(true, fractions.change(BigDecimal.valueOf(6087L, 4),
                                                BigDecimal.valueOf(6086L, 4),
                                                14,
                                                23));

            assertEquals(BigDecimal.valueOf(6087L, 4),
                         fractions.roundedUp(14, 23)
                                         .orElseThrow());
        } finally {
            // Ensure no fractions with denominator of 23 or more are left around
            assertEquals(1L,
                         fractions.destroy(14, "Twenty-Thirds"));
        }
    }

    /**
     * Use a NativeQuery method that returns a page of results. Retrieve the
     * second page, then the next (third) page, then the next (fourth) page.
     * Finally, retrieve the previous page from the second page, which is page 1.
     */
    @Test
    public void testNativeQueryRetrievesPages() {
        // Fractions n/d where 2^n < d^2, ordered by denominator ASC, numerator ASC.
        // With page size 8: page 1 = items 1-8, page 2 = items 9-16, etc.

        // Hibernate has trouble with SELECT * in native query combined with
        // limit for SQL Server
        if (isHibernatePersistence() && isSQLServer())
            return;

        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        PageRequest page2Req = PageRequest.ofSize(8).pageNumber(2);

        Page<Fraction> page2 = fractions //
                        .pageOfNumSquaredLessThanDenomPowerOf(2,
                                                              page2Req);

        assertEquals(List.of("3/5",
                             "4/5",
                             "1/6",
                             "2/6",
                             "3/6",
                             "4/6",
                             "5/6",
                             "1/7"),
                     page2.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .collect(Collectors.toList()));

        assertEquals(2L,
                     page2.pageRequest().pageNumber());
        assertEquals(8,
                     page2.numberOfElements());
        assertEquals(true,
                     page2.hasPrevious());
        assertEquals(true,
                     page2.hasNext());

        Page<Fraction> page3 = fractions //
                        .pageOfNumSquaredLessThanDenomPowerOf(2,
                                                              page2.nextPageRequest());

        assertEquals(List.of("2/7",
                             "3/7",
                             "4/7",
                             "5/7",
                             "1/8",
                             "2/8",
                             "3/8",
                             "4/8"),
                     page3.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .collect(Collectors.toList()));

        assertEquals(3L,
                     page3.pageRequest().pageNumber());
        assertEquals(8,
                     page3.numberOfElements());
        assertEquals(true,
                     page3.hasPrevious());
        assertEquals(true,
                     page3.hasNext());

        Page<Fraction> page4 = fractions //
                        .pageOfNumSquaredLessThanDenomPowerOf(2,
                                                              page3.nextPageRequest());

        assertEquals(List.of("5/8",
                             "1/9",
                             "2/9",
                             "3/9",
                             "4/9",
                             "5/9",
                             "6/9",
                             "1/10"),
                     page4.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .collect(Collectors.toList()));

        assertEquals(4L,
                     page4.pageRequest().pageNumber());
        assertEquals(8,
                     page4.numberOfElements());
        assertEquals(true,
                     page4.hasPrevious());
        assertEquals(true,
                     page4.hasNext());

        Page<Fraction> page1 = fractions //
                        .pageOfNumSquaredLessThanDenomPowerOf(2,
                                                              page2.previousPageRequest());

        assertEquals(List.of("1/2",
                             "1/3",
                             "2/3",
                             "1/4",
                             "2/4",
                             "3/4",
                             "1/5",
                             "2/5"),
                     page1.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .collect(Collectors.toList()));

        assertEquals(1L,
                     page1.pageRequest().page());
        assertEquals(8,
                     page1.numberOfElements());
        assertEquals(false,
                     page1.hasPrevious());
        assertEquals(true,
                     page1.hasNext());
    }

    /**
     * Use a NativeQuery method that returns subsets of entity attributes
     * as an array of Java records
     */
    // @Test // TODO Java record results?
    public void testNativeQueryReturnsArrayOfRecord() {
        assertEquals(List.of("1:8",
                             "2:7",
                             "3:6",
                             "4:5",
                             "5:4",
                             "6:3",
                             "7:2",
                             "8:1"),
                     Stream.of(fractions.ratioArrayWithDenominator(9))
                                     .map(Ratio::toString)
                                     .toList());
    }

    /**
     * Use a NativeQuery method that selects the first matching entity.
     */
    @Test
    public void testNativeQueryReturnsFirstEntity() {
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        assertEquals("Seven Twentieths",
                     fractions.firstValueWithin(0.334, 0.4)
                                     .orElseThrow().name);
    }

    /**
     * Use a NativeQuery method that selects multiple entities as a list.
     * Also covers a NativeQuery that has no parameters.
     */
    @Test
    public void testNativeQueryReturnsListOfEntities() {
        // Native query uses lowercase column names; EclipseLink creates them uppercase and SQL Server binary collation is case-sensitive
        if (!isHibernatePersistence() && isSQLServer())
            return;
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        assertEquals(List.of("1/2",
                             "1/3",
                             "1/4", "2/4",
                             "1/5", "2/5",
                             "1/6", "2/6",
                             "1/7", "2/7",
                             "1/8", "2/8",
                             "1/9", "2/9", "3/9"),
                     fractions.numeratorLTESquareRootOfDenominator(Limit.of(15))
                                     .stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());
    }

    /**
     * Use a NativeQuery method that returns subsets of entity attributes
     * as a List of Java records
     */
    // @Test // TODO Java record results?
    public void testNativeQueryReturnsListOfRecord() {
        assertEquals(List.of("1:11",
                             "2:12",
                             "3:13",
                             "4:14",
                             "5:15",
                             "6:16",
                             "7:17",
                             "8:18",
                             "9:19"),
                     fractions.ratioListWithDifferenceOfTerms(10)
                                     .stream()
                                     .map(Ratio::toString)
                                     .toList());
    }

    /**
     * Use a NativeQuery method that returns subsets of entity attributes
     * as a Stream of Java records
     */
    // @Test // TODO Java record results?
    public void testNativeQueryReturnsStreamOfRecord() {
        assertEquals(List.of("1:7",
                             "2:6",
                             "3:5",
                             "4:4",
                             "5:3",
                             "6:2",
                             "7:1"),
                     fractions.ratioStreamWithSumOfTerms(8)
                                     .map(Ratio::toString)
                                     .toList());
    }

    /**
     * Use a NativeQuery method that selects the result of a count operation
     * as a single value.
     */
    @Test
    public void testNativeQuerySelectsCount() {
        // Native query uses lowercase column names; EclipseLink creates them uppercase and SQL Server binary collation is case-sensitive
        if (!isHibernatePersistence() && isSQLServer())
            return;
        if (!atLeastJPA4)
            return; // TODO remove once using persistence-4.0

        assertEquals(6L, // 1/18, 5/18, 7/18, 11/18, 13/18, 17/18
                     fractions.numReducedWithDenominatorOf(18, true));
    }

    /**
     * Use a NativeQuery method that executes a SQL query with named parameters,
     * where the named parameter names are implied from the method parameter names.
     */
    @Test
    public void testNativeQueryWithImplicitNamedParameters() {
        // Relies on optional capability where Hibernate provides named parameters
        // for SQL queries
        if (isHibernatePersistence()) {
            Fraction fiveTwelfths = fractions.ifReduced(true, 5, 12)
                            .orElseThrow();
            assertEquals(5,
                         fiveTwelfths.numerator);
            assertEquals(12,
                         fiveTwelfths.denominator);
            assertEquals("Five Twelfths",
                         fiveTwelfths.name);
            assertEquals(true,
                         fiveTwelfths.reduced);
            // TODO would require Hibernate support for
            // @QueryOptions(entityGraph = "EagerlyLoadRoundedValues")
            // on native queries
            //assertEquals(List.of(BigDecimal.valueOf(400, 3),
            //                     BigDecimal.valueOf(420, 3),
            //                     BigDecimal.valueOf(417, 3)),
            //             fiveTwelfths.rounded);
            assertEquals(BigDecimal.valueOf(4167, 4),
                         fiveTwelfths.decimal.ceiling());
            assertEquals(BigDecimal.valueOf(4166, 4),
                         fiveTwelfths.decimal.truncated());
            assertEquals(5.0 / 12.0,
                         fiveTwelfths.decimal.value(),
                         0.0001);
            assertEquals(2.4,
                         fiveTwelfths.decimal.inverse(),
                         0.0001);
            assertEquals("41",
                         fiveTwelfths.decimal.digits().nonrepeating());
            assertEquals("6",
                         fiveTwelfths.decimal.digits().repeating());
        }
    }

    /**
     * Use a NativeQuery method that executes a SQL query with some method
     * parameters correponding to named parameters and another being a special
     * parameter of type Limit.
     */
    @Test
    public void testNativeQueryWithNamedAndSpecialParameters() {
        // Relies on optional capability where Hibernate provides named parameters
        // for SQL queries
        if (isHibernatePersistence())
            assertEquals(List.of("Eight Elevenths",
                                 "Eight Fifteenths",
                                 "Eight Nineteenths",
                                 "Eight Ninths",
                                 "Eight Seventeenths",
                                 "Eight Thirteenths",
                                 "Eighteen Nineteenths",
                                 "Eleven Eighteenths",
                                 "Eleven Fifteenths"),
                         fractions.alphabetized(true, Limit.of(9)));
    }

    /**
     * Use a NativeQuery method that executes a SQL query with named parameters,
     * where the named parameter names are indicted by the Param annotation of each
     * method parameter.
     */
    @Test
    public void testNativeQueryWithNamedParameters() {
        // Relies on optional capability where Hibernate provides named parameters
        // for SQL queries
        if (isHibernatePersistence())
            assertEquals(List.of("Nine Eighteenths",
                                 "Nine Fifteenths",
                                 "Nine Fourteenths",
                                 "Nine Nineteenths",
                                 "Nine Seventeenths",
                                 "Nine Sixteenths",
                                 "Nine Thirteenths"),
                         Stream.of(fractions.withNamePattern("Nine ",
                                                             "teenths"))
                                         .map(f -> f.name)
                                         .toList());
    }

    /**
     * Supply a Restriction to a repository method where the Restriction
     * requires navigating through 2 levels of embeddables to compute the
     * expressions that are used in its constraint.
     */
    @Test
    public void testNavigableAttribute() {
        Restriction<Fraction> twiceAsManyNonrepeatingVsRepeatingDigits = //
                        _Fraction.decimal
                                        .navigate(_Decimal.digits)
                                        .navigate(_Digits.nonrepeating)
                                        .length()
                                        .equalTo(_Fraction.decimal
                                                        .navigate(_Decimal.digits)
                                                        .navigate(_Digits.repeating)
                                                        .length()
                                                        .times(2));

        assertEquals(List.of("4166...",
                             "5833...",
                             "9166..."),
                     fractions.withNameLike("%ths",
                                            twiceAsManyNonrepeatingVsRepeatingDigits,
                                            Order.by(_Fraction.decimal_value.desc())) //
                                     .map(f -> f.decimal.digits().toString())
                                     .sorted()
                                     .collect(Collectors.toList()));
    }

    /**
     * Tests that the NotNull and AtMost constraint types can be assigned to
     * repository method parameters to enforce that matching entity attributes
     * are not null and less than or equal to a provided value.
     */
    @Test
    public void testNotNullAndAtMostConstraints() {

        assertEquals(List.of("One Fourth",
                             "Two Fourths",
                             "Three Fourths",
                             "One Third",
                             "Two Thirds",
                             "One Half"),
                     fractions.denominatoredUpTo(NotNull.instance(),
                                                 AtMost.max(4),
                                                 Sort.desc(_Fraction.DENOMINATOR),
                                                 Sort.asc(_Fraction.NUMERATOR)) //
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * Request offset pagination from a repository method that accepts a
     * Restriction parameter. Verify the total count of elements and pages
     * takes into account the given Restriction value.
     */
    @Test
    public void testOffsetPageCountWithRestrictions() {
        @SuppressWarnings("unchecked")
        Page<Fraction> page1 = fractions //
                        .fetchOffsetPage(12,
                                         _Fraction.reduced.isTrue(),
                                         PageRequest.ofSize(9),
                                         _Fraction.name.asc());
        assertEquals(45,
                     page1.totalElements());
        assertEquals(5,
                     page1.totalPages());

        @SuppressWarnings("unchecked")
        Page<Fraction> page3 = fractions //
                        .fetchOffsetPage(12,
                                         _Fraction.reduced.isTrue(),
                                         PageRequest.ofSize(9).pageNumber(3),
                                         _Fraction.name.asc());
        assertEquals(45,
                     page3.totalElements());
        assertEquals(5,
                     page3.totalPages());

        Restriction<Fraction> restriction = Restrict //
                        .any(_Fraction.reduced.isTrue(),
                             _Fraction.numerator.equalTo(3),
                             _Fraction.name.length().equalTo(10));

        @SuppressWarnings("unchecked")
        Page<Fraction> page2 = fractions //
                        .fetchOffsetPage(12,
                                         restriction,
                                         PageRequest.ofSize(8).pageNumber(2),
                                         _Fraction.numerator.asc(),
                                         _Fraction.denominator.desc());
        assertEquals(52,
                     page2.totalElements());
        assertEquals(7,
                     page2.totalPages());
    }

    /**
     * Use a stateless repository to find an entity. Modify the entity. Verify the
     * updates can be committed or rolled back.
     */
    @Test
    public void testPersistenceContext() throws Exception {

        // Populate with 2/23 and 3/23.
        // Ensure deletion in the finally block.
        statefulFractionRepo.persistAll(List.of(Fraction.of(2, 23),
                                                Fraction.of(3, 23)));
        boolean removed = false;
        try {
            System.out.println("Fetch 2/23 to modify and commit");

            tx.begin();
            Fraction f = statefulFractions.fetch(2, 23).orElseThrow();
            f.numerator = f.numerator * 2;
            f.decimal = Decimal.of(f.numerator, 23);
            tx.commit();

            assertEquals(BigDecimal.valueOf(1739, 4),
                         statefulFractions.fetch(4, 23).orElseThrow() //
                                         .decimal.truncated());

            assertEquals(true,
                         statefulFractions.fetch(2, 23).isEmpty());

            System.out.println("Fetch 3/23 to modify and roll back");

            tx.begin();
            f = statefulFractions.fetch(3, 23).orElseThrow();
            f.numerator = f.numerator - 2;
            f.decimal = Decimal.of(f.numerator, 23);
            tx.rollback();

            Fraction f3_23 = statefulFractions.fetch(3, 23).orElseThrow();
            assertEquals(BigDecimal.valueOf(1304, 4),
                         f3_23.decimal.truncated());

            assertEquals(true,
                         statefulFractions.fetch(1, 23).isEmpty());

            Fraction f4_23 = statefulFractions.fetch(4, 23).orElseThrow();

            statefulFractionRepo.remove(f3_23, f4_23);
            removed = true;
        } finally {
            if (tx.getStatus() != Status.STATUS_NO_TRANSACTION)
                tx.rollback();

            // Ensure no fractions with denominator of 23 or more are left around
            if (!removed)
                fractions.discard(AtLeast.min(23),
                                  AtMost.max(Integer.MAX_VALUE),
                                  Restrict.unrestricted());
        }
    }

    /**
     * Supply plus and divide expressions to a restriction that is
     * supplied to a repository method.
     */
    // Oracle doesn't do integer division, it always returns a floating point number
    @SkipIfSysProp(SkipIfSysProp.DB_Oracle)
    @Test
    public void testPlusAndDivide() {

        Restriction<Fraction> restriction = //
                        _Fraction.denominator
                                        .plus(1)
                                        .dividedBy(_Fraction.numerator)
                                        .equalTo(2);

        assertEquals(List.of("Two Thirds", //     (3+1)/2 = 2
                             "Two Fourths", //    (4+1)/2 floor is 2
                             "Three Fifths", //   (5+1)/3 = 2
                             "Three Sixths", //   (6+1)/3 floor is 2
                             "Four Sevenths", //  (7+1)/4 = 2
                             "Three Sevenths", // (7+1)/3 floor is 2
                             "Four Eighths", //   (8+1)/4 floor is 2
                             "Five Ninths", //    (9+1)/5 = 2
                             "Four Ninths", //    (9+1)/4 floor is 2
                             "Five Tenths", //   (10+1)/5 floor is 2
                             "Four Tenths", //   (10+1)/4 floor is 2
                             "Six Elevenths", // (11+1)/6 = 2
                             "Five Elevenths", // ...
                             "Six Twelfths",
                             "Five Twelfths",
                             "Seven Thirteenths",
                             "Six Thirteenths",
                             "Five Thirteenths",
                             "Seven Fourteenths",
                             "Six Fourteenths",
                             "Eight Fifteenths",
                             "Seven Fifteenths",
                             "Six Fifteenths",
                             "Eight Sixteenths",
                             "Seven Sixteenths",
                             "Six Sixteenths",
                             "Nine Seventeenths",
                             "Eight Seventeenths",
                             "Seven Seventeenths",
                             "Nine Eighteenths",
                             "Eight Eighteenths",
                             "Seven Eighteenths",
                             "Ten Nineteenths",
                             "Nine Nineteenths",
                             "Eight Nineteenths",
                             "Seven Nineteenths",
                             "Ten Twentieths",
                             "Nine Twentieths",
                             "Eight Twentieths"),
                     fractions.where(restriction)
                                     .map(f -> f.name)
                                     .collect(Collectors.toList()));
    }

    /**
     * A repository method is annotated by Query and Select and returns
     * a Java record. The Select annotations on the method determine the
     * order of and which entity attributes are chosen to construct an
     * instance of the Java record.
     */
    @Test
    public void testQueryAndSelectAnnosOnMethod() {
        Ratio ratio = fractions.asRatioOfNumeratorToDenominator("Five Twelfths")
                        .orElseThrow();
        assertEquals(5,
                     ratio.term1());
        assertEquals(12,
                     ratio.term2());

        assertEquals(false,
                     fractions.asRatioOfNumeratorToDenominator("none")
                                     .isPresent());
    }

    /**
     * A repository method is annotated Query and returns a Java record
     * with record components that are annotated Select. The Select
     * annotations on the record components determine the order of and
     * which entity attributes are chosen to construct instances of the
     * Java record.
     */
    @Test
    public void testQueryAnnoOnMethodAndSelectOnRecordComponents() {
        assertEquals(List.of(new Slope(2, 15),
                             new Slope(4, 15),
                             new Slope(7, 15),
                             new Slope(8, 15),
                             new Slope(11, 15),
                             new Slope(13, 15),
                             new Slope(14, 15),
                             new Slope(2, 5),
                             new Slope(3, 5),
                             new Slope(4, 5)),
                     fractions.asSlopesIfReduced("% Fif%ths", true));
    }

    /**
     * Request offset pagination from a query by method name that accepts a
     * Restriction parameter, and specify a restriction.
     * Verify the total count of elements and pages is computed correctly.
     */
    @Test
    public void testQueryByMethodNameWithRestriction() {
        Page<Fraction> page1 = fractions//
                        .findPageByDenominatorInAndNumeratorBetweenOrderByNumerator //
                        (List.of(12, 20, 16),
                         3,
                         17,
                         _Fraction.denominator.desc(),
                         _Fraction.reduced.isTrue(),
                         PageRequest.ofSize(6));

        assertEquals(List.of("3/20",
                             "3/16",
                             "5/16",
                             "5/12",
                             "7/20",
                             "7/16"),
                     page1.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());

        assertEquals(16L,
                     page1.totalElements());
        assertEquals(3L,
                     page1.totalPages());

        assertEquals(true,
                     page1.hasNext());

        Page<Fraction> page2 = fractions//
                        .findPageByDenominatorInAndNumeratorBetweenOrderByNumerator //
                        (List.of(12, 20, 16),
                         3,
                         17,
                         _Fraction.denominator.desc(),
                         _Fraction.reduced.isTrue(),
                         page1.nextPageRequest());

        assertEquals(List.of("7/12",
                             "9/20",
                             "9/16",
                             "11/20",
                             "11/16",
                             "11/12"),
                     page2.stream()
                                     .map(f -> f.numerator + "/" + f.denominator)
                                     .toList());

        assertEquals(16L,
                     page2.totalElements());
        assertEquals(3L,
                     page2.totalPages());

    }

    /**
     * Tests a Query method with the First annotation defaulting to a value
     * of 1.
     */
    @Test
    public void testQueryFirst1() {

        assertEquals("Fifteen Sixteenths",
                     fractions.greatestLessThan1(16).orElseThrow() //
                                     .name);

        assertEquals("Seven Eighths",
                     fractions.greatestLessThan1(8).orElseThrow() //
                                     .name);
    }

    /**
     * Tests a Query method with the First annotation defaulting to a value
     * of 1.
     */
    @Test
    public void testQueryFirstNoneFound() {

        assertEquals(false,
                     fractions.greatestLessThan1(0).isPresent());
    }

    /**
     * Use a repository method annotated QueryOptions that specifies a
     * hint for jakarta.persistence.loadgraph. Verify that the requested
     * association is eagerly loaded, while the other association and the
     * element collection are lazily loaded and therefore unavailable after
     * the stateless repository method returns the results.
     */
    @Test
    public void testQueryOptionHintsLoadGraph() {
        // TODO enable once EclipseLink issue tracked by #34901 is fixed
        if (!isHibernatePersistence())
            return;

        // Grants from foundations, ordered by recipient focus and name:
        // 1003: MHS -> History Center of Olmsted County (EDUCATION)
        // 1002: RAF -> Quarry Hill Nature Center (ENVIRONMENT)
        // 1004: RAF -> Mayo Clinic (HEALTH)
        List<Grant> list = grants.withRecipientOnly(Giver.Category.FOUNDATION);

        assertEquals(3,
                     list.size());

        assertEquals(List.of(1003L, 1002L, 1004L),
                     list.stream()
                                     .map(g -> g.id)
                                     .toList());

        assertEquals(List.of("Stoppel Farmstead Restoration Project",
                             "Oak Savanna Restoration",
                             "Rural Health Initiative"),
                     list.stream()
                                     .map(g -> g.title)
                                     .toList());

        // recipient was eagerly loaded by the load graph
        assertEquals(List.of(true, true, true),
                     list.stream()
                                     .map(g -> Persistence.getPersistenceUtil()
                                                     .isLoaded(g, "recipient"))
                                     .toList());

        assertEquals(List.of("History Center of Olmsted County",
                             "Quarry Hill Nature Center",
                             "Mayo Clinic"),
                     list.stream()
                                     .map(g -> g.recipient.name)
                                     .toList());

        assertEquals(List.of(Grantee.Focus.EDUCATION,
                             Grantee.Focus.ENVIRONMENT,
                             Grantee.Focus.HEALTH),
                     list.stream()
                                     .map(g -> g.recipient.focus)
                                     .toList());

        // giver and reportingDates were not requested by the load graph;
        // PersistenceUtil.isLoaded is the reliable way to check this because
        // accessing a public field on a lazy @ManyToOne proxy returns null
        // rather than raising LazyInitializationException (Hibernate only
        // intercepts initialization through bytecode-enhanced getters, not
        // direct public field reads)
        assertEquals(List.of(false, false, false),
                     list.stream()
                                     .map(g -> Persistence.getPersistenceUtil()
                                                     .isLoaded(g, "giver"))
                                     .toList());

        assertEquals(List.of(false, false, false),
                     list.stream()
                                     .map(g -> Persistence.getPersistenceUtil()
                                                     .isLoaded(g, "reportingDates"))
                                     .toList());
    }

    /**
     * Use the QueryOptions annotation to establish a query timeout on a
     * repository method annotated NativeQuery.
     */
    // Oracle does not support a query timeout on a statement that is blocked waiting
    // for a lock. Hibernate only passes accidentally because ORA-02049 fires on its
    // connections after Oracle's distributed_lock_timeout (default 60s), which
    // surfaces as a DataException. EclipseLink connections are not classified as
    // distributed transactions, so ORA-02049 never fires and no DataException is raised.
    // SQL Server ignores ATTENTION tokens while waiting for a lock, so the query timeout
    // never fires and the test hangs indefinitely.
    @SkipIfSysProp({ SkipIfSysProp.DB_Oracle, SkipIfSysProp.DB_SQLServer })
    @AllowedFFDC({ "javax.transaction.xa.XAException", // due to query timeout
                   "jakarta.transaction.RollbackException", // Postgres logs warnings; Hibernate reads them after timeout rolls back the transaction
                   "jakarta.resource.ResourceException" }) // caused by the above during connection re-association
    @Test
    public void testQueryTimeoutAsQueryOptionOnNativeQuery() throws Exception {
        // TODO UnsupportedOperationException for change method with NativeQuery and QueryOptions
        if (!isHibernatePersistence())
            return;
        // Derby ignores query timeout and the lock timeout ends up applying instead.
        // Hibernate does not honor the query timeout on native queries with DB2.
        if (isDerby() || (isDB2() && isHibernatePersistence()))
            return;

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch blocked = new CountDownLatch(1);

        CompletableFuture<Boolean> lockDB = CompletableFuture.supplyAsync(() -> {
            try {
                tx.setTransactionTimeout((int) TIMEOUT_S * 3);
                tx.begin();
                boolean found = fractions.change(BigDecimal.valueOf(1880, 4),
                                                 BigDecimal.valueOf(1870, 4),
                                                 3,
                                                 16);
                System.out.println("Obtained lock on 3/16");
                locked.countDown();
                blocked.await(TIMEOUT_S * 2, TimeUnit.SECONDS);
                System.out.println("Release lock on 3/16");
                tx.rollback();
                return found;
            } catch (RuntimeException x) {
                throw x;
            } catch (Exception x) {
                throw new CompletionException(x);
            }
        });

        try {
            assertEquals(true, locked.await(TIMEOUT_S, TimeUnit.SECONDS));
            try {
                boolean found = fractions.change(BigDecimal.valueOf(1900, 4),
                                                 BigDecimal.valueOf(1800, 4),
                                                 3,
                                                 16);
                fail("Query timeout on QueryOptions should have caused the" +
                     " query to time out. Instead found entity? " + found);
            } catch (DataException x) {
                // expected for query timeout
            }

            blocked.countDown();

            // changes must be rolled back and the lock released
            Fraction f3_16 = fractions.of(3, 16)
                            .orElseThrow();
            assertEquals(BigDecimal.valueOf(1875, 4),
                         f3_16.decimal.ceiling());
            assertEquals(BigDecimal.valueOf(1875, 4),
                         f3_16.decimal.truncated());

            // allow error to be raised if any
            lockDB.get(TIMEOUT_S, TimeUnit.SECONDS);
        } finally {
            locked.countDown();
            blocked.countDown();
        }
    }

    /**
     * Use a stateful repository to find an entity. Modify the entity. Use a
     * repository Refresh method to restore the state of the entity from the
     * database and verify that the previously modified entity attributes
     * have been restored to their prior values.
     */
    @Test
    public void testRefresh() throws Exception {

        // Populate with 7/23 and 8/23.
        // Ensure deletion in the finally block.
        statefulFractionRepo.persistAll(List.of(Fraction.of(7, 23),
                                                Fraction.of(8, 23)));
        boolean removed = false;
        try {
            System.out.println("Fetch 7/23 to modify and refresh outside of tran");

            Fraction f7_23 = statefulFractions.fetch(7, 23).orElseThrow();
            f7_23.decimal = Decimal.of(7, 21);
            f7_23.reduced = false;
            statefulFractionRepo.restore(f7_23);
            assertEquals(true,
                         f7_23.reduced);
            assertEquals(BigDecimal.valueOf(3043, 4), // first 4 decimals of 7/23
                         f7_23.decimal.truncated());

            System.out.println("Fetch 8/23 to modify and refresh within tran");

            tx.begin();
            Fraction f8_23 = statefulFractions.fetch(8, 23).orElseThrow();
            f8_23.decimal = Decimal.of(8, 16);
            f8_23.reduced = false;
            statefulFractionRepo.restore(f8_23);
            assertEquals(true,
                         f8_23.reduced);
            assertEquals(BigDecimal.valueOf(3478, 4), // first 4 decimals of 8/23
                         f8_23.decimal.truncated());
            tx.commit();

            f8_23 = statefulFractions.fetch(8, 23).orElseThrow();

            statefulFractionRepo.remove(f7_23, f8_23);
            removed = true;
        } finally {
            if (tx.getStatus() != Status.STATUS_NO_TRANSACTION)
                tx.rollback();

            // Ensure no fractions with denominator of 23 or more are left around
            if (!removed)
                fractions.discard(AtLeast.min(23),
                                  AtMost.max(Integer.MAX_VALUE),
                                  Restrict.unrestricted());
        }
    }

    /**
     * Use a stateful repository to remove entities.
     */
    @Test
    public void testRemove() throws Exception {

        // Populate with 9/23, 10/23, 11/23, and 12/23.
        // Ensure deletion in the finally block.
        statefulFractionRepo.persistAll(List.of(Fraction.of(9, 23),
                                                Fraction.of(10, 23),
                                                Fraction.of(11, 23),
                                                Fraction.of(12, 23)));
        try {
            System.out.println("Remove 10/23 and 12/23 within the same tran");

            tx.begin();
            Fraction f10_23 = statefulFractions.fetch(10, 23).orElseThrow();
            Fraction f12_23 = statefulFractions.fetch(12, 23).orElseThrow();
            statefulFractionRepo.remove(f10_23, f12_23);
            tx.commit();

            Fraction f9_23 = statefulFractions.fetch(9, 23).orElseThrow();

            assertEquals(true,
                         statefulFractions.fetch(10, 23).isEmpty());

            Fraction f11_23 = statefulFractions.fetch(11, 23).orElseThrow();

            assertEquals(true,
                         statefulFractions.fetch(12, 23).isEmpty());

            System.out.println("Remove 11/23, fetched outside of tran");

            statefulFractionRepo.remove(f11_23);

            f9_23 = statefulFractions.fetch(9, 23).orElseThrow();

            assertEquals(true,
                         statefulFractions.fetch(11, 23).isEmpty());
        } finally {
            if (tx.getStatus() != Status.STATUS_NO_TRANSACTION)
                tx.rollback();

            // Ensure no fractions with denominator of 23 or more are left around
            fractions.discard(AtLeast.min(23),
                              AtMost.max(Integer.MAX_VALUE),
                              Restrict.unrestricted());
        }
    }

    /**
     * Use a repository method that imposes restrictions on a Query By Method Name
     * count method that has no constraints indicated by the method name.
     */
    @Test
    public void testRestrictedCount() {

        Restriction<Fraction> filter = _Fraction.denominator
                        .in(// 1/18, 2/19, 3/20:
                            _Fraction.numerator.plus(17),
                            // 2/3, 3/8, 4/15:
                            _Fraction.numerator.plus(1)
                                            .times(_Fraction.numerator.minus(1)),
                            // One Ninth
                            // Two Tenths
                            // Six Tenths
                            // Two Twelfths
                            // Six Twelfths
                            // Ten Twelfths
                            // One Fourteenth
                            // Four Fifteenths (duplicate of 4/15 from above)
                            // Five Fifteenths
                            // Nine Fifteenths
                            // Three Sixteenths
                            // Seven Sixteenths
                            // Eight Sixteenths
                            // Four Seventeenths
                            // Five Seventeenths
                            // Nine Seventeenths
                            // Eleven Eighteenths
                            // Twelve Eighteenths
                            // Fifteen Nineteenths
                            // Sixteen Nineteenths
                            // Seventeen Twentieths:
                            _Fraction.name.length());

        assertEquals(Long.valueOf(26),
                     fractions.count(filter));
    }

    /**
     * Use a repository method that imposes restrictions on a Query By Method Name
     * count method that has a Between constraint from its method name.
     */
    @Test
    public void testRestrictedCountBy() {

        Restriction<Fraction> filter = //
                        Restrict.all(_Fraction.reduced.isTrue(),
                                     _Fraction.denominator
                                                     .minus(_Fraction.numerator)
                                                     .lessThanEqual(3));

        assertEquals(8L, // 1/3, 2/3, 1/4, 3/4, 2/5, 3/5, 4/5, 5/6
                     fractions.countByDenominatorBetween(3, 6, filter));
    }

    /**
     * Use a repository method that imposes restrictions and constraints on
     * deletion.
     */
    @Test
    public void testRestrictedDeletion() {

        // Populate with fractions that have denominators of 21 and 22.
        // These will be deleted by the test case.
        List<Fraction> twentyFirstsAndTwentySeconds = new ArrayList<>(41);
        for (int n = 1; n < 21; n++)
            twentyFirstsAndTwentySeconds.add(Fraction.of(n, 21));
        for (int n = 1; n < 22; n++)
            twentyFirstsAndTwentySeconds.add(Fraction.of(n, 22));

        fractions.supply(twentyFirstsAndTwentySeconds);
        try {
            List<Fraction> removed;

            System.out.println("Deletion with constraint and composite restriction:");

            Restriction<Fraction> restriction = Restrict
                            .all(_Fraction.numerator
                                            .plus(_Fraction.denominator)
                                            .lessThan(30),
                                 _Fraction.denominator.greaterThan(20));
            removed = fractions.remove(Like.prefix("Tw"), restriction);
            assertEquals(List.of("Two Twenty-firsts",
                                 "Two Twenty-seconds"),
                         removed.stream()
                                         .map(f -> f.name)
                                         .sorted()
                                         .toList());

            System.out.println("Deletion with constraint and unrestricted restriction:");

            Like first6CharsRepeatedAtPosition8 = //
                            Like.pattern(_Fraction.name.left(6).append("%").prepend("______ "),
                                         '$');
            removed = fractions.remove(first6CharsRepeatedAtPosition8,
                                       Restrict.unrestricted());
            assertEquals(List.of("Twenty Twenty-firsts",
                                 "Twenty Twenty-seconds"),
                         removed.stream()
                                         .map(f -> f.name)
                                         .sorted()
                                         .toList());

            System.out.println("Deletion with constraint and single restriction:");

            removed = fractions.remove(Like.pattern("-i--teen *^-*", '-', '*', '^'),
                                       _Fraction.name.like("%e________n%"));
            assertEquals(List.of("Eighteen Twenty-seconds",
                                 "Nineteen Twenty-firsts",
                                 "Nineteen Twenty-seconds"),
                         removed.stream()
                                         .map(f -> f.name)
                                         .sorted()
                                         .toList());

            System.out.println("Deletion with 2 constraints and simple Like restriction:");

            assertEquals(4L, // 11/21, 12/21, 11/22, 12/22
                         fractions.discard(AtLeast.min(21),
                                           AtMost.max(22),
                                           _Fraction.name.like(":l:ve:", '.', ':')));

            System.out.println("Deletion with 2 constraints and arithmetic restriction:");

            restriction = _Fraction.numerator
                            .plus(_Fraction.name.length())
                            .minus(_Fraction.denominator)
                            .equalTo(6);
            assertEquals(6L, // 8/21, 9/21, 10/21, 8/22, 9/22, 10/22
                         fractions.discard(AtLeast.min(21),
                                           AtMost.max(22),
                                           restriction));

            System.out.println("Deletion with 2 constraints and composite restriction:");

            restriction = Restrict.any(_Fraction.numerator.in(21, 13),
                                       _Fraction.reduced.isFalse());
            assertEquals(13L,
                         // numerator in:  21/22, 13/23, 13/22
                         // not reduced:   3/21, 6/21, 7/21, 14/21, 15/21, 18/21,
                         //                4/22, 6/22, 14/22, 16/22,
                         fractions.discard(AtLeast.min(21),
                                           AtMost.max(22),
                                           restriction));

            System.out.println("Deletion by method name query with restriction:");

            restriction = Restrict.all(_Fraction.name.left(5).right(1).equalTo(" "),
                                       _Fraction.denominator.between(21, 30));

            assertEquals(3, // 4/21, 5/21, 5/22
                         fractions.deleteByNameStartsWith("F", restriction));

            // If the assertions above complete successfully, the following remain:
            //  1/21 One Twenty-first
            // 16/21 Sixteen Twenty-firsts
            // 17/21 Seventeen Twenty-firsts
            //  1/22 One Twenty-second
            //  3/22 Three Twenty-seconds
            //  7/22 Seven Twenty-seconds
            // 15/22 Fifteen Twenty-seconds
            // 17/22 Seventeen Twenty-seconds
        } finally {
            // Ensure no fractions with deninators above 20 are left around
            fractions.discard(AtLeast.min(21),
                              AtMost.max(Integer.MAX_VALUE),
                              Restrict.unrestricted());
        }
    }

    /**
     * Use a repository method that imposes restrictions on a Query By Method Name
     * exists method that has no constraints indicated by the method name.
     */
    @Test
    public void testRestrictedExists() {

        assertEquals(true,
                     fractions.exists(_Fraction.numerator
                                     .times(_Fraction.denominator)
                                     .equalTo(133))); // 7/19 is present in data

        assertEquals(false,
                     fractions.exists(_Fraction.numerator
                                     .times(_Fraction.denominator)
                                     .equalTo(134))); // 2/67 and 1/134 not present
    }

    /**
     * Use a repository method that imposes restrictions on a Query By Method Name
     * exists method that has additional constraints from its method name.
     */
    @Test
    public void testRestrictedExistsBy() {

        Restriction<Fraction> filter = //
                        Restrict.all(_Fraction.reduced.isTrue(),
                                     _Fraction.numerator.between(2, 4));

        assertEquals(Boolean.FALSE, // none of (2/6, 3/6, 4/6) are reduced
                     fractions.existsByDenominatorGreaterThanAndDenominatorLessThan //
                     (5,
                      7,
                      filter));

        assertEquals(Boolean.TRUE, // at least one of (2/8, 3/8, 4/8) is reduced
                     fractions.existsByDenominatorGreaterThanAndDenominatorLessThan //
                     (7,
                      9,
                      filter));
    }

    /**
     * Use a repository method that imposes restrictions and constraints on
     * a find-and-delete operation.
     */
    @Test
    public void testRestrictedFindAndDelete() {
        ads.removeBySponsorIn(List.of("IBM", "Open Liberty"));

        ads.add(Billboard.create(7,
                                 "Open Liberty",
                                 LocalDate.now().minusDays(5),
                                 LocalDate.now(),
                                 "3222 40th Avenue NW, Rochester, MN 55901"));

        ads.add(Billboard.create(8,
                                 "IBM",
                                 LocalDate.now().minusDays(8),
                                 LocalDate.now(),
                                 "3222 40th Avenue NW, Rochester, MN 55901"));

        ads.add(Billboard.create(9,
                                 "Open Liberty",
                                 LocalDate.now().minusDays(9),
                                 LocalDate.now().minusDays(1),
                                 "3222 40th Avenue NW, Rochester, MN 55901"));

        ads.add(Billboard.create(10,
                                 "Open Liberty",
                                 LocalDate.now().minusDays(5),
                                 LocalDate.now(),
                                 "2800 37th Street NW, Rochester, MN 55901"));

        List<Billboard> removed = ads //
                        .dismantle("3222 40th Avenue NW, Rochester, MN 55901",
                                   _Advertisement.sponsor //
                                                   .upper()
                                                   .equalTo("OPEN LIBERTY"));

        assertEquals(List.of(7, 9),
                     removed.stream()
                                     .map(b -> b.id)
                                     .sorted()
                                     .toList());

        assertEquals(2L,
                     ads.removeBySponsorIn(List.of("IBM", "Open Liberty")));
    }

    /**
     * Use a repository method that includes a Restriction and also has
     * sorting by expressions.
     */
    @Test
    public void testRestrictionsAndSortByExpressions() {

        Restriction<Fraction> denominator8or9 = //
                        Restrict.any(_Fraction.denominator.equalTo(8),
                                     _Fraction.denominator.equalTo(9));

        Sort<Fraction> chars8thThrough3rdFromRightAsc = //
                        _Fraction.name.right(8).left(6).asc();

        NumericExpression<Fraction, Integer> fifteenTimesInverse = //
                        _Fraction.denominator.times(15)
                                        .dividedBy(_Fraction.numerator);

        Sort<Fraction> fifteenTimesInverseDesc = isHibernatePersistence() //
                        ? fifteenTimesInverse.desc() //
                        // works around EclipseLink parsing bug:
                        : fifteenTimesInverse.abs().desc();

        assertEquals(List.of("Three Eighths",
                             "Five Eighths",
                             "One Eighth",
                             "Three Ninths",
                             "Five Ninths",
                             "One Ninth"),
                     fractions.withNameLike("%e %",
                                            denominator8or9,
                                            Order.by(chars8thThrough3rdFromRightAsc,
                                                     fifteenTimesInverseDesc))
                                     .map(f -> f.name)
                                     .toList());
    }

    /**
     * Annotations from the jakarta.annotation.security package that are
     * found on a repository interface methods are automatically copied to the
     * respective method on the repository bean instance/proxy.
     * Data PR 1507 would like to add class level annotations as well, but
     * Weld does not preserve them on bean proxies/interceptor proxies.
     * This test case enforces that the current behavior is not regressed.
     */
    @Test
    public void testSecurityAnnotationsTransferedToBeanMethods() throws Exception {

        // repository bean method: alter(Sector)

        Method alter = sectors.getClass().getMethod("alter", Sector.class);
        RolesAllowed rolesForMethod = alter.getAnnotation(RolesAllowed.class);
        assertNotNull("Repository bean method " + alter +
                      " lacks the RolesAllowed annotation",
                      rolesForMethod);

        assertEquals(List.of("operator"),
                     List.of(rolesForMethod.value()));

        for (Annotation anno : alter.getAnnotations())
            if (RolesAllowed.class.getPackageName()
                            .equals(anno.annotationType().getPackageName())
                &&
                !RolesAllowed.class.equals(anno.annotationType()))
                fail("Unexpected security annotation on repository bean method: " +
                     anno);

        // repository bean method: byLabel(String)

        Method byLabel = sectors.getClass().getMethod("byLabel", String.class);
        assertNotNull(byLabel.getAnnotation(PermitAll.class));

        for (Annotation anno : byLabel.getAnnotations())
            if (PermitAll.class.getPackageName()
                            .equals(anno.annotationType().getPackageName())
                &&
                !PermitAll.class.equals(anno.annotationType()))
                fail("Unexpected security annotation on repository bean method: " +
                     anno);

        // repository bean method: create(Sector)

        Method create = sectors.getClass().getMethod("create", Sector.class);

        for (Annotation anno : create.getAnnotations())
            if (PermitAll.class.getPackageName()
                            .equals(anno.annotationType().getPackageName()))
                fail("Unexpected security annotation on repository bean method: " +
                     anno);

        // repository bean method: destroy(Sector)

        Method destroy = sectors.getClass().getMethod("destroy", Sector.class);

        for (Annotation anno : destroy.getAnnotations())
            if (PermitAll.class.getPackageName()
                            .equals(anno.annotationType().getPackageName()))
                fail("Unexpected security annotation on repository bean method: " +
                     anno);

        // repository bean method: eraseEverything()

        Method eraseEverything = sectors.getClass().getMethod("eraseEverything");
        assertNotNull(eraseEverything.getAnnotation(DenyAll.class));

        for (Annotation anno : eraseEverything.getAnnotations())
            if (DenyAll.class.getPackageName()
                            .equals(anno.annotationType().getPackageName())
                &&
                !DenyAll.class.equals(anno.annotationType()))
                fail("Unexpected security annotation on repository bean method: " +
                     anno);

        // repository bean class

        RolesAllowed rolesForClass = //
                        sectors.getClass().getAnnotation(RolesAllowed.class);
        // The Weld proxy for the bean does not include class-level annotations.
        // Jakarta Security would need to define these annotations as interceptor
        // bindings to have them to apply to CDI beans.
        // TODO add test based on changes made during EE 12

        for (Annotation anno : sectors.getClass().getAnnotations())
            if (RolesAllowed.class.getPackageName()
                            .equals(anno.annotationType().getPackageName())
                &&
                !RolesAllowed.class.equals(anno.annotationType()))
                fail("Unexpected security annotation on repository bean: " + anno);

    }

    /**
     * Use a repository method that performs a Query consisting of a SELECT
     * clause that uses the NEW keyword to specify the constructor for a
     * Java record.
     */
    @Test
    public void testSelectNewQuery() {

        assertEquals(new Ratio(5, 3),
                     fractions.singleRatio(5, 8).orElseThrow());
    }

    /**
     * Use a repository method that performs a Query with SELECT and ORDER BY
     * clauses only, retrieving a subset of entity attributes as a Java record.
     */
    @Test
    public void testSelectOrderByQueryReturnsPageOfRecords() {

        Page<Ratio> page1 = fractions.pageOfRatios(PageRequest.ofSize(12));

        assertEquals(List.of("1:19",
                             "1:18",
                             "2:18",
                             "1:17",
                             "2:17",
                             "3:17",
                             "1:16",
                             "2:16",
                             "3:16",
                             "4:16",
                             "1:15",
                             "2:15"),
                     page1.stream()
                                     .map(Ratio::toString)
                                     .collect(Collectors.toList()));

        Page<Ratio> page2 = fractions.pageOfRatios(page1.nextPageRequest());

        assertEquals(List.of("3:15",
                             "4:15",
                             "5:15",
                             "1:14",
                             "2:14",
                             "3:14",
                             "4:14",
                             "5:14",
                             "6:14",
                             "1:13",
                             "2:13",
                             "3:13"),
                     page2.stream()
                                     .map(Ratio::toString)
                                     .collect(Collectors.toList()));
    }

    /**
     * Use a repository method that performs a Query consisting of a SELECT
     * clause only, retrieving a subset of entity attributes as a Java record.
     */
    @Test
    public void testSelectQueryReturnsStreamOfRecords() {

        assertEquals(List.of("10:1",
                             "10:10",
                             "10:2",
                             "10:3",
                             "10:4",
                             "10:5",
                             "10:6",
                             "10:7",
                             "10:8",
                             "10:9",
                             "11:1",
                             "11:2",
                             "11:3",
                             "11:4",
                             "11:5"),
                     fractions.streamOfRatios()
                                     .map(Ratio::toString)
                                     .sorted()
                                     .limit(15)
                                     .collect(Collectors.toList()));
    }

    /**
     * Request sorting of results according to a mixture of
     * two sort expressions and one entity attribute.
     */
    @Test
    public void testSortByMixtureOfExpressionsAndAttributes() {
        // EclipseLink generates NULLS FIRST in ORDER BY which SQL Server does not support
        if (!isHibernatePersistence() && isSQLServer())
            return;

        //                                      sort1 sort2 sort3 sort4
        assertEquals(List.of("Two Sixteenths", //   7     F Two
                             "Two Fifteenths", //   7     T Two   3
                             "Ten Seventeenths", // 7     T Ten   588..
                             "Two Eighteenths", //  8     F Two   1
                             "Two Fourteenths", //  8     F Two   142..
                             "Ten Eighteenths", //  8     F Ten   5
                             "Ten Fourteenths", //  8     F Ten   714..
                             "Two Nineteenths", //  8     T Two   105..
                             "Two Thirteenths", //  8     T Two   153..
                             "Ten Nineteenths", //  8     T Ten   526..
                             "Ten Thirteenths", //  8     T Ten   769..
                             "Ten Sixteenths"), //  9     F Ten
                     fractions.named(Like.pattern("T?? #teenths", '?', '#', '!'),
                                     Order.by(_Fraction.numerator.times(2)
                                                     .minus(_Fraction.name.length())
                                                     .plus(3)
                                                     .abs()
                                                     .asc(),
                                              _Fraction.reduced.asc(),
                                              _Fraction.name.left(4).desc(),
                                              _Fraction.decimal.navigate(_Decimal.digits)
                                                              .navigate(_Digits.repeating)
                                                              .asc()
                                                              .nullsFirst()), //For Oracle returning "" as null
                                     Limit.of(12)));
    }

    /**
     * Request sorting of results according to a single sort expression.
     */
    @Test
    public void testSortBySingleExpression() {
        In<Integer> numeratorExpressions = //
                        In.expressions(_Fraction.denominator.minus(3),
                                       NumericLiteral.of(1),
                                       _Fraction.name.length().dividedBy(2));

        Sort<Fraction> nameLengthDesc = _Fraction.name.length().desc();

        assertEquals(List.of("Seven Twelfths", // length / 2 = 7
                             "Nine Twelfths", // 12 - 3 = 9
                             "Six Twelfths", // length / 2 = 6
                             "One Twelfth"), // literal of 1
                     fractions.withNumeratorsAndDenominator(numeratorExpressions,
                                                            12,
                                                            nameLengthDesc));
    }

    /**
     * Request sorting of results according to two sort expressions.
     */
    @Test
    public void testSortByTwoExpressions() {

        Sort<Fraction> numDenomDifferenceAsc = //
                        _Fraction.denominator.minus(_Fraction.numerator).asc();
        Sort<Fraction> right4Desc = _Fraction.name.upper().right(4).desc();

        assertEquals(List.of("Three Fourths",
                             "Two Thirds",
                             "One Half",
                             "Four Fifths",
                             "Two Fourths",
                             "One Third",
                             "Three Fifths",
                             "One Fourth",
                             "Two Fifths",
                             "One Fifth"),
                     fractions.denominatoredUpTo(NotNull.instance(),
                                                 AtMost.max(5),
                                                 numDenomDifferenceAsc,
                                                 right4Desc)
                                     .map(f -> f.name)
                                     .toList());
    }

    /**
     * Invoke methods on a stateful repository while running on an unmanaged
     * thread that is not part of any request scope.
     */
    @Test
    public void testStatefulOnUnmanagedThread() throws Exception {

        CompletableFuture.supplyAsync(() -> {
            try {
                try {
                    tx.begin();
                    statefulFractionRepo.write(Fraction.of(13, 23));
                    tx.commit();

                    tx.begin();
                    Fraction f = statefulFractions.fetch(13, 23).orElseThrow();
                    f.decimal = Decimal.of(1, 23);
                    statefulFractionRepo.restore(f);
                    f.reduced = false;
                    statefulFractions.flush();
                    statefulFractions.detach(f);
                    f.numerator = 1;
                    tx.commit();

                    f.numerator = 13;
                    f.denominator = 26;
                    tx.begin();
                    f = statefulFractionRepo.manage(f); // merge operation
                    tx.commit();
                } finally {
                    if (tx.getStatus() != Status.STATUS_NO_TRANSACTION)
                        tx.rollback();
                }
            } catch (RuntimeException x) {
                throw x;
            } catch (Exception x) {
                throw new CompletionException(x);
            }
            return "testStatefulOnUnmanagedThread async operations completed";
        }).get(TIMEOUT_S, TimeUnit.SECONDS);

        boolean removed = false;
        tx.begin();
        try {
            assertEquals(true,
                         statefulFractions.fetch(13, 23).isEmpty());

            Fraction f = statefulFractions.fetch(13, 26).orElseThrow();
            assertEquals(false,
                         f.reduced);
            assertEquals(13,
                         f.numerator);
            assertEquals(26,
                         f.denominator);
            assertEquals(BigDecimal.valueOf(5652, 4), // first 4 decimals of 13/23
                         f.decimal.truncated());
            statefulFractionRepo.remove(f);
            tx.commit();
            removed = true;
        } finally {
            if (!removed)
                fractions.discard(AtLeast.min(23),
                                  AtMost.max(Integer.MAX_VALUE),
                                  Restrict.unrestricted());
        }
    }

    /**
     * Use a stateful repository to find an entity. Make updates to the entity.
     * Obtain the EntityManager via a resource accessor method and use it to
     * flush changes to the database. Then use a repository detach operation to
     * make the entity unmanaged and make additional changes to the entity.
     * After committing, verify that only the updates from before the flush
     * are written to the database.
     */
    @Test
    public void testStatefulResourceAccessor() throws Exception {

        // Populate with 6/23.
        // Ensure deletion in the finally block.
        statefulFractionRepo.write(Fraction.of(6, 23));
        boolean removed = false;
        try {
            System.out.println("Fetch 6/23 to modify, flush, detach, modify," +
                               " and commit");

            tx.begin();
            Fraction f = statefulFractions.fetch(6, 23).orElseThrow();
            f.reduced = false;
            statefulFractions.flush(); // via resource accessor
            statefulFractions.detach(f);
            f.decimal = Decimal.of(3, 23);
            tx.commit();

            f = statefulFractions.fetch(6, 23).orElseThrow();

            // modifications from before flush should be persisted

            assertEquals(false,
                         f.reduced);

            // modifications from after detach should not be persisted

            assertEquals(BigDecimal.valueOf(2608, 4), // first 4 decimals of 6/23
                         f.decimal.truncated());

            statefulFractionRepo.remove(f);
            removed = true;
        } finally {
            if (tx.getStatus() != Status.STATUS_NO_TRANSACTION)
                tx.rollback();

            // Ensure no fractions with denominator of 23 or more are left around
            if (!removed)
                fractions.discard(AtLeast.min(23),
                                  AtMost.max(Integer.MAX_VALUE),
                                  Restrict.unrestricted());
        }
    }

}
