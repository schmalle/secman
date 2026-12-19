package com.secman.service

/**
 * Lets the caller of an import observe its progress. The importer calls [heartbeat] after each
 * repository and installation; the coordinator uses it to renew the import lease. Returning false
 * (the lease is lost) makes the importer stop at once.
 */
fun interface GithubImportProgress {
    fun heartbeat(): Boolean

    companion object {
        /** No observer: never stops the import. */
        val NONE = GithubImportProgress { true }
    }
}
