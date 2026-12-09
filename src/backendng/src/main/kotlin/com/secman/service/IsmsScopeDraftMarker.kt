package com.secman.service

import com.secman.domain.IsmsScope
import com.secman.domain.IsmsScopeStatus
import com.secman.repository.IsmsScopeRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.time.Instant

/**
 * The one place that records an edit of the scope document. Any edit drops the earlier approval,
 * because what was approved is no longer what is stored, and names the editor, who counts as the
 * document's submitter for segregation of duties. Kept apart from the services that call it so
 * the scope record, the registers and the assembler can depend on it without a cycle.
 */
@Singleton
open class IsmsScopeDraftMarker(private val scopeRepository: IsmsScopeRepository) {

    /** Applies [change] to the scope row (created when missing), resets it to DRAFT and stamps [actor]. */
    @Transactional
    open fun edit(actor: String, change: (IsmsScope) -> Unit = {}): IsmsScope {
        val scope = scopeRepository.findAllOrdered().firstOrNull() ?: IsmsScope()
        change(scope)
        scope.status = IsmsScopeStatus.DRAFT
        scope.approvedBy = null
        scope.approvedAt = null
        scope.updatedBy = actor
        scope.updatedAt = Instant.now()
        return if (scope.id == null) scopeRepository.save(scope) else scopeRepository.update(scope)
    }
}
