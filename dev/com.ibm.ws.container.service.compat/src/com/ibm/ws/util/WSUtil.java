/*******************************************************************************
 * Copyright (c) 2010, 2026 IBM Corporation and others.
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
package com.ibm.ws.util;

import java.util.ArrayList;
import java.util.StringTokenizer;

import com.ibm.ejs.ras.Tr;
import com.ibm.ejs.ras.TraceComponent;

public class WSUtil {
    // Using the same trace style as used by
    // com.ibm.ws.util.ThreadPool
    private static TraceComponent tc =
        Tr.register(WSUtil.class, "Runtime", "com.ibm.ws.runtime.runtime");
    
    // rewrote method to improve perf (251221)    
    @SuppressWarnings("unchecked")
    public static String resolveURI(String uriToResolve) {

        //Not much to resolve in this case
        if (uriToResolve == null) {
            return null;
        }

        int qindex = Integer.MAX_VALUE;
        String qstring = null;
        boolean parsedQuery = false;

        // begin 154268: part 1
        // just to be safe.. convert "\" to "/"
        if (uriToResolve.indexOf('\\') != -1) {
            parsedQuery = true;
            int tmpindex = -1;
            if ((tmpindex = uriToResolve.indexOf('?')) != -1) { // need to remove query string first to avoid altering query params.
                qindex = tmpindex;
                qstring = uriToResolve.substring(qindex);
                uriToResolve = uriToResolve.substring(0, qindex);
                if (uriToResolve == null || uriToResolve.equals("")) { // no uri to resolve; return queryString untouched.
                    return qstring;
                }
            }
            uriToResolve = uriToResolve.replace('\\', '/');
        }
        // end 154268

        // URI contains no metacharacters
        int tmpIndex = -1;
        int testIndex = -1;
        int resolveIndex = Integer.MAX_VALUE; // hold onto index of lowest match --
        // later used to compare against
        // queryString index.
        // 258806: Reduction of one indexOf call in standard uri case
        if ((testIndex = uriToResolve.indexOf("/.")) != -1) {
            if ((tmpIndex = uriToResolve.indexOf("/../", testIndex)) != -1) {
                resolveIndex = tmpIndex;
            }
            if ((tmpIndex = uriToResolve.indexOf("/./", testIndex)) != -1) {
                resolveIndex = resolveIndex < tmpIndex ? resolveIndex : tmpIndex;
            }
        }
        if ((tmpIndex = uriToResolve.indexOf("//")) != -1) {
            resolveIndex = resolveIndex < tmpIndex ? resolveIndex : tmpIndex;
        }

        if (!parsedQuery) {
            if (resolveIndex == Integer.MAX_VALUE) { // no special characters.
                return uriToResolve;
            }
            if ((qindex = uriToResolve.indexOf('?')) != -1) { // need to check for query string.
                qstring = uriToResolve.substring(qindex);
                uriToResolve = uriToResolve.substring(0, qindex);
                if (uriToResolve == null || uriToResolve.equals("")) { // no uri to resolve; return queryString untouched.
                    return qstring;
                }
                if (qindex <= resolveIndex) { // true if query string appears prior to special metacharacters
                    // needing to be resolved.
                    return uriToResolve + qstring;
                }
            }
        } else {
            if (qindex <= resolveIndex) { // true if query string appears prior to special metacharacters needing
                // to be resolved.
                if (qstring == null) {
                    return uriToResolve;
                } else {
                    return uriToResolve + qstring;
                }
            }
        }

        StringTokenizer uriParser = new StringTokenizer(uriToResolve, "/", false);
        String currentElement = null;
        @SuppressWarnings("rawtypes")
        ArrayList uriElements = new ArrayList();

        while (uriParser.hasMoreTokens() == true) {
            currentElement = uriParser.nextToken();

            if ((currentElement == null) || (currentElement.length() < 1)) {
                continue;
            }

            // Attempt to remove the last saved URI element from the list
            if (currentElement.equals("..") == true) {
                if (uriElements.size() < 1) {
                    // URI is outside the current context

                    // Start: Issue 17123:
                    // "UPDATE ERROR OUTPUT TO MEET THE MESSAGING STANDARD" 
                    //
                    // Per the issue, the current text is to be changed to a
                    // generic message, and error details are to be written
                    // to server logs.
                    
                    // throw new java.lang.IllegalArgumentException(
                    //     "The specified URI, " + uriToResolve + ", is invalid because" +
                    //     " it contains more references to parent directories (\"..\")" +
                    //     " than is possible.");

                    if ( TraceComponent.isAnyTracingEnabled() && tc.isErrorEnabled() ) {
                        Tr.error(tc,
                            "Non-valid URI [ " + uriToResolve + " ]:" +
                            " The URI contains too many parent directory elements (\"..\")."); 
                    }
                    throw new IllegalArgumentException("Non-valid URI.");

                    // End: Issue 17123
                }

                uriElements.remove(uriElements.size() - 1);

                continue;
            }

            // Ignore, don't add to list of elements
            if (currentElement.equals(".") == true) {
                continue;
            }

            // Keep track of this URI element
            uriElements.add(currentElement);
        }

        // Build a String from the remaining elements of the passed URI

        StringBuffer resolvedURI = new StringBuffer();
        int elementCount = uriElements.size();

        for (int elementIndex = 0; elementIndex < elementCount; ++elementIndex) {
            resolvedURI.append("/" + (String) uriElements.get(elementIndex));
        }

        if (qstring == null) {
            return resolvedURI.toString();
        } else {
            return resolvedURI.toString() + qstring;
        }

    }

    /**
     * Resolves a decoded path string (without a query component) and returns
     * the result truncated at the first semicolon, while validating that the
     * full input path stays within the root context.
     *
     * @param uri The decoded path to resolve and truncate
     * @return The resolved path truncated at the first semicolon (if any)
     * @throws IllegalArgumentException if the path contains too many parent segments
     */
    public static String resolveAndTruncateURI(String uri) throws IllegalArgumentException {
        if ( TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled() ) {
            Tr.debug(tc, "resolveAndTruncateURI ", uri);
        }

        if (uri == null) {
            return null;
        }

        // Input is a decoded path only, so treat all characters other than path
        // separators and ';' as normal path text.
        int semiIndex = uri.indexOf(';');
        if (semiIndex == -1) {
            return resolvePathURI(uri);
        }

        boolean hasPathAfterSemi = uri.indexOf('/', semiIndex) != -1 ||
                                   uri.indexOf('\\', semiIndex) != -1;

        if (!hasPathAfterSemi) {
            return resolvePathURI(uri.substring(0, semiIndex));
        }

        // Validate the full path before returning the truncated, resolved form.
        resolvePathURI(uri);
        return resolvePathURI(uri.substring(0, semiIndex));
    }

    /**
     * Resolves dot segments and separators in a decoded path string without
     * splitting on '?'.
     */
    private static String resolvePathURI(String uriToResolve) {
        if (uriToResolve.indexOf('\\') != -1) {
            uriToResolve = uriToResolve.replace('\\', '/');
        }

        boolean needsResolve = uriToResolve.indexOf("//") != -1 ||
                               uriToResolve.indexOf("/./") != -1 ||
                               uriToResolve.indexOf("/../") != -1 ||
                               uriToResolve.startsWith("./") ||
                               uriToResolve.startsWith("../") ||
                               uriToResolve.endsWith("/.") ||
                               uriToResolve.endsWith("/..") ||
                               uriToResolve.equals(".") ||
                               uriToResolve.equals("..");

        if (!needsResolve) {
            return uriToResolve.isEmpty() ? "/" : uriToResolve;
        }

        StringTokenizer uriParser = new StringTokenizer(uriToResolve, "/", false);
        ArrayList<String> uriElements = new ArrayList<String>();

        while (uriParser.hasMoreTokens()) {
            String currentElement = uriParser.nextToken();

            if (currentElement.isEmpty() || currentElement.equals(".")) {
                continue;
            }

            if (currentElement.equals("..")) {
                if (uriElements.isEmpty()) {
                    if ( TraceComponent.isAnyTracingEnabled() && tc.isErrorEnabled() ) {
                        Tr.error(tc,
                            "Non-valid URI [ " + uriToResolve + " ]:" +
                            " The URI contains too many parent directory elements (\"..\").");
                    }
                    throw new IllegalArgumentException("Non-valid URI.");
                }
                uriElements.remove(uriElements.size() - 1);
                continue;
            }

            uriElements.add(currentElement);
        }

        if (uriElements.isEmpty()) {
            return "/";
        }

        StringBuilder resolvedURI = new StringBuilder();
        for (String element : uriElements) {
            resolvedURI.append('/').append(element);
        }
        return resolvedURI.toString();
    }
}
