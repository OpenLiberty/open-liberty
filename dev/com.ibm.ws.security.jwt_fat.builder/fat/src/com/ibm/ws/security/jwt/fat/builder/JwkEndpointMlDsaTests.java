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
 * IBM Corporation - initial API and implementation
 *******************************************************************************/
package com.ibm.ws.security.jwt.fat.builder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Base64;

import javax.json.Json;
import javax.json.JsonArray;
import javax.json.JsonObject;

import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.keys.resolvers.JwksVerificationKeyResolver;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.gargoylesoftware.htmlunit.Page;
import com.ibm.json.java.JSONObject;
import com.ibm.websphere.simplicity.log.Log;
import com.ibm.ws.security.fat.common.CommonSecurityFat;
import com.ibm.ws.security.fat.common.expectations.Expectations;
import com.ibm.ws.security.fat.common.jwt.HeaderConstants;
import com.ibm.ws.security.fat.common.jwt.PayloadConstants;
import com.ibm.ws.security.fat.common.jwt.servers.JwtServerInstanceUtils;
import com.ibm.ws.security.fat.common.utils.CommonExpectations;
import com.ibm.ws.security.fat.common.utils.CommonWaitForAppChecks;
import com.ibm.ws.security.fat.common.utils.SecurityFatHttpUtils;
import com.ibm.ws.security.fat.common.web.WebResponseUtils;
import com.ibm.ws.security.jwt.fat.builder.actions.JwtBuilderActions;
import com.ibm.ws.security.jwt.fat.builder.utils.BuilderHelpers;
import com.ibm.ws.security.jwt.fat.builder.utils.JwtBuilderMessageConstants;
import com.ibm.ws.security.jwt.fat.builder.validation.BuilderTestValidationUtils;

import componenttest.annotation.MinimumJavaLevel;
import componenttest.annotation.Server;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.custom.junit.runner.Mode;
import componenttest.custom.junit.runner.Mode.TestMode;
import componenttest.topology.impl.LibertyServer;

/**
 * Tests the ML-DSA-44 (RFC 9964, post quantum) signature algorithm when the signing key is generated dynamically by
 * the jwtBuilder (jwkEnabled=true) and published at the jwk endpoint.
 * <p>
 * The same dynamically generated key is used three ways:
 * <OL>
 * <LI>jwtBuilder: the jwk endpoint publishes an "AKP" JWK for ML-DSA-44 and the builder signs a token with it.
 * <LI>jwk consumption by a bare jose4j library: the token signature validates against the key set from the endpoint.
 * <LI>oidcClient (inbound propagation): a resource server validates the token using the key from its jwkEndpointUrl.
 * </OL>
 * ML-DSA is only available in the JDK (java.security.spec.NamedParameterSpec "ML-DSA-44") from Java 24.
 */
@Mode(TestMode.LITE)
@MinimumJavaLevel(javaLevel = 24)  // TODO: Test if this could be run on Java 17 or below
@RunWith(FATRunner.class)
public class JwkEndpointMlDsaTests extends CommonSecurityFat {

    private static final Class<?> thisClass = JwkEndpointMlDsaTests.class;

    @Server("com.ibm.ws.security.jwt_fat.builder")
    public static LibertyServer builderServer;

    @Server("com.ibm.ws.security.jwt_fat.builder.rs")
    public static LibertyServer rsServer;

    private static final JwtBuilderActions actions = new JwtBuilderActions();
    public static final BuilderTestValidationUtils validationUtils = new BuilderTestValidationUtils();

    private static final String ML_DSA_44 = "ML-DSA-44";
    /** FIPS 204 ML-DSA-44 raw public key length in bytes (RFC 9964 "pub" member) */
    private static final int ML_DSA_44_PUBLIC_KEY_LENGTH = 1312;
    private static final String BUILDER_ID = "jwkEnabled_ML-DSA-44";
    private static final String URL_PART = "jwt/ibm/api/";
    private static final String URL_JWK_PART = "/jwk";

    private static boolean doesAddressResolve = false;

