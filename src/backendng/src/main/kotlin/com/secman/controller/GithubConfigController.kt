package com.secman.controller

import com.secman.domain.GithubAppConfig
import com.secman.service.GithubConnectionService
import com.secman.service.GithubConnectionService.ConnectionNotFoundException
import com.secman.service.GithubConnectionService.InvalidConnectionException
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.*
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.serde.annotation.Serdeable
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.slf4j.LoggerFactory

/**
 * ADMIN-only management of GitHub App **connections** (one App on one GitHub instance; several can be
 * enabled at once). The private key and the webhook secret are encrypted at rest and every response
 * masks them — mirrors [FalconConfigController]. The rules live in [GithubConnectionService], which
 * the MCP connection tools share.
 */
@Controller("/api/github-config")
@Secured("ADMIN")
@ExecuteOn(TaskExecutors.BLOCKING)
open class GithubConfigController(
    private val connections: GithubConnectionService
) {
    private val log = LoggerFactory.getLogger(GithubConfigController::class.java)

    @Serdeable
    data class CreateGithubConfigRequest(
        @NotBlank val appId: String,
        @NotBlank val privateKeyPem: String,
        @Nullable val installationId: String? = null,
        @Nullable val organization: String? = null,
        @Nullable val apiBaseUrl: String? = null,
        @Nullable val displayName: String? = null,
        @Nullable val allowedOrganizations: String? = null,
        @Nullable val ownerDiscoveryEnabled: Boolean? = null,
        @Nullable val webhookSecret: String? = null,
        @Nullable val isActive: Boolean? = null
    )

    @Serdeable
    data class UpdateGithubConfigRequest(
        @Nullable val appId: String? = null,
        @Nullable val privateKeyPem: String? = null,
        @Nullable val installationId: String? = null,
        @Nullable val organization: String? = null,
        @Nullable val apiBaseUrl: String? = null,
        @Nullable val displayName: String? = null,
        @Nullable val allowedOrganizations: String? = null,
        @Nullable val ownerDiscoveryEnabled: Boolean? = null,
        @Nullable val webhookSecret: String? = null,
        @Nullable val isActive: Boolean? = null
    )

    @Serdeable
    data class ErrorResponse(val error: String)

    @Get
    open fun listConfigs(): HttpResponse<List<GithubAppConfig>> = HttpResponse.ok(connections.list())

    @Get("/{id}")
    open fun getConfig(id: Long): HttpResponse<*> = mapConnectionErrors("read", id) { HttpResponse.ok(connections.get(id)) }

    /** Creates a connection; the private key and webhook secret are accepted only here and on update (REST/UI), never over MCP. */
    @Post
    open fun createConfig(@Valid @Body request: CreateGithubConfigRequest, authentication: Authentication): HttpResponse<*> =
        mapConnectionErrors("create", null) {
            val created = connections.create(
                GithubConnectionService.NewConnection(
                    appId = request.appId,
                    privateKeyPem = request.privateKeyPem,
                    installationId = request.installationId,
                    organization = request.organization,
                    apiBaseUrl = request.apiBaseUrl,
                    displayName = request.displayName,
                    allowedOrganizations = request.allowedOrganizations,
                    ownerDiscoveryEnabled = request.ownerDiscoveryEnabled ?: true,
                    webhookSecret = request.webhookSecret,
                    enabled = request.isActive ?: true
                ),
                authentication.name
            )
            HttpResponse.created(created)
        }

    /** Partial update: a masked or omitted secret keeps the stored one, a blank text field clears a pin or filter. */
    @Put("/{id}")
    open fun updateConfig(id: Long, @Valid @Body request: UpdateGithubConfigRequest, authentication: Authentication): HttpResponse<*> =
        mapConnectionErrors("update", id) {
            HttpResponse.ok(
                connections.update(
                    id,
                    GithubConnectionService.ConnectionUpdate(
                        appId = request.appId,
                        privateKeyPem = request.privateKeyPem,
                        installationId = request.installationId,
                        organization = request.organization,
                        apiBaseUrl = request.apiBaseUrl,
                        displayName = request.displayName,
                        allowedOrganizations = request.allowedOrganizations,
                        ownerDiscoveryEnabled = request.ownerDiscoveryEnabled,
                        webhookSecret = request.webhookSecret,
                        enabled = request.isActive
                    ),
                    authentication.name
                )
            )
        }

    /** Removes the connection; its imported repositories stay but lose the link (FK set to null). */
    @Delete("/{id}")
    open fun deleteConfig(id: Long, authentication: Authentication): HttpResponse<*> =
        mapConnectionErrors("delete", id) {
            connections.delete(id, authentication.name)
            HttpResponse.noContent<Any>()
        }

    /** Enables the connection; unlike before, other enabled connections stay enabled. Kept as an alias of `/enable`. */
    @Post("/{id}/activate")
    open fun activateConfig(id: Long, authentication: Authentication): HttpResponse<*> = enableConfig(id, authentication)

    @Post("/{id}/enable")
    open fun enableConfig(id: Long, authentication: Authentication): HttpResponse<*> =
        mapConnectionErrors("enable", id) { HttpResponse.ok(connections.setEnabled(id, true, authentication.name)) }

    @Post("/{id}/disable")
    open fun disableConfig(id: Long, authentication: Authentication): HttpResponse<*> =
        mapConnectionErrors("disable", id) { HttpResponse.ok(connections.setEnabled(id, false, authentication.name)) }

    /** Credential and permission check: lists the installations with granted and missing App permissions. */
    @Post("/{id}/test")
    open fun testConfig(id: Long, authentication: Authentication): HttpResponse<*> =
        mapConnectionErrors("test", id) { HttpResponse.ok(connections.test(id, authentication.name)) }

    /** Runs [block] and turns the service's not-found and validation errors into 404/400; anything else is a generic 500 (detail only in the log). */
    private fun mapConnectionErrors(action: String, id: Long?, block: () -> HttpResponse<*>): HttpResponse<*> =
        try {
            block()
        } catch (e: ConnectionNotFoundException) {
            HttpResponse.notFound(ErrorResponse("GitHub connection not found"))
        } catch (e: InvalidConnectionException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid request"))
        } catch (e: Exception) {
            log.error("Error during GitHub connection {} (id={})", action, id, e)
            HttpResponse.serverError(ErrorResponse("Failed to $action GitHub connection"))
        }
}
