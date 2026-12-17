package com.secman.integration

import com.secman.crowdstrike.dto.CrowdStrikeDeviceRecord
import com.secman.crowdstrike.dto.CrowdStrikeDeviceSelection
import com.secman.crowdstrike.dto.CrowdStrikeFindingCoverage
import com.secman.domain.Vulnerability
import com.secman.dto.CrowdStrikeVulnerabilityBatchDto
import com.secman.dto.VulnerabilityDto
import com.secman.repository.AssetRepository
import com.secman.repository.CrowdStrikeAssetIdentityRepository
import com.secman.repository.CrowdStrikeSnapshotRepository
import com.secman.repository.VulnerabilityRepository
import com.secman.service.CrowdStrikeIdentityConflict
import com.secman.service.CrowdStrikeVulnerabilityImportService
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.AfterEach
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID

@MicronautTest(environments = ["test"], transactional = false)
class CrowdStrikeInstanceTransitionIntegrationTest {
    @Inject lateinit var importer: CrowdStrikeVulnerabilityImportService
    @Inject lateinit var identities: CrowdStrikeAssetIdentityRepository
    @Inject lateinit var assets: AssetRepository
    @Inject lateinit var findings: VulnerabilityRepository
    @Inject lateinit var snapshots: CrowdStrikeSnapshotRepository
    @Inject lateinit var workgroups: com.secman.repository.WorkgroupRepository
    @Inject lateinit var em: EntityManager
    @Inject lateinit var transactions: io.micronaut.transaction.TransactionOperations<java.sql.Connection>
    @Inject lateinit var jpaTransactions: io.micronaut.transaction.TransactionOperations<org.hibernate.Session>
    @Inject lateinit var deletion: com.secman.service.AssetCascadeDeleteService
    private val deviceAids = mutableListOf<String>()
    private val groupIds = mutableListOf<Long>()

    @AfterEach
    fun removeOwnedFixtures() {
        jpaTransactions.executeWrite {
            val bindings = identities.findByCrowdStrikeAidIn(deviceAids)
            val ids = bindings.mapNotNull { it.asset.id }.distinct()
            // Hibernate's test schema does not reproduce the migration's ON DELETE CASCADE.
            // Delete owned findings before removing bindings used by the visibility filter.
            ids.forEach { id ->
                em.createNativeQuery("DELETE FROM vulnerability WHERE asset_id = :id")
                    .setParameter("id", id).executeUpdate()
            }
            identities.deleteAll(bindings)
            em.flush()
            ids.forEach { deletion.deleteAsset(it, "test-admin") }
        }
        groupIds.forEach(workgroups::deleteById)
    }

    private fun device() = CrowdStrikeDeviceRecord(UUID.randomUUID().toString().replace("-", ""),
        "transition-${UUID.randomUUID()}.example.test", instanceId = "i-" + UUID.randomUUID().toString().replace("-", "").take(17),
        cloudAccountId = "123456789012", adDomain = "example.test", firstSeen = Instant.parse("2026-01-01T00:00:00Z"),
        lastSeen = Instant.now().minusSeconds(30), productType = "Server").also { deviceAids.add(it.aid) }

    private fun batch(device: CrowdStrikeDeviceRecord, observed: Instant = Instant.now(), scope: List<String>? = null,
        rows: List<VulnerabilityDto> = listOf(VulnerabilityDto("CVE-2026-1234", "HIGH", "Product", 10))) =
        CrowdStrikeVulnerabilityBatchDto(device.hostname, null, device.cloudAccountId, device.instanceId, device.adDomain,
            null, null, vulnerabilities = rows, crowdStrikeAids = setOf(device.aid), runSeverities = scope,
            deviceSelection = CrowdStrikeDeviceSelection(device, observedAt = observed))