    @BeforeClass
    public static void setUp() throws Exception {
        transformApps(builderServer);
        transformApps(rsServer);

        serverTracker.addServer(builderServer);
        skipRestoreServerTracker.addServer(builderServer);
        builderServer.addInstalledAppForValidation(JWTBuilderConstants.JWT_BUILDER_SERVLET);
        builderServer.startServerUsingExpandedConfiguration("server_configTests.xml", CommonWaitForAppChecks.getSecurityReadyMsgs());
        SecurityFatHttpUtils.saveServerPorts(builderServer, JWTBuilderConstants.BVT_SERVER_1_PORT_NAME_ROOT);

        // the server's default config contains invalid values (on purpose), tell the fat framework to ignore them
        builderServer.addIgnoredErrors(Arrays.asList(JwtBuilderMessageConstants.CWWKG0032W_CONFIG_INVALID_VALUE,
                                                     JwtBuilderMessageConstants.CWWKS6055W_BETA_SIGNATURE_ALGORITHM_USED,
                                                     JwtBuilderMessageConstants.CWWKS6059W_KEY_MANAGEMENT_KEY_ALIAS_MISSING));

        doesAddressResolve = canConnectUsingIpAddress();
        if (doesAddressResolve) {
            // resource server running an oidcClient that validates tokens using the builder's jwk endpoint
            serverTracker.addServer(rsServer);
            skipRestoreServerTracker.addServer(rsServer);
            JwtServerInstanceUtils.addHostNameAndAddrToBootstrap(rsServer);
            rsServer.addInstalledAppForValidation(JWTBuilderConstants.HELLOWORLD_APP);
            rsServer.startServerUsingExpandedConfiguration("rs_server_orig.xml", CommonWaitForAppChecks.getSecurityReadyMsgs());
            SecurityFatHttpUtils.saveServerPorts(rsServer, JWTBuilderConstants.BVT_SERVER_2_PORT_NAME_ROOT);
        } else {
            Log.info(thisClass, "setUp", "Will NOT start the RS server because we can not connect to the builder server using the ip address");
        }
    }

    /**
     * Invoke the jwk endpoint of a builder configured with ML-DSA-44 and jwkEnabled=true.
     * <p>
     * The endpoint must publish "AKP" keys (RFC 9964) that hold only the public portion of the dynamically generated key:
     * kty=AKP, alg=ML-DSA-44, use=sig, a kid, and a "pub" member that decodes to a 1312 byte ML-DSA-44 public key.
     * The "priv" member (the seed) must never be published.
     */
    @Test
    public void JwkEndpointMlDsaTests_jwkEndpointPublishesAkpKey() throws Exception {

        String url = buildEndpointUrl_http(BUILDER_ID, URL_JWK_PART);

        Expectations expectations = new Expectations();
        expectations.addExpectations(CommonExpectations.successfullyReachedUrl(null, url));

        Page response = actions.invokeUrl(_testName, url);
        validationUtils.validateResult(response, expectations);

        JsonArray keys = getKeys(response);
        assertFalse("The jwk endpoint did not return any keys", keys.isEmpty());

        for (JsonObject key : keys.getValuesAs(JsonObject.class)) {
            Log.info(thisClass, _testName, "Checking key: " + key);
            assertEquals("Wrong key type (kty)", "AKP", key.getString("kty"));
            assertEquals("Wrong algorithm (alg)", ML_DSA_44, key.getString("alg"));
            assertEquals("Wrong use", "sig", key.getString("use"));
            assertTrue("The key did not contain a kid", key.containsKey("kid") && !key.getString("kid").isEmpty());
            assertTrue("The key did not contain the public key (pub)", key.containsKey("pub"));
            assertEquals("The public key (pub) is not the length of an ML-DSA-44 public key",
                         ML_DSA_44_PUBLIC_KEY_LENGTH, Base64.getUrlDecoder().decode(key.getString("pub")).length);
            assertFalse("The private key (priv) must NOT be published by the jwk endpoint", key.containsKey("priv"));
        }
    }

