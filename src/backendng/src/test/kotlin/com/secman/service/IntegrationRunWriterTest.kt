package com.secman.service

import io.mockk.mockk
import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.*
import com.secman.dto.*
import com.secman.repository.IntegrationRepository
import com.secman.repository.UserRepository
import com.secman.testutil.TestDataFactory
import io.micronaut.context.event.ApplicationEventPublisher
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import io.mockk.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Optional

class IntegrationRunWriterTest {
    private val repository = mockk<IntegrationRepository>()
    private val filters = mockk<AssetFilterService>()
    private val users = mockk<UserRepository>()
    private val exceptions = mockk<ExceptionMaterializationService>()
    private val access = IntegrationAccessService(filters, users)
    private val events = mockk<ApplicationEventPublisher<PqcReadinessDegradedEvent>>(relaxed = true)
    private val register = mockk<com.secman.repository.AwsPublicIpRepository>(relaxed = true)
    private val writer = IntegrationRunWriter(repository, access, exceptions, events, register)
    private val validator = IntegrationRunValidator(ObjectMapper().findAndRegisterModules())
    private val time = Instant.parse("2026-09-06T10:00:00Z")
    private val user = TestDataFactory.createAdminUser().also { it.id = 10 }
    private val auth = Authentication.build(user.username, listOf("ADMIN"))
    private val scanner = IntegrationScanner(id = 1, name = "scanner", source = "VISUAL", serviceUserId = 10)
    private val subject = IntegrationSubject(id = 2, scannerId = 1, assetId = 3)
    private val asset = TestDataFactory.createAsset().also { it.id = 3 }
    private val findings = mutableMapOf<String, IntegrationFinding>()
    private val runs = mutableMapOf<String, IntegrationRun>()
    private val projections = mutableMapOf<Long, Vulnerability>()
    private val attachments = mutableListOf<IntegrationAttachment>()
    private val components = mutableMapOf<String, WebComponent>()
    private var exposure: WebExposure? = null
    private var nextId = 100L

    @BeforeEach
    fun setUp() {
        every { repository.invalidateCurrentInventoryCaches() } returns Unit
        every { repository.deleteScreenshotsBeyond(2, 3) } just Runs
        every { repository.openPqcPeriod(any(), any(), any()) } returns null
        every { repository.scannerForSubmission(1) } returns scanner
        every { repository.lock(IntegrationSubject::class.java, 2) } returns subject
        every { repository.lock(Asset::class.java, 3) } returns asset
        every { filters.canAccessAsset(3, auth) } returns true
        every { users.findByUsername(user.username) } returns Optional.of(user)
        every { repository.replay(1, 2, any()) } answers { runs[thirdArg()] }
        every { repository.finding(2, any()) } answers { findings[secondArg()] }
        every { repository.webExposure(2) } answers { exposure }
        every { repository.webComponent(2, any()) } answers { components[secondArg()] }
        every { repository.find(Vulnerability::class.java, any()) } answers { projections[secondArg()] }
        every { repository.openFindingPage(2, any()) } answers {
            findings.values.filter { it.state == "OPEN" && it.id!! > secondArg<Long>() }.sortedBy { it.id }.take(500)
        }
        every { repository.openWebComponentPage(2, any()) } answers {
            components.values.filter { it.state == "OPEN" && it.id!! > secondArg<Long>() }
                .sortedBy { it.id }.take(500)
        }
        every { repository.persist(any()) } answers {
            when (val entity = firstArg<Any>()) {
                is IntegrationFinding -> { entity.id = nextId++; findings[entity.externalId] = entity }
                is IntegrationRun -> { entity.id = nextId++; runs[entity.runKey] = entity }
                is Vulnerability -> { entity.id = nextId++; projections[entity.id!!] = entity }
                is IntegrationAttachment -> { entity.id = nextId++; attachments += entity }
                is WebExposure -> { entity.id = nextId++; exposure = entity }
                is WebComponent -> { entity.id = nextId++; components[entity.componentKey] = entity }
            }
        }
        every { repository.remove(any()) } answers { projections.remove(firstArg<Vulnerability>().id); Unit }
        every { repository.flush() } just Runs
        every { exceptions.recomputeForAsset(3) } returns 0
        every { repository.legacyCandidates(3, any()) } returns emptyList()
        every { repository.projectionClaimed(any()) } returns false
        every { repository.legacyIdentityClaimed(3, any()) } returns false
    }

