/*******************************************************************************
 * Copyright (c) 2025 IBM Corporation and others.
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
package com.ibm.ws.sip.stack.util;

import java.net.InetAddress;
import java.net.UnknownHostException;

import com.ibm.sip.util.log.Log;
import com.ibm.sip.util.log.LogMgr;
import com.ibm.ws.sip.properties.CoreProperties;
import com.ibm.ws.sip.container.properties.PropertiesStore;

/**
 * Matching of a host and port against the {@code sipProxyAllowList}
 * custom property, shared by the SIP router and the transport layer.
 * <p>
 * Entries are comma separated, either {@code host} (any port) or
 * {@code host:port}. Hosts are compared by name, or by resolved address.
 * An empty allow list matches nothing.
 */
public class ProxyAllowList
{
	/** class logger */
	private static final LogMgr s_logger = Log.get(ProxyAllowList.class);

	/** utility class, not instantiated */
	private ProxyAllowList() {
	}

	/**
	 * @return the entries of the {@code sipProxyAllowList} custom property.
	 *  empty if the property is not set.
	 */
	public static String[] getEntries() {
		String allowListStr = PropertiesStore.getInstance().getProperties()
			.getString(CoreProperties.SIP_PROXY_ALLOW_LIST);
		return (allowListStr != null) ? allowListStr.split(",") : new String[0];
	}

	/**
	 * @return true if the {@code checkViaMaddr} custom property is on (the default).
	 *  When on, a Via {@code maddr} is used as a destination only if it matches
	 *  the allow list.
	 */
	public static boolean isViaMaddrChecked() {
		return PropertiesStore.getInstance().getProperties()
			.getBoolean(CoreProperties.CHECK_VIA_MADDR);
	}

	/**
	 * Checks a Via {@code maddr} against the {@code sipProxyAllowList}.
	 * 
	 * @param maddr the maddr of a Via header
	 * @param port the port of the Via header, or -1 when absent
	 * @param secure true if the Via transport is TLS
	 * @return true if the maddr is in the allow list
	 */
	public static boolean isViaMaddrAllowed(String maddr, int port, boolean secure) {
		return matches(maddr, port, secure, getEntries());
	}

	/**
	 * Returns true if the given host:port matches at least one allow-list entry.
	 *
	 * @param targetHost host to check
	 * @param targetPort port to check, or -1 when absent (defaults to 5060, or 5061 if secure)
	 * @param secure     whether the URI scheme is sips
	 * @param entries    allow-list entries (already split on commas)
	 */
	public static boolean matches(String targetHost, int targetPort, boolean secure, String[] entries) {
		// Resolve the host once, outside the loop.
		InetAddress targetAddr = resolveHost(targetHost);

		for (String entry : entries) {
			entry = entry.trim();
			if (entry.isEmpty()) continue;

			int colonIdx = entry.lastIndexOf(':');
			if (colonIdx > 0) {
				// entry is "host:port"
				String allowHost = entry.substring(0, colonIdx).trim();
				String portStr   = entry.substring(colonIdx + 1).trim();
				try {
					int allowPort = Integer.parseInt(portStr);
					int effectiveTarget = (targetPort == -1) ? (secure ? 5061 : 5060) : targetPort;
					if (hostsMatch(allowHost, targetHost, targetAddr) && allowPort == effectiveTarget) {
						return true;
					}
				} catch (NumberFormatException e) {
					if (s_logger.isTraceDebugEnabled()) {
						s_logger.traceDebug(ProxyAllowList.class.getName(), "matches",
								"Skipping malformed sipProxyAllowList entry: " + entry);
					}
				}
			} else {
				// entry is "host" only - matches any port
				if (hostsMatch(entry, targetHost, targetAddr)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Returns true if allowHost refers to the same network address as
	 * targetHost. Resolves both via DNS; falls back to case-insensitive string
	 * comparison if resolution fails for either side.
	 *
	 * @param allowHost  the host from the allow-list entry
	 * @param targetHost the host to check
	 * @param targetAddr pre-resolved InetAddress for targetHost, or
	 *                   null if resolution previously failed
	 */
	private static boolean hostsMatch(String allowHost, String targetHost, InetAddress targetAddr) {
		if (allowHost.equalsIgnoreCase(targetHost)) {
			return true;
		}
		InetAddress allowAddr = resolveHost(allowHost);
		if (allowAddr != null && targetAddr != null) {
			return allowAddr.equals(targetAddr);
		}
		return false;
	}

	/**
	 * Resolves a hostname or IP-address literal to an InetAddress.
	 * Returns null and logs a trace message if resolution fails.
	 *
	 * @param host hostname or IP address string
	 */
	private static InetAddress resolveHost(String host) {
		try {
			return InetAddress.getByName(host);
		} catch (UnknownHostException e) {
			if (s_logger.isTraceDebugEnabled()) {
				s_logger.traceDebug(ProxyAllowList.class.getName(), "resolveHost",
						"Could not resolve host '" + host + "' - will use string comparison");
			}
			return null;
		}
	}
}
