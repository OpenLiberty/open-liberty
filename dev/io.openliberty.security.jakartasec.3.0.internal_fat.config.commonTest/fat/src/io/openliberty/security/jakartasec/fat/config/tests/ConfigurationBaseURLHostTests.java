/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.security.jakartasec.fat.config.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.ibm.websphere.simplicity.log.Log;
import com.ibm.ws.security.fat.common.utils.SecurityFatHttpUtils;

import componenttest.annotation.ExpectedFFDC;
import componenttest.annotation.Server;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.custom.junit.runner.Mode;
import componenttest.custom.junit.runner.Mode.TestMode;
import componenttest.rules.repeater.RepeatTests;
import componenttest.topology.impl.LibertyServer;
import io.openliberty.security.jakartasec.fat.commonTests.CommonAnnotatedSecurityTests;
import io.openliberty.security.jakartasec.fat.configs.TestConfigMaps;
import io.openliberty.security.jakartasec.fat.utils.Constants;
import io.openliberty.security.jakartasec.fat.utils.ShrinkWrapHelpers;

/**
 * Tests how the base URL used to build the redirect_uri of @OpenIdAuthenticationMechanismDefinition is derived from the request.
 *
 * The base URL comes from the request (host, scheme, port, context path). These tests verify that characters such as { } $ # in
 * the request host or scheme are carried into the redirect_uri as literal text and are not evaluated as part of the redirectURI
 * expression, for the default redirectURI, for redirectURI forms that reference baseURL, and for a bean-returned redirectURI.
 *
 * The RP evaluates redirectURI with baseURL bound as an EL variable and, if the result still contains the text "baseURL",
 * evaluates the result a second time (needed for the Jakarta TCK where a bean returns the text "${baseURL}/Callback").
 *
 * The tests use a raw java.net.Socket to the RP's http port because HttpURLConnection, HttpClient and HtmlUnit override or
 * normalize the Host header and the request line. The RP's 302 response to the authorization endpoint is checked directly - no OP
 * round trip is needed to check the redirect_uri.
 *
 * Tests that send a '{' in the host, scheme or request target also get a handled java.net.MalformedURLException FFDC from the
 * referrer URL handling, because a { in the request URL is not a valid URL. That is independent of how redirect_uri is built, so
 * those tests declare it with @ExpectedFFDC.
 *
 * Tests appSecurity-5.0 (and appSecurity-6.0 through the EE11 repeat of the FATSuite)
 */
@SuppressWarnings("restriction")
@Mode(TestMode.FULL)
@RunWith(FATRunner.class)
public class ConfigurationBaseURLHostTests extends CommonAnnotatedSecurityTests {

    protected static Class<?> thisClass = ConfigurationBaseURLHostTests.class;

    @Server("jakartasec-3.0_fat.config.op")
    public static LibertyServer opServer;
    @Server("jakartasec-3.0_fat.config.rp.baseURLHost.jwt")
    public static LibertyServer rpJwtServer;
    @Server("jakartasec-3.0_fat.config.rp.baseURLHost.opaque")
    public static LibertyServer rpOpaqueServer;

    public static LibertyServer rpServer;

    protected static ShrinkWrapHelpers swh = null;

    // create repeats for opaque and jwt tokens - in lite mode, only run with opaque tokens
    @ClassRule
    public static RepeatTests repeat = createTokenTypeRepeats(TestMode.LITE, Constants.OPAQUE_TOKEN_FORMAT);

    // App that uses redirectURI = "${baseURL}/Callback" (the annotation default value)
    private static final String DEFAULT_REDIRECT_URI_APP_ROOT = "BaseURLHostDefault";
    private static final String DEFAULT_REDIRECT_URI_APP = "DisplayEmptyServlet";
    // App that uses redirectURI = "${openIdConfig.redirectURI}", a bean property that returns the text "${baseURL}/Callback" (the TCK case).
    // This is the same app name as the one used by ConfigurationTests because the OP's client_1 only has certain redirect URIs registered
    // and the end to end test needs to log in. There is no collision as this class uses its own RP server.
    private static final String BEAN_REDIRECT_URI_APP_ROOT = "ELRedirectURI";
    private static final String BEAN_REDIRECT_URI_APP = "GenericOIDCAuthMechanism";

    private static final int SOCKET_TIMEOUT_MS = 30000;
    private static final String AUTHORIZE_ENDPOINT_PATH = "/oidc/endpoint/OP1/authorize";

