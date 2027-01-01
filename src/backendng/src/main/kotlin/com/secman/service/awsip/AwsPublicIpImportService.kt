package com.secman.service.awsip

import com.secman.dto.AwsIpChangeDto
import com.secman.dto.AwsIpImportResult
import com.secman.repository.UserRepository
import com.secman.service.logSafe
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.util.concurrent.locks.ReentrantLock

/** Entry point of the import for REST and MCP; the callers enforce ADMIN. */
@Singleton
class AwsPublicIpImportService(
    private val parser: AwsPublicIpParser,
    private val applier: AwsPublicIpApplier,
    private val users: UserRepository
) {
    private companion object {
        const val LIST_CAP = 200
    }

    private val log = LoggerFactory.getLogger(AwsPublicIpImportService::class.java)
    private val applying = ReentrantLock()

    /** Parses outside, plans and writes inside the transaction; logs counts, never content. */
    fun import(content: ByteArray, dryRun: Boolean, allowMassRetire: Boolean, auth: Authentication): AwsIpImportResult {
        val file = try {
            parser.parse(content)
        } catch (e: AwsIpFileException) {
            log.warn("AWS public IP import rejected: actor={} outcome=invalid-file", logSafe(auth.name))
            throw HttpStatusException(HttpStatus.BAD_REQUEST, e.message ?: "Invalid file")
        }
        val plan = if (dryRun) applier.run(file, allowMassRetire, null) else apply(file, allowMassRetire, auth)
        val applied = !dryRun && !plan.blocked
        log.info("AWS public IP import: actor={} dryRun={} applied={} blocked={} rows={} accounts={} counts={}",
            logSafe(auth.name), dryRun, applied, plan.blocked, file.rows, file.accounts.size, plan.counts)
        val changes = plan.changes.filter { it.action != AwsIpAction.UNCHANGED }
        return AwsIpImportResult(dryRun, applied, plan.blocked, plan.blockReason, file.rows, file.accounts.size,
            file.addressCount, plan.counts, changes.take(LIST_CAP).map {
                AwsIpChangeDto(it.action.name, it.ip, it.accountId, it.previousAccountId, it.owner, it.label, it.scannable)
            }, changes.size, plan.issues.take(LIST_CAP), plan.issues.size)
    }

    /** The lock is taken outside the transaction, so a waiting caller never holds a connection. */
    private fun apply(file: ParsedFile, allowMassRetire: Boolean, auth: Authentication): AwsIpPlan {
        val creator = users.findByUsername(auth.name)
            .orElseThrow { HttpStatusException(HttpStatus.FORBIDDEN, "Unknown user") }
        if (!applying.tryLock()) conflict("Another import is running")
        try {
            return applier.run(file, allowMassRetire, creator)
        } catch (e: Exception) {
            if (generateSequence<Throwable>(e) { it.cause }.none { it is java.sql.SQLIntegrityConstraintViolationException }) throw e
            log.warn("AWS public IP import conflict: actor={} outcome=conflict", logSafe(auth.name))
            conflict("The register changed during the import; try again")
        } finally {
            applying.unlock()
        }
    }

    private fun conflict(message: String): Nothing = throw HttpStatusException(HttpStatus.CONFLICT, message)
}
