package com.secman.controller

import com.secman.dto.IsmsMyInvitationDto
import com.secman.dto.IsmsReviewEmailRequest
import com.secman.dto.IsmsReviewEmailResultDto
import com.secman.dto.IsmsReviewParticipantDto
import com.secman.dto.IsmsReviewRecipientDto
import com.secman.dto.IsmsReviewResponseRequest
import com.secman.service.IsmsReviewMailService
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication

/**
 * Management review mail and responses. The literal paths `recipients` and `my-invitations`
 * are more specific than `/management-reviews/{id}` in IsmsImprovementController, which Micronaut
 * resolves in their favour; IsmsReviewMailIntegrationTest proves it.
 */
@Controller("/api/isms")
@Secured(IsmsRoles.ADMIN, IsmsRoles.SECCHAMPION, IsmsRoles.ISMS_MANAGER)
@ExecuteOn(TaskExecutors.BLOCKING)
open class IsmsReviewMailController(private val mailService: IsmsReviewMailService) {

    @Get("/management-reviews/recipients")
    open fun recipients(): List<IsmsReviewRecipientDto> = mailService.recipients()

    @Get("/management-reviews/my-invitations")
    open fun myInvitations(authentication: Authentication): List<IsmsMyInvitationDto> =
        mailService.myInvitations(authentication.name)

    @Post("/management-reviews/{id}/email")
    open fun send(@PathVariable id: Long, @Body request: IsmsReviewEmailRequest, authentication: Authentication): IsmsReviewEmailResultDto =
        mailService.send(id, request, authentication.name)

    @Get("/management-reviews/{id}/participants")
    open fun participants(@PathVariable id: Long): List<IsmsReviewParticipantDto> = mailService.participants(id)

    @Post("/management-reviews/{id}/response")
    open fun respond(@PathVariable id: Long, @Body request: IsmsReviewResponseRequest, authentication: Authentication): HttpResponse<Void> {
        mailService.respond(id, request, authentication.name)
        return HttpResponse.noContent()
    }
}
