package com.secman.controller

import com.secman.dto.AwsPublicIpFilter
import com.secman.service.awsip.AwsPublicIpImportService
import com.secman.service.awsip.AwsPublicIpParser
import com.secman.service.awsip.AwsPublicIpReadService
import com.secman.service.logSafe
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Consumes
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Error
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Part
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Produces
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.http.multipart.CompletedFileUpload
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import org.slf4j.LoggerFactory

/** The AWS public IP register: ADMIN imports, ADMIN/VULN/SECCHAMPION read within their asset scope. */
@Controller("/api/aws-public-ips")
@Secured("ADMIN", "VULN", "SECCHAMPION")
@ExecuteOn(TaskExecutors.BLOCKING)
open class AwsPublicIpController(
    private val imports: AwsPublicIpImportService,
    private val reads: AwsPublicIpReadService
) {
    private companion object {
        const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    }

    private val log = LoggerFactory.getLogger(AwsPublicIpController::class.java)

    /** Preview unless `dryRun` is explicitly false. */
    @Post("/import")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Secured("ADMIN")
    open fun import(
        @Part csvFile: CompletedFileUpload,
        @Nullable @Part("dryRun") dryRunPart: String?,
        @Nullable @Part("allowMassRetire") massRetirePart: String?,
        @Nullable @QueryValue("dryRun") dryRunQuery: String?,
        @Nullable @QueryValue("allowMassRetire") massRetireQuery: String?,
        authentication: Authentication
    ): HttpResponse<*> {
        validate(csvFile, authentication)
        // Anything but an explicit value keeps the safe default.
        val dryRun = !"false".equals(dryRunPart ?: dryRunQuery, ignoreCase = true)
        val massRetire = "true".equals(massRetirePart ?: massRetireQuery, ignoreCase = true)
        return HttpResponse.ok(imports.import(csvFile.bytes, dryRun, massRetire, authentication))
    }

    private fun validate(file: CompletedFileUpload, auth: Authentication) {
        val type = file.contentType.map { it.toString() }.orElse("")
        val reason = when {
            file.size > AwsPublicIpParser.MAX_BYTES -> "File exceeds 5 MB"
            !file.filename.orEmpty().lowercase().endsWith(".csv") -> "Expected a .csv file"
            listOf("csv", "text", "octet-stream").none { type.contains(it, ignoreCase = true) } ->
                "Unsupported CSV content type"
            file.size == 0L -> "Empty file uploaded"
            else -> return
        }
        log.warn("AWS public IP upload rejected: actor={} reason={} outcome=rejected", logSafe(auth.name), reason)
        val status = if (file.size > AwsPublicIpParser.MAX_BYTES) HttpStatus.REQUEST_ENTITY_TOO_LARGE
        else HttpStatus.BAD_REQUEST
        throw HttpStatusException(status, reason)
    }

    @Get
    open fun list(
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "50") size: Int,
        @Nullable @QueryValue state: String?,
        @Nullable @QueryValue accountId: String?,
        @Nullable @QueryValue scannable: Boolean?,
        @Nullable @QueryValue search: String?,
        authentication: Authentication
    ) = reads.list(page, size, AwsPublicIpFilter(state, accountId, scannable, search), authentication)

    @Get("/export")
    @Produces(XLSX)
    open fun export(
        @Nullable @QueryValue state: String?,
        @Nullable @QueryValue accountId: String?,
        @Nullable @QueryValue scannable: Boolean?,
        @Nullable @QueryValue search: String?,
        authentication: Authentication
    ): HttpResponse<ByteArray> = HttpResponse
        .ok(reads.export(AwsPublicIpFilter(state, accountId, scannable, search), authentication))
        .header("Content-Disposition", "attachment; filename=\"aws-public-ips.xlsx\"")

    @Error(exception = HttpStatusException::class)
    fun failure(e: HttpStatusException): HttpResponse<Map<String, String>> =
        HttpResponse.status<Map<String, String>>(e.status).contentType(MediaType.APPLICATION_JSON_TYPE)
            .body(mapOf("error" to (e.message ?: "Request failed")))
}