    private fun assetId(device: CrowdStrikeDeviceRecord) = requireNotNull(identities.findByCrowdStrikeAidIn(listOf(device.aid)).single().asset.id)
    private fun scalar(query: String, vararg parameters: Any?): Any = transactions.executeRead { status ->
        status.connection.prepareStatement(query).use { statement ->
            parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeQuery().use { result -> check(result.next()); result.getObject(1) }
        }
    }
    private fun transitionCount(id: Long) = (scalar("SELECT COUNT(*) FROM crowdstrike_instance_transition WHERE asset_id = ?", id) as Number).toInt()

    @Test
    fun `instance correction is idempotent preserves manual metadata and records supported CVE coverage`() {
        val original = device()
        val observed = Instant.now().minusSeconds(5)
        importer.importVulnerabilitiesForServer(batch(original, observed), "test-admin", true)
        val id = assetId(original)
        val group = workgroups.save(com.secman.domain.Workgroup(name = "Preserved-${UUID.randomUUID()}"))
        groupIds.add(requireNotNull(group.id))
        val asset = jpaTransactions.executeWrite {
            val stored = assets.findById(id).orElseThrow()
            stored.workgroups.add(group)
            assets.update(stored)
        }
        asset.name = "Human display name"
        asset.nameOverriddenAt = LocalDateTime.now()
        asset.nameOverriddenBy = "test-admin"
        asset.owner = "Human owner"
        assets.update(asset)
        findings.save(Vulnerability(asset = asset, vulnerabilityId = "MANUAL-KEEP", cvssSeverity = "HIGH", source = "MANUAL",
            scanTimestamp = LocalDateTime.now()))
        val firstSeen = scalar("SELECT first_seen_at FROM vulnerability WHERE asset_id = ? AND source = 'CROWDSTRIKE'", id)
        val incoming = original.copy(instanceId = "i-" + UUID.randomUUID().toString().replace("-", "").take(17))
        val payload = batch(incoming, observed.plusSeconds(1)).copy(findingCoverage = CrowdStrikeFindingCoverage(3, 1, missingCve = 2))
        val result = importer.importVulnerabilitiesForServer(payload, "test-admin", true)
        assertThat(result.outcome!!.formerInstanceId).isEqualTo(original.instanceId)
        assertThat(result.vulnerabilitiesSkipped).isEqualTo(2)
        assertThat(assetId(incoming)).isEqualTo(id)
        val stored = assets.findById(id).orElseThrow()
        assertThat(stored.cloudInstanceId).isEqualTo(incoming.instanceId)
        assertThat(stored.name).isEqualTo("Human display name")
        assertThat(stored.owner).isEqualTo("Human owner")
        assertThat((scalar("SELECT COUNT(*) FROM asset_workgroups WHERE asset_id = ? AND workgroup_id = ?", id, group.id) as Number).toInt()).isEqualTo(1)
        assertThat(transitionCount(id)).isEqualTo(1)
        assertThat((scalar("SELECT COUNT(*) FROM vulnerability WHERE asset_id = ? AND source = 'MANUAL'", id) as Number).toInt()).isEqualTo(1)
        assertThat(scalar("SELECT first_seen_at FROM vulnerability WHERE asset_id = ? AND source = 'CROWDSTRIKE'", id)).isEqualTo(firstSeen)
        val high = snapshots.findByAssetIdAndActive(id, true).single { it.severity == "HIGH" }
        assertThat(high.coverageKind).isEqualTo("SUPPORTED_CVE")
        assertThat(high.fetchedCount).isEqualTo(3)
        assertThat(high.missingCveCount).isEqualTo(2)
        importer.importVulnerabilitiesForServer(payload.copy(deviceSelection = CrowdStrikeDeviceSelection(incoming)), "test-admin", true)
        assertThat(transitionCount(id)).isEqualTo(1)
        assertThatThrownBy { importer.importVulnerabilitiesForServer(batch(original, observed), "test-admin", true) }
            .isInstanceOf(CrowdStrikeIdentityConflict::class.java)
        assertThat(assets.findById(id).orElseThrow().cloudInstanceId).isEqualTo(incoming.instanceId)
    }