    /**
     * Build a token using the ML-DSA-44 builder config and validate it against the jwk endpoint.
     * <OL>
     * <LI>The header must contain alg=ML-DSA-44 and a kid that is one of the kids published by the jwk endpoint.
     * <LI>The signature must verify using only a bare jose4j library and the key set from the jwk endpoint.
     * </OL>
     */
    @Test
    public void JwkEndpointMlDsaTests_builtTokenSignatureValidatesWithJwkEndpointKey() throws Exception {

        String url = buildEndpointUrl_http(BUILDER_ID, URL_JWK_PART);

        Page builderResponse = buildJwt(BUILDER_ID);
        String jwtToken = BuilderHelpers.extractJwtTokenFromResponse(builderResponse, JWTBuilderConstants.BUILT_JWT_TOKEN);

        // alg and kid in the token must match what the jwk endpoint returns
        Expectations validateExpectations = BuilderHelpers.createGoodValidationEndpointExpectations(jwtToken, url);
        Page jwkResponse = actions.invokeUrl(_testName, url);
        validationUtils.validateResult(jwkResponse, validateExpectations);

        JsonObject header = BuilderHelpers.getJsonOjbectPart(jwtToken, 0);
        assertEquals("Wrong signature algorithm in the token header", ML_DSA_44, header.getString(HeaderConstants.ALGORITHM));
        String kid = header.getString(HeaderConstants.KEY_ID);
        assertNotNull("The token header did not contain a kid", kid);

        boolean kidFound = false;
        for (JsonObject key : getKeys(jwkResponse).getValuesAs(JsonObject.class)) {
            kidFound |= kid.equals(key.getString("kid"));
        }
        assertTrue("The kid (" + kid + ") of the token was not published by the jwk endpoint", kidFound);

        // verify the signature with jose4j only - no Liberty code is involved in the verification
        JsonWebKeySet jwks = new JsonWebKeySet(WebResponseUtils.getResponseText(jwkResponse));
        JwtConsumer consumer = new JwtConsumerBuilder()
                        .setVerificationKeyResolver(new JwksVerificationKeyResolver(jwks.getJsonWebKeys()))
                        .setSkipDefaultAudienceValidation()
                        .setAllowedClockSkewInSeconds(60)
                        .build();
        consumer.processToClaims(jwtToken);
    }

    /**
     * Build a token using the ML-DSA-44 builder config, then use it to access an app protected by an oidcClient
     * (inbound propagation) that is configured with signatureAlgorithm=ML-DSA-44 and a jwkEndpointUrl that points to
     * the builder's jwk endpoint. The oidcClient must retrieve the AKP key and validate the ML-DSA-44 signature.
     */
    @Test
    public void JwkEndpointMlDsaTests_oidcClientValidatesToken() throws Exception {

        // the RS server is only started when the builder server can be reached using its ip address
        assumeTrue(doesAddressResolve);

        Page builderResponse = buildJwt(BUILDER_ID);

        String protectedApp = SecurityFatHttpUtils.getServerUrlBase(rsServer) + "helloworld/rest/helloworld_" + ML_DSA_44;
        Page appResponse = actions.invokeProtectedAppWithJwtTokenInHeader(_testName, builderResponse, protectedApp);

        Expectations appExpectations = new Expectations();
        appExpectations.addExpectations(CommonExpectations.successfullyReachedUrl(protectedApp));
        validationUtils.validateResult(appResponse, appExpectations);
    }

    /**
     * Builds a token with the default test claims using the specified builder config.
     */
    private Page buildJwt(String builderId) throws Exception {

        JSONObject expectationSettings = BuilderHelpers.setDefaultClaims();
        JSONObject testSettings = new JSONObject();
        testSettings.put(PayloadConstants.SUBJECT, "testuser");
        expectationSettings.put("overrideSettings", testSettings);
        expectationSettings.put("alg", ML_DSA_44);

        Expectations builderExpectations = BuilderHelpers.createGoodBuilderExpectations(JWTBuilderConstants.JWT_BUILDER_SETAPIS_ENDPOINT, expectationSettings, builderServer);

        Page builderResponse = actions.invokeJwtBuilder_setApis(_testName, builderServer, builderId, testSettings);
        validationUtils.validateResult(builderResponse, builderExpectations);

        return builderResponse;
    }

    private JsonArray getKeys(Page jwkResponse) throws Exception {
        String body = WebResponseUtils.getResponseText(jwkResponse);
        return Json.createReader(new StringReader(body)).readObject().getJsonArray("keys");
    }

    private String buildEndpointUrl_http(String builderId, String endpoint) throws Exception {
        return SecurityFatHttpUtils.getServerIpUrlBase(builderServer) + URL_PART + builderId + endpoint;
    }

    /**
     * Check if we can access the builder server using the ip address - some test systems have issues resolving the
     * host name and address. The oidcClient test is skipped if we can not.
     */
    private static boolean canConnectUsingIpAddress() {
        try {
            HttpURLConnection connection = (HttpURLConnection) new URL(SecurityFatHttpUtils.getServerIpUrlBase(builderServer)).openConnection();
            connection.setRequestMethod("HEAD");
            return connection.getResponseCode() == 200;
        } catch (Exception e) {
            Log.info(thisClass, "canConnectUsingIpAddress", "Could not connect to the builder server using the ip address: " + e.getMessage());
            return false;
        }
    }
}
