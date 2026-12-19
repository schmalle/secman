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

    /** The collector run of one (scanner, collectedAt); all pages and replays share it. */
    fun findByCollectorScannerIdAndCollectedAt(collectorScannerId: Long, collectedAt: java.time.Instant): Optional<GithubImportRun>

    /** The newest run of one collector scanner. */
    fun findFirstByCollectorScannerIdOrderByCollectedAtDesc(collectorScannerId: Long): Optional<GithubImportRun>
}