    private fun run(offset: Long, status: String = "SUCCESS", complete: Boolean = true, present: List<IntegrationFindingInput> = emptyList()) =
        IntegrationRunRequest(1, 2, "key-$offset", status, complete, time.plusSeconds(offset), time.plusSeconds(offset), findings = present)
    private fun finding() = IntegrationFindingInput("stable", severity = "HIGH", title = "Title", evidence = "Original",
        attachments = listOf(IntegrationAttachmentInput("evidence.txt", "text/plain", "ZXZpZGVuY2U=")))
    private fun submit(request: IntegrationRunRequest) = writer.apply(validator.validate(request, time.plusSeconds(1000)), auth)

    @Test
    fun `source snapshots cannot resolve by absence even when client claims complete coverage`() {
        scanner.source = "SOURCE_CODE"
        assertThatThrownBy { submit(run(1, present = listOf(finding()))) }
            .isInstanceOf(HttpStatusException::class.java)
        assertThat(runs).isEmpty()
        submit(run(2, complete = false, present = listOf(finding())))
        submit(run(3, complete = false))
        assertThat(findings.getValue("stable").state).isEqualTo("OPEN")
    }

    @Test
    fun `same key is replayed without mutation but changed content conflicts`() {
        val request = run(1, present = listOf(finding()))
        val first = submit(request)
        val replay = submit(request)
        assertThat(replay.id).isEqualTo(first.id)
        assertThat(replay.replayed).isTrue()
        assertThat(runs).hasSize(1)
        assertThat(attachments).hasSize(1)
        assertThatThrownBy { submit(request.copy(completeCoverage = false)) }.isInstanceOf(HttpStatusException::class.java)
    }

    @Test
    fun `partial failed skipped incomplete and older scans preserve missing findings`() {
        submit(run(1, present = listOf(finding())))
        submit(run(2, "PARTIAL"))
        submit(run(3, "FAILED"))
        submit(run(4, "SKIPPED"))
        submit(run(5, complete = false))
        assertThat(findings.getValue("stable").state).isEqualTo("OPEN")
        assertThat(projections).hasSize(1)
        assertThatThrownBy { submit(run(0)) }.isInstanceOf(HttpStatusException::class.java)
        assertThat(subject.lastScanAt).isEqualTo(time.plusSeconds(5))
        assertThat(findings.getValue("stable").state).isEqualTo("OPEN")
    }

    @Test
    fun `complete zero resolves projection retains evidence and reopen preserves identity and SLA`() {
        submit(run(1, present = listOf(finding())))
        val initial = projections.values.single()
        val key = initial.vulnerabilityId
        val firstSeen = initial.firstSeenAt
        assertThat(submit(run(2)).resolved).isEqualTo(1)
        assertThat(projections).isEmpty()
        assertThat(findings.getValue("stable").evidence).isEqualTo("Original")
        assertThat(attachments).hasSize(1)
        submit(run(3, present = listOf(finding().copy(severity = "INFO", title = "Changed title"))))
        val reopened = projections.values.single()
        assertThat(reopened.id).isNotEqualTo(initial.id)
        assertThat(reopened.vulnerabilityId).isEqualTo(key)
        assertThat(reopened.firstSeenAt).isEqualTo(firstSeen)
        assertThat(reopened.cvssSeverity).isEqualTo("Informational")
        assertThat(findings.getValue("stable").resolvedAt).isNull()
    }

    @Test
    fun `web security findings project to the generic Webserver product`() {
        scanner.source = "WEB_SECURITY"

        submit(run(1, present = listOf(finding())))

        assertThat(projections.values.single().vulnerableProductVersions).isEqualTo("Webserver")
        assertThat(findings.getValue("stable").projectionProduct).isEqualTo("Webserver")
    }

    @Test
    fun `web inventory observes resolves and reopens components independently from findings`() {
        scanner.source = "WEB_SECURITY"
        val component = WebComponentInput(
            "javascript_library:abc", "JAVASCRIPT_LIBRARY", "jQuery", "3.7.1",
            0.95, "RESOURCE_URL", "Matched jQuery resource URL",
            "https://cdn.example.test/jquery-3.7.1.min.js"
        )
        val inventory = WebInventoryInput(
            true,
            WebExposureInput(
                "https://example.test/", "https://example.test/", "REACHABLE",
                200, 0, "secman-web-check"
            ),
            listOf(component)
        )

        submit(run(1).copy(inventory = inventory))
        val firstSeen = components.getValue(component.componentKey).firstSeenAt
        submit(run(2, status = "PARTIAL").copy(inventory = inventory.copy(components = emptyList())))
        assertThat(components.getValue(component.componentKey).state).isEqualTo("OPEN")
        submit(run(3).copy(inventory = inventory.copy(components = emptyList())))
        assertThat(components.getValue(component.componentKey).state).isEqualTo("RESOLVED")
        submit(run(4).copy(inventory = inventory.copy(components = listOf(component))))

        assertThat(components.getValue(component.componentKey).state).isEqualTo("OPEN")
        assertThat(components.getValue(component.componentKey).firstSeenAt).isEqualTo(firstSeen)
        assertThat(exposure?.reachability).isEqualTo("REACHABLE")
    }

