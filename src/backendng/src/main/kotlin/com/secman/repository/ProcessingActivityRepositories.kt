package com.secman.repository

import com.secman.domain.ProcessingActivity
import com.secman.domain.ProcessingActivityHistory
import com.secman.domain.ProcessingRegisterSettings
import com.secman.domain.ProcessingStatus
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import java.util.Optional

/** Persistence for the records of processing activities. */
@Repository
interface ProcessingActivityRepository : JpaRepository<ProcessingActivity, Long> {
    @Query(
        value = """
        SELECT p FROM ProcessingActivity p
        WHERE (:status IS NULL OR p.status = :status)
          AND (:search IS NULL OR LOWER(p.name) LIKE :search OR LOWER(p.department) LIKE :search OR LOWER(p.purpose) LIKE :search)
        ORDER BY p.name ASC, p.id ASC
        """,
        countQuery = """
        SELECT COUNT(p) FROM ProcessingActivity p
        WHERE (:status IS NULL OR p.status = :status)
          AND (:search IS NULL OR LOWER(p.name) LIKE :search OR LOWER(p.department) LIKE :search OR LOWER(p.purpose) LIKE :search)
        """
    )
    fun search(status: ProcessingStatus?, search: String?, pageable: Pageable): Page<ProcessingActivity>

    @Query("SELECT COUNT(p) FROM ProcessingActivity p WHERE :applicationId MEMBER OF p.applicationIds")
    fun countByApplication(applicationId: Long): Long
}

/** Persistence for the change history of processing activities. */
@Repository
interface ProcessingActivityHistoryRepository : JpaRepository<ProcessingActivityHistory, Long> {
    fun findByActivityIdOrderByIdDesc(activityId: Long, pageable: Pageable): Page<ProcessingActivityHistory>
}

/** Persistence for the single settings row. */
@Repository
interface ProcessingRegisterSettingsRepository : JpaRepository<ProcessingRegisterSettings, Long> {
    fun findFirstOrderById(): Optional<ProcessingRegisterSettings>
}
