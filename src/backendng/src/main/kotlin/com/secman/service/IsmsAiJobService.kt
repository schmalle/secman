package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.IsmsAiJob
import com.secman.domain.IsmsAiJobKind
import com.secman.domain.IsmsAiJobStatus
import com.secman.dto.IsmsAiGenerateAllRequest
import com.secman.dto.IsmsAiGenerationRequest
import com.secman.dto.IsmsAiJobDto
import com.secman.dto.IsmsAiJobItemDto
import com.secman.dto.IsmsAiReviewRequest
import com.secman.dto.IsmsPage
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsAiJobRepository
import io.micronaut.context.event.StartupEvent
import io.micronaut.runtime.event.annotation.EventListener
import jakarta.inject.Named
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore

/** What a finished job body reports back to the job runner. */
data class IsmsAiOutcome(
    val resultVersionId: Long? = null,
    val resultReviewId: Long? = null,
    val failed: Boolean = false,
    val error: String? = null
)

/**
 * Persists AI jobs and runs them on the `ai` executor, at most [MAX_CONCURRENT] at once. A job
 * row is committed before it is submitted, and no database transaction is held while the model
 * is called. The client only ever sees a generic [IsmsAiJob.error]; the detail stays in the log.
 */
@Singleton
open class IsmsAiJobService(
    private val jobs: IsmsAiJobRepository,
    private val availability: IsmsAiAvailability,
    private val generation: IsmsAiGenerationService,
    private val review: IsmsAiReviewService,
    private val mapper: ObjectMapper,
    @Named("ai") private val executor: ExecutorService
) {
    private val log = LoggerFactory.getLogger(IsmsAiJobService::class.java)
    private val slots = Semaphore(MAX_CONCURRENT)
    private val exclusiveLock = Any()

    companion object {
        const val MAX_CONCURRENT = 2
        const val INTERRUPTED = "Interrupted by a restart"
        const val GENERIC_ERROR = "The AI job failed"
        private val ACTIVE = listOf(IsmsAiJobStatus.QUEUED, IsmsAiJobStatus.RUNNING)
    }

    /** A job still QUEUED or RUNNING after a restart can never finish, so it is closed as FAILED. */
    @EventListener
    open fun onStartup(event: StartupEvent) {
        try {
            val closed = jobs.failInterrupted(IsmsAiJobStatus.FAILED, INTERRUPTED, Instant.now(), ACTIVE)
            if (closed > 0) log.warn("Marked {} interrupted ISMS AI jobs as FAILED", closed)
        } catch (e: Exception) {
            log.warn("Could not close interrupted ISMS AI jobs: {}", e.javaClass.simpleName)
        }
    }

    // ---- Submit ----------------------------------------------------------------------------

    /** Resolves or creates the DRAFT target and queues a GENERATE job for it. */
    open fun submitGenerate(request: IsmsAiGenerationRequest, actor: String): IsmsAiJobDto {
        val target = generation.resolveTarget(request, actor)
        val job = create(IsmsAiJobKind.GENERATE, actor, target.documentId, null, target.catalogue?.code)
        return submit(job) {
            val result = generation.generate(target, request.guidance, actor)
            IsmsAiOutcome(resultVersionId = result.versionId)
        }
    }

    /** 409 while another GENERATE_ALL is queued or running. */
    open fun submitGenerateAll(request: IsmsAiGenerateAllRequest?, actor: String): IsmsAiJobDto {
        availability.requireUsable()
        val guidance = IsmsInput.optional(request?.guidance, "Guidance", IsmsAiGenerationService.MAX_GUIDANCE)
        val job = synchronized(exclusiveLock) {
            if (jobs.existsByKindAndStatusIn(IsmsAiJobKind.GENERATE_ALL, ACTIVE)) {
                throw IsmsAiConflictException("A generate-all job is already queued or running")
            }
            create(IsmsAiJobKind.GENERATE_ALL, actor, null, null, null)
        }
        return submit(job) { jobId -> generateAll(jobId, guidance, actor) }
    }

    /** Validates the review request (feature, ids, classification, size) and queues a REVIEW job. */
    open fun submitReview(documentId: Long, versionId: Long, request: IsmsAiReviewRequest?, actor: String): IsmsAiJobDto {
        val plan = review.prepare(documentId, versionId, request?.focus)
        val job = create(IsmsAiJobKind.REVIEW, actor, documentId, versionId, null)
        return submit(job) {
            val stored = review.run(plan, actor)
            IsmsAiOutcome(resultReviewId = stored.id)
        }
    }

    // ---- Read ------------------------------------------------------------------------------

    open fun list(page: Int?, size: Int?): IsmsPage<IsmsAiJobDto> =
        IsmsPage.of(jobs.findNewestFirst(IsmsInput.pageable(page, size)), ::toDto)

    open fun get(id: Long): IsmsAiJobDto = toDto(jobs.findById(id).orElseThrow { IsmsNotFoundException("AI job") })

    // ---- Run -------------------------------------------------------------------------------

    private fun create(kind: IsmsAiJobKind, actor: String, documentId: Long?, versionId: Long?, code: String?): IsmsAiJob =
        jobs.save(
            IsmsAiJob(
                kind = kind, status = IsmsAiJobStatus.QUEUED, documentId = documentId, versionId = versionId,
                catalogueCode = code, model = availability.model, requestedBy = actor
            )
        )

    /** The row is already committed here, so the worker can never run ahead of its own job. */
    private fun submit(job: IsmsAiJob, body: (Long) -> IsmsAiOutcome): IsmsAiJobDto {
        val id = job.id!!
        try {
            executor.execute { run(id, body) }
        } catch (e: RejectedExecutionException) {
            log.error("ISMS AI job {} was rejected by the executor", id)
            finish(id, IsmsAiOutcome(failed = true, error = "The job could not be queued"))
        }
        return get(id)
    }

    private fun run(id: Long, body: (Long) -> IsmsAiOutcome) {
        try {
            slots.acquire()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            finish(id, IsmsAiOutcome(failed = true, error = INTERRUPTED))
            return
        }
        try {
            if (!markRunning(id)) return
            val outcome = try {
                body(id)
            } catch (e: Exception) {
                logFailure(id, e)
                IsmsAiOutcome(failed = true, error = safeMessage(e))
            }
            finish(id, outcome)
        } finally {
            slots.release()
        }
    }

    private fun generateAll(jobId: Long, guidance: String?, actor: String): IsmsAiOutcome {
        val entries = generation.pendingEntries()
        update(jobId) { it.progressTotal = entries.size }
        val items = mutableListOf<IsmsAiJobItemDto>()
        for (entry in entries) {
            items += try {
                val target = generation.catalogueTarget(entry, actor)
                val generated = generation.generate(target, guidance, actor)
                IsmsAiJobItemDto(entry.code, true, generated.documentId, generated.versionId)
            } catch (e: Exception) {
                logFailure(jobId, e)
                IsmsAiJobItemDto(entry.code, false, error = safeMessage(e))
            }
            update(jobId) { job ->
                job.progressDone = items.size
                job.progressJson = mapper.writeValueAsString(items.map(::itemMap))
            }
        }
        val failed = items.count { !it.succeeded }
        return when {
            failed == 0 -> IsmsAiOutcome()
            failed == items.size -> IsmsAiOutcome(failed = true, error = "All $failed documents failed")
            else -> IsmsAiOutcome(error = "$failed of ${items.size} documents failed")
        }
    }

    private fun markRunning(id: Long): Boolean {
        var started = false
        update(id) {
            if (it.status == IsmsAiJobStatus.QUEUED) {
                it.status = IsmsAiJobStatus.RUNNING
                it.startedAt = Instant.now()
                started = true
            }
        }
        return started
    }

    private fun finish(id: Long, outcome: IsmsAiOutcome) {
        update(id) {
            it.status = if (outcome.failed) IsmsAiJobStatus.FAILED else IsmsAiJobStatus.SUCCEEDED
            it.resultVersionId = outcome.resultVersionId
            it.resultReviewId = outcome.resultReviewId
            it.error = outcome.error?.take(500)
            it.finishedAt = Instant.now()
        }
        log.info("ISMS AI job {} finished status={}", id, if (outcome.failed) IsmsAiJobStatus.FAILED else IsmsAiJobStatus.SUCCEEDED)
    }

    private fun update(id: Long, change: (IsmsAiJob) -> Unit) {
        val job = jobs.findById(id).orElse(null) ?: return
        change(job)
        jobs.update(job)
    }

    private fun logFailure(id: Long, e: Exception) {
        // The exception is logged for the operator; messages never carry document text or upstream bodies.
        log.warn("ISMS AI job {} failed: {} {}", id, e.javaClass.simpleName, IsmsInput.forLog(e.message))
    }

    private fun safeMessage(e: Exception): String = when (e) {
        is IsmsValidationException, is IsmsAiUpstreamException, is IsmsAiOutputException -> e.message ?: GENERIC_ERROR
        else -> GENERIC_ERROR
    }

    private fun itemMap(i: IsmsAiJobItemDto) = linkedMapOf(
        "catalogueCode" to i.catalogueCode, "succeeded" to i.succeeded, "documentId" to i.documentId,
        "versionId" to i.versionId, "error" to i.error
    )

    open fun toDto(j: IsmsAiJob) = IsmsAiJobDto(
        id = j.id!!, kind = j.kind, status = j.status, documentId = j.documentId, versionId = j.versionId,
        catalogueCode = j.catalogueCode, model = j.model, requestedBy = j.requestedBy,
        progressTotal = j.progressTotal, progressDone = j.progressDone,
        resultVersionId = j.resultVersionId, resultReviewId = j.resultReviewId, error = j.error,
        createdAt = j.createdAt, startedAt = j.startedAt, finishedAt = j.finishedAt,
        items = readItems(j.progressJson)
    )

    private fun readItems(json: String?): List<IsmsAiJobItemDto> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            mapper.readTree(json).map {
                IsmsAiJobItemDto(
                    catalogueCode = it.get("catalogueCode").asText(), succeeded = it.get("succeeded").asBoolean(),
                    documentId = it.get("documentId")?.takeIf { n -> !n.isNull }?.asLong(),
                    versionId = it.get("versionId")?.takeIf { n -> !n.isNull }?.asLong(),
                    error = it.get("error")?.takeIf { n -> !n.isNull }?.asText()
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
