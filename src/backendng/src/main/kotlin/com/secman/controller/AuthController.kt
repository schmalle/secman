package com.secman.controller

import com.secman.security.UserView
import com.secman.domain.User
import com.secman.repository.AwsAccountSharingRepository
import com.secman.repository.UserMappingRepository
import com.secman.repository.UserProfilePictureRepository
import com.secman.repository.UserRepository
import com.secman.repository.WorkgroupRepository
import com.secman.service.ActiveUserTracker
import com.secman.service.AssetFilterService
import com.secman.service.AuthCookieService
import com.secman.service.InputValidationService
import com.secman.service.TrustedProxyResolver
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.*
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.authentication.UsernamePasswordCredentials
import io.micronaut.security.rules.SecurityRule
import com.secman.security.SecmanTokenIssuer
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Inject
import jakarta.transaction.Transactional
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import com.github.benmanes.caffeine.cache.Caffeine
import java.time.Instant
import java.util.*
import java.util.concurrent.TimeUnit

@Controller("/api/auth")
open class AuthController(
    private val userRepository: UserRepository,
    private val assetFilterService: AssetFilterService,
    private val userMappingRepository: UserMappingRepository,
    private val awsAccountSharingRepository: AwsAccountSharingRepository,
    private val workgroupRepository: WorkgroupRepository,
    private val tokenIssuer: SecmanTokenIssuer,
    private val inputValidationService: InputValidationService,
    private val authCookieService: AuthCookieService,
    private val activeUserTracker: ActiveUserTracker,
    private val profilePictureRepository: UserProfilePictureRepository,
    private val trustedProxyResolver: TrustedProxyResolver
) {

    private val passwordEncoder = BCryptPasswordEncoder()
    private val logger = LoggerFactory.getLogger(AuthController::class.java)

    // Login rate limiting with automatic TTL eviction. Two counters: failures per
    // (username, client address) pair, so a remote caller cannot lock out someone else's
    // account, and failures per client address, so one address cannot spray passwords across
    // many usernames.
    // shortcut: counters are per process, so N backend instances allow N times the limit and a restart
    // resets them; move them to the database when we run more than one instance.
    // Uses Caffeine cache to prevent unbounded memory growth and ensure entries expire
    // after the lockout window, even under sustained enumeration attacks.
    private data class LoginAttemptRecord(val count: Int, val firstAttemptAt: Instant)
    private val loginAttempts = Caffeine.newBuilder()
        .expireAfterWrite(15, TimeUnit.MINUTES)
        .maximumSize(10_000)
        .build<String, LoginAttemptRecord>()
    private val clientLoginAttempts = Caffeine.newBuilder()
        .expireAfterWrite(15, TimeUnit.MINUTES)
        .maximumSize(10_000)
        .build<String, LoginAttemptRecord>()
    private val maxLoginAttempts = 5
    private val maxFailedLoginsPerClient = 30
    private val lockoutDurationSeconds = 900L // 15 minutes

    private fun isLoginLocked(
        key: String,
        cache: com.github.benmanes.caffeine.cache.Cache<String, LoginAttemptRecord>,
        limit: Int
    ): Boolean {
        val record = cache.getIfPresent(key) ?: return false
        if (record.count >= limit) {
            val elapsed = java.time.Duration.between(record.firstAttemptAt, Instant.now()).seconds
            if (elapsed < lockoutDurationSeconds) {
                return true
            }
            // Lockout expired, reset
            cache.invalidate(key)
        }
        return false
    }

    private fun recordFailedLogin(key: String, cache: com.github.benmanes.caffeine.cache.Cache<String, LoginAttemptRecord>) {
        val existing = cache.getIfPresent(key)
        if (existing == null) {
            cache.put(key, LoginAttemptRecord(1, Instant.now()))
        } else {
            val elapsed = java.time.Duration.between(existing.firstAttemptAt, Instant.now()).seconds
            if (elapsed >= lockoutDurationSeconds) {
                cache.put(key, LoginAttemptRecord(1, Instant.now()))
            } else {
                cache.put(key, LoginAttemptRecord(existing.count + 1, existing.firstAttemptAt))
            }
        }
    }

    private fun clearFailedLogins(key: String) {
        loginAttempts.invalidate(key)
    }

    private fun recordFailedLogin(accountKey: String, clientIp: String) {
        recordFailedLogin(accountKey, loginAttempts)
        recordFailedLogin(clientIp, clientLoginAttempts)
    }

    /**
     * Client address for login throttling only, never for authorization. X-Forwarded-For is
     * believed only when the TCP peer is a trusted proxy (see [TrustedProxyResolver]).
     */
    private fun clientAddress(request: HttpRequest<*>): String {
        val forwarded = request.headers.get("X-Forwarded-For")?.takeIf { it.length <= 256 }
        return trustedProxyResolver.resolveClientAddress(request.remoteAddress.address, forwarded)
    }

    @Serdeable
    data class LoginRequest(
        val username: String,
        val password: String
    )

    @Serdeable
    data class MfaRequiredResponse(
        val mfaRequired: Boolean = true,
        val username: String
    )

    @Serdeable
    data class LoginResponse(
        val id: Long,
        val username: String,
        val email: String,
        val roles: List<String>,
        val workgroupCount: Long = 0,
        val awsAccountCount: Long = 0,
        val domainCount: Long = 0
    )

    @Serdeable
    data class StatusResponse(
        val id: Long,
        val username: String,
        val email: String,
        val roles: List<String>,
        val workgroupCount: Long = 0,
        val awsAccountCount: Long = 0,
        val domainCount: Long = 0,
        // (Layout.astro) and feeds window.currentUser, so it is the single channel that keeps the
        // header avatar fresh everywhere. hasProfilePicture must gate the <img> - an
        // unconditional request would 404 on every page for users without a picture.
        val hasProfilePicture: Boolean = false,
        val profilePictureUpdatedAt: java.time.Instant? = null,
        val accountVulnsAvailable: Boolean = false,
        /** True while this request runs in [UserView]. */
        val userView: Boolean = false,
        /** True for a SECCHAMPION, who may switch views. */
        val canSwitchView: Boolean = false
    )

    @Serdeable
    data class ActivitySummaryResponse(
        val activeUsers: Int,
        val windowSeconds: Long,
        val generatedAt: String
    )

    @Post("/login")
    @Secured(SecurityRule.IS_ANONYMOUS)
    @Transactional
    open fun login(@Valid @Body loginRequest: LoginRequest, request: HttpRequest<*>): HttpResponse<*> {
        if (loginRequest.username.isBlank() || loginRequest.password.isBlank()) {
            return HttpResponse.badRequest(mapOf("error" to "Username and password are required"))
        }
        
        // Validate username format
        val usernameValidation = inputValidationService.validateName(loginRequest.username, "Username")
        if (!usernameValidation.isValid) {
            return HttpResponse.badRequest(mapOf("error" to usernameValidation.errorMessage))
        }
        
        // Validate password length (basic check, don't reveal too much)
        if (loginRequest.password.length > 200) {
            return HttpResponse.badRequest(mapOf("error" to "Invalid credentials"))
        }
        
        // Check for potential injection attempts
        if (inputValidationService.containsCommandInjection(loginRequest.username) ||
            inputValidationService.containsPathTraversal(loginRequest.username)) {
            // Log the attempt but return generic error
            return HttpResponse.unauthorized<Any>().body(mapOf("error" to "Invalid credentials"))
        }

        // Rate limiting: per (username, client address) pair and per client address
        val clientIp = clientAddress(request)
        val rateLimitKey = "${loginRequest.username.lowercase()}|$clientIp"
        val accountLocked = isLoginLocked(rateLimitKey, loginAttempts, maxLoginAttempts)
        val clientLocked = isLoginLocked(clientIp, clientLoginAttempts, maxFailedLoginsPerClient)
        if (accountLocked || clientLocked) {
            logger.warn(
                "Login rate limit exceeded: outcome=rejected limit={} client={} user={}",
                if (accountLocked) "account" else "client", clientIp,
                loginRequest.username.replace(Regex("[\\r\\n]"), "_")
            )
            return HttpResponse.status<Any>(io.micronaut.http.HttpStatus.TOO_MANY_REQUESTS)
                .body(mapOf("error" to "Too many failed login attempts. Please try again later."))
        }

        val userOptional = userRepository.findByUsername(loginRequest.username)
        
        if (userOptional.isEmpty) {
            recordFailedLogin(rateLimitKey, clientIp)
            return HttpResponse.unauthorized<Any>().body(mapOf("error" to "Invalid credentials"))
        }

        val user = userOptional.get()
        
        if (!user.enabled || !passwordEncoder.matches(loginRequest.password, user.passwordHash)) {
            recordFailedLogin(rateLimitKey, clientIp)
            return HttpResponse.unauthorized<Any>().body(mapOf("error" to "Invalid credentials"))
        }

        // Successful login - clear failed attempts
        clearFailedLogins(rateLimitKey)

        // Check if MFA is required - do NOT issue JWT until MFA is completed
        if (user.mfaEnabled) {
            logger.info("MFA required for user: {}", user.username)
            return HttpResponse.ok(MfaRequiredResponse(username = user.username))
        }

        // Generate JWT token
        val tokenOptional = tokenIssuer.issue(user)
        
        if (tokenOptional.isEmpty) {
            return HttpResponse.serverError<Any>().body(mapOf("error" to "Failed to generate token"))
        }

        // Update last login timestamp
        user.lastLogin = Instant.now()
        userRepository.update(user)

        val token = tokenOptional.get()

        val directAwsCount = userMappingRepository.countDistinctAwsAccountsByEmail(user.email)
        val sharedAwsCount = awsAccountSharingRepository.countByTargetUserId(user.id!!)

        val response = LoginResponse(
            id = user.id!!,
            username = user.username,
            email = user.email,
            roles = user.roles.map { it.name },
            workgroupCount = workgroupRepository.countDirectWorkgroupsByUserEmail(user.email),
            awsAccountCount = directAwsCount + sharedAwsCount,
            domainCount = userMappingRepository.countDistinctDomainsByEmail(user.email)
        )

        activeUserTracker.markActive(user.username)

        // Set JWT in HttpOnly secure cookie (primary auth mechanism)
        return HttpResponse.ok(response).cookie(authCookieService.createAuthCookie(token))
    }

    @Post("/logout")
    @Secured(SecurityRule.IS_AUTHENTICATED)
    fun logout(authentication: Authentication): HttpResponse<*> {
        activeUserTracker.remove(authentication.name)
        // Clear the auth cookie by setting an expired cookie
        return HttpResponse.ok(mapOf("message" to "Logged out successfully"))
            .cookie(authCookieService.createLogoutCookie())
    }

    /**
     * Clear the auth session cookie without requiring authentication.
     * Used by the frontend before initiating OAuth flows to prevent stale-cookie login loops.
     */
    @Post("/clear-session")
    @Secured(SecurityRule.IS_ANONYMOUS)
    fun clearSession(): HttpResponse<*> {
        return HttpResponse.ok(mapOf("message" to "Session cleared"))
            .cookie(authCookieService.createLogoutCookie())
    }

    @Get("/status")
    @Secured(SecurityRule.IS_AUTHENTICATED)
    fun status(authentication: Authentication): HttpResponse<*> {
        val row = userRepository.findAuthStatusRows(authentication.name).firstOrNull()
            ?: return HttpResponse.unauthorized<Any>().body(mapOf("error" to "User not found"))
        val userId = (row[0] as Number).toLong()
        val pictureUpdatedAt = row[7] as java.time.Instant?

        val liveRoles = userRepository.findIdentityRows(userId).mapNotNull { (it[3] as? Enum<*>)?.name }
        val userView = UserView.isActive()
        val roles = if (userView) UserView.reduce(liveRoles) else liveRoles
        val response = StatusResponse(
            id = userId,
            username = row[1] as String,
            email = row[2] as String,
            // Same projection the identity rule uses; the role collection is never hydrated.
            roles = roles,
            workgroupCount = (row[5] as Number).toLong(),
            awsAccountCount = (row[3] as Number).toLong() + (row[4] as Number).toLong(),
            domainCount = (row[6] as Number).toLong(),
            accountVulnsAvailable = assetFilterService.hasAccountVulnsView(userId, row[2] as String, roles),
            hasProfilePicture = pictureUpdatedAt != null,
            profilePictureUpdatedAt = pictureUpdatedAt,
            userView = userView,
            canSwitchView = "SECCHAMPION" in liveRoles
        )

        return HttpResponse.ok(response)
    }

    @Get("/activity-summary")
    @Secured("ADMIN")
    fun activitySummary(): HttpResponse<ActivitySummaryResponse> {
        return HttpResponse.ok(
            ActivitySummaryResponse(
                activeUsers = activeUserTracker.countActiveUsers(),
                windowSeconds = activeUserTracker.activeWindow.seconds,
                generatedAt = Instant.now().toString()
            )
        )
    }

    @Serdeable
    data class RefreshResponse(
        val success: Boolean = true,
        val expiresIn: Int = 28800  // 8 hours in seconds
    )

    @Serdeable
    data class HeartbeatResponse(
        val status: String = "ok",
        val timestamp: Long = System.currentTimeMillis()
    )

    /**
     * Refresh the current JWT token.
     * Issues a new token with extended expiration if the current token is still valid.
     */
    @Post("/refresh")
    @Secured(SecurityRule.IS_AUTHENTICATED)
    fun refresh(authentication: Authentication): HttpResponse<*> {
        val username = authentication.name
        val userOptional = userRepository.findByUsername(username)

        if (userOptional.isEmpty) {
            return HttpResponse.unauthorized<Any>().body(mapOf("error" to "User not found"))
        }

        val user = userOptional.get()

        // Generate a fresh JWT token
        val tokenOptional = tokenIssuer.issue(user)

        if (tokenOptional.isEmpty) {
            return HttpResponse.serverError<Any>().body(mapOf("error" to "Failed to generate token"))
        }

        val token = tokenOptional.get()
        // SECURITY: Only set the token in the HttpOnly cookie, never expose in response body
        return HttpResponse.ok(RefreshResponse())
            .cookie(authCookieService.createAuthCookie(token))
    }

    /**
     * Lightweight heartbeat endpoint for session keep-alive.
     * Validates the token is still valid without generating a new one.
     */
    @Get("/heartbeat")
    @Secured(SecurityRule.IS_AUTHENTICATED)
    fun heartbeat(authentication: Authentication): HttpResponse<HeartbeatResponse> {
        // If we reach here, the token is valid
        return HttpResponse.ok(HeartbeatResponse())
    }
}
