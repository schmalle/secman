package com.secman.service

import java.net.InetAddress
import java.net.URI

/** Shared HTTPS/host/public-address boundary for configured evidence sources. */
object OutboundUrlPolicy {
    /**
     * [privateHosts] is an opt-in for on-premises endpoints (GitHub Enterprise Server): a host named
     * there (and also in [allowedHosts]) may resolve to loopback or private ranges, but never to
     * link-local (cloud metadata), unspecified or multicast addresses. Empty by default, so existing
     * callers keep the public-address-only rule.
     */
    fun validate(
        uri: URI,
        allowedHosts: Set<String>,
        privateHosts: Set<String> = emptySet(),
        resolve: (String) -> Array<InetAddress> = InetAddress::getAllByName
    ): URI {
        require(uri.isAbsolute && uri.scheme.equals("https", true)) { "Source URL must use https" }
        require(uri.userInfo == null && (uri.port == -1 || uri.port == 443)) { "Source URL has unsafe authority" }
        val host = requireNotNull(uri.host) { "Source URL has no host" }
        require(host.lowercase() in allowedHosts.map { it.lowercase() }.toSet()) { "Source host is not in allowed-hosts" }
        require(uri.fragment == null) { "Source URL has a fragment" }
        val addresses = resolve(host)
        val privateAllowed = host.lowercase() in privateHosts.map { it.lowercase() }.toSet()
        val acceptable: (InetAddress) -> Boolean = if (privateAllowed) ::isReachableOnPrivateNetwork else ::isPublic
        require(addresses.isNotEmpty() && addresses.all(acceptable)) { "Source host resolves to a non-public address" }
        return uri
    }

    /** Addresses acceptable for an explicitly private host: everything except link-local, unspecified and multicast. */
    fun isReachableOnPrivateNetwork(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLinkLocalAddress || address.isMulticastAddress) return false
        val b = address.address.map { it.toInt() and 255 }
        return !(b.size == 4 && (b[0] == 0 || b[0] >= 224))
    }

    fun isPublic(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val b = address.address.map { it.toInt() and 255 }
        if (b.size == 16) {
            if ((b[0] and 254) == 252 || b.take(12) == List(10) { 0 } + listOf(255, 255)) return false
            return true
        }
        return b[0] != 0 && b[0] != 127 && b[0] != 10 && b[0] < 224 &&
            !(b[0] == 100 && b[1] in 64..127) && !(b[0] == 169 && b[1] == 254) &&
            !(b[0] == 172 && b[1] in 16..31) && !(b[0] == 192 && b[1] == 168) &&
            !(b[0] == 198 && b[1] in 18..19)
    }
}
