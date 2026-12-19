package com.secman.service

import com.secman.domain.GithubImportRun
import io.micronaut.context.annotation.Secondary
import jakarta.inject.Singleton

/**
 * Called once after an import run ended SUCCESS or PARTIAL, outside any transaction. The owner
 * discovery of a later phase plugs in here by providing its own bean; failures of a hook are logged
 * and never change the run's status.
 */
interface GithubPostImportHook {
    /** [run] is the finished run row; the hook may read it but must not change its status. */
    fun afterImport(run: GithubImportRun)
}

/** Default: nothing to do yet. */
@Singleton
@Secondary
class NoopGithubPostImportHook : GithubPostImportHook {
    override fun afterImport(run: GithubImportRun) = Unit
}
