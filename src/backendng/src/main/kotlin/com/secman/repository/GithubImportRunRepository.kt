package com.secman.repository

import com.secman.domain.GithubImportRun
import com.secman.domain.GithubImportStatus
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import java.util.Optional

/** Import run history; reads are always paged. */
@Repository
interface GithubImportRunRepository : JpaRepository<GithubImportRun, Long> {

    /** Newest first; the pageable carries the (bounded) page size. */
    fun findAllOrderByStartedAtDesc(pageable: Pageable): Page<GithubImportRun>


    fun findByStatus(status: GithubImportStatus): List<GithubImportRun>
}
