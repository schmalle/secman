package com.secman.controller

import com.secman.service.CSVGithubIdentityLinkParser
import com.secman.service.GithubIdentityLinkService
import com.secman.service.GithubIdentityRow
import com.secman.service.GithubOwnerDiscoveryService
import com.secman.service.GithubRepoContactService
import com.secman.service.OwnerDiscoveryRequest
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
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * Owner resolution for GitHub repositories (design 7.1, R21 to R25).
 *
 * - `POST /api/github/owner-discovery/jobs` (ADMIN, VULN): runs the discovery synchronously for at most
 *   `limit` due repositories (default 200, at most 1000) or the given `repositoryIds` (at most 200). One
 *   run at a time per backend instance (in-process guard): a second call answers 409.
 * - `GET /api/github/repositories/{id}/contacts` and `POST .../contacts/{cid}/{confirm,reject}`
 *   (ADMIN, VULN, SECCHAMPION); every decision is audited with actor, target and outcome.
 * - `GET|POST|DELETE /api/github/identity-links[/{id}]`, `POST .../import` (rows as JSON) and `POST .../upload-csv` (ADMIN).
 */
@Controller("/api/github")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
open class GithubOwnerDiscoveryController(
    private val discovery: GithubOwnerDiscoveryService,
    private val contactService: GithubRepoContactService,
    private val identities: GithubIdentityLinkService,
    private val identityCsv: CSVGithubIdentityLinkParser
) {
    private val log = LoggerFactory.getLogger(GithubOwnerDiscoveryController::class.java)

    /** Body of `POST /api/github/owner-discovery/jobs`. */
    @Serdeable
    data class DiscoveryJobRequest(val dryRun: Boolean = false, @Nullable val repositoryIds: List<Long>? = null, @Nullable val limit: Int? = null)

    /** Body of `POST /api/github/identity-links`. */
    @Serdeable
    data class IdentityLinkRequest(val instance: String, val login: String, val email: String)

    /** Error body shared by the endpoints of this controller. */
    /** Body of `POST /api/github/identity-links/import`: at most 1000 rows. */
    @Serdeable
    data class IdentityLinkImportRequest(val rows: List<GithubIdentityRow> = emptyList())

    @Serdeable
    data class ErrorResponse(val error: String)

    /** Runs the owner discovery on demand: a bounded batch of due repositories or the given ids. */
    @Post("/owner-discovery/jobs")
    @Secured("ADMIN", "VULN")
    open fun startDiscovery(@Body request: DiscoveryJobRequest, authentication: Authentication): HttpResponse<*> {
        val ids = request.repositoryIds
        if (ids != null && (ids.isEmpty() || ids.size > MAX_EXPLICIT_IDS || ids.any { it <= 0 })) {
            return HttpResponse.badRequest(ErrorResponse("repositoryIds must hold 1 to $MAX_EXPLICIT_IDS positive ids"))
        }
        val limit = (request.limit ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        return try {
            HttpResponse.ok(discovery.discover(OwnerDiscoveryRequest(request.dryRun, ids, authentication.name, limit)))
        } catch (e: GithubOwnerDiscoveryService.AlreadyRunningException) {
            HttpResponse.status<ErrorResponse>(HttpStatus.CONFLICT).body(ErrorResponse("An owner discovery is already running"))
        } catch (e: IllegalStateException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "Owner discovery is not available"))
        } catch (e: Exception) {
            log.error("GitHub owner discovery failed", e)
            HttpResponse.serverError(ErrorResponse("Owner discovery failed"))
        }
    }

    @Get("/repositories/{id}/contacts")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun listContacts(id: Long): HttpResponse<*> =
        contactService.list(id)?.let { HttpResponse.ok(it) } ?: HttpResponse.notFound(ErrorResponse("Repository not found"))

    @Post("/repositories/{id}/contacts/{contactId}/confirm")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun confirmContact(id: Long, contactId: Long, authentication: Authentication): HttpResponse<*> = decide(id, contactId, true, authentication)

    @Post("/repositories/{id}/contacts/{contactId}/reject")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun rejectContact(id: Long, contactId: Long, authentication: Authentication): HttpResponse<*> = decide(id, contactId, false, authentication)

    private fun decide(id: Long, contactId: Long, confirm: Boolean, authentication: Authentication): HttpResponse<*> =
        contactService.decide(id, contactId, confirm, authentication.name)?.let { HttpResponse.ok(it) }
            ?: HttpResponse.notFound(ErrorResponse("Contact not found"))

    /** Pages the identity links for the admin tab. */
    @Get("/identity-links")
    @Secured("ADMIN")
    open fun listIdentityLinks(@Nullable @QueryValue search: String?, pageable: Pageable): HttpResponse<*> {
        val page = identities.list(search, pageable)
        return HttpResponse.ok(
            mapOf("content" to page.content, "totalElements" to page.totalSize, "totalPages" to page.totalPages, "size" to page.size, "number" to page.pageNumber)
        )
    }

    /** Creates or updates the manual link for one login. */
    @Post("/identity-links")
    @Secured("ADMIN")
    open fun createIdentityLink(@Valid @Body request: IdentityLinkRequest, authentication: Authentication): HttpResponse<*> = try {
        HttpResponse.created(identities.createManual(request.instance, request.login, request.email, authentication.name))
    } catch (e: GithubIdentityLinkService.InvalidIdentityException) {
        HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid identity link"))
    }

    /** Removes one identity link; 404 when it is gone. */
    @Delete("/identity-links/{id}")
    @Secured("ADMIN")
    open fun deleteIdentityLink(id: Long, authentication: Authentication): HttpResponse<*> = try {
        identities.delete(id, authentication.name)
        HttpResponse.noContent<Any>()
    } catch (e: GithubIdentityLinkService.NotFoundException) {
        HttpResponse.notFound(ErrorResponse(e.message ?: "Identity link not found"))
    }

    /** The JSON form of the CSV upload for the CLI: at most 1000 rows, invalid rows are reported by number. */
    @Post("/identity-links/import")
    @Secured("ADMIN")
    open fun importIdentityLinks(@Body request: IdentityLinkImportRequest, authentication: Authentication): HttpResponse<*> = try {
        HttpResponse.ok(identities.importRows(request.rows, authentication.name))
    } catch (e: GithubIdentityLinkService.InvalidIdentityException) {
        HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid import"))
    }

    /** CSV `instance,login,email`, at most 5000 rows and 2 MB; extension, content type and size are checked before parsing. */
    @Post("/identity-links/upload-csv")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Secured("ADMIN")
    open fun uploadIdentityLinksCsv(@Part csvFile: CompletedFileUpload, authentication: Authentication): HttpResponse<*> {
        rejectUpload(csvFile)?.let { return it }
        val tempPath = try {
            Files.createTempFile("gh_identity_csv_", ".csv", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } catch (e: UnsupportedOperationException) {
            Files.createTempFile("gh_identity_csv_", ".csv")
        }
        return try {
            csvFile.inputStream.use { input -> Files.newOutputStream(tempPath).use { input.copyTo(it) } }
            HttpResponse.ok(identityCsv.parse(tempPath.toFile(), authentication.name))
        } catch (e: IllegalArgumentException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid CSV format"))
        } catch (e: IOException) {
            HttpResponse.serverError(ErrorResponse("Failed to read CSV file"))
        } finally {
            Files.deleteIfExists(tempPath)
        }
    }

    private fun rejectUpload(file: CompletedFileUpload): HttpResponse<*>? = when {
        file.size > MAX_CSV_BYTES -> HttpResponse.status<ErrorResponse>(HttpStatus.REQUEST_ENTITY_TOO_LARGE).body(ErrorResponse("File size exceeds the limit of 2MB"))
        file.size == 0L -> HttpResponse.badRequest(ErrorResponse("Empty file uploaded"))
        !file.filename.orEmpty().lowercase().endsWith(".csv") -> HttpResponse.badRequest(ErrorResponse("Only .csv files are supported"))
        file.contentType.map { it.name.lowercase() }.orElse("text/csv") !in CSV_TYPES -> HttpResponse.badRequest(ErrorResponse("Unsupported content type"))
        else -> null
    }

    private companion object {
        const val DEFAULT_LIMIT = 200
        const val MAX_LIMIT = 1000
        const val MAX_EXPLICIT_IDS = 200
        const val MAX_CSV_BYTES = 2L * 1024 * 1024
        val CSV_TYPES = setOf("text/csv", "text/plain", "application/csv", "application/vnd.ms-excel", "application/octet-stream")
    }
}
