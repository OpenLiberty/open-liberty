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
package test.jakarta.data.v1_1;

import java.util.Optional;

import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.runner.RunWith;
import org.testcontainers.containers.JdbcDatabaseContainer;

import com.ibm.websphere.simplicity.ShrinkHelper;
import com.ibm.websphere.simplicity.config.DataSource;
import com.ibm.websphere.simplicity.config.DataSourceProperties;
import com.ibm.websphere.simplicity.config.ServerConfiguration;
import com.ibm.websphere.simplicity.config.dsprops.Properties_db2_jcc;

import componenttest.annotation.MaximumJavaLevel;
import componenttest.annotation.MinimumJavaLevel;
import componenttest.annotation.Server;
import componenttest.annotation.TestServlet;
import componenttest.annotation.TestServlets;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.topology.database.H2Database;
import componenttest.topology.database.container.DatabaseContainerFactory;
import componenttest.topology.database.container.DatabaseContainerUtil;
import componenttest.topology.impl.LibertyServer;
import componenttest.topology.utils.FATServletClient;
import test.jakarta.data.v1_1.hibernate.Data_1_1_HibernateServlet;
import test.jakarta.data.v1_1.web.Data_1_1_Servlet;

@RunWith(FATRunner.class)
@MinimumJavaLevel(javaLevel = 17)
@MaximumJavaLevel(javaLevel = 25) // TODO remove once RTC 309096 updates Byte Buddy to a version that supports java 26+
public class Data_1_1_HibernateTest extends FATServletClient {
    /**
     * Error messages, typically for invalid repository methods, that are
     * intentionally caused by tests to cover error paths.
     * These are ignored when checking the messages.log file for errors.
     */
    static final String[] EXPECTED_ERROR_MESSAGES = //
                    new String[] {
                                   "CWWKD1054E.*findByIsControlTrueAndNumericValueBetween",
                                   "CWWKD1091E.*countBySurgePriceGreaterThanEqual",
                                   "DSRA0302E.*XA_RBTIMEOUT", // query timeout
                                   "DSRA0304E.*", // query timeout
                                   "DSRA9400E.*", // Postgres logs warnings; Hibernate reads them after timeout rolls back the transaction
                                   "J2CA0026E.*", // caused by the above during connection re-association
                                   "J2CA0027E.*" // query timeout
                    };

    private static final H2Database h2Database = //
                    H2Database.create("dbuser1", "dbpwd1").withDatabaseName("testdb");

    @ClassRule
    public static final JdbcDatabaseContainer<?> testContainer = //
                    DatabaseContainerFactory.createH2(Optional.of(h2Database));

    @Server("io.openliberty.data.internal.fat.1.1.hibernate")
    @TestServlets({ @TestServlet(servlet = Data_1_1_HibernateServlet.class,
                                 contextRoot = "Data_1_1_App"),
                    @TestServlet(servlet = Data_1_1_Servlet.class,
                                 contextRoot = "Data_1_1_App")
    })
    public static LibertyServer server;

    @BeforeClass
    public static void setUp() throws Exception {
        FATSuite.standardizeCollation(testContainer);

        DatabaseContainerUtil.build(server, testContainer)
                        .withDriverVariable()
                        .withDatabaseProperties()
                        .modify();

        ServerConfiguration config = server.getServerConfiguration();
        for (DataSource ds : config.getDataSources()) {
            for (DataSourceProperties props : ds.getDataSourceProperties()) {
                if (props instanceof Properties_db2_jcc) {
                    Properties_db2_jcc db2Props = (Properties_db2_jcc) props;
                    db2Props.setTraceLevel("-1");
                    db2Props.setTraceFile("${server.output.dir}/logs/jcc-trace.log");
                }
            }
        }
        server.updateServerConfiguration(config);

        WebArchive war = ShrinkHelper
                        .buildDefaultApp("Data_1_1_App",
                                         "test.jakarta.data.v1_1.hibernate",
                                         "test.jakarta.data.v1_1.web");
        ShrinkHelper.exportAppToServer(server, war);

        server.addEnvVar("TEST_HIBERNATE", "true");

        server.startServer();
    }

    @AfterClass
    public static void tearDown() throws Exception {
        server.stopServer(EXPECTED_ERROR_MESSAGES);
    }
}
