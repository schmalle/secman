package com.secman.util

import java.net.URI
import java.security.MessageDigest

/**
 * Identity of a direct-run URL within one asset: SHA-256 of `scheme://host:port/path` with lower-case
 * scheme and host and an explicit port. [endpointOnly] drops the path and reads `http` on port 80 as
 * `https` on 443. Null for anything that is not an
 * absolute http(s) URL. The SQL in `ScanTargetSql` computes the same value and must stay in step.
 */
fun targetKey(url: String, endpointOnly: Boolean): String? {
    val uri = webUri(url) ?: return null
    var scheme = uri.scheme.lowercase()
    var port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
    // An endpoint check of a plain-http address on the default port contacts TLS on 443.
    if (endpointOnly && scheme == "http" && port == 80) {
        scheme = "https"
        port = 443
    }
    val path = if (endpointOnly) "/" else uri.rawPath.orEmpty().ifEmpty { "/" }
    return MessageDigest.getInstance("SHA-256").digest("$scheme://${uri.host.lowercase()}:$port$path".toByteArray())
        .joinToString("") { "%02x".format(it) }
}

fun urlHost(url: String?): String? = url?.let(::webUri)?.host

/** Scheme, host, port and path of a repository web URL, ignoring host case, a trailing slash and `.git`. */
fun repositoryUrlKey(url: String?): String? {
    val uri = url?.let(::webUri) ?: return null
    val port = if (uri.port == -1) "" else ":${uri.port}"
    val path = uri.rawPath.orEmpty().trimEnd('/').removeSuffix(".git").trimEnd('/')
    return "${uri.scheme.lowercase()}:${uri.host.lowercase()}$port$path"
}

/** The spellings of a repository URL worth looking up; the caller still compares [repositoryUrlKey]. */
fun repositoryUrlVariants(url: String): List<String> {
    val base = url.trimEnd('/').removeSuffix(".git").trimEnd('/')
    return listOf(base, "$base/", "$base.git", url).distinct()
}

private fun webUri(url: String): URI? {
    val uri = try { URI(url) } catch (_: Exception) { return null }
    return uri.takeIf { it.scheme?.lowercase() in setOf("http", "https") && !it.host.isNullOrBlank() }
}
