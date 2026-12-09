package com.secman.controller

import com.secman.domain.IsmsContextIssue
import com.secman.domain.IsmsInterestedParty
import com.secman.domain.IsmsIssueKind
import com.secman.domain.IsmsResponsibility
import com.secman.domain.IsmsScope
import com.secman.dto.IsmsContextIssueRequest
import com.secman.dto.IsmsDashboardDto
import com.secman.dto.IsmsInterestedPartyRequest
import com.secman.dto.IsmsPage
import com.secman.dto.IsmsResponsibilityRequest
import com.secman.dto.IsmsScopeApprovalRequest
import com.secman.dto.IsmsScopeRequest
import com.secman.repository.UserRepository
import com.secman.service.IsmsContextService
import com.secman.service.IsmsDashboardService
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Put
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication

/**
 * ISMS dashboard, context and scope (clause 4) and roles (5.3). Every ISMS controller is
 * restricted to ADMIN, SECCHAMPION and ISMS_MANAGER; see docs/ISMS.md.
 */
@Controller("/api/isms")
@Secured(IsmsRoles.ADMIN, IsmsRoles.SECCHAMPION, IsmsRoles.ISMS_MANAGER)
@ExecuteOn(TaskExecutors.BLOCKING)
open class IsmsContextController(
    private val contextService: IsmsContextService,
    private val dashboardService: IsmsDashboardService,
    private val userRepository: UserRepository
) {

    @Get("/dashboard")
    open fun dashboard(): IsmsDashboardDto = dashboardService.dashboard()

    /** Owner picker. Usernames only: ISMS roles get no emails or roles from the user directory. */
    @Get("/users")
    open fun users(): List<String> = userRepository.findAssignableUsernames()

    @Get("/scope")
    open fun scope(): IsmsScope = contextService.getScope()

    @Put("/scope")
    open fun saveScope(@Body request: IsmsScopeRequest, authentication: Authentication): IsmsScope =
        contextService.saveScope(request, authentication.name)

    @Post("/scope/approve")
    open fun approveScope(@Body request: IsmsScopeApprovalRequest?, authentication: Authentication): IsmsScope =
        contextService.approveScope(authentication.name, request?.decision, request?.comment, "UI")

    @Get("/context-issues")
    open fun issues(
        @QueryValue kind: IsmsIssueKind?,
        @QueryValue page: Int?,
        @QueryValue size: Int?
    ): IsmsPage<IsmsContextIssue> = contextService.listIssues(kind, page, size)

    @Post("/context-issues")
    open fun createIssue(@Body request: IsmsContextIssueRequest, authentication: Authentication): HttpResponse<IsmsContextIssue> =
        HttpResponse.created(contextService.saveIssue(null, request, authentication.name))

    @Put("/context-issues/{id}")
    open fun updateIssue(@PathVariable id: Long, @Body request: IsmsContextIssueRequest, authentication: Authentication): IsmsContextIssue =
        contextService.saveIssue(id, request, authentication.name)

    /** Deletes the record and answers 204; 404 when it does not exist. */
    @Delete("/context-issues/{id}")
    open fun deleteIssue(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        contextService.deleteIssue(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/interested-parties")
    open fun parties(@QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsInterestedParty> =
        contextService.listParties(page, size)

    @Post("/interested-parties")
    open fun createParty(@Body request: IsmsInterestedPartyRequest, authentication: Authentication): HttpResponse<IsmsInterestedParty> =
        HttpResponse.created(contextService.saveParty(null, request, authentication.name))

    @Put("/interested-parties/{id}")
    open fun updateParty(@PathVariable id: Long, @Body request: IsmsInterestedPartyRequest, authentication: Authentication): IsmsInterestedParty =
        contextService.saveParty(id, request, authentication.name)

    /** Deletes the record and answers 204; 404 when it does not exist. */
    @Delete("/interested-parties/{id}")
    open fun deleteParty(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        contextService.deleteParty(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/responsibilities")
    open fun responsibilities(@QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsResponsibility> =
        contextService.listResponsibilities(page, size)

    @Post("/responsibilities")
    open fun createResponsibility(@Body request: IsmsResponsibilityRequest, authentication: Authentication): HttpResponse<IsmsResponsibility> =
        HttpResponse.created(contextService.saveResponsibility(null, request, authentication.name))

    @Put("/responsibilities/{id}")
    open fun updateResponsibility(
        @PathVariable id: Long,
        @Body request: IsmsResponsibilityRequest,
        authentication: Authentication
    ): IsmsResponsibility = contextService.saveResponsibility(id, request, authentication.name)

    /** Deletes the record and answers 204; 404 when it does not exist. */
    @Delete("/responsibilities/{id}")
    open fun deleteResponsibility(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        contextService.deleteResponsibility(id, authentication.name)
        return HttpResponse.noContent()
    }
}

/** Role names allowed into the ISMS workspace; one place so the controllers cannot drift. */
object IsmsRoles {
    const val ADMIN = "ADMIN"
    const val SECCHAMPION = "SECCHAMPION"
    const val ISMS_MANAGER = "ISMS_MANAGER"
    val ALL = listOf(ADMIN, SECCHAMPION, ISMS_MANAGER)
}
