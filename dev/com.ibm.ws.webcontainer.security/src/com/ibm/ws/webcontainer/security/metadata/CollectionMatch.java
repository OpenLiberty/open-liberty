/*******************************************************************************
 * Copyright (c) 2011 IBM Corporation and others.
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
package com.ibm.ws.webcontainer.security.metadata;

/**
 * Represents a match in the WebResourceCollection.
 * It contains the pattern that was matched, the match type.
 */
public class CollectionMatch {

    public static final CollectionMatch RESPONSE_NO_MATCH = new CollectionMatch("", MatchType.NO_MATCH);
    public static final CollectionMatch RESPONSE_DENY_MATCH = new CollectionMatch("", MatchType.DENY_MATCH);
    public static final CollectionMatch RESPONSE_DENY_MATCH_BY_OMISSION = new CollectionMatch("", MatchType.DENY_MATCH_BY_OMISSION);
    public static final CollectionMatch RESPONSE_EXACT_MATCH_BY_OMISSION = new CollectionMatch("", MatchType.EXACT_MATCH_BY_OMISSION);
    public static final CollectionMatch RESPONSE_PERMIT = new CollectionMatch("", MatchType.PERMIT);

    private final String urlPattern;
    private final MatchType matchType;

    public CollectionMatch(String urlPattern, MatchType matchType) {
        this.urlPattern = urlPattern;
        this.matchType = matchType;
    }

    public String getUrlPattern() {
        return urlPattern;
    }

    public boolean isExactMatch() {
        return MatchType.EXACT_MATCH.equals(matchType);
    }

    public boolean isPathMatch() {
        return MatchType.PATH_MATCH.equals(matchType);
    }

    public boolean isExtensionMatch() {
        return MatchType.EXTENSION_MATCH.equals(matchType);
    }

    public boolean isDefaultMatch() {
        return MatchType.DEFAULT_MATCH.equals(matchType);
    }

    public boolean isContextRootMatch() {
        return MatchType.CONTEXT_ROOT_MATCH.equals(matchType);
    }

    public boolean isDenyMatch() {
        return MatchType.DENY_MATCH.equals(matchType);
    }

    public boolean isDenyMatchByOmission() {
        return MatchType.DENY_MATCH_BY_OMISSION.equals(matchType);
    }

    public boolean isPermitMatch() {
        return MatchType.PERMIT.equals(matchType);
    }

    public enum MatchType {
        EXACT_MATCH,
        PATH_MATCH,
        EXTENSION_MATCH,
        DEFAULT_MATCH,
        CONTEXT_ROOT_MATCH,
        NO_MATCH,
        DENY_MATCH,
        DENY_MATCH_BY_OMISSION,
        EXACT_MATCH_BY_OMISSION,
        PERMIT
    }
}
