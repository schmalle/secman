package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.config.IsmsAiConfig
import com.secman.config.OpenRouterConfig
import com.secman.domain.IsmsAiJob
import com.secman.domain.IsmsAiJobKind
import com.secman.domain.IsmsAiJobStatus
import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsDocumentAiReview
import com.secman.domain.IsmsDocumentType
import com.secman.dto.IsmsAiGenerateAllRequest
import com.secman.dto.IsmsAiGenerationRequest
import com.secman.dto.IsmsAiReviewRequest
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsAiJobRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Optional
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

/** Job state machine, exclusivity and startup recovery. */
class IsmsAiJobServiceTest {
    /** Runs a task at once, or holds it until [runPending] so a job can be observed while QUEUED. */
    private class TestExecutor(private val deferred: Boolean) : AbstractExecutorService() {
        private val pending = mutableListOf<Runnable>()
        override fun execute(command: Runnable) { if (deferred) pending += command else command.run() }
        fun runPending() { pending.toList().also { pending.clear() }.forEach { it.run() } }
        override fun shutdown() = Unit
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private val store = linkedMapOf<Long, IsmsAiJob>()
    private val jobs = mockk<IsmsAiJobRepository>()
    private val generation = mockk<IsmsAiGenerationService>()
    private val review = mockk<IsmsAiReviewService>()
    private val availability = IsmsAiAvailability(IsmsAiConfig(enabled = true), OpenRouterConfig(apiKey = "key"))
    private var nextId = 1L

    @BeforeEach
    fun setUp() {
        every { jobs.save(any()) } answers { firstArg<IsmsAiJob>().also { it.id = nextId++; store[it.id!!] = it } }
        every { jobs.findById(any()) } answers { Optional.ofNullable(store[firstArg()]) }
        every { jobs.update(any()) } answers { firstArg() }
        every { jobs.existsByKindAndStatusIn(any(), any()) } answers {
            store.values.any { it.kind == firstArg<IsmsAiJobKind>() && it.status in secondArg<Collection<IsmsAiJobStatus>>() }
        }
    }

    private fun service(executor: TestExecutor) =
        IsmsAiJobService(jobs, availability, generation, review, ObjectMapper(), executor)

    private val plan = IsmsAiReviewPlan(1, 5, "1.0", "D-1", "Doc", "POLICY", null, "d.txt", null)

    @Test
    fun `a review job runs QUEUED to RUNNING to SUCCEEDED`() {
        every { review.prepare(1, 5, "focus") } returns plan
        every { review.run(plan, "alice") } returns IsmsDocumentAiReview(id = 42)
        val executor = TestExecutor(deferred = true)
        val svc = service(executor)

        val queued = svc.submitReview(1, 5, IsmsAiReviewRequest("focus"), "alice")
        assertThat(queued.status).isEqualTo(IsmsAiJobStatus.QUEUED)
        assertThat(queued.kind).isEqualTo(IsmsAiJobKind.REVIEW)
        assertThat(queued.requestedBy).isEqualTo("alice")

        executor.runPending()
        val done = svc.get(queued.id)
        assertThat(done.status).isEqualTo(IsmsAiJobStatus.SUCCEEDED)
        assertThat(done.resultReviewId).isEqualTo(42)
        assertThat(done.startedAt).isNotNull()
        assertThat(done.finishedAt).isNotNull()
        assertThat(done.error).isNull()
    }

    @Test
    fun `a failing job reports a generic error and never the internal detail`() {
        every { review.prepare(any(), any(), any()) } returns plan
        every { review.run(any(), any()) } throws IllegalStateException("jdbc:mariadb://secret-host password=hunter2")
        val failed = service(TestExecutor(false)).submitReview(1, 5, null, "alice")
        assertThat(failed.status).isEqualTo(IsmsAiJobStatus.FAILED)
        assertThat(failed.error).isEqualTo(IsmsAiJobService.GENERIC_ERROR)
    }

    @Test
    fun `an upstream failure keeps its secman-written message`() {
        every { review.prepare(any(), any(), any()) } returns plan
        every { review.run(any(), any()) } throws IsmsAiUpstreamException("The AI service answered with status 503")
        val failed = service(TestExecutor(false)).submitReview(1, 5, null, "alice")
        assertThat(failed.status).isEqualTo(IsmsAiJobStatus.FAILED)
        assertThat(failed.error).isEqualTo("The AI service answered with status 503")
    }

