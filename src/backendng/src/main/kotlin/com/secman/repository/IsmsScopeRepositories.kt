package com.secman.repository

import com.secman.domain.IsmsComplianceObligation
import com.secman.domain.IsmsInterface
import com.secman.domain.IsmsProcess
import com.secman.domain.IsmsScopeEntity
import com.secman.domain.IsmsScopeExclusion
import com.secman.domain.IsmsScopeMeta
import com.secman.domain.IsmsScopeReference
import com.secman.domain.IsmsScopeReviewTrigger
import com.secman.domain.IsmsScopeRevision
import com.secman.domain.IsmsScopeSection
import com.secman.domain.IsmsScopeSectionKey
import com.secman.domain.IsmsScopeSystemCategory
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import java.util.Optional

/*
 * Repositories of the scope document registers. Lists are read through findAll(Pageable) with the
 * row cap of IsmsScopeRegisterService, so no register is ever loaded unbounded (CLAUDE.md A04).
 */

/** Free-text chapters, one row per key. */
@Repository
interface IsmsScopeSectionRepository : JpaRepository<IsmsScopeSection, Long> {
    fun findBySectionKey(sectionKey: IsmsScopeSectionKey): Optional<IsmsScopeSection>
}

/** The single document-metadata row. */
@Repository
interface IsmsScopeMetaRepository : JpaRepository<IsmsScopeMeta, Long>

/** ISMS processes. */
@Repository
interface IsmsProcessRepository : JpaRepository<IsmsProcess, Long>

/** Scope exclusions. */
@Repository
interface IsmsScopeExclusionRepository : JpaRepository<IsmsScopeExclusion, Long>

/** Interfaces and dependencies. */
@Repository
interface IsmsInterfaceRepository : JpaRepository<IsmsInterface, Long>

/** Compliance obligations. */
@Repository
interface IsmsComplianceObligationRepository : JpaRepository<IsmsComplianceObligation, Long>

/** Reference documents. */
@Repository
interface IsmsScopeReferenceRepository : JpaRepository<IsmsScopeReference, Long>

/** System and service categories. */
@Repository
interface IsmsScopeSystemCategoryRepository : JpaRepository<IsmsScopeSystemCategory, Long>

/** Legal entities and locations. */
@Repository
interface IsmsScopeEntityRepository : JpaRepository<IsmsScopeEntity, Long>

/** Review triggers. */
@Repository
interface IsmsScopeReviewTriggerRepository : JpaRepository<IsmsScopeReviewTrigger, Long>

/** Revision history. */
@Repository
interface IsmsScopeRevisionRepository : JpaRepository<IsmsScopeRevision, Long>
