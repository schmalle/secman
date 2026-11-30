package com.secman.service

import com.secman.domain.Asset
import com.secman.domain.Criticality
import com.secman.domain.User
import com.secman.domain.Workgroup
import com.secman.domain.WorkgroupAccessChangedEvent
import com.secman.repository.AssetRepository
import com.secman.repository.UserRepository
import com.secman.repository.WorkgroupAdDomainRepository
import com.secman.repository.WorkgroupAwsAccountRepository
import com.secman.repository.WorkgroupRepository
import io.micronaut.context.event.ApplicationEventPublisher
import jakarta.inject.Singleton
import jakarta.transaction.Transactional

/**
 * Service for Workgroup business logic
 *
 * Handles workgroup CRUD operations, validation, and membership management
 */
@Singleton
open class WorkgroupService(
    private val workgroupRepository: WorkgroupRepository,
    private val userRepository: UserRepository,
    private val assetRepository: AssetRepository,
    private val workgroupAwsAccountRepository: WorkgroupAwsAccountRepository,
    private val workgroupAdDomainRepository: WorkgroupAdDomainRepository,
    private val validationService: WorkgroupValidationService,
    private val workgroupAccessChangedPublisher: ApplicationEventPublisher<WorkgroupAccessChangedEvent>,
    private val catchAllWorkgroupSafetyService: CatchAllWorkgroupSafetyService
) {

    companion object {
        private const val DEVOPS_WORKGROUP_PREFIX = "aws-DevOps-"
    }

    /**
     * Create a new workgroup with validation
     * FR-001, FR-004, FR-006: Create with unique name (case-insensitive)
     * Feature 039: Accept criticality parameter (defaults to MEDIUM if not provided)
     *
     * @param name Workgroup name (1-100 chars, alphanumeric + spaces + hyphens)
     * @param description Optional description (max 512 chars)
     * @param criticality Criticality level (defaults to MEDIUM)
     * @return Created workgroup
     * @throws IllegalArgumentException if name already exists or validation fails
     */
    @Transactional
    open fun createWorkgroup(
        name: String,
        description: String? = null,
        criticality: Criticality = Criticality.MEDIUM,
        creatorUserId: Long? = null,
        ownerEmail: String? = null
    ): Workgroup {
        // Validate name uniqueness (case-insensitive)
        if (workgroupRepository.existsByNameIgnoreCase(name)) {
            throw IllegalArgumentException("Workgroup name already exists (case-insensitive): $name")
        }

        // Name format validation handled by @Pattern annotation on entity
        // Length validation handled by @Size annotation on entity

        val creator = creatorUserId?.let {
            userRepository.findById(it).orElseThrow {
                IllegalArgumentException("Creator user not found: $creatorUserId")
            }
        }

        val normalizedOwnerEmail = normalizeOwnerEmail(ownerEmail)
        val workgroup = Workgroup(
            name = name,
            description = description,
            criticality = criticality,
            createdBy = creator,
            ownerEmail = normalizedOwnerEmail
        )

        if (requiresOwnerToEnable(name, normalizedOwnerEmail)) {
            workgroup.disable("MISSING_OWNER", "CREATE_WORKGROUP")
        }
        return workgroupRepository.save(workgroup)
    }

    /**
     * Create a workgroup and atomically enroll the creator as a member.
     * Used when a non-admin user creates their own workgroup so they retain
     * edit/delete access to it under the member-driven authorization rules.
     *
     * @param name Workgroup name
     * @param description Optional description
     * @param criticality Criticality (defaults to MEDIUM)
     * @param creatorUserId User to add as the first member
     * @return Created workgroup
     */
    @Transactional
    open fun createWorkgroupWithCreator(
        name: String,
        description: String? = null,
        criticality: Criticality = Criticality.MEDIUM,
        creatorUserId: Long,
        ownerEmail: String? = null
    ): Workgroup {
        val workgroup = createWorkgroup(name, description, criticality, creatorUserId, ownerEmail)
        val creator = userRepository.findByIdWithWorkgroups(creatorUserId).orElseThrow {
            IllegalArgumentException("Creator user not found: $creatorUserId")
        }
        creator.workgroups.add(workgroup)
        userRepository.update(creator)
        return workgroup
    }

    /**
     * Update workgroup name, description, criticality, and/or enabled status.
     * FR-002: Allow administrators to edit workgroups
     * Feature 039: Accept criticality parameter
     *
     * @param id Workgroup ID
     * @param name New name (optional, must be unique if provided)
     * @param description New description (optional)
     * @param criticality New criticality level (optional)
     * @return Updated workgroup
     * @throws IllegalArgumentException if workgroup not found or name already exists
     */
    @Transactional
    open fun updateWorkgroup(
        id: Long,
        name: String? = null,
        description: String? = null,
        criticality: Criticality? = null,
        enabled: Boolean? = null,
        ownerEmail: String? = null
    ): Workgroup {
        val workgroup = workgroupRepository.findById(id).orElseThrow {
            IllegalArgumentException("Workgroup not found: $id")
        }
        val previousEnabled = workgroup.enabled

        // If name is being changed, validate uniqueness
        if (name != null && name != workgroup.name) {
            if (workgroupRepository.existsByNameIgnoreCase(name)) {
                throw IllegalArgumentException("Workgroup name already exists (case-insensitive): $name")
            }
            workgroup.name = name
        }

        if (description != null) {
            workgroup.description = description
        }

        if (criticality != null) {
            workgroup.criticality = criticality
        }

        if (ownerEmail != null) {
            workgroup.ownerEmail = normalizeOwnerEmail(ownerEmail)
        }

        when {
            enabled == true && !previousEnabled -> {
                validateWorkgroupRecovery(workgroup, id)
                workgroup.enable()
            }
            requiresOwnerToEnable(workgroup.name, workgroup.ownerEmail) ->
                workgroup.disable("MISSING_OWNER", "UPDATE_WORKGROUP")
            enabled == false -> workgroup.disable("MANUAL", "UPDATE_WORKGROUP")
        }

        val enabledChanged = workgroup.enabled != previousEnabled
        val updated = workgroupRepository.update(workgroup)
        if (enabledChanged) {
            workgroupAccessChangedPublisher.publishEvent(WorkgroupAccessChangedEvent(setOf(id)))
        }
        return updated
    }

    private fun validateWorkgroupRecovery(workgroup: Workgroup, id: Long) {
        require(!(workgroup.awsAccountManaged || requiresOwnerToEnable(workgroup.name, workgroup.ownerEmail)) ||
            !workgroup.ownerEmail.isNullOrBlank()) { "Set a workgroup owner before enabling this workgroup" }
        val userCount = workgroupRepository.countUsersByWorkgroupId(id)
        require(!catchAllWorkgroupSafetyService.exceedsMembershipLimit(userCount)) {
            "Reduce workgroup membership below the safety limit before enabling this workgroup"
        }
        if (workgroup.awsAccountManaged) {
            require(userCount > 0) { "Add a workgroup member before enabling this workgroup" }
            require(workgroupAwsAccountRepository.findByWorkgroupId(id).size == 1) {
                "Link exactly one AWS account before enabling this workgroup"
            }
        }
    }

    private fun normalizeOwnerEmail(ownerEmail: String?): String? =
        ownerEmail?.trim()?.lowercase()?.also {
            require(it.isNotEmpty()) { "Workgroup owner email must not be blank" }
        }

    private fun requiresOwnerToEnable(name: String, ownerEmail: String?): Boolean =
        name.startsWith(DEVOPS_WORKGROUP_PREFIX) && ownerEmail.isNullOrBlank()

    /**
     * Delete workgroup
     * FR-003, FR-026: Delete workgroup and clear all memberships
     *
     * @param id Workgroup ID
     * @throws IllegalArgumentException if workgroup not found
     */
    @Transactional
    open fun deleteWorkgroup(id: Long) {
        val workgroup = workgroupRepository.findById(id).orElseThrow {
            IllegalArgumentException("Workgroup not found: $id")
        }

        clearWorkgroupMemberships(id)
        workgroupRepository.delete(workgroup)
    }

    /**
     * Clear user_workgroups and asset_workgroups join-table rows for a workgroup.
     * Why: Workgroup.users / Workgroup.assets are the inverse side (mappedBy = "workgroups"),
     * so JPA does NOT cascade-remove join-table entries. The owning sides on User and Asset
     * must be mutated and flushed before the workgroup row can be deleted, otherwise
     * MariaDB rejects the parent delete with FK constraint FK6j9r8w7d56uuai13rkudmf8o8.
     */
    private fun clearWorkgroupMemberships(workgroupId: Long) {
        userRepository.findByWorkgroupsIdOrderByUsernameAsc(workgroupId).forEach { user ->
            userRepository.findByIdWithWorkgroups(user.id!!).ifPresent { managed ->
                managed.workgroups.removeIf { it.id == workgroupId }
                userRepository.update(managed)
            }
        }
        assetRepository.findByWorkgroupsIdOrderByNameAsc(workgroupId).forEach { asset ->
            assetRepository.findByIdWithWorkgroups(asset.id!!).ifPresent { managed ->
                managed.workgroups.removeIf { it.id == workgroupId }
                assetRepository.update(managed)
            }
        }
        // Workgroup AWS accounts are owned-side ManyToOne pointing at workgroup,
        // and the FK is ON DELETE CASCADE — but we still flush the orphans here
        // for consistency with users/assets and to avoid stale JPA cache state.
        workgroupAwsAccountRepository.deleteByWorkgroupId(workgroupId)
        workgroupAdDomainRepository.deleteByWorkgroupId(workgroupId)
    }

    /**
     * Assign users to workgroup
     * FR-007: Allow administrators to assign users to workgroups
     * Feature 073: Uses findByIdWithWorkgroups() for LAZY loading support.
     *
     * @param workgroupId Workgroup ID
     * @param userIds List of user IDs to assign
     * @throws IllegalArgumentException if workgroup not found or any user not found
     */
    @Transactional
    open fun assignUsersToWorkgroup(workgroupId: Long, userIds: List<Long>): Boolean {
        val workgroup = workgroupRepository.findById(workgroupId).orElseThrow {
            IllegalArgumentException("Workgroup not found: $workgroupId")
        }

        userIds.forEach { userId ->
            // Feature 073: Use findByIdWithWorkgroups() to load workgroups with LAZY loading
            val user = userRepository.findByIdWithWorkgroups(userId).orElseThrow {
                IllegalArgumentException("User not found: $userId")
            }
            user.workgroups.add(workgroup)
            userRepository.update(user)
        }
        return workgroupId in catchAllWorkgroupSafetyService.enforceAffected(setOf(workgroupId))
    }

    /**
     * Remove user from workgroup
     * FR-008: Allow administrators to remove users from workgroups
     * Feature 073: Uses findByIdWithWorkgroups() for LAZY loading support.
     *
     * @param workgroupId Workgroup ID
     * @param userId User ID
     * @throws IllegalArgumentException if workgroup or user not found, or user not in workgroup
     */
    @Transactional
    open fun removeUserFromWorkgroup(workgroupId: Long, userId: Long) {
        val workgroup = workgroupRepository.findById(workgroupId).orElseThrow {
            IllegalArgumentException("Workgroup not found: $workgroupId")
        }

        // Feature 073: Use findByIdWithWorkgroups() to load workgroups with LAZY loading
        val user = userRepository.findByIdWithWorkgroups(userId).orElseThrow {
            IllegalArgumentException("User not found: $userId")
        }

        if (!user.workgroups.contains(workgroup)) {
            throw IllegalArgumentException("User $userId not found in workgroup $workgroupId")
        }

        user.workgroups.remove(workgroup)
        userRepository.update(user)
    }

    /**
     * Bulk-remove users from a workgroup. Mirrors assignUsersToWorkgroup so the
     * "Assign Users" UI can apply removals in a single round-trip.
     *
     * Idempotent: users that are not in the workgroup are silently skipped.
     * Missing users throw, same as the single-user path, so the controller can
     * return 404 consistently.
     *
     * @return number of users actually removed (excludes skips)
     */
    @Transactional
    open fun removeUsersFromWorkgroup(workgroupId: Long, userIds: List<Long>): Int {
        val workgroup = workgroupRepository.findById(workgroupId).orElseThrow {
            IllegalArgumentException("Workgroup not found: $workgroupId")
        }
        var removed = 0
        userIds.forEach { userId ->
            val user = userRepository.findByIdWithWorkgroups(userId).orElseThrow {
                IllegalArgumentException("User not found: $userId")
            }
            if (user.workgroups.contains(workgroup)) {
                user.workgroups.remove(workgroup)
                userRepository.update(user)
                removed++
            }
        }
        return removed
    }

    /**
     * Assign assets to workgroup
     * FR-011: Allow administrators to assign assets to workgroups
     * Feature 073: Uses findByIdWithWorkgroups() for LAZY loading support.
     *
     * @param workgroupId Workgroup ID
     * @param assetIds List of asset IDs to assign
     * @throws IllegalArgumentException if workgroup not found or any asset not found
     */
    @Transactional
    open fun assignAssetsToWorkgroup(workgroupId: Long, assetIds: List<Long>) {
        val workgroup = workgroupRepository.findById(workgroupId).orElseThrow {
            IllegalArgumentException("Workgroup not found: $workgroupId")
        }


        assetIds.forEach { assetId ->
            // Feature 073: Use findByIdWithWorkgroups() to load workgroups with LAZY loading
            val asset = assetRepository.findByIdWithWorkgroups(assetId).orElseThrow {
                IllegalArgumentException("Asset not found: $assetId")
            }
            asset.workgroups.add(workgroup)
            assetRepository.update(asset)
        }
    }

    /**
     * Remove asset from workgroup
     * FR-012: Allow administrators to remove assets from workgroups
     * Feature 073: Uses findByIdWithWorkgroups() for LAZY loading support.
     *
     * @param workgroupId Workgroup ID
     * @param assetId Asset ID
     * @throws IllegalArgumentException if workgroup or asset not found, or asset not in workgroup
     */
    @Transactional
    open fun removeAssetFromWorkgroup(workgroupId: Long, assetId: Long) {
        val workgroup = workgroupRepository.findById(workgroupId).orElseThrow {
            IllegalArgumentException("Workgroup not found: $workgroupId")
        }

        // Feature 073: Use findByIdWithWorkgroups() to load workgroups with LAZY loading
        val asset = assetRepository.findByIdWithWorkgroups(assetId).orElseThrow {
            IllegalArgumentException("Asset not found: $assetId")
        }

        if (!asset.workgroups.contains(workgroup)) {
            throw IllegalArgumentException("Asset $assetId not found in workgroup $workgroupId")
        }

        asset.workgroups.remove(workgroup)
        assetRepository.update(asset)
    }

    /**
     * Bulk-remove assets from a workgroup. Mirrors assignAssetsToWorkgroup so the
     * "Manage Assets" UI can apply removals in a single round-trip.
     *
     * Idempotent: assets that are not in the workgroup are silently skipped and
     * counted as "skipped" by the caller. Missing assets throw, same as the
     * single-asset path, so the controller can return 404 consistently.
     *
     * @return number of assets actually removed (excludes skips)
     */
    @Transactional
    open fun removeAssetsFromWorkgroup(workgroupId: Long, assetIds: List<Long>): Int {
        val workgroup = workgroupRepository.findById(workgroupId).orElseThrow {
            IllegalArgumentException("Workgroup not found: $workgroupId")
        }
        var removed = 0
        assetIds.forEach { assetId ->
            val asset = assetRepository.findByIdWithWorkgroups(assetId).orElseThrow {
                IllegalArgumentException("Asset not found: $assetId")
            }
            if (asset.workgroups.contains(workgroup)) {
                asset.workgroups.remove(workgroup)
                assetRepository.update(asset)
                removed++
            }
        }
        return removed
    }

    /**
     * Get all workgroups
     * FR-005: Provide list view of all workgroups
     *
     * @return List of all workgroups
     */
    open fun listAllWorkgroups(): List<Workgroup> {
        return workgroupRepository.findAll()
    }

    /**
     * Get workgroup by ID with details
     * FR-003: Get workgroup details including counts
     *
     * @param id Workgroup ID
     * @return Workgroup with loaded relationships
     * @throws IllegalArgumentException if workgroup not found
     */
    open fun getWorkgroupById(id: Long): Workgroup {
        return workgroupRepository.findById(id).orElseThrow {
            IllegalArgumentException("Workgroup not found: $id")
        }
    }

    // Feature 040: Nested Workgroups - Hierarchy Operations

    /**
     * Create a child workgroup under a parent
     * Feature 040: Nested Workgroups (User Story 1)
     *
     * @param parentId ID of parent workgroup
     * @param name Child workgroup name (must be unique among siblings)
     * @param description Optional description
     * @return Created child workgroup
     * @throws IllegalArgumentException if parent not found
     * @throws ValidationException if depth limit exceeded or name conflict
     */
    @Transactional
    open fun createChildWorkgroup(
        parentId: Long,
        name: String,
        description: String? = null,
        creatorUserId: Long? = null
    ): Workgroup {
        val parent = workgroupRepository.findById(parentId).orElseThrow {
            IllegalArgumentException("Parent workgroup not found: $parentId")
        }

        // Validate depth limit
        validationService.validateDepthLimit(parent)

        // Validate sibling uniqueness
        validationService.validateSiblingUniqueness(name, parent)

        val creator = creatorUserId?.let {
            userRepository.findById(it).orElseThrow {
                IllegalArgumentException("Creator user not found: $creatorUserId")
            }
        }

        val child = Workgroup(
            name = name,
            description = description,
            parent = parent,
            createdBy = creator
        )

        return workgroupRepository.save(child)
    }

    /**
     * Move a workgroup to a new parent
     * Feature 040: Nested Workgroups (User Story 3)
     *
     * @param workgroupId ID of workgroup to move
     * @param newParentId ID of new parent (null to move to root level)
     * @return Updated workgroup
     * @throws IllegalArgumentException if workgroup or parent not found
     * @throws ValidationException if move would violate constraints
     */
    @Transactional
    open fun moveWorkgroup(workgroupId: Long, newParentId: Long?): Workgroup {
        val workgroup = workgroupRepository.findById(workgroupId).orElseThrow {
            IllegalArgumentException("Workgroup not found: $workgroupId")
        }

        val newParent = if (newParentId != null) {
            workgroupRepository.findById(newParentId).orElseThrow {
                IllegalArgumentException("New parent workgroup not found: $newParentId")
            }
        } else {
            null
        }

        // Validate move operation
        validationService.validateMove(workgroup, newParent)

        workgroup.parent = newParent
        return workgroupRepository.update(workgroup)
    }

    /**
     * Delete a workgroup and promote its children to grandparent
     * Feature 040: Nested Workgroups (User Story 4)
     *
     * @param workgroupId ID of workgroup to delete
     * @throws IllegalArgumentException if workgroup not found
     */
    @Transactional
    open fun deleteWorkgroupWithPromotion(workgroupId: Long) {
        val workgroup = workgroupRepository.findById(workgroupId).orElseThrow {
            IllegalArgumentException("Workgroup not found: $workgroupId")
        }

        val grandparent = workgroup.parent

        // Promote all children to grandparent level
        workgroup.children.forEach { child ->
            child.parent = grandparent
            workgroupRepository.update(child)
        }

        clearWorkgroupMemberships(workgroupId)
        workgroupRepository.delete(workgroup)
    }

    /**
     * Get all direct children of a workgroup
     * Feature 040: Nested Workgroups (User Story 2)
     *
     * @param parentId ID of parent workgroup
     * @return List of direct children
     */
    open fun getChildren(parentId: Long): List<Workgroup> {
        val parent = workgroupRepository.findById(parentId).orElseThrow {
            IllegalArgumentException("Parent workgroup not found: $parentId")
        }
        return workgroupRepository.findByParent(parent)
    }

    /**
     * Get all root-level workgroups (no parent)
     * Feature 040: Nested Workgroups (User Story 2)
     *
     * @return List of root-level workgroups
     */
    open fun getRootWorkgroups(): List<Workgroup> {
        return workgroupRepository.findRootLevelWorkgroups()
    }

    /**
     * Get all ancestors from root to immediate parent
     * Feature 040: Nested Workgroups (User Story 5)
     *
     * @param workgroupId ID of workgroup
     * @return List of ancestors (root first, immediate parent last)
     */
    open fun getAncestors(workgroupId: Long): List<Workgroup> {
        val workgroup = workgroupRepository.findById(workgroupId).orElseThrow {
            IllegalArgumentException("Workgroup not found: $workgroupId")
        }
        return workgroup.getAncestors()
    }

    /**
     * Get all descendants (entire subtree)
     * Feature 040: Nested Workgroups (User Story 2)
     *
     * @param workgroupId ID of root workgroup
     * @return List of all descendants
     */
    open fun getDescendants(workgroupId: Long): List<Workgroup> {
        return workgroupRepository.findAllDescendants(workgroupId)
    }
}