    @Test
    fun `non web scanners cannot submit component inventory`() {
        val inventory = WebInventoryInput(components = emptyList())

        assertThatThrownBy { submit(run(1).copy(inventory = inventory)) }
            .isInstanceOf(HttpStatusException::class.java)
        assertThat(runs).isEmpty()
    }

    @Test
    fun `non web security findings retain their external identity as product`() {
        submit(run(1, present = listOf(finding())))

        assertThat(projections.values.single().vulnerableProductVersions).isEqualTo("stable")
        assertThat(findings.getValue("stable").projectionProduct).isEqualTo("stable")
    }

    @Test
    fun `legacy adoption preserves exception identity product and earliest first seen`() {
        val oldTime = LocalDateTime.ofInstant(time.minusSeconds(5000), ZoneOffset.UTC)
        val legacy = Vulnerability(id = 44, asset = asset, vulnerabilityId = "LEGACY-1", source = "CLI_MANUAL",
            scanTimestamp = oldTime, firstSeenAt = oldTime, vulnerableProductVersions = "Original product")
        projections[44] = legacy
        every { repository.legacyCandidates(3, listOf("LEGACY-1")) } returns listOf(legacy)
        submit(run(1, present = listOf(finding().copy(legacyIds = listOf("LEGACY-1")))))
        assertThat(projections).hasSize(1)
        assertThat(legacy.vulnerabilityId).isEqualTo("LEGACY-1")
        assertThat(legacy.vulnerableProductVersions).isEqualTo("Original product")
        submit(run(2))
        submit(run(3, present = listOf(finding())))
        assertThat(projections.values.single().vulnerabilityId).isEqualTo("LEGACY-1")
        assertThat(projections.values.single().firstSeenAt).isEqualTo(oldTime)
    }

    @Test
    fun `legacy identities already claimed by resolved findings cannot be adopted twice`() {
        every { repository.legacyIdentityClaimed(3, listOf("LEGACY-1")) } returns true
        assertThatThrownBy { submit(run(1, present = listOf(finding().copy(legacyIds = listOf("LEGACY-1"))))) }
            .isInstanceOf(HttpStatusException::class.java)
        assertThat(projections).isEmpty()
    }

    @Test
    fun `cross scanner assignment disabled scanner and out of scope assets are denied before writes`() {
        scanner.serviceUserId = 99
        assertThatThrownBy { submit(run(1)) }.isInstanceOf(HttpStatusException::class.java)
        scanner.serviceUserId = 10; scanner.enabled = false
        assertThatThrownBy { submit(run(1)) }.isInstanceOf(HttpStatusException::class.java)
        scanner.enabled = true; subject.scannerId = 99
        assertThatThrownBy { submit(run(1)) }.isInstanceOf(HttpStatusException::class.java)
        subject.scannerId = 1
        every { filters.canAccessAsset(3, auth) } returns false
        assertThatThrownBy { submit(run(1)) }.isInstanceOf(HttpStatusException::class.java)
        verify(exactly = 0) { repository.persist(any()) }
    }

    @Test
    fun `chat event fires only when a known good endpoint turns bad, not on first scan or replay`() {
        var stored: PqcObservation? = null
        val web = IntegrationScanner(id = 1, name = "web", source = "WEB_SECURITY", serviceUserId = 10)
        every { repository.scannerForSubmission(1) } returns web
        every { repository.pqcObservation(3, "a.example.test", 443) } answers { stored }
        every { repository.persist(any<PqcObservation>()) } answers { stored = firstArg<PqcObservation>().also { it.id = 1 } }
        fun run(key: String, minute: Long, status: String) = validator.validate(IntegrationRunRequest(1, 2, key, "SUCCESS", false,
            time, time.plusSeconds(minute * 60), pqc = PqcObservationInput("https://a.example.test:443/", status)),
            time.plusSeconds(3600))

        writer.apply(run("first", 1, "CLASSICAL_ONLY"), auth)
        writer.apply(run("fixed", 2, "PQ_PREFERRED"), auth)
        verify(exactly = 0) { events.publishEvent(any()) }

        val worse = run("worse", 3, "NO_TLS13")
        writer.apply(worse, auth)
        writer.apply(worse, auth)
        verify(exactly = 1) { events.publishEvent(PqcReadinessDegradedEvent(3)) }
        assertThat(stored!!.statusChangedAt).isEqualTo(time.plusSeconds(180))
    }
}