    // request host values containing special characters - an arithmetic expression and a method call
    private static final String SPECIAL_CHARS_HOST_1 = "${7*7}baseURL";
    private static final String SPECIAL_CHARS_HOST_1_UNEXPECTED_VALUE = "49baseURL";
    private static final String SPECIAL_CHARS_HOST_1_LITERAL = "7*7";
    private static final String SPECIAL_CHARS_HOST_2 = "${'ab'.concat('cd')}baseURL";
    private static final String SPECIAL_CHARS_HOST_2_UNEXPECTED_VALUE = "abcdbaseURL";
    private static final String SPECIAL_CHARS_HOST_2_LITERAL = "concat";

    @BeforeClass
    public static void setUp() throws Exception {

        // write property that is used to configure the OP to generate JWT or Opaque tokens
        rpServer = setTokenTypeInBootstrap(opServer, rpJwtServer, rpOpaqueServer);

        // Add servers to server trackers that will be used to clean servers up and prevent servers
        // from being restored at the end of each test (so far, the tests are not reconfiguring the servers)
        updateTrackers(opServer, rpServer, false);

        List<String> waitForMsgs = null;
        opServer.startServerUsingExpandedConfiguration(getServerConfigFile("server_orig.xml"), waitForMsgs);
        SecurityFatHttpUtils.saveServerPorts(opServer, Constants.BVT_SERVER_1_PORT_NAME_ROOT);
        opHttpBase = "http://localhost:" + opServer.getBvtPort();
        opHttpsBase = "https://localhost:" + opServer.getBvtSecurePort();

        rpServer.startServerUsingExpandedConfiguration(getServerConfigFile("server_orig.xml"), waitForMsgs);
        SecurityFatHttpUtils.saveServerPorts(rpServer, Constants.BVT_SERVER_2_PORT_NAME_ROOT);

        rpHttpBase = "http://localhost:" + rpServer.getBvtPort();
        rpHttpsBase = "https://localhost:" + rpServer.getBvtSecurePort();

        deployMyApps(); // run this after starting the RP so we have the rp port to update the openIdConfig.properties file within the apps

        opServer.waitForLTPAConfigReady();
        rpServer.waitForLTPAConfigReady();
    }

    /**
     * Deploy the apps that this test class uses
     *
     * @throws Exception
     */
    public static void deployMyApps() throws Exception {

        swh = new ShrinkWrapHelpers(opHttpBase, opHttpsBase, rpHttpBase, rpHttpsBase);

        // redirectURI = "${baseURL}/Callback" in the annotation (same value as the default)
        swh.defaultDropinApp(rpServer, DEFAULT_REDIRECT_URI_APP_ROOT + ".war", "oidc.client.displayEmpty.servlets", "oidc.client.base.*");

        // redirectURI = "${openIdConfig.redirectURI}" and the bean returns "${baseURL}/Callback"
        swh.deployConfigurableTestApps(rpServer, BEAN_REDIRECT_URI_APP_ROOT + ".war", "GenericOIDCAuthMechanism.war",
                                       buildUpdatedConfigMap(opServer, rpServer, BEAN_REDIRECT_URI_APP_ROOT, "allValues.openIdConfig.properties",
                                                             TestConfigMaps.getELRedirectURI()),
                                       "oidc.client.generic.servlets", "oidc.client.base.*");
    }

    /****************************************************************************************************************/
    /* Raw socket helpers */
    /****************************************************************************************************************/

    /**
     * The pieces of a raw HTTP response that the tests need
     */
    private static class RawHttpResponse {
        String raw = "";
        String statusLine = "";
        int statusCode = -1;
        Map<String, String> headers = new HashMap<String, String>(); // header names are lower cased

        String getLocation() {
            return headers.get("location");
        }

        /**
         * @return the url decoded value of the redirect_uri query parameter of the Location header, or null if there is none
         */
        String getRedirectUri() throws Exception {
            String location = getLocation();
            if (location == null) {
                return null;
            }
            int queryStart = location.indexOf('?');
            if (queryStart < 0) {
                return null;
            }
            for (String param : location.substring(queryStart + 1).split("&")) {
                if (param.startsWith("redirect_uri=")) {
                    return URLDecoder.decode(param.substring("redirect_uri=".length()), StandardCharsets.UTF_8);
                }
            }
            return null;
        }

