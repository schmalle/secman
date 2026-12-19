package com.secman.controller

import com.secman.domain.GithubRepoAlertException
import com.secman.repository.GithubRepoAlertExceptionRepository
import com.secman.repository.GithubRepositoryRepository
import com.secman.service.CSVGithubOwnerEmailMappingParser
import com.secman.service.GithubOwnerEmailDiscoveryService
import com.secman.service.GithubOwnerEmailMappingService
import com.secman.service.GithubRepoImportService
import com.secman.service.GithubRepositoryFilter
import com.secman.service.GithubRepositoryQueryService
import com.secman.service.GithubSummaryDto
import io.micronaut.core.annotation.Nullable
import io.micronaut.data.model.Pageable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.*
import io.micronaut.http.multipart.CompletedFileUpload
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import io.micronaut.serde.annotation.Serdeable
import io.micronaut.transaction.annotation.Transactional
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant

/**
 * GitHub repository inventory.
 *
 * - `GET /api/github/repositories` — the Vulnerability Management → GitHub
 *   view, paginated (`page`/`size`/`sort` query params) with optional
 *   `search` across full name/owner/owner email. ADMIN/VULN/SECCHAMPION
 *   (mirrors Dependabot alerts).
 * - `GET /api/github/repositories/summary` — critical/high/total counts
 *   across all repositories, independent of pagination/search.
 *   ADMIN/VULN/SECCHAMPION.
 * - `PUT /api/github/repositories/{id}/owner-email` — maintain the alert
 *   recipient. ADMIN/VULN.
 * - `POST /api/github/import` — run the GitHub App import. ADMIN/VULN.
 * - `GET|POST|DELETE /api/github/repo-alert-exceptions` — exceptions from the
 *   30-day non-decrease alerting. Read: ADMIN/VULN/SECCHAMPION; write: ADMIN/VULN.
 * - `GET|POST|PUT|DELETE /api/github/owner-email-mappings` — default owner
 *   (org/user login) -> email mappings, auto-filling `ownerEmail` for repos
 *   that don't have one set. Read: ADMIN/VULN/SECCHAMPION; write: ADMIN/VULN.
 * - `POST /api/github/owner-email-mappings/upload-csv` — bulk-create the
 *   above from a CSV of `owner,email` rows. ADMIN/VULN.
 */
