package com.secman.service

import com.secman.domain.GithubOwnerEmailMapping
import com.secman.repository.GithubOwnerEmailMappingRepository
import com.secman.repository.GithubRepositoryRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory

/**
 * CRUD for [GithubOwnerEmailMapping], the default owner->email mapping. A mapping is the ORG_MAPPING
 * source (MEDIUM) of the owner resolution: it becomes a candidate contact at the next owner
 * discovery and never writes [com.secman.domain.GithubRepository.ownerEmail], which stays the manual
 * override. (Earlier versions copied the address into `ownerEmail` on import and on mapping changes.)
 */
@Singleton
open class GithubOwnerEmailMappingService(
    private val mappingRepository: GithubOwnerEmailMappingRepository,
    private val githubRepositoryRepository: GithubRepositoryRepository
) {
    private val log = LoggerFactory.getLogger(GithubOwnerEmailMappingService::class.java)

    private val emailRegex = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

    class DuplicateOwnerException(owner: String) : IllegalStateException("A mapping for owner '$owner' already exists")
    class InvalidEmailException(email: String) : IllegalArgumentException("Invalid email address: $email")
    class NotFoundException(id: Long) : NoSuchElementException("Mapping $id not found")

    @Transactional
    open fun list(): List<GithubOwnerEmailMapping> = mappingRepository.findAll().sortedBy { it.owner.lowercase() }

    fun repoCountFor(owner: String): Long = githubRepositoryRepository.countByOwnerIgnoreCase(owner)

    @Transactional
    open fun create(owner: String, email: String, actor: String): GithubOwnerEmailMapping {
        val trimmedOwner = owner.trim()
        val normalizedEmail = validateAndNormalize(email)

        if (mappingRepository.findByOwnerIgnoreCase(trimmedOwner).isPresent) {
            throw DuplicateOwnerException(trimmedOwner)
        }

        val saved = mappingRepository.save(
            GithubOwnerEmailMapping(
                owner = trimmedOwner,
                email = normalizedEmail,
                createdBy = actor
            )
        )
        log.info("GitHub owner email mapping created: {} -> {} by {}", trimmedOwner, normalizedEmail, actor)
        return saved
    }

    @Transactional
    open fun update(id: Long, email: String): GithubOwnerEmailMapping {
        val mapping = mappingRepository.findById(id).orElseThrow { NotFoundException(id) }
        val normalizedEmail = validateAndNormalize(email)

        mapping.email = normalizedEmail
        mapping.updatedAt = java.time.Instant.now()
        val saved = mappingRepository.update(mapping)
        log.info("GitHub owner email mapping {} updated to {}", mapping.owner, normalizedEmail)
        return saved
    }

    @Transactional
    open fun delete(id: Long) {
        val mapping = mappingRepository.findById(id).orElseThrow { NotFoundException(id) }
        mappingRepository.delete(mapping)
        log.info("GitHub owner email mapping for {} deleted", mapping.owner)
    }

    private fun validateAndNormalize(email: String): String {
        val trimmed = email.trim()
        if (!emailRegex.matches(trimmed)) {
            throw InvalidEmailException(email)
        }
        return trimmed.lowercase()
    }
}