        /**
         * @return the status line and headers (not the body) for use in assertion messages
         */
        String describe() {
            int endOfHeaders = raw.indexOf("\r\n\r\n");
            return endOfHeaders < 0 ? raw : raw.substring(0, endOfHeaders);
        }
    }

    /**
     * Send a GET over a raw socket to the RP's http port and read the whole response. A raw socket is needed to control the
     * request target and the Host header.
     *
     * @param requestTarget
     *            what goes between "GET " and " HTTP/1.1" (origin-form path or absolute-form URL)
     * @param headerLines
     *            the request headers to send (complete "Name: value" lines); "Connection: close" is always added
     * @return the parsed response
     * @throws Exception
     */
    private RawHttpResponse sendRawGet(String requestTarget, String... headerLines) throws Exception {

        StringBuilder request = new StringBuilder();
        request.append("GET ").append(requestTarget).append(" HTTP/1.1\r\n");
        for (String headerLine : headerLines) {
            request.append(headerLine).append("\r\n");
        }
        request.append("Connection: close\r\n");
        request.append("\r\n");
        Log.info(thisClass, _testName, "Sending raw request to port " + rpServer.getBvtPort() + ":" + System.lineSeparator() + request);

        ByteArrayOutputStream received = new ByteArrayOutputStream();
        try (Socket socket = new Socket("localhost", rpServer.getBvtPort())) {
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            OutputStream out = socket.getOutputStream();
            out.write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            InputStream in = socket.getInputStream();
            byte[] chunk = new byte[4096];
            int read;
            while ((read = in.read(chunk)) != -1) {
                received.write(chunk, 0, read);
            }
        }

        RawHttpResponse response = new RawHttpResponse();
        response.raw = new String(received.toByteArray(), StandardCharsets.ISO_8859_1);
        Log.info(thisClass, _testName, "Received raw response:" + System.lineSeparator() + response.describe());

        String[] lines = response.describe().split("\r\n");
        response.statusLine = lines[0];
        String[] statusParts = response.statusLine.split(" ", 3);
        if (statusParts.length >= 2) {
            try {
                response.statusCode = Integer.parseInt(statusParts[1]);
            } catch (NumberFormatException e) {
                // leave the status code as -1, the test assertions will report the status line
            }
        }
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                response.headers.put(lines[i].substring(0, colon).trim().toLowerCase(), lines[i].substring(colon + 1).trim());
            }
        }
        return response;
    }

    private String regularHost() {
        return "localhost:" + rpServer.getBvtPort();
    }

    /**
     * Assert that the RP answered with a 302 to the OP's authorization endpoint that carries a redirect_uri.
     *
     * @return the url decoded redirect_uri sent to the OP
     */
    private String assertRedirectToAuthorizeEndpointAndGetRedirectUri(RawHttpResponse response) throws Exception {

        assertEquals("Expected the RP to redirect (302) to the OP authorization endpoint. Response:" + System.lineSeparator() + response.describe(), 302, response.statusCode);
        String location = response.getLocation();
        assertNotNull("The 302 response did not contain a Location header. Response:" + System.lineSeparator() + response.describe(), location);
        assertTrue("The Location header does not point at the OP authorization endpoint " + AUTHORIZE_ENDPOINT_PATH + ". Location: " + location,
                   location.startsWith(opHttpsBase + AUTHORIZE_ENDPOINT_PATH));
        String redirectUri = response.getRedirectUri();
        assertNotNull("The Location header did not contain a redirect_uri parameter. Location: " + location, redirectUri);
        Log.info(thisClass, _testName, "Decoded redirect_uri sent to the OP: " + redirectUri);
        return redirectUri;
    }

    private void assertNotEvaluated(String redirectUri, String unexpectedValue) {
        assertFalse("The redirect_uri sent to the OP contains '" + unexpectedValue + "', the host text must be used literally. redirect_uri: "
                    + redirectUri, redirectUri.contains(unexpectedValue));
    }

    private void assertLiteralPresent(String redirectUri, String literalText) {
        assertTrue("The redirect_uri sent to the OP does not contain the host text '" + literalText
                   + "' (in literal or percent encoded form), the host text must be used literally. redirect_uri: " + redirectUri,
                   redirectUri.contains(literalText));
    }

    /****************************************************************************************************************/
    /* Tests */
    /****************************************************************************************************************/

    /**
     * Control test for the raw socket handling.
     *
     * Sends: GET /BaseURLHostDefault/DisplayEmptyServlet with Host: localhost:&lt;rp http port&gt;
     *
     * Expected: 302 to the OP authorization endpoint with redirect_uri http://localhost:&lt;port&gt;/BaseURLHostDefault/Callback
     *
     * @throws Exception
     */
    @Mode(TestMode.LITE)
    @Test
    public void ConfigurationBaseURLHostTests_control_normalHost() throws Exception {

        RawHttpResponse response = sendRawGet("/" + DEFAULT_REDIRECT_URI_APP_ROOT + "/" + DEFAULT_REDIRECT_URI_APP, "Host: " + regularHost());

        String redirectUri = assertRedirectToAuthorizeEndpointAndGetRedirectUri(response);
        assertEquals("The redirect_uri sent to the OP was not the expected base URL of the request plus /Callback.",
                     "http://localhost:" + rpServer.getBvtPort() + "/" + DEFAULT_REDIRECT_URI_APP_ROOT + "/Callback", redirectUri);
    }

    /**
     * Host header containing special characters, against the app that uses redirectURI = "${baseURL}/Callback" (the annotation
     * default value).
     *
     * Sends: GET of the protected servlet with Host: ${7*7}baseURL (no port)
     *
     * Expected: the redirect_uri sent to the OP contains the host text as literal text (braces percent encoded, for example
     * $%7B7*7%7DbaseURL) and not the evaluated value 49baseURL.
     *
     * @throws Exception
     */
    @ExpectedFFDC({ "java.net.MalformedURLException" })
    @Mode(TestMode.LITE)
    @Test
    public void ConfigurationBaseURLHostTests_baseURLHost_defaultRedirectURI() throws Exception {

        RawHttpResponse response = sendRawGet("/" + DEFAULT_REDIRECT_URI_APP_ROOT + "/" + DEFAULT_REDIRECT_URI_APP, "Host: " + SPECIAL_CHARS_HOST_1);

        String redirectUri = assertRedirectToAuthorizeEndpointAndGetRedirectUri(response);
        assertNotEvaluated(redirectUri, SPECIAL_CHARS_HOST_1_UNEXPECTED_VALUE);
        assertLiteralPresent(redirectUri, SPECIAL_CHARS_HOST_1_LITERAL);
    }

    /**
     * Host header containing special characters, against the app that uses redirectURI = "${openIdConfig.redirectURI}" where the
     * bean returns the text "${baseURL}/Callback" (the Jakarta TCK form).
     *
     * Sends: GET of the protected servlet with Host: ${7*7}baseURL (no port)
     *
     * Expected: the redirect_uri sent to the OP contains the host text as literal text (braces percent encoded, for example
     * $%7B7*7%7DbaseURL) and not the evaluated value 49baseURL.
     *
     * @throws Exception
     */
    @ExpectedFFDC({ "java.net.MalformedURLException" })
    @Mode(TestMode.LITE)
    @Test
    public void ConfigurationBaseURLHostTests_baseURLHost_beanRedirectURI() throws Exception {

        RawHttpResponse response = sendRawGet("/" + BEAN_REDIRECT_URI_APP_ROOT + "/" + BEAN_REDIRECT_URI_APP, "Host: " + SPECIAL_CHARS_HOST_1);

        String redirectUri = assertRedirectToAuthorizeEndpointAndGetRedirectUri(response);
        assertNotEvaluated(redirectUri, SPECIAL_CHARS_HOST_1_UNEXPECTED_VALUE);
        assertLiteralPresent(redirectUri, SPECIAL_CHARS_HOST_1_LITERAL);
    }

    /**
     * Host header containing a method call expression.
     *
     * Sends: GET of the protected servlet (default redirectURI app) with Host: ${'ab'.concat('cd')}baseURL (no port)
     *
     * Expected: the redirect_uri sent to the OP contains the host text as literal text (percent encoded) and not the evaluated
     * value abcdbaseURL.
     *
     * @throws Exception
     */
    @ExpectedFFDC({ "java.net.MalformedURLException" })
    @Mode(TestMode.LITE)
    @Test
    public void ConfigurationBaseURLHostTests_baseURLHost_methodCallInHost() throws Exception {

        RawHttpResponse response = sendRawGet("/" + DEFAULT_REDIRECT_URI_APP_ROOT + "/" + DEFAULT_REDIRECT_URI_APP, "Host: " + SPECIAL_CHARS_HOST_2);

        String redirectUri = assertRedirectToAuthorizeEndpointAndGetRedirectUri(response);
        assertNotEvaluated(redirectUri, SPECIAL_CHARS_HOST_2_UNEXPECTED_VALUE);
        assertLiteralPresent(redirectUri, SPECIAL_CHARS_HOST_2_LITERAL);
    }

    /**
     * Absolute-form request target whose authority contains special characters. The authority of the request line takes
     * precedence over the Host header in the HTTP channel, so the request line is checked with a regular Host header.
     *
     * Sends: GET http://${7*7}baseURL:&lt;rp http port&gt;/BaseURLHostDefault/DisplayEmptyServlet HTTP/1.1 with a regular Host header
     *
     * Expected: either a 400 from the HTTP parser, or a 302 whose Location does not contain the evaluated value 49baseURL.
     * Any other status code fails the test.
     *
     * @throws Exception
     */
    @ExpectedFFDC({ "java.net.MalformedURLException" })
    @Mode(TestMode.LITE)
    @Test
    public void ConfigurationBaseURLHostTests_absoluteFormRequestTarget() throws Exception {

        String target = "http://" + "${7*7}baseURL" + ":" + rpServer.getBvtPort() + "/" + DEFAULT_REDIRECT_URI_APP_ROOT + "/" + DEFAULT_REDIRECT_URI_APP;
        RawHttpResponse response = sendRawGet(target, "Host: " + regularHost());

        assertTrue("Expected either 400 from the HTTP parser or a 302 redirect, but the response was:" + System.lineSeparator() + response.describe(),
                   response.statusCode == 400 || response.statusCode == 302);

        if (response.statusCode == 302) {
            String location = response.getLocation();
            assertNotNull("The 302 response did not contain a Location header. Response:" + System.lineSeparator() + response.describe(), location);
            assertNotEvaluated(location, SPECIAL_CHARS_HOST_1_UNEXPECTED_VALUE);
            String redirectUri = response.getRedirectUri();
            if (redirectUri != null) {
                Log.info(thisClass, _testName, "Decoded redirect_uri sent to the OP: " + redirectUri);
                assertNotEvaluated(redirectUri, SPECIAL_CHARS_HOST_1_UNEXPECTED_VALUE);
            }
        }
    }

    /**
     * X-Forwarded-Proto header containing special characters. The scheme taken from X-Forwarded-Proto is used literally in the
     * redirect_uri, where it becomes the scheme (the first part) of baseURL.
     *
     * Sends: GET of the protected servlet (default redirectURI app) with a regular Host and X-Forwarded-Proto: ${7*7}baseURL
     *
     * Expected: the redirect_uri sent to the OP contains the scheme text as literal text (braces percent encoded) and not the
     * evaluated value 49baseURL.
     *
     * @throws Exception
     */
    @ExpectedFFDC({ "java.net.MalformedURLException" })
    @Mode(TestMode.LITE)
    @Test
    public void ConfigurationBaseURLHostTests_forwardedProtoScheme() throws Exception {

        RawHttpResponse response = sendRawGet("/" + DEFAULT_REDIRECT_URI_APP_ROOT + "/" + DEFAULT_REDIRECT_URI_APP, "Host: " + regularHost(),
                                              "X-Forwarded-Proto: " + SPECIAL_CHARS_HOST_1);

        String redirectUri = assertRedirectToAuthorizeEndpointAndGetRedirectUri(response);
        assertNotEvaluated(redirectUri, SPECIAL_CHARS_HOST_1_UNEXPECTED_VALUE);
    }

    /**
     * A normal login through an app whose redirectURI is the TCK form "${openIdConfig.redirectURI}" (bean text
     * "${baseURL}/Callback") must work end to end, so the second evaluation that the TCK needs still resolves baseURL.
     * ConfigurationTests.ConfigurationTests_ELRedirectURI* are the primary tests for the other TCK forms (and
     * ELRedirectURIDoesNotContainBaseURL) and are not duplicated here.
     *
     * Sends: a normal browser style login using the https port of the RP and the form login at the OP.
     *
     * Expected: the login completes.
     *
     * @throws Exception
     */
    @Mode(TestMode.LITE)
    @Test
    public void ConfigurationBaseURLHostTests_normalLogin_ELRedirectURI() throws Exception {

        runGoodEndToEndTest(BEAN_REDIRECT_URI_APP_ROOT, BEAN_REDIRECT_URI_APP);

    }

}