@Controller("/api/github")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
open class GithubRepositoryController(
    private val githubRepositoryRepository: GithubRepositoryRepository,
    private val exceptionRepository: GithubRepoAlertExceptionRepository,
    private val importService: GithubRepoImportService,
    private val queryService: GithubRepositoryQueryService,
    private val ownerEmailMappingService: GithubOwnerEmailMappingService,
    private val ownerEmailMappingCsvParser: CSVGithubOwnerEmailMappingParser,
    private val ownerEmailDiscoveryService: GithubOwnerEmailDiscoveryService
) {
    private val log = LoggerFactory.getLogger(GithubRepositoryController::class.java)

    companion object {
        private const val MAX_MAPPING_CSV_SIZE = 10 * 1024 * 1024L // 10MB
    }

    @Serdeable
    data class GithubRepositorySummaryDto(
        val criticalTotal: Long,
        val highTotal: Long,
        val totalCount: Long
    )

    @Serdeable
    data class UpdateOwnerEmailRequest(@Nullable val ownerEmail: String? = null)

    @Serdeable
    data class GithubOwnerEmailMappingDto(
        val id: Long,
        val owner: String,
        val email: String,
        val repoCount: Long,
        val createdBy: String,
        val createdAt: Instant,
        val updatedAt: Instant
    )

    @Serdeable
    data class CreateOwnerEmailMappingRequest(@NotBlank val owner: String, @NotBlank val email: String)

    @Serdeable
    data class UpdateOwnerEmailMappingRequest(@NotBlank val email: String)

    @Serdeable
    data class DiscoverOwnerEmailMappingsRequest(val dryRun: Boolean = false)

    @Serdeable
    data class CreateExceptionRequest(
        val githubRepositoryId: Long,
        @NotBlank val reason: String,
        @Nullable val expirationDate: Instant? = null
    )

    @Serdeable
    data class ErrorResponse(val error: String)

    private val emailRegex = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

    /**
     * Paged inventory. Filters (all optional): `instance` (web host), `status` (OK, DISABLED, FORBIDDEN,
     * ERROR, UNKNOWN), `unowned` (no notification email yet), `minSeverity` (critical|high|medium|low),
     * `q` / `search` (full name, owner, owner email), `includeRemoved`. Existing callers that send only
     * `search`, `page`, `size` and `sort` keep working.
     */
    @Get("/repositories")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun listRepositories(
        @Nullable @QueryValue search: String?,
        @Nullable @QueryValue q: String?,
        @Nullable @QueryValue instance: String?,
        @Nullable @QueryValue status: String?,
        @Nullable @QueryValue unowned: Boolean?,
        @Nullable @QueryValue minSeverity: String?,
        @Nullable @QueryValue includeRemoved: Boolean?,
        pageable: Pageable
    ): HttpResponse<*> {
        val filter = GithubRepositoryFilter(
            instance = instance, status = status, unowned = unowned ?: false, minSeverity = minSeverity,
            search = q ?: search, includeRemoved = includeRemoved ?: false
        )
        val page = try {
            queryService.search(filter, pageable)
        } catch (e: GithubRepositoryQueryService.InvalidFilterException) {
            return HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid filter"))
        }
        return HttpResponse.ok(
            mapOf(
                "content" to page.content,
                "totalElements" to page.totalSize,
                "totalPages" to page.totalPages,
                "size" to page.size,
                "number" to page.pageNumber
            )
        )
    }

    @Get("/repositories/{id}")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun getRepository(id: Long): HttpResponse<*> =
        queryService.get(id)?.let { HttpResponse.ok(it) } ?: HttpResponse.notFound(ErrorResponse("Repository not found"))

    /** Totals per instance and severity plus the number of unowned and not-OK repositories. */
    @Get("/summary")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun githubSummary(): HttpResponse<GithubSummaryDto> = HttpResponse.ok(queryService.summary())

    @Get("/repositories/summary")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    @Transactional(readOnly = true)
    open fun repositoriesSummary(): HttpResponse<GithubRepositorySummaryDto> {
        return HttpResponse.ok(
            GithubRepositorySummaryDto(
                criticalTotal = githubRepositoryRepository.sumCriticalCount(),
                highTotal = githubRepositoryRepository.sumHighCount(),
                totalCount = githubRepositoryRepository.count()
            )
        )
    }

    /** Open alerts of one repository (REST read for the UI; `severity` narrows to one level). */
    @Get("/repositories/{id}/alerts")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun listRepositoryAlerts(id: Long, @Nullable @QueryValue severity: String?): HttpResponse<*> {
        val alerts = try {
            queryService.alertsOf(id, severity)
        } catch (e: GithubRepositoryQueryService.InvalidFilterException) {
            return HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid filter"))
        }
        return alerts?.let { HttpResponse.ok(it) } ?: HttpResponse.notFound(ErrorResponse("Repository not found"))
    }

    @Put("/repositories/{id}/owner-email")
    @Secured("ADMIN", "VULN")
    @Transactional
    open fun updateOwnerEmail(
        id: Long,
        @Body request: UpdateOwnerEmailRequest,
        authentication: Authentication
    ): HttpResponse<*> {
        val repo = githubRepositoryRepository.findById(id).orElse(null)
            ?: return HttpResponse.notFound(ErrorResponse("Repository not found"))

        val email = request.ownerEmail?.trim()?.takeIf { it.isNotBlank() }
        if (email != null && !emailRegex.matches(email)) {
            return HttpResponse.badRequest(ErrorResponse("Invalid email address"))
        }
        repo.ownerEmail = email?.lowercase()
        val saved = githubRepositoryRepository.update(repo)
        log.info("Owner email for {} set to {} by {}", saved.fullName, saved.ownerEmail ?: "(none)", authentication.name)
        return HttpResponse.ok(mapOf("id" to saved.id, "ownerEmail" to saved.ownerEmail))
    }

    @Post("/import")
    @Secured("ADMIN", "VULN")
    open fun importRepositories(authentication: Authentication): HttpResponse<*> {
        log.info("GitHub repo import triggered by {}", authentication.name)
        return try {
            HttpResponse.ok(importService.importRepositories())
        } catch (e: IllegalStateException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "No enabled GitHub App connection"))
        } catch (e: Exception) {
            log.error("GitHub repo import failed", e)
            HttpResponse.serverError(ErrorResponse("Import failed"))
        }
    }

    @Get("/repo-alert-exceptions")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    @Transactional(readOnly = true)
    open fun listExceptions(): HttpResponse<List<GithubRepoAlertException>> {
        return HttpResponse.ok(exceptionRepository.findAll().sortedByDescending { it.createdAt })
    }

    @Post("/repo-alert-exceptions")
    @Secured("ADMIN", "VULN")
    @Transactional
    open fun createException(
        @Valid @Body request: CreateExceptionRequest,
        authentication: Authentication
    ): HttpResponse<*> {
        val repo = githubRepositoryRepository.findById(request.githubRepositoryId).orElse(null)
            ?: return HttpResponse.badRequest(ErrorResponse("Repository not found"))
        if (request.reason.isBlank()) {
            return HttpResponse.badRequest(ErrorResponse("Reason is required"))
        }
        if (request.expirationDate != null && !request.expirationDate.isAfter(Instant.now())) {
            return HttpResponse.badRequest(ErrorResponse("Expiration date must be in the future"))
        }
        val exception = exceptionRepository.save(
            GithubRepoAlertException(
                githubRepositoryId = repo.id!!,
                reason = request.reason.trim(),
                expirationDate = request.expirationDate,
                createdBy = authentication.name,
                createdAt = Instant.now()
            )
        )
        log.info("GitHub repo alert exception created for {} by {}", repo.fullName, authentication.name)
        return HttpResponse.created(exception)
    }

    @Delete("/repo-alert-exceptions/{id}")
    @Secured("ADMIN", "VULN")
    @Transactional
    open fun deleteException(id: Long, authentication: Authentication): HttpResponse<*> {
        val exception = exceptionRepository.findById(id).orElse(null)
            ?: return HttpResponse.notFound(ErrorResponse("Exception not found"))
        exceptionRepository.delete(exception)
        log.info("GitHub repo alert exception {} deleted by {}", id, authentication.name)
        return HttpResponse.noContent<Any>()
    }

    @Get("/owner-email-mappings")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun listOwnerEmailMappings(): HttpResponse<List<GithubOwnerEmailMappingDto>> {
        val dtos = ownerEmailMappingService.list().map { m ->
            GithubOwnerEmailMappingDto(
                id = m.id!!,
                owner = m.owner,
                email = m.email,
                repoCount = ownerEmailMappingService.repoCountFor(m.owner),
                createdBy = m.createdBy,
                createdAt = m.createdAt,
                updatedAt = m.updatedAt
            )
        }
        return HttpResponse.ok(dtos)
    }

    @Post("/owner-email-mappings")
    @Secured("ADMIN", "VULN")
    open fun createOwnerEmailMapping(
        @Valid @Body request: CreateOwnerEmailMappingRequest,
        authentication: Authentication
    ): HttpResponse<*> {
        return try {
            val mapping = ownerEmailMappingService.create(request.owner, request.email, authentication.name)
            HttpResponse.created(
                GithubOwnerEmailMappingDto(
                    id = mapping.id!!,
                    owner = mapping.owner,
                    email = mapping.email,
                    repoCount = ownerEmailMappingService.repoCountFor(mapping.owner),
                    createdBy = mapping.createdBy,
                    createdAt = mapping.createdAt,
                    updatedAt = mapping.updatedAt
                )
            )
        } catch (e: GithubOwnerEmailMappingService.DuplicateOwnerException) {
            HttpResponse.status<ErrorResponse>(HttpStatus.CONFLICT).body(ErrorResponse(e.message ?: "Duplicate owner"))
        } catch (e: GithubOwnerEmailMappingService.InvalidEmailException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid email address"))
        }
    }

    @Put("/owner-email-mappings/{id}")
    @Secured("ADMIN", "VULN")
    open fun updateOwnerEmailMapping(
        id: Long,
        @Valid @Body request: UpdateOwnerEmailMappingRequest
    ): HttpResponse<*> {
        return try {
            val mapping = ownerEmailMappingService.update(id, request.email)
            HttpResponse.ok(
                GithubOwnerEmailMappingDto(
                    id = mapping.id!!,
                    owner = mapping.owner,
                    email = mapping.email,
                    repoCount = ownerEmailMappingService.repoCountFor(mapping.owner),
                    createdBy = mapping.createdBy,
                    createdAt = mapping.createdAt,
                    updatedAt = mapping.updatedAt
                )
            )
        } catch (e: GithubOwnerEmailMappingService.NotFoundException) {
            HttpResponse.notFound(ErrorResponse(e.message ?: "Mapping not found"))
        } catch (e: GithubOwnerEmailMappingService.InvalidEmailException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid email address"))
        }
    }

    @Delete("/owner-email-mappings/{id}")
    @Secured("ADMIN", "VULN")
    open fun deleteOwnerEmailMapping(id: Long): HttpResponse<*> {
        return try {
            ownerEmailMappingService.delete(id)
            HttpResponse.noContent<Any>()
        } catch (e: GithubOwnerEmailMappingService.NotFoundException) {
            HttpResponse.notFound(ErrorResponse(e.message ?: "Mapping not found"))
        }
    }

    @Post("/owner-email-mappings/discover")
    @Secured("ADMIN", "VULN")
    open fun discoverOwnerEmailMappings(
        @Body request: DiscoverOwnerEmailMappingsRequest,
        authentication: Authentication
    ): HttpResponse<*> {
        log.info("GitHub owner email discovery triggered by {} (dryRun={})", authentication.name, request.dryRun)
        return try {
            HttpResponse.ok(ownerEmailDiscoveryService.discover(request.dryRun, authentication.name))
        } catch (e: IllegalStateException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "No enabled GitHub App connection"))
        } catch (e: Exception) {
            log.error("GitHub owner email discovery failed", e)
            HttpResponse.serverError(ErrorResponse(e.message ?: "Discovery failed"))
        }
    }

    @Post("/owner-email-mappings/upload-csv")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Secured("ADMIN", "VULN")
    open fun uploadOwnerEmailMappingsCsv(
        @Part csvFile: CompletedFileUpload,
        authentication: Authentication
    ): HttpResponse<*> {
        return try {
            if (csvFile.size > MAX_MAPPING_CSV_SIZE) {
                return HttpResponse.status<ErrorResponse>(HttpStatus.REQUEST_ENTITY_TOO_LARGE)
                    .body(ErrorResponse("File size exceeds maximum limit of ${MAX_MAPPING_CSV_SIZE / 1024 / 1024}MB"))
            }
            val filename = csvFile.filename.orEmpty()
            if (!filename.lowercase().endsWith(".csv")) {
                return HttpResponse.badRequest(ErrorResponse("Only .csv files are supported"))
            }
            if (csvFile.size == 0L) {
                return HttpResponse.badRequest(ErrorResponse("Empty file uploaded"))
            }

            val tempPath = try {
                val attrs = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
                Files.createTempFile("gh_owner_email_csv_", ".csv", attrs)
            } catch (e: UnsupportedOperationException) {
                Files.createTempFile("gh_owner_email_csv_", ".csv")
            }
            try {
                csvFile.inputStream.use { input ->
                    Files.newOutputStream(tempPath).use { output -> input.copyTo(output) }
                }
                val result = ownerEmailMappingCsvParser.parse(tempPath.toFile(), authentication.name)
                HttpResponse.ok(result)
            } finally {
                Files.deleteIfExists(tempPath)
            }
        } catch (e: IllegalArgumentException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid CSV format"))
        } catch (e: IOException) {
            HttpResponse.status<ErrorResponse>(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse("Failed to read CSV file"))
        }
    }
}