    @Test
    fun `failure after metadata update rolls back instance identity audit and findings`() {
        val original = device()
        importer.importVulnerabilitiesForServer(batch(original), "test-admin", true)
        val id = assetId(original)
        val incoming = original.copy(instanceId = "i-" + UUID.randomUUID().toString().replace("-", "").take(17))
        // The scope mismatch fails after updateAsset and snapshot creation, before commit.
        assertThatThrownBy { importer.importVulnerabilitiesForServer(batch(incoming, scope = listOf("LOW")), "test-admin", true) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("outside the declared")
        assertThat(assets.findById(id).orElseThrow().cloudInstanceId).isEqualTo(original.instanceId)
        assertThat(transitionCount(id)).isZero()
        assertThat(snapshots.findByAssetIdAndActive(id, true)).hasSize(6)
        assertThat((scalar("SELECT COUNT(*) FROM vulnerability WHERE asset_id = ?", id) as Number).toInt()).isEqualTo(1)
        assertThatThrownBy {
            jpaTransactions.executeWrite<Unit> {
                importer.importVulnerabilitiesForServer(batch(incoming), "test-admin", true)
                em.flush()
                assertThat((em.createNativeQuery("SELECT COUNT(*) FROM crowdstrike_instance_transition WHERE asset_id = :id")
                    .setParameter("id", id).singleResult as Number).toInt()).isEqualTo(1)
                throw IllegalStateException("Simulated failure after audit and findings")
            }
        }.isInstanceOf(IllegalStateException::class.java)
        assertThat(assets.findById(id).orElseThrow().cloudInstanceId).isEqualTo(original.instanceId)
        assertThat(transitionCount(id)).isZero()
    }

    @Test
    fun `concurrent identities cannot claim the same incoming instance`() {
        val first = device(); val second = device()
        importer.importVulnerabilitiesForServer(batch(first), "test-admin", true)
        importer.importVulnerabilitiesForServer(batch(second), "test-admin", true)
        val shared = "i-" + UUID.randomUUID().toString().replace("-", "").take(17)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val results = listOf(first, second).map { device -> pool.submit<Boolean> {
                try {
                    importer.importVulnerabilitiesForServer(batch(device.copy(instanceId = shared)), "test-admin", true)
                    true
                } catch (e: CrowdStrikeIdentityConflict) {
                    assertThat(e.code).isEqualTo("INSTANCE_ALREADY_BOUND")
                    false
                }
            } }.map { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
            assertThat(results.count { it }).isEqualTo(1)
            assertThat((scalar("SELECT COUNT(*) FROM asset WHERE cloud_instance_id = ? AND cloud_account_id = ?", shared, first.cloudAccountId) as Number).toInt()).isEqualTo(1)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `incomplete supported coverage rejects before changing instance or findings`() {
        val original = device()
        importer.importVulnerabilitiesForServer(batch(original), "test-admin", true)
        val id = assetId(original)
        val incoming = original.copy(instanceId = "i-" + UUID.randomUUID().toString().replace("-", "").take(17))
        val payload = batch(incoming).copy(findingCoverage = CrowdStrikeFindingCoverage(2, 1, invalid = 1, complete = false))
        assertThatThrownBy { importer.importVulnerabilitiesForServer(payload, "test-admin", true) }
            .isInstanceOf(CrowdStrikeIdentityConflict::class.java)
        assertThat(assets.findById(id).orElseThrow().cloudInstanceId).isEqualTo(original.instanceId)
        assertThat(transitionCount(id)).isZero()
    }

    @Test
    fun `backend supported snapshot counts include its own duplicate collapse`() {
        val device = device()
        val row = VulnerabilityDto("CVE-2026-1234", "HIGH", "Product", 10)
        val result = importer.importVulnerabilitiesForServer(batch(device, rows = listOf(row, row)), "test-admin", true)
        assertThat(result.vulnerabilitiesImported).isEqualTo(1)
        assertThat(result.outcome!!.coverage).isEqualTo(CrowdStrikeFindingCoverage(2, 1, duplicates = 1))
        assertThat(snapshots.findByAssetIdAndActive(assetId(device), true).first().duplicateCount).isEqualTo(1)
    }

    @Test
    fun `moved superseded agent does not merge physical instances and is idempotent`() {
        val original = device()
        importer.importVulnerabilitiesForServer(batch(original), "test-admin", true)
        val formerId = assetId(original)
        val former = assets.findById(formerId).orElseThrow()
        former.owner = "Human owner"
        assets.update(former)
        findings.save(Vulnerability(asset = former, vulnerabilityId = "MANUAL-KEEP", cvssSeverity = "HIGH",
            source = "MANUAL", scanTimestamp = LocalDateTime.now()))
        val moved = original.copy(instanceId = "i-" + UUID.randomUUID().toString().replace("-", "").take(17),
            adDomain = null, lastSeen = Instant.now().minusSeconds(2))
        val selected = moved.copy(aid = UUID.randomUUID().toString().replace("-", ""), firstSeen = original.firstSeen!!.plusSeconds(60),
            lastSeen = moved.lastSeen!!.plusSeconds(1))
        deviceAids.add(selected.aid)
        val payload = batch(selected).copy(deviceSelection = CrowdStrikeDeviceSelection(selected, listOf(moved)))
        repeat(2) { importer.importVulnerabilitiesForServer(payload, "test-admin", true) }
        val destinationId = assetId(selected)
        assertThat(destinationId).isNotEqualTo(formerId)
        assertThat(assets.findById(formerId).orElseThrow().cloudInstanceId).isEqualTo(original.instanceId)
        assertThat(assets.findById(formerId).orElseThrow().owner).isEqualTo("Human owner")
        assertThat(identities.findByCrowdStrikeAidIn(listOf(original.aid))).isEmpty()
        assertThat(transitionCount(formerId)).isEqualTo(1)
        assertThat((scalar("SELECT COUNT(*) FROM vulnerability WHERE asset_id = ? AND source = 'MANUAL'", formerId) as Number).toInt()).isEqualTo(1)
        assertThat((scalar("SELECT COUNT(*) FROM vulnerability WHERE asset_id = ? AND source = 'CROWDSTRIKE'", formerId) as Number).toInt()).isZero()
        assertThat(snapshots.findByAssetIdAndActive(formerId, true)).isEmpty()
        // The retired inventory intentionally has no current AID; clean it by its exact owned ID.
        jpaTransactions.executeWrite {
            em.createNativeQuery("DELETE FROM vulnerability WHERE asset_id = :id").setParameter("id", formerId).executeUpdate()
            deletion.deleteAsset(formerId, "test-admin")
        }
    }

    @Test
    fun `roaming enrollment absorbs its bootstrap sensor and the stale bootstrap AID is skipped in either order`() {
        val roaming = device()
        importer.importVulnerabilitiesForServer(batch(roaming), "test-admin", true)
        val machineId = assetId(roaming)
        val newInstance = "i-" + UUID.randomUUID().toString().replace("-", "").take(17)
        val bootstrap = roaming.copy(aid = UUID.randomUUID().toString().replace("-", ""), hostname = "EC2AMAZ-${UUID.randomUUID().toString().take(7)}",
            instanceId = newInstance, adDomain = null, firstSeen = Instant.now().minusSeconds(400), lastSeen = Instant.now().minusSeconds(250))
        deviceAids.add(bootstrap.aid)
        importer.importVulnerabilitiesForServer(batch(bootstrap), "test-admin", true)
        val bootstrapAssetId = assetId(bootstrap)

        val arrived = roaming.copy(instanceId = newInstance, lastSeen = Instant.now().minusSeconds(10))
        importer.importVulnerabilitiesForServer(batch(arrived).copy(
            deviceSelection = CrowdStrikeDeviceSelection(arrived, listOf(bootstrap))), "test-admin", true)
        assertThat(assetId(roaming)).isEqualTo(machineId)
        assertThat(assets.findById(machineId).orElseThrow().cloudInstanceId).isEqualTo(newInstance)
        assertThat(identities.findByCrowdStrikeAidIn(listOf(bootstrap.aid))).isEmpty()
        assertThat(assets.findById(bootstrapAssetId)).isEmpty()
        assertThat(transitionCount(machineId)).isEqualTo(1)

        fun importAlone(device: CrowdStrikeDeviceRecord) =
            importer.importServerVulnerabilities(listOf(batch(device)), "test-admin", triggerRefresh = false, allowDeviceReplacement = true)
        // Falcon still lists the bootstrap AID alone, first while the machine holds its instance ...
        listOf(importAlone(bootstrap), run {
            // ... and again after the machine has roamed to a further instance.
            val roamed = roaming.copy(instanceId = "i-" + UUID.randomUUID().toString().replace("-", "").take(17),
                lastSeen = Instant.now().minusSeconds(5))
            importer.importVulnerabilitiesForServer(batch(roamed), "test-admin", true)
            importAlone(bootstrap)
        }).forEach { result ->
            assertThat(result.errors).isEmpty()
            assertThat(result.failedHostnames).isEmpty()
            assertThat(result.serversCreated + result.serversUpdated).isZero()
            assertThat(result.hostOutcomes.single().status).isEqualTo("SKIPPED_SUPERSEDED")
        }
        assertThat(identities.findByCrowdStrikeAidIn(listOf(bootstrap.aid))).isEmpty()

        // A bootstrap AID that reports after its successor contradicts the evidence and is imported normally.
        val revived = importAlone(bootstrap.copy(lastSeen = Instant.now().minusSeconds(1)))
        assertThat(revived.hostOutcomes.single().status).isEqualTo("CREATED")
    }

    @Test
    fun `bootstrap AID of a fresh machine is skipped although the machine enrolled after it`() {
        val bootstrap = device().copy(hostname = "EC2AMAZ-${UUID.randomUUID().toString().take(7)}", adDomain = null,
            firstSeen = Instant.now().minusSeconds(400), lastSeen = Instant.now().minusSeconds(250))
        deviceAids.add(bootstrap.aid)
        val machine = bootstrap.copy(aid = UUID.randomUUID().toString().replace("-", ""),
            hostname = "fresh-${UUID.randomUUID()}.example.test", adDomain = "example.test",
            firstSeen = Instant.now().minusSeconds(300), lastSeen = Instant.now().minusSeconds(20))
        deviceAids.add(machine.aid)
        importer.importVulnerabilitiesForServer(batch(machine).copy(
            deviceSelection = CrowdStrikeDeviceSelection(machine, listOf(bootstrap))), "test-admin", true)
        val result = importer.importServerVulnerabilities(listOf(batch(bootstrap)), "test-admin",
            triggerRefresh = false, allowDeviceReplacement = true)
        assertThat(result.errors).isEmpty()
        assertThat(result.hostOutcomes.single().status).isEqualTo("SKIPPED_SUPERSEDED")
        assertThat(identities.findByCrowdStrikeAidIn(listOf(bootstrap.aid))).isEmpty()
    }

    @Test
    fun `sensor that lived under two minutes is never imported and is not a failure`() {
        val shortLived = device().let { it.copy(firstSeen = it.lastSeen!!.minusSeconds(119)) }
        val result = importer.importServerVulnerabilities(listOf(batch(shortLived)), "test-admin",
            triggerRefresh = false, allowDeviceReplacement = true)
        assertThat(result.errors).isEmpty()
        assertThat(result.failedHostnames).isEmpty()
        assertThat(result.serversCreated + result.serversUpdated).isZero()
        assertThat(result.hostOutcomes.single().status).isEqualTo("SKIPPED_SHORT_LIVED")
        assertThat(identities.findByCrowdStrikeAidIn(listOf(shortLived.aid))).isEmpty()
        assertThat(assets.findByNameIgnoreCase(shortLived.hostname)).isNull()

        val twoMinutes = device().let { it.copy(firstSeen = it.lastSeen!!.minusSeconds(120)) }
        assertThat(importer.importServerVulnerabilities(listOf(batch(twoMinutes)), "test-admin",
            triggerRefresh = false, allowDeviceReplacement = true).hostOutcomes.single().status).isEqualTo("CREATED")
    }

    @Test
    fun `parallel distinct cloud imports do not lock unrelated asset rows`() {
        val devices = (1..18).map { device() }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            devices.chunked(6).map { chunk -> pool.submit<com.secman.dto.ImportStatisticsDto> {
                importer.importServerVulnerabilities(chunk.map { batch(it) }, "test-admin", triggerRefresh = false,
                    allowDeviceReplacement = true)
            } }.forEach { future ->
                val result = future.get(60, java.util.concurrent.TimeUnit.SECONDS)
                assertThat(result.errors).isEmpty()
                assertThat(result.serversCreated).isEqualTo(6)
            }
        } finally {
            pool.shutdownNow()
        }
        assertThat(identities.findByCrowdStrikeAidIn(devices.map { it.aid })).hasSize(18)
    }

    @Test
    fun `foreign EC2 identity stored earlier is cleared once and keeps findings dates and workgroups`() {
        val original = device().copy(serviceProvider = "AWS_EC2")
        val observed = Instant.now().minusSeconds(5)
        importer.importVulnerabilitiesForServer(batch(original, observed), "test-admin", true)
        val id = assetId(original)
        val group = workgroups.save(com.secman.domain.Workgroup(name = "Foreign-${UUID.randomUUID()}"))
        groupIds.add(requireNotNull(group.id))
        jpaTransactions.executeWrite {
            val stored = assets.findById(id).orElseThrow()
            stored.workgroups.add(group)
            assets.update(stored)
        }
        val firstSeen = scalar("SELECT first_seen_at FROM vulnerability WHERE asset_id = ? AND source = 'CROWDSTRIKE'", id)
        val foreign = original.copy(instanceId = null, cloudAccountId = null, rejectedCloudIdentity =
            com.secman.crowdstrike.dto.CrowdStrikeRejectedCloudIdentity(original.instanceId!!, original.cloudAccountId, "VMware, Inc."))
        val wrongMaker = foreign.copy(rejectedCloudIdentity = foreign.rejectedCloudIdentity!!.copy(systemManufacturer = "Amazon EC2"))
        assertThatThrownBy { importer.importVulnerabilitiesForServer(batch(wrongMaker, observed.plusSeconds(1)), "test-admin", true) }
            .isInstanceOf(CrowdStrikeIdentityConflict::class.java)
        assertThat(assets.findById(id).orElseThrow().cloudInstanceId).isEqualTo(original.instanceId)
        importer.importVulnerabilitiesForServer(batch(foreign, observed.plusSeconds(2)), "test-admin", true)
        val stored = assets.findById(id).orElseThrow()
        assertThat(stored.cloudInstanceId).isNull()
        assertThat(stored.cloudAccountId).isNull()
        assertThat(transitionCount(id)).isEqualTo(1)
        assertThat(scalar("SELECT reason FROM crowdstrike_instance_transition WHERE asset_id = ?", id)).isEqualTo("FOREIGN_EC2_IDENTITY_CLEARED")
        assertThat(scalar("SELECT first_seen_at FROM vulnerability WHERE asset_id = ? AND source = 'CROWDSTRIKE'", id)).isEqualTo(firstSeen)
        assertThat((scalar("SELECT COUNT(*) FROM asset_workgroups WHERE asset_id = ? AND workgroup_id = ?", id, group.id) as Number).toInt()).isEqualTo(1)
        assertThat(assetId(foreign)).isEqualTo(id)
        importer.importVulnerabilitiesForServer(batch(foreign, observed.plusSeconds(3)), "test-admin", true)
        assertThat(transitionCount(id)).isEqualTo(1)
    }
}
