package com.secman.repository

import com.secman.domain.GithubAppConfig
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import java.util.*

@Repository
interface GithubAppConfigRepository : JpaRepository<GithubAppConfig, Long> {

    /** Enabled (`true`) or disabled connections. Any number of connections may be enabled. */
    fun findByIsActive(isActive: Boolean): List<GithubAppConfig>

    /** The connection of one App on one instance (unique). */
    fun findByInstanceHostAndAppId(instanceHost: String, appId: String): Optional<GithubAppConfig>
}
