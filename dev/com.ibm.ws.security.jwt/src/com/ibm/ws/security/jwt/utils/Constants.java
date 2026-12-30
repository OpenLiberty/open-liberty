/*******************************************************************************
 * Copyright (c) 2016, 2026 IBM Corporation and others.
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
package com.ibm.ws.security.jwt.utils;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public class Constants {

    public static final Charset UTF_8 = StandardCharsets.UTF_8;

    public static final String SIGNATURE_ALG_HS256 = "HS256";
    public static final String SIGNATURE_ALG_HS384 = "HS384";
    public static final String SIGNATURE_ALG_HS512 = "HS512";
    public static final String SIGNATURE_ALG_RS256 = "RS256";
    public static final String SIGNATURE_ALG_RS384 = "RS384";
    public static final String SIGNATURE_ALG_RS512 = "RS512";
    public static final String SIGNATURE_ALG_ES256 = "ES256";
    public static final String SIGNATURE_ALG_ES384 = "ES384";
    public static final String SIGNATURE_ALG_ES512 = "ES512";
    public static final String SIGNATURE_ALG_ML_DSA_44 = "ML-DSA-44";
    public static final String SIGNATURE_ALG_ML_DSA_65 = "ML-DSA-65";
    public static final String SIGNATURE_ALG_ML_DSA_87 = "ML-DSA-87";
    public static final String SIGNATURE_FROM_HEADER = "FROM_HEADER";

    public static final String SIGNING_KEY_X509 = "x509";
    public static final String SIGNING_KEY_JWK = "jwk";
    public static final String SIGNING_KEY_SECRET = "shared secret";

    public static final String ALL_AUDIENCES = "ALL_AUDIENCES";
    public static final String ALL_ISSUERS = "ALL_ISSUERS";

}
