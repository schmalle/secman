package com.secman.service

import com.secman.crowdstrike.dto.CrowdStrikeDeviceRecord
import com.secman.crowdstrike.dto.CrowdStrikeDeviceSelection
import com.secman.domain.Asset
import com.secman.domain.CrowdStrikeAssetIdentity
import com.secman.dto.CrowdStrikeVulnerabilityBatchDto
import com.secman.repository.AssetRepository
import com.secman.repository.CrowdStrikeAssetIdentityRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

class CrowdStrikeDeviceReplacementServiceTest {
    private val assets = mockk<AssetRepository>(relaxed = true)
    private val identities = mockk<CrowdStrikeAssetIdentityRepository>(relaxed = true)
    private val deletion = mockk<AssetCascadeDeleteService>(relaxed = true)
    private val em = mockk<EntityManager>(relaxed = true)
    private val products = mockk<com.secman.repository.InstalledProductRepository>(relaxed = true)
    private val service = CrowdStrikeDeviceReplacementService(assets, identities, products, deletion, em)
    private val older = CrowdStrikeDeviceRecord("aid-old", "server.example.test", instanceId = "i-shared", cloudAccountId = "account-a", firstSeen = Instant.parse("2026-01-01T00:00:00Z"), lastSeen = Instant.parse("2026-01-02T00:00:00Z"))
    private val newest = older.copy(aid = "aid-new", firstSeen = Instant.parse("2026-02-01T00:00:00Z"), lastSeen = Instant.parse("2026-02-02T00:00:00Z"))
    private val selection = CrowdStrikeDeviceSelection(newest, listOf(older))
    private val batch = CrowdStrikeVulnerabilityBatchDto(newest.hostname, null, newest.cloudAccountId, newest.instanceId, null, null, null,
        vulnerabilities = emptyList(), crowdStrikeAids = setOf(newest.aid), deviceSelection = selection)

    private fun stub(vararg bindings: CrowdStrikeAssetIdentity) {
        val candidates = bindings.map { it.asset }.distinctBy { it.id }
        val owners = mockk<jakarta.persistence.Query>(relaxed = true)
        every { owners.setParameter(any<String>(), any()) } returns owners
        every { owners.resultList } returns emptyList<Any>()
        every { em.createNativeQuery(match { it.contains("SELECT id FROM asset") }) } returns owners
        every { assets.findCrowdStrikeReplacementCandidates(any(), any()) } returns
            Page.of(candidates, Pageable.from(0, 102), candidates.size.toLong())
        every { identities.findByCrowdStrikeAidIn(any()) } answers {
            val aids = firstArg<Collection<String>>()
            bindings.filter { it.crowdStrikeAid in aids }
        }
        every { identities.findByAssetIdIn(any()) } answers {
            val ids = firstArg<Collection<Long>>()
            bindings.filter { it.asset.id in ids }
        }
        every { identities.save(any<CrowdStrikeAssetIdentity>()) } answers { firstArg() }
        candidates.forEach { asset -> every { em.find(Asset::class.java, asset.id, LockModeType.PESSIMISTIC_WRITE) } returns asset }
    }

