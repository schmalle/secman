package com.secman.repository

import com.secman.domain.Asset
import com.secman.domain.AwsAccountSharing
import com.secman.domain.Criticality
import com.secman.domain.MappingStatus
import com.secman.domain.User
import com.secman.domain.UserMapping
import com.secman.domain.Workgroup
import com.secman.domain.WorkgroupAwsAccount
import com.secman.dto.UpdateUserMappingRequest
import com.secman.service.AssetFilterService
import com.secman.service.UserMappingService
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestDataFactory
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

@MicronautTest(environments = ["test"], transactional = false, startApplication = false)
open class AssetRepositoryEnabledWorkgroupAccessTest : BaseIntegrationTest() {

    @Inject
    lateinit var assetRepository: AssetRepository

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var workgroupRepository: WorkgroupRepository

    @Inject
    lateinit var assetFilterService: AssetFilterService

    @Inject
    lateinit var mappingRepository: UserMappingRepository

    @Inject
    lateinit var userMappings: UserMappingService

    @Inject
    lateinit var sharingRepository: AwsAccountSharingRepository

    @Inject
    lateinit var workgroupAccounts: WorkgroupAwsAccountRepository

    private val assets = mutableListOf<Asset>()
    private var user: User? = null
    private val workgroups = mutableListOf<Workgroup>()

    @AfterEach
    fun tearDown() {
        assets.forEach { assetRepository.deleteById(it.id!!) }
        user?.let { userRepository.deleteById(it.id!!) }
        workgroups.forEach { workgroupRepository.deleteById(it.id!!) }
        assets.clear()
        user = null
        workgroups.clear()
    }

    @Test
    fun `disabled membership is denied while enabled membership and personal provenance remain allowed`() {
        val suffix = System.nanoTime()
        val enabled = workgroupRepository.save(
            Workgroup(name = "enabled-access-$suffix", criticality = Criticality.MEDIUM)
        )
        val disabled = workgroupRepository.save(
            Workgroup(name = "disabled-access-$suffix", criticality = Criticality.MEDIUM, enabled = false)
        )
        workgroups += listOf(enabled, disabled)

        val member = TestDataFactory.createRegularUser(
            username = "enabled-access-user-$suffix",
            email = "enabled-access-user-$suffix@example.test"
        ).apply {
            workgroups = mutableSetOf(enabled, disabled)
        }
        user = userRepository.save(member)

        val disabledOnly = saveAsset("a-disabled-only-$suffix", disabled)
        val enabledMembership = saveAsset("b-enabled-membership-$suffix", enabled)
        val manualCreator = saveAsset("c-manual-creator-$suffix", disabled).also {
            it.manualCreator = user
            assetRepository.update(it)
        }
        val scanUploader = saveAsset("d-scan-uploader-$suffix", disabled).also {
            it.scanUploader = user
            assetRepository.update(it)
        }

        val accessible = assetRepository.findAccessibleByWorkgroupMembership(user!!.id!!)

        assertThat(accessible.map { it.id }).containsExactly(
            enabledMembership.id
        )
        assertThat(accessible.map { it.id }).doesNotContain(disabledOnly.id, manualCreator.id, scanUploader.id)
    }

    @Test
    fun `only enabled member workgroups make empty accounts available`() {
        val suffix = System.nanoTime()
        val group = workgroupRepository.save(Workgroup(name = "empty-account-$suffix"))
        workgroups += group
        val member = userRepository.save(TestDataFactory.createRegularUser(
            username = "empty-account-$suffix", email = "empty-account-$suffix@example.test"
        ).apply { workgroups = mutableSetOf(group) })
        user = member
        val id = requireNotNull(member.id)
        val grant = workgroupAccounts.save(WorkgroupAwsAccount(workgroup = group, awsAccountId = "123456789012", createdBy = null))
        try {
            assertThat(assetFilterService.getAccessibleAwsAccountIds(id, member.email))
                .containsExactly(grant.awsAccountId)
            assertThat(assetFilterService.hasAccountVulnsView(id, member.email, listOf("USER"))).isTrue()

            group.enabled = false
            workgroupRepository.update(group)
            assertThat(assetFilterService.getAccessibleAwsAccountIds(id, member.email)).isEmpty()
            assertThat(assetFilterService.hasAccountVulnsView(id, member.email, listOf("USER"))).isFalse()
        } finally {
            workgroupAccounts.delete(grant)
        }
    }

    @Test
    fun `renamed AWS mapping owner and share recipient keep only their authorized accounts`() {
        val suffix = System.nanoTime()
        val oldEmail = "aws-owner-$suffix@example.test"
        val owner = userRepository.save(TestDataFactory.createRegularUser(
            username = "aws-owner-$suffix", email = oldEmail
        ))
        val recipient = userRepository.save(TestDataFactory.createRegularUser(
            username = "aws-recipient-$suffix", email = "aws-recipient-$suffix@example.test"
        ))
        val account = "123456789012"
        val mapping = mappingRepository.save(UserMapping(email = oldEmail, awsAccountId = account, domain = null))
        val share = sharingRepository.save(AwsAccountSharing(
            sourceUser = owner, targetUser = recipient, createdBy = owner,
            selectedAwsAccountIds = mutableSetOf(account)
        ))
        val asset = assetRepository.save(TestDataFactory.createAsset(
            name = "aws-owner-asset-$suffix", owner = "test-owner"
        ).apply { cloudAccountId = account }).also { assets += it }
        var newEmailHolder: User? = null
        try {
            userMappings.updateMapping(owner.id!!, mapping.id!!, UpdateUserMappingRequest(oldEmail, account, null, null))
            val bound = mappingRepository.findById(mapping.id!!).orElseThrow()
            assertThat(bound.user?.id).isEqualTo(owner.id)
            assertThat(bound.status).isEqualTo(MappingStatus.ACTIVE)

            owner.email = "aws-owner-renamed-$suffix@example.test"
            userRepository.update(owner)
            val replacement = userRepository.save(TestDataFactory.createRegularUser(
                username = "aws-email-holder-$suffix", email = oldEmail
            ))
            newEmailHolder = replacement

            assertThat(mappingRepository.findDistinctAwsAccountIdByEmail(owner.email)).containsExactly(account)
            assertThat(mappingRepository.findDistinctAwsAccountIdByEmail(oldEmail)).isEmpty()
            assertThat(sharingRepository.findSharedAwsAccountIdsByTargetUserId(recipient.id!!)).containsExactly(account)
            assertThat(assetRepository.countAccessibleById(asset.id!!, owner.id!!, owner.email)).isEqualTo(1)
            assertThat(assetRepository.countAccessibleById(asset.id!!, recipient.id!!, recipient.email)).isEqualTo(1)
            assertThat(assetRepository.countAccessibleById(asset.id!!, replacement.id!!, oldEmail)).isZero()
        } finally {
            sharingRepository.delete(share)
            mappingRepository.delete(mapping)
            newEmailHolder?.id?.let(userRepository::deleteById)
            userRepository.deleteById(recipient.id!!)
            userRepository.deleteById(owner.id!!)
        }
    }

    private fun saveAsset(name: String, workgroup: Workgroup): Asset {
        val asset = TestDataFactory.createAsset(name = name, owner = "import-$name").apply {
            workgroups = mutableSetOf(workgroup)
        }
        return assetRepository.save(asset).also { assets += it }
    }
}
