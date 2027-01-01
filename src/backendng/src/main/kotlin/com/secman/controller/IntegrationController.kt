package com.secman.controller

import com.secman.domain.IntegrationAttachment
import com.secman.dto.*
import com.secman.service.*
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.*
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import java.time.Instant

@Controller("/api/integrations/v1")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
open class IntegrationController(
    private val admin: IntegrationAdminService,
    private val reads: IntegrationReadService,
    private val scans: IntegrationScanService,
    private val health: IntegrationHealthNotifier,
    private val direct: IntegrationDirectRunService,
    private val privacy: IntegrationPrivacyNotificationService,
    private val targets: IntegrationScanTargetService
) {
    @Get("/scanners")
    open fun scanners(authentication: Authentication) = reads.scanners(authentication)

    @Post("/scanners")
    @Secured("ADMIN")
    open fun createScanner(@Body request: IntegrationScannerRequest, authentication: Authentication) =
        admin.saveScanner(null, request, authentication)

    @Put("/scanners/{id}")
    @Secured("ADMIN")
    open fun updateScanner(@PathVariable id: Long, @Body request: IntegrationScannerRequest, authentication: Authentication) =
        admin.saveScanner(id, request, authentication)

    @Get("/binding-target")
    @Secured("ADMIN")
    open fun bindingTarget(@Nullable @QueryValue assetId: Long?, @Nullable @QueryValue githubRepositoryId: Long?,
                           authentication: Authentication) =
        reads.bindingTarget(IntegrationSubjectRequest(assetId, githubRepositoryId), authentication)

    @Post("/scanners/{id}/subjects")
    @Secured("ADMIN")
    open fun bind(@PathVariable id: Long, @Body request: IntegrationSubjectRequest, authentication: Authentication) =
        reads.subject(admin.bind(id, request, authentication), authentication)

    @Get("/scanners/{id}/subjects")
    open fun subjects(@PathVariable id: Long, @QueryValue(defaultValue = "0") page: Int,
                      @QueryValue(defaultValue = "100") size: Int, authentication: Authentication) =
        reads.subjects(id, page, size, authentication)

    /** One authorized subject by ID: the same stored-record scope as the listing, 404 outside it. */
    @Get("/subjects/{id}")
    open fun subject(@PathVariable id: Long, authentication: Authentication) = reads.subject(id, authentication)

    /** Limits and supported sources/modes; carries no data, so any authenticated caller may read it. */
    @Get("/capabilities")
    open fun capabilities() = reads.capabilities()

    @Post("/runs")
    open fun submit(@Body request: IntegrationRunRequest, authentication: Authentication) =
        scans.submit(request, authentication).also(health::completed)

    /** Personal-data inventory mail to DPMANAGER users; scanner service user and asset access checked in the service. */
    @Post("/privacy-notifications")
    open fun privacyNotification(@Body request: IntegrationPrivacyNotificationRequest, authentication: Authentication) =
        privacy.send(request, authentication)

    /** Direct web-check import; role-gated here, asset access enforced in the service. */
    @Post("/direct-runs")
    @Secured("ADMIN", "VULN")
    open fun submitDirect(@Body request: DirectIntegrationRunRequest, authentication: Authentication) =
        direct.submit(request, authentication).also {
            health.completed(IntegrationRunAck(it.runId, it.scannerId, it.subjectId, it.status, it.accepted, it.resolved, it.replayed))
        }

    @Get("/summary")
    open fun summary(authentication: Authentication) = reads.summary(authentication)

    @Get("/web-exposure/summary")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun webExposureSummary(authentication: Authentication) =
        reads.webExposureSummary(authentication)

    @Get("/web-exposures")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun webExposures(
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "100") size: Int,
        @Nullable @QueryValue reachability: String?,
        @Nullable @QueryValue assetId: Long?,
        authentication: Authentication
    ) = reads.webExposures(page, size, WebExposureFilter(reachability, assetId), authentication)

    @Get("/web-components")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun webComponents(
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "100") size: Int,
        @Nullable @QueryValue category: String?,
        @Nullable @QueryValue(defaultValue = "OPEN") state: String?,
        @Nullable @QueryValue search: String?,
        @Nullable @QueryValue assetId: Long?,
        @QueryValue(defaultValue = "false") includeHistorical: Boolean,
        authentication: Authentication
    ) = reads.webComponents(page, size, WebComponentFilter(category, state, search, assetId, includeHistorical), authentication)

    @Get("/scan-targets")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun scanTargets(
        @QueryValue(defaultValue = "pqc") mode: String,
        @Nullable @QueryValue state: String?,
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "100") size: Int,
        @Nullable @QueryValue awsIps: String?,
        @QueryValue(defaultValue = "false") includeUnscannable: Boolean,
        authentication: Authentication
    ) = targets.targets(mode, state, page, size, authentication, awsIps, includeUnscannable)

    @Get("/privacy-summaries")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun privacySummaries(
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "100") size: Int,
        @Nullable @QueryValue category: String?,
        @Nullable @QueryValue potential: Boolean?,
        @Nullable @QueryValue assetId: Long?,
        authentication: Authentication
    ) = reads.privacySummaries(page, size, PrivacySummaryFilter(category, potential, assetId), authentication)

    @Get("/runs/{id}")
    open fun run(@PathVariable id: Long, authentication: Authentication) = reads.run(id, authentication)

    @Get("/runs/{id}/screenshots/{screenshotId}")
    open fun screenshot(@PathVariable id: Long, @PathVariable screenshotId: Long, authentication: Authentication) =
        download(reads.screenshot(id, screenshotId, authentication))

    @Get("/runs")
    open fun runs(@QueryValue(defaultValue = "0") page: Int, @QueryValue(defaultValue = "100") size: Int,
                  @Nullable @QueryValue scannerId: Long?, @Nullable @QueryValue subjectId: Long?,
                  @Nullable @QueryValue assetId: Long?, @Nullable @QueryValue status: String?,
                  @Nullable @QueryValue since: Instant?, authentication: Authentication) =
        reads.runs(page, size, IntegrationRunFilter(scannerId, subjectId, assetId, status, since), authentication)

    @Get("/findings")
    open fun findings(@QueryValue(defaultValue = "0") page: Int, @QueryValue(defaultValue = "100") size: Int,
                      @Nullable @QueryValue scannerId: Long?, @Nullable @QueryValue subjectId: Long?,
                      @Nullable @QueryValue githubRepositoryId: Long?, @Nullable @QueryValue source: String?,
                      @Nullable @QueryValue owner: String?, @Nullable @QueryValue severity: String?,
                      @Nullable @QueryValue state: String?, @Nullable @QueryValue search: String?,
                      @QueryValue(defaultValue = "false") includeHistorical: Boolean,
                      @Nullable @QueryValue assetId: Long?, @Nullable @QueryValue ruleId: String?,
                      @Nullable @QueryValue cwe: String?, @Nullable @QueryValue owasp: String?,
                      @Nullable @QueryValue validation: String?, @Nullable @QueryValue suppressed: Boolean?,
                      authentication: Authentication) =
        reads.findings(page, size, IntegrationFindingFilter(scannerId, subjectId, githubRepositoryId, source, owner,
            severity, state, search, includeHistorical, assetId, ruleId, cwe, owasp, validation, suppressed), authentication)

    @Get("/findings/{id}")
    open fun finding(@PathVariable id: Long, authentication: Authentication) = reads.finding(id, authentication)

    @Get("/findings/{id}/attachments/{attachmentId}")
    open fun attachment(@PathVariable id: Long, @PathVariable attachmentId: Long, authentication: Authentication) =
        download(reads.attachment(id, attachmentId, authentication))

    private fun download(attachment: IntegrationAttachment): HttpResponse<ByteArray> =
        HttpResponse.ok(attachment.content).contentType(attachment.contentType)
            .header("X-Content-Type-Options", "nosniff")
            .header("Content-Disposition", "attachment; filename=\"" + attachment.fileName + "\"")
            .header("Cache-Control", "private, no-store")
}