    @Test
    fun `hostname retry excludes external superseded bindings without retiring them`() {
        val outside = Asset(id = 99L, name = "old-hostname.example.test", type = "SERVER", owner = "CrowdStrike Import",
            cloudInstanceId = "i-former", cloudAccountId = older.cloudAccountId)
        val historical = CrowdStrikeAssetIdentity(asset = outside, crowdStrikeAid = older.aid, sourceHostname = outside.name)
        stub(historical)
        every { assets.findCrowdStrikeReplacementCandidates(any(), any()) } returns Page.of(emptyList<Asset>(), Pageable.from(0, 102), 0)
        // The old binding has no verified enrollment; the normal replacement path refuses it.
        assertThatThrownBy { service.prepare(batch, selection) }.isInstanceOf(CrowdStrikeIdentityConflict::class.java)
        val result = service.prepare(batch, selection, hostnameRecovery = true)
        assertThat(result.asset).isNull()
        assertThat(result.duplicates).isEmpty()
        assertThat(result.relocatedBindings).isEmpty()
        assertThat(result.preservedHistoricalAids).containsExactly(older.aid)
        verify(exactly = 0) { identities.delete(any<CrowdStrikeAssetIdentity>()) }
        verify(exactly = 0) { deletion.deleteAsset(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `shared asset keeps user metadata and replaces the old snapshot`() {
        val asset = Asset(id = 1L, name = "User display name", crowdStrikeHostname = newest.hostname,
            type = "SERVER", owner = "User owner")
        val oldBinding = CrowdStrikeAssetIdentity(asset = asset, crowdStrikeAid = older.aid, sourceHostname = older.hostname)
        val newBinding = oldBinding.copy(crowdStrikeAid = newest.aid)
        stub(oldBinding, newBinding)
        val plan = service.prepare(batch, selection)
        assertThat(plan.asset).isSameAs(asset)
        assertThat(plan.snapshotChanged).isTrue()
        assertThat(plan.duplicates).isEmpty()
        service.finish(asset, plan, selection, "admin")
        verify { identities.delete(oldBinding) }
        verify { products.deleteByAssetId(1L) }
        verify(exactly = 0) { deletion.deleteAsset(any(), any(), any(), any()) }
        assertThat(asset.name).isEqualTo("User display name")
        assertThat(asset.owner).isEqualTo("User owner")
        assertThat(newBinding.falconFirstSeenAt).isEqualTo(LocalDateTime.ofInstant(newest.firstSeen, ZoneOffset.UTC))
    }

    @Test
    fun `known AID cannot silently move to a conflicting cloud instance`() {
        val asset = Asset(id = 1L, name = newest.hostname, type = "SERVER", owner = "CrowdStrike Import",
            cloudInstanceId = "i-old", cloudAccountId = "account-a", adDomain = "old.test")
        val binding = CrowdStrikeAssetIdentity(asset = asset, crowdStrikeAid = newest.aid, sourceHostname = newest.hostname)
        stub(binding)
        every { assets.findByCloudInstanceIdIgnoreCase(any()) } returns null
        val incoming = newest.copy(instanceId = "i-0123456789abcdef1", cloudAccountId = "account-a", adDomain = "new.test", lastSeen = Instant.now())
        val evidence = CrowdStrikeDeviceSelection(incoming)
        val incomingBatch = batch.copy(cloudInstanceId = incoming.instanceId, cloudAccountId = incoming.cloudAccountId,
            adDomain = incoming.adDomain, deviceSelection = evidence)
        assertThatThrownBy { service.prepare(incomingBatch, evidence) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.prepare(incomingBatch.copy(cloudAccountId = "account-b"),
            CrowdStrikeDeviceSelection(incoming.copy(cloudAccountId = "account-b"))) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("cloud account")
    }

    @Test
    fun `same instance account contradiction exposes exact recoverable target`() {
        val incoming = newest.copy(instanceId = "i-0195e4497a3f7ddcc", cloudAccountId = "012345678901")
        val asset = Asset(id = 42305L, name = incoming.hostname, type = "SERVER", owner = "CrowdStrike Import",
            cloudInstanceId = incoming.instanceId, cloudAccountId = "034362056090", adDomain = null,
            updatedAt = LocalDateTime.of(2026, 10, 19, 6, 0, 8))
        stub(CrowdStrikeAssetIdentity(asset = asset, crowdStrikeAid = incoming.aid, sourceHostname = incoming.hostname))
        val payload = incomingBatch(incoming)
        val conflict = org.junit.jupiter.api.assertThrows<CrowdStrikeIdentityConflict> {
            service.prepare(payload, payload.deviceSelection!!)
        }
        assertThat(conflict.code).isEqualTo("CLOUD_ACCOUNT_CONFLICT")
        assertThat(conflict.assetId).isEqualTo(42305L)
        assertThat(conflict.formerInstanceId).isEqualTo(incoming.instanceId)
        assertThat(conflict.aid).isEqualTo(incoming.aid)
        assertThat(conflict.assetUpdatedAt).isEqualTo(asset.updatedAt)
    }

    @Test
    fun `same instance missing account is incomplete evidence and cannot authorize deletion`() {
        val incoming = newest.copy(instanceId = "i-0195e4497a3f7ddcc", cloudAccountId = null)
        val asset = Asset(id = 42305L, name = incoming.hostname, type = "SERVER", owner = "CrowdStrike Import",
            cloudInstanceId = incoming.instanceId, cloudAccountId = "034362056090")
        stub(CrowdStrikeAssetIdentity(asset = asset, crowdStrikeAid = incoming.aid, sourceHostname = incoming.hostname))
        val payload = incomingBatch(incoming)
        assertThatThrownBy { service.prepare(payload, payload.deviceSelection!!) }
            .isInstanceOf(CrowdStrikeIdentityConflict::class.java).extracting("code").isEqualTo("INCOMPLETE_IDENTITY")
    }

    @Test
    fun `unproven legacy duplicates expose a typed recoverable identity conflict`() {
        stub()
        val legacyRows = listOf(1L, 2L).map { id -> Asset(id = id, name = newest.hostname, type = "SERVER",
            owner = "Legacy import", cloudInstanceId = newest.instanceId, cloudAccountId = newest.cloudAccountId) }
        every { assets.findCrowdStrikeReplacementCandidates(any(), any()) } returns Page.of(legacyRows, Pageable.from(0, 102), 2)
        legacyRows.forEach { asset -> every { em.find(Asset::class.java, asset.id, LockModeType.PESSIMISTIC_WRITE) } returns asset }
        val payload = incomingBatch(newest)
        val conflict = org.junit.jupiter.api.assertThrows<CrowdStrikeIdentityConflict> { service.prepare(payload, payload.deviceSelection!!) }
        assertThat(conflict.code).isEqualTo("DUPLICATE_ASSET_CONFLICT")
        assertThat(conflict.aid).isEqualTo(newest.aid)
        verify(exactly = 0) { deletion.deleteAsset(any(), any(), any(), any(), any()) }
    }

    private fun instanceChange(): Triple<Asset, CrowdStrikeAssetIdentity, CrowdStrikeDeviceRecord> {
        val asset = Asset(id = 1L, name = "Human display name", type = "SERVER", owner = "Human owner",
            cloudInstanceId = "i-0123456789abcdef0", cloudAccountId = "123456789012", adDomain = "example.test")
        val incoming = newest.copy(instanceId = "i-0123456789abcdef1", cloudAccountId = asset.cloudAccountId,
            adDomain = asset.adDomain, lastSeen = Instant.parse("2026-03-01T00:00:00Z"))
        val binding = CrowdStrikeAssetIdentity(asset = asset, crowdStrikeAid = incoming.aid, sourceHostname = incoming.hostname,
            falconFirstSeenAt = LocalDateTime.ofInstant(requireNotNull(incoming.firstSeen), ZoneOffset.UTC))
        stub(binding)
        return Triple(asset, binding, incoming)
    }

    private fun incomingBatch(device: CrowdStrikeDeviceRecord, observed: Instant = Instant.now()) = batch.copy(
        cloudInstanceId = device.instanceId, cloudAccountId = device.cloudAccountId, adDomain = device.adDomain,
        deviceSelection = CrowdStrikeDeviceSelection(device, observedAt = observed))

    @Test
    fun `same verified enrollment permits audited instance correction and keeps metadata`() {
        val (asset, binding, incoming) = instanceChange()
        val payload = incomingBatch(incoming)
        val plan = service.prepare(payload, requireNotNull(payload.deviceSelection))
        assertThat(plan.asset).isSameAs(asset)
        assertThat(plan.formerInstanceId).isEqualTo(asset.cloudInstanceId)
        assertThat(plan.snapshotChanged).isFalse()
        assertThat(plan.duplicates).isEmpty()
        service.finish(asset, plan, requireNotNull(payload.deviceSelection), "admin")
        verify { em.persist(match<com.secman.domain.CrowdStrikeInstanceTransition> {
            it.assetId == 1L && it.formerInstanceId == "i-0123456789abcdef0" && it.instanceId == incoming.instanceId
        }) }
        assertThat(binding.identityObservedAt).isEqualTo(LocalDateTime.ofInstant(payload.deviceSelection!!.observedAt, ZoneOffset.UTC))
        assertThat(asset.name).isEqualTo("Human display name")
        verify(exactly = 0) { products.deleteByAssetId(any()) }
        verify(exactly = 0) { deletion.deleteAsset(any(), any(), any(), any()) }
    }

    @Test
    fun `instance correction rejects account domain enrollment and incomplete metadata`() {
        val (_, _, incoming) = instanceChange()
        val cases = listOf(
            incoming.copy(cloudAccountId = "other-account") to "CLOUD_ACCOUNT_CONFLICT",
            incoming.copy(cloudAccountId = null) to "INCOMPLETE_IDENTITY",
            incoming.copy(adDomain = null) to "AD_DOMAIN_CONFLICT",
            incoming.copy(adDomain = "other.test") to "AD_DOMAIN_CONFLICT",
            incoming.copy(instanceId = null) to "INCOMPLETE_IDENTITY",
            incoming.copy(lastSeen = null) to "INCOMPLETE_IDENTITY",
            incoming.copy(firstSeen = incoming.firstSeen!!.plusSeconds(1)) to "ENROLLMENT_MISMATCH")
        cases.forEach { (device, code) ->
            val payload = incomingBatch(device)
            assertThatThrownBy { service.prepare(payload, requireNotNull(payload.deviceSelection)) }
                .isInstanceOf(CrowdStrikeIdentityConflict::class.java)
                .extracting("code").isEqualTo(code)
        }
        verify(exactly = 0) { em.persist(any()) }
    }

    @Test
    fun `instance correction refuses another asset owning the incoming instance`() {
        val (_, _, incoming) = instanceChange()
        val competing = Asset(id = 2L, name = "other", type = "SERVER", owner = "Human owner", cloudInstanceId = incoming.instanceId,
            cloudAccountId = incoming.cloudAccountId)
        val owners = mockk<jakarta.persistence.Query>()
        every { owners.setParameter(any<String>(), any()) } returns owners
        every { owners.resultList } returns listOf(2L)
        every { em.createNativeQuery(match { it.contains("SELECT id FROM asset") }) } returns owners
        every { em.find(Asset::class.java, 2L, LockModeType.PESSIMISTIC_WRITE) } returns competing
        val payload = incomingBatch(incoming)
        assertThatThrownBy { service.prepare(payload, payload.deviceSelection!!) }
            .isInstanceOf(CrowdStrikeIdentityConflict::class.java).extracting("code").isEqualTo("INSTANCE_ALREADY_BOUND")
    }

    private fun bootstrapHolder(holderAid: String): Triple<Asset, CrowdStrikeDeviceRecord, CrowdStrikeDeviceRecord> {
        val (asset, binding, incoming) = instanceChange()
        val bootstrap = incoming.copy(aid = "aid-bootstrap", hostname = "EC2AMAZ-BOOT", adDomain = null,
            firstSeen = Instant.parse("2026-02-28T23:59:00Z"), lastSeen = Instant.parse("2026-02-28T23:59:05Z"))
        val holder = Asset(id = 2L, name = bootstrap.hostname, type = "SERVER", owner = "CrowdStrike Import",
            cloudInstanceId = incoming.instanceId, cloudAccountId = incoming.cloudAccountId)
        val holderBinding = CrowdStrikeAssetIdentity(asset = holder, crowdStrikeAid = holderAid, sourceHostname = bootstrap.hostname,
            falconFirstSeenAt = LocalDateTime.ofInstant(requireNotNull(bootstrap.firstSeen), ZoneOffset.UTC),
            falconLastSeenAt = LocalDateTime.ofInstant(requireNotNull(bootstrap.lastSeen), ZoneOffset.UTC))
        stub(binding, holderBinding)
        val owners = mockk<jakarta.persistence.Query>()
        every { owners.setParameter(any<String>(), any()) } returns owners
        every { owners.resultList } returns listOf(2L)
        every { em.createNativeQuery(match { it.contains("SELECT id FROM asset") }) } returns owners
        return Triple(asset, incoming, bootstrap)
    }

    @Test
    fun `roaming enrollment absorbs the bootstrap sensor asset holding its new instance`() {
        val (asset, incoming, bootstrap) = bootstrapHolder("aid-bootstrap")
        val payload = incomingBatch(incoming).copy(deviceSelection = CrowdStrikeDeviceSelection(incoming, listOf(bootstrap)))
        val plan = service.prepare(payload, requireNotNull(payload.deviceSelection))
        assertThat(plan.asset).isSameAs(asset)
        assertThat(plan.formerInstanceId).isEqualTo("i-0123456789abcdef0")
        assertThat(plan.duplicates.map { it.id }).containsExactly(2L)
    }

    @Test
    fun `instance holder bound to an AID outside the selection still blocks the instance change`() {
        val (_, incoming, bootstrap) = bootstrapHolder("aid-foreign")
        val payload = incomingBatch(incoming).copy(deviceSelection = CrowdStrikeDeviceSelection(incoming, listOf(bootstrap)))
        assertThatThrownBy { service.prepare(payload, payload.deviceSelection!!) }
            .isInstanceOf(CrowdStrikeIdentityConflict::class.java).extracting("code").isEqualTo("INSTANCE_ALREADY_BOUND")
    }

    @Test
    fun `superseding enrollment lookup needs instance and contact evidence`() {
        assertThat(service.supersedingEnrollment(CrowdStrikeDeviceSelection(newest.copy(instanceId = null)))).isNull()
        assertThat(service.supersedingEnrollment(CrowdStrikeDeviceSelection(newest.copy(lastSeen = null)))).isNull()
        verify(exactly = 0) { em.createNativeQuery(match { it.contains("crowdstrike_enrollment_history") }) }
        val history = mockk<jakarta.persistence.Query>()
        every { history.setParameter(any<String>(), any()) } returns history
        every { history.resultList } returns listOf("aid-persistent")
        every { em.createNativeQuery(match { it.contains("crowdstrike_enrollment_history") }) } returns history
        assertThat(service.supersedingEnrollment(CrowdStrikeDeviceSelection(newest))).isEqualTo("aid-persistent")
        verify { history.setParameter("aid", newest.aid) }
        verify { history.setParameter("instance", newest.instanceId) }
    }

    @Test
    fun `superseded enrollment moved to another instance preserves the former inventory`() {
        val oldAsset = Asset(id = 1L, name = "Former machine", type = "SERVER", owner = "Human owner",
            cloudInstanceId = "i-0123456789abcdef0", cloudAccountId = "123456789012", adDomain = "old.test")
        val retired = older.copy(instanceId = "i-0123456789abcdef1", cloudAccountId = oldAsset.cloudAccountId,
            lastSeen = Instant.parse("2026-03-01T00:00:00Z"))
        val selected = retired.copy(aid = newest.aid, firstSeen = newest.firstSeen, lastSeen = retired.lastSeen!!.plusSeconds(1))
        val binding = CrowdStrikeAssetIdentity(asset = oldAsset, crowdStrikeAid = retired.aid,
            sourceHostname = retired.hostname, falconFirstSeenAt = LocalDateTime.ofInstant(retired.firstSeen, ZoneOffset.UTC))
        stub(binding)
        val evidence = CrowdStrikeDeviceSelection(selected, listOf(retired))
        val payload = incomingBatch(selected).copy(deviceSelection = evidence)
        val plan = service.prepare(payload, evidence)
        assertThat(plan.asset).isNull()
        assertThat(plan.duplicates).isEmpty()
        assertThat(plan.relocatedBindings).containsExactly(binding)
        val destination = oldAsset.copy(id = 2L, name = selected.hostname, cloudInstanceId = selected.instanceId, adDomain = null)
        every { identities.findByAssetIdIn(listOf(2L)) } returns emptyList()
        service.finish(destination, plan, evidence, "admin")
        verify { identities.delete(binding) }
        verify { em.persist(match<com.secman.domain.CrowdStrikeInstanceTransition> {
            it.assetId == 1L && it.crowdStrikeAid == retired.aid && it.reason == "SUPERSEDED_ENROLLMENT_MOVED"
        }) }
        verify(exactly = 0) { deletion.deleteAsset(any(), any(), any(), any()) }
        assertThat(oldAsset.cloudInstanceId).isEqualTo("i-0123456789abcdef0")
        assertThat(oldAsset.adDomain).isEqualTo("old.test")
        verify { em.createNativeQuery(match { it.contains("SELECT id FROM asset") && !it.contains("FOR UPDATE") && !it.contains("LOWER(") }) }
    }

    @Test
    fun `moved superseded enrollment requires continuity and rejects unexplained bindings`() {
        val oldAsset = Asset(id = 1L, name = "Former machine", type = "SERVER", owner = "Human owner",
            cloudInstanceId = "i-0123456789abcdef0", cloudAccountId = "123456789012")
        val retired = older.copy(instanceId = "i-0123456789abcdef1", cloudAccountId = oldAsset.cloudAccountId,
            lastSeen = Instant.parse("2026-03-01T00:00:00Z"))
        val binding = CrowdStrikeAssetIdentity(asset = oldAsset, crowdStrikeAid = retired.aid,
            sourceHostname = retired.hostname, falconFirstSeenAt = LocalDateTime.ofInstant(retired.firstSeen, ZoneOffset.UTC))
        stub(binding)
        listOf(retired.copy(cloudAccountId = "other-account"),
            retired.copy(firstSeen = retired.firstSeen!!.plusSeconds(1), lastSeen = retired.lastSeen!!.plusSeconds(1))).forEach { old ->
            val selected = old.copy(aid = newest.aid, firstSeen = newest.firstSeen, lastSeen = old.lastSeen!!.plusSeconds(1))
            val evidence = CrowdStrikeDeviceSelection(selected, listOf(old))
            val payload = incomingBatch(selected).copy(deviceSelection = evidence)
            assertThatThrownBy { service.prepare(payload, evidence) }
                .isInstanceOf(CrowdStrikeIdentityConflict::class.java).extracting("code")
                .isEqualTo("SUPERSEDED_IDENTITY_CONFLICT")
        }
        val selected = retired.copy(aid = newest.aid, firstSeen = newest.firstSeen, lastSeen = retired.lastSeen!!.plusSeconds(1))
        val evidence = CrowdStrikeDeviceSelection(selected, listOf(retired))
        every { identities.findByAssetIdIn(listOf(1L)) } returns listOf(binding, binding.copy(crowdStrikeAid = "unverified"))
        assertThatThrownBy { service.prepare(incomingBatch(selected).copy(deviceSelection = evidence), evidence) }
            .isInstanceOf(CrowdStrikeIdentityConflict::class.java).extracting("code").isEqualTo("UNEXPLAINED_AID")
        verify(exactly = 0) { identities.delete(any()) }
        verify(exactly = 0) { em.persist(any()) }
    }

    @Test
    fun `stale account domain and enrollment conflicts cannot become destructive recovery candidates`() {
        val (_, binding, incoming) = instanceChange()
        val accepted = Instant.now().minusSeconds(5)
        binding.identityObservedAt = LocalDateTime.ofInstant(accepted, ZoneOffset.UTC)
        val conflicting = listOf(incoming.copy(cloudAccountId = "other-account"),
            incoming.copy(adDomain = "other.test"), incoming.copy(firstSeen = incoming.firstSeen!!.plusSeconds(1)))
        for (device in conflicting) {
            for (observed in listOf(accepted.minusSeconds(1), accepted)) {
                val payload = incomingBatch(device, observed)
                assertThatThrownBy { service.prepare(payload, payload.deviceSelection!!) }
                    .isInstanceOf(CrowdStrikeIdentityConflict::class.java).extracting("code").isEqualTo("STALE_IDENTITY_OBSERVATION")
            }
            binding.falconLastSeenAt = LocalDateTime.ofInstant(incoming.lastSeen!!.plusSeconds(1), ZoneOffset.UTC)
            val payload = incomingBatch(device)
            assertThatThrownBy { service.prepare(payload, payload.deviceSelection!!) }
                .isInstanceOf(CrowdStrikeIdentityConflict::class.java).extracting("code").isEqualTo("STALE_IDENTITY_OBSERVATION")
        }
        verify(exactly = 0) { deletion.deleteAsset(any(), any(), any(), any()) }
    }

    @Test
    fun `older and tied identity observations cannot restore former instance`() {
        val (_, binding, incoming) = instanceChange()
        val accepted = Instant.now().minusSeconds(5)
        binding.identityObservedAt = LocalDateTime.ofInstant(accepted, ZoneOffset.UTC)
        listOf(accepted.minusSeconds(1), accepted).forEach { observed ->
            val payload = incomingBatch(incoming, observed)
            assertThatThrownBy { service.prepare(payload, payload.deviceSelection!!) }
                .isInstanceOf(CrowdStrikeIdentityConflict::class.java).extracting("code").isEqualTo("STALE_IDENTITY_OBSERVATION")
        }
    }

    @Test
    fun `older enrollment and unknown additional AIDs cannot replace current device`() {
        val asset = Asset(id = 1L, name = newest.hostname, type = "SERVER", owner = "CrowdStrike Import")
        val binding = CrowdStrikeAssetIdentity(asset = asset, crowdStrikeAid = newest.aid, sourceHostname = newest.hostname,
            falconFirstSeenAt = LocalDateTime.ofInstant(newest.firstSeen, ZoneOffset.UTC).plusDays(1))
        stub(binding)
        assertThatThrownBy { service.prepare(batch, selection) }.isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("enrollment timestamp changed")
        stub(binding, binding.copy(crowdStrikeAid = "unverified"))
        assertThatThrownBy { service.prepare(batch, selection) }.isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("unverified")
        verify(exactly = 0) { deletion.deleteAsset(any(), any(), any(), any()) }
    }

    @Test
    fun `tampered selection and mismatched import metadata are rejected`() {
        assertThatThrownBy { service.prepare(batch, CrowdStrikeDeviceSelection(older, listOf(newest))) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.prepare(batch.copy(adDomain = "different.test"), selection) }
            .isInstanceOf(IllegalArgumentException::class.java)
        verify(exactly = 0) { assets.findCrowdStrikeReplacementCandidates(any(), any()) }
    }
    @Test
    fun `proven retired identity with inventory relationships is preserved for review`() {
        val oldAsset = Asset(id = 1L, name = older.hostname, type = "SERVER", owner = "CrowdStrike Import")
        val newAsset = Asset(id = 2L, name = newest.hostname, type = "SERVER", owner = "CrowdStrike Import")
        stub(CrowdStrikeAssetIdentity(asset = oldAsset, crowdStrikeAid = older.aid, sourceHostname = older.hostname),
            CrowdStrikeAssetIdentity(asset = newAsset, crowdStrikeAid = newest.aid, sourceHostname = newest.hostname))
        val counts = mockk<jakarta.persistence.TypedQuery<Long>>()
        every { counts.setParameter(any<String>(), any()) } returns counts
        every { counts.singleResult } returns 0L
        every { em.createQuery(any<String>(), Long::class.javaObjectType) } returns counts
        val links = mockk<jakarta.persistence.Query>()
        every { links.setParameter(any<String>(), any()) } returns links
        every { links.singleResult } returns 1L
        every { links.resultList } returns emptyList<Any>()
        every { links.executeUpdate() } returns 1
        every { em.createNativeQuery(any<String>()) } returns links
        val replacement = service.prepare(batch, selection)
        service.finish(requireNotNull(replacement.asset), replacement, selection, "test-admin")
        verify(exactly = 0) { deletion.deleteAsset(any(), any(), any(), any()) }
        verify { identities.delete(any()) }
    }

    @Test
    fun `independent AID with same hostname creates separate asset and reimport keeps its binding`() {
        val other = Asset(id = 20L, name = "ARCGIS", type = "SERVER", owner = "Human owner")
        val incoming = newest.copy(hostname = "ARCGIS", instanceId = null, cloudAccountId = null)
        val evidence = CrowdStrikeDeviceSelection(incoming)
        val incomingBatch = batch.copy(hostname = "ARCGIS", cloudInstanceId = null, cloudAccountId = null,
            crowdStrikeAids = setOf(incoming.aid), deviceSelection = evidence)
        val otherBinding = CrowdStrikeAssetIdentity(asset = other, crowdStrikeAid = "aid-other", sourceHostname = "ARCGIS")
        stub(otherBinding)
        val fresh = service.prepare(incomingBatch, evidence)
        assertThat(fresh.asset).isNull()
        assertThat(fresh.duplicates).isEmpty()
        val mine = other.copy(id = 21L)
        val binding = otherBinding.copy(asset = mine, crowdStrikeAid = incoming.aid,
            falconFirstSeenAt = LocalDateTime.ofInstant(incoming.firstSeen, ZoneOffset.UTC))
        stub(otherBinding, binding)
        val repeat = service.prepare(incomingBatch, evidence)
        assertThat(repeat.asset).isSameAs(mine)
        assertThat(repeat.duplicates).isEmpty()
        service.finish(mine, repeat, evidence, "admin")
        verify(exactly = 0) { identities.delete(otherBinding) }
        verify(exactly = 0) { deletion.deleteAsset(any(), any(), any(), any()) }
    }

    private val vmEvidence = com.secman.crowdstrike.dto.CrowdStrikeRejectedCloudIdentity(
        "i-0123456789abcdef0", "123456789012", "VMware, Inc.")
    private val foreign = newest.copy(instanceId = null, cloudAccountId = null, serviceProvider = "AWS_EC2",
        lastSeen = Instant.parse("2026-03-01T00:00:00Z"), rejectedCloudIdentity = vmEvidence)

    private fun foreignBinding(device: CrowdStrikeDeviceRecord = foreign, instance: String? = vmEvidence.instanceId,
        account: String? = vmEvidence.cloudAccountId, firstSeen: Instant? = device.firstSeen): CrowdStrikeAssetIdentity {
        val asset = Asset(id = 7L, name = device.hostname, type = "SERVER", owner = "CrowdStrike Import",
            cloudInstanceId = instance, cloudAccountId = account)
        return CrowdStrikeAssetIdentity(asset = asset, crowdStrikeAid = device.aid, sourceHostname = device.hostname,
            falconFirstSeenAt = firstSeen?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) },
            falconLastSeenAt = LocalDateTime.of(2026, 2, 10, 0, 0),
            identityObservedAt = LocalDateTime.of(2026, 2, 11, 0, 0))
    }

    private fun foreignBatch(device: CrowdStrikeDeviceRecord) = batch.copy(hostname = device.hostname,
        cloudInstanceId = null, cloudAccountId = null, crowdStrikeAids = setOf(device.aid),
        deviceSelection = CrowdStrikeDeviceSelection(device))

    @Test
    fun `foreign EC2 identity stored by an earlier import is cleared and audited without a reset`() {
        val binding = foreignBinding()
        stub(binding)
        val evidence = CrowdStrikeDeviceSelection(foreign)
        val plan = service.prepare(foreignBatch(foreign), evidence)
        assertThat(plan.asset).isSameAs(binding.asset)
        assertThat(plan.foreignIdentityCleared).isTrue()
        assertThat(plan.snapshotChanged).isFalse()
        assertThat(plan.formerInstanceId).isNull()
        val transition = io.mockk.slot<com.secman.domain.CrowdStrikeInstanceTransition>()
        every { em.persist(capture(transition)) } returns Unit
        every { assets.update(any<Asset>()) } answers { firstArg() }
        service.finish(binding.asset, plan, evidence, "admin\nforged")
        assertThat(binding.asset.cloudInstanceId).isNull()
        assertThat(binding.asset.cloudAccountId).isNull()
        assertThat(transition.captured.reason).isEqualTo("FOREIGN_EC2_IDENTITY_CLEARED")
        assertThat(transition.captured.formerInstanceId).isEqualTo(vmEvidence.instanceId)
        assertThat(transition.captured.instanceId).isNull()
        assertThat(transition.captured.actor).doesNotContain("\n")
        verify { assets.update(binding.asset) }
        verify(exactly = 0) { products.deleteByAssetId(any()) }
    }

    @Test
    fun `stored account without instance is cleared when it equals the rejected account`() {
        val binding = foreignBinding(instance = null)
        stub(binding)
        assertThat(service.prepare(foreignBatch(foreign), CrowdStrikeDeviceSelection(foreign)).foreignIdentityCleared).isTrue()
    }

    @Test
    fun `ordinary blank metadata never clears the stored identity`() {
        val noEvidence = foreign.copy(rejectedCloudIdentity = null)
        stub(foreignBinding(noEvidence))
        assertThatThrownBy { service.prepare(foreignBatch(noEvidence), CrowdStrikeDeviceSelection(noEvidence)) }
            .isInstanceOf(CrowdStrikeIdentityConflict::class.java)
    }

    @Test
    fun `unproven foreign identity claims keep the existing rejection`() {
        fun refused(device: CrowdStrikeDeviceRecord, binding: CrowdStrikeAssetIdentity, vararg extra: CrowdStrikeAssetIdentity) {
            stub(binding, *extra)
            assertThatThrownBy { service.prepare(foreignBatch(device), CrowdStrikeDeviceSelection(device)) }
                .isInstanceOf(CrowdStrikeIdentityConflict::class.java)
        }
        fun withMaker(maker: String) = foreign.copy(rejectedCloudIdentity = vmEvidence.copy(systemManufacturer = maker))
        withMaker("Amazon EC2").let { refused(it, foreignBinding(it)) }
        withMaker("Acme Works").let { refused(it, foreignBinding(it)) }
        refused(foreign, foreignBinding(instance = "i-0fedcba9876543210"))
        refused(foreign, foreignBinding(account = "999999999999"))
        refused(foreign, foreignBinding(firstSeen = foreign.firstSeen!!.plusSeconds(60)))
        val binding = foreignBinding()
        refused(foreign, binding, CrowdStrikeAssetIdentity(asset = binding.asset, crowdStrikeAid = "aid-other",
            sourceHostname = foreign.hostname))
    }
}