    @Test
    fun `a refused request creates no job`() {
        every { review.prepare(any(), any(), any()) } throws IsmsValidationException("AI assistance is disabled")
        assertThatThrownBy { service(TestExecutor(false)).submitReview(1, 5, null, "alice") }.isInstanceOf(IsmsValidationException::class.java)
        assertThat(store).isEmpty()
    }

    @Test
    fun `a second generate-all is a conflict while one is queued or running`() {
        every { generation.pendingEntries() } returns emptyList()
        val executor = TestExecutor(deferred = true)
        val svc = service(executor)
        val first = svc.submitGenerateAll(IsmsAiGenerateAllRequest("guide"), "alice")
        assertThat(first.kind).isEqualTo(IsmsAiJobKind.GENERATE_ALL)
        assertThatThrownBy { svc.submitGenerateAll(null, "bob") }.isInstanceOf(IsmsAiConflictException::class.java)

        executor.runPending()
        assertThat(svc.get(first.id).status).isEqualTo(IsmsAiJobStatus.SUCCEEDED)
        assertThat(svc.submitGenerateAll(null, "bob").id).isNotEqualTo(first.id)
    }

    @Test
    fun `generate-all records per-item progress and one failure does not stop the rest`() {
        val entries = IsmsAiCatalogue().entries.take(3)
        every { generation.pendingEntries() } returns entries
        every { generation.catalogueTarget(any(), "alice") } answers {
            val entry = firstArg<IsmsAiCatalogueEntry>()
            IsmsAiTarget(entry.code.length.toLong(), entry.docCode, entry.title, entry.docType, IsmsClassification.INTERNAL, "alice", entry)
        }
        every { generation.generate(any(), "g", "alice") } answers {
            val target = firstArg<IsmsAiTarget>()
            if (target.docCode == entries[1].docCode) throw IsmsAiOutputException("The AI service returned an empty answer")
            IsmsAiGenerated(target.documentId, 100 + target.documentId)
        }
        val job = service(TestExecutor(false)).submitGenerateAll(IsmsAiGenerateAllRequest("g"), "alice")

        assertThat(job.status).isEqualTo(IsmsAiJobStatus.SUCCEEDED)
        assertThat(job.progressTotal).isEqualTo(3)
        assertThat(job.progressDone).isEqualTo(3)
        assertThat(job.error).isEqualTo("1 of 3 documents failed")
        assertThat(job.items.map { it.succeeded }).containsExactly(true, false, true)
        assertThat(job.items[1].error).isEqualTo("The AI service returned an empty answer")
    }

    @Test
    fun `a single generation stores the new version on the job`() {
        val request = IsmsAiGenerationRequest(title = "Clean desk", docType = IsmsDocumentType.POLICY, guidance = "short")
        val target = IsmsAiTarget(8, "AI-1", "Clean desk", IsmsDocumentType.POLICY, IsmsClassification.INTERNAL, "alice", null)
        every { generation.resolveTarget(request, "alice") } returns target
        every { generation.generate(target, "short", "alice") } returns IsmsAiGenerated(8, 77)
        val job = service(TestExecutor(false)).submitGenerate(request, "alice")
        assertThat(job.status).isEqualTo(IsmsAiJobStatus.SUCCEEDED)
        assertThat(job.documentId).isEqualTo(8)
        assertThat(job.resultVersionId).isEqualTo(77)
    }

    @Test
    fun `jobs left active by a restart are marked FAILED at startup`() {
        every { jobs.failInterrupted(any(), any(), any(), any()) } returns 2
        service(TestExecutor(false)).onStartup(io.micronaut.context.event.StartupEvent(mockk(relaxed = true)))
        verify {
            jobs.failInterrupted(
                IsmsAiJobStatus.FAILED, "Interrupted by a restart", any(),
                match { it.toSet() == setOf(IsmsAiJobStatus.QUEUED, IsmsAiJobStatus.RUNNING) }
            )
        }
    }
}
