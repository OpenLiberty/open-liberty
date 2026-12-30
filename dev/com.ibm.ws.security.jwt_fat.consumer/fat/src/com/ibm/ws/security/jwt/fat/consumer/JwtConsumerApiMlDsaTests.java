/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.security.jwt.fat.consumer;

import java.util.Arrays;

import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.gargoylesoftware.htmlunit.Page;
import com.ibm.ws.security.fat.common.CommonSecurityFat;
import com.ibm.ws.security.fat.common.expectations.Expectations;
import com.ibm.ws.security.fat.common.jwt.JwtConstants;
import com.ibm.ws.security.fat.common.servers.ServerInstanceUtils;
import com.ibm.ws.security.fat.common.utils.SecurityFatHttpUtils;
import com.ibm.ws.security.fat.common.validation.TestValidationUtils;
import com.ibm.ws.security.jwt.fat.consumer.actions.JwtConsumerActions;
import com.ibm.ws.security.jwt.fat.consumer.utils.ConsumerHelpers;
import com.ibm.ws.security.jwt.fat.consumer.utils.JwtConsumerMessageConstants;

import componenttest.annotation.MinimumJavaLevel;
import componenttest.annotation.Server;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.custom.junit.runner.Mode;
import componenttest.custom.junit.runner.Mode.TestMode;
import componenttest.topology.impl.LibertyServer;

/**
 * Tests the jwtConsumer with the ML-DSA-44 (RFC 9964, post quantum) signature algorithm.
 * <p>
 * The jwtBuilder in the server signs with a dynamically generated key (jwkEnabled=true) and the jwtConsumer (jwkEnabled=true)
 * retrieves the public ("AKP" JWK) key from the jwkEndpointUrl of that builder.
 * ML-DSA key generation needs Java 24 or later.
 */
@Mode(TestMode.LITE)
@MinimumJavaLevel(javaLevel = 24)  // TODO: Test if this could be run on Java 17 or below
@RunWith(FATRunner.class)
public class JwtConsumerApiMlDsaTests extends CommonSecurityFat {

    @Server("com.ibm.ws.security.jwt_fat.consumer")
    public static LibertyServer consumerServer;

    private static final TestValidationUtils validationUtils = new TestValidationUtils();
    private static final ConsumerHelpers consumerHelpers = new ConsumerHelpers();
    private static final JwtConsumerActions actions = new JwtConsumerActions();
    private final String currentAction = null;

    private static final String ML_DSA_44 = "ML-DSA-44";
    private static final String JWK_ENABLED_ML_DSA_44 = "jwkEnabled_ML-DSA-44";

    @BeforeClass
    public static void setUp() throws Exception {
        transformApps(consumerServer);

        serverTracker.addServer(consumerServer);
        skipRestoreServerTracker.addServer(consumerServer);
        consumerServer.addInstalledAppForValidation(JwtConsumerConstants.JWT_CONSUMER_SERVLET);
        consumerServer.addInstalledAppForValidation(JwtConstants.JWT_SIMPLE_BUILDER_SERVLET);
        consumerServer.startServerUsingExpandedConfiguration("server_configTests.xml");
        SecurityFatHttpUtils.saveServerPorts(consumerServer, JwtConsumerConstants.BVT_SERVER_1_PORT_NAME_ROOT);
        // server_configTests.xml has configs that result in these warnings on purpose - mark them as "OK"
        consumerServer.addIgnoredErrors(Arrays.asList(JwtConsumerMessageConstants.CWWKG0032W_CONFIG_INVALID_VALUE + ".+" + "signatureAlgorithm",
                                                      JwtConsumerMessageConstants.CWWKS6055W_BETA_SIGNATURE_ALGORITHM_USED));

        ServerInstanceUtils.waitForKeyStores(consumerServer);
    }

    /**
     * The builder signs a token with a dynamically generated ML-DSA-44 key. The consumer is configured with
     * signatureAlgorithm=ML-DSA-44 and a jwkEndpointUrl that points at the builder's jwk endpoint.
     * The consumer must find the key (by kid), validate the ML-DSA-44 signature and return the token content.
     */
    @Test
    public void JwtConsumerApiMlDsaTests_jwkEnabled_goodToken() throws Exception {

        String jwtToken = actions.getJwtTokenUsingBuilder(_testName, consumerServer, JWK_ENABLED_ML_DSA_44, null);

        Expectations expectations = consumerHelpers.addGoodConsumerAlgExpectations(currentAction, consumerServer, ML_DSA_44);

        Page response = actions.invokeJwtConsumer(_testName, consumerServer, JWK_ENABLED_ML_DSA_44, jwtToken);
        validationUtils.validateResult(response, currentAction, expectations);
    }

    /**
     * The consumer ("RS256", keystore based) requires RS256, but the token is signed with ML-DSA-44.
     * The consumer must reject it because of the algorithm mismatch.
     */
    @Test
    public void JwtConsumerApiMlDsaTests_tokenMlDsa44_consumerRS256() throws Exception {

        String jwtToken = actions.getJwtTokenUsingBuilder(_testName, consumerServer, JWK_ENABLED_ML_DSA_44, null);

        Expectations expectations = consumerHelpers.buildNegativeAttributeExpectations(JwtConsumerMessageConstants.CWWKS6028E_BAD_ALGORITHM + ".+" + ML_DSA_44 + ".+" + JwtConsumerConstants.SIGALG_RS256,
                                                                                       currentAction, consumerServer, JwtConsumerConstants.SIGALG_RS256);

        Page response = actions.invokeJwtConsumer(_testName, consumerServer, JwtConsumerConstants.SIGALG_RS256, jwtToken);
        validationUtils.validateResult(response, currentAction, expectations);
    }

    /**
     * The consumer requires ML-DSA-44, but the token is signed with RS256 (keystore key).
     * The consumer must reject it because of the algorithm mismatch.
     */
    @Test
    public void JwtConsumerApiMlDsaTests_tokenRS256_consumerMlDsa44() throws Exception {

        String jwtToken = actions.getJwtTokenUsingBuilder(_testName, consumerServer, "sigAlg_RS256", null);

        Expectations expectations = consumerHelpers.buildNegativeAttributeExpectations(JwtConsumerMessageConstants.CWWKS6028E_BAD_ALGORITHM + ".+" + JwtConsumerConstants.SIGALG_RS256 + ".+" + ML_DSA_44,
                                                                                       currentAction, consumerServer, JWK_ENABLED_ML_DSA_44);

        Page response = actions.invokeJwtConsumer(_testName, consumerServer, JWK_ENABLED_ML_DSA_44, jwtToken);
        validationUtils.validateResult(response, currentAction, expectations);
    }
}
