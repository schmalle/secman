package com.secman.controller

import com.secman.service.IsmsAuditDocumentScope
import com.secman.service.IsmsAuditPackageService
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.server.types.files.StreamedFile
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

/** Auditor ZIP of the ISMS registers, documents and final management reviews. */
@Controller("/api/isms")
@Secured(IsmsRoles.ADMIN, IsmsRoles.SECCHAMPION, IsmsRoles.ISMS_MANAGER)
@ExecuteOn(TaskExecutors.BLOCKING)
open class IsmsAuditPackageController(private val packageService: IsmsAuditPackageService) {

    /** Streams the finished ZIP from a temporary file that is deleted when the response closes. */
    @Get("/audit-package")
    open fun download(@QueryValue documents: String?, authentication: Authentication): HttpResponse<StreamedFile> {
        val pkg = packageService.build(IsmsAuditDocumentScope.parse(documents), authentication.name)
        val stream: InputStream = try {
            DeleteOnCloseStream(pkg.file)
        } catch (e: Throwable) {
            runCatching { Files.deleteIfExists(pkg.file) }
            throw e
        }
        // The file name is generated here from a timestamp, so it cannot break out of the header.
        return HttpResponse.ok(StreamedFile(stream, MediaType.of("application/zip"), System.currentTimeMillis(), pkg.size))
            .header("Content-Disposition", "attachment; filename=\"${pkg.filename}\"")
            .header("X-Content-Type-Options", "nosniff")
    }

    /** Reads the temporary file and removes it as soon as the response closes the stream. */
    private class DeleteOnCloseStream(private val path: Path) : FilterInputStream(Files.newInputStream(path)) {
        override fun close() {
            try {
                super.close()
            } finally {
                runCatching { Files.deleteIfExists(path) }
            }
        }
    }
}
