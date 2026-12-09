package com.secman.controller

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Builds a real auditor package over HTTP and checks its contents, manifest and access rules. */
@MicronautTest(environments = ["test"], transactional = false)
class IsmsAuditPackageIntegrationTest : IsmsHttpTestBase("ap") {

    private companion object {
        /** Test packages are tiny; anything larger means the decompressed size is unbounded. */
        const val MAX_ENTRY_BYTES = 16 * 1024 * 1024
    }

    private fun zipEntries(user: com.secman.domain.User, query: String): Pair<Map<String, ByteArray>, io.micronaut.http.HttpResponse<ByteArray>> {
        val response = client.toBlocking().exchange(
            HttpRequest.GET<Any>("/api/isms/audit-package$query").bearerAuth(token(user)), ByteArray::class.java
        )
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(response.body()!!)).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entry ->
                // The archive goes to external auditors: no entry may climb out of the extraction folder.
                assertThat(entry.name.split('/')).`as`("unsafe entry ${entry.name}").doesNotContain("..", ".", "")
                assertThat(entry.name).doesNotStartWith("/").doesNotContain("\\")
                val bytes = zip.readNBytes(MAX_ENTRY_BYTES + 1)
                assertThat(bytes.size).isLessThanOrEqualTo(MAX_ENTRY_BYTES)
                entries[entry.name] = bytes
            }
        }
        return entries to response
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `the package holds registers, the approved document, minutes and a matching manifest`() {
        val code = "AP-${suffix % 100000}"
        val documentId = (call(
            HttpRequest.POST("/api/isms/documents", mapOf("docCode" to code, "title" to "Audit policy", "docType" to "POLICY")), manager
        )["id"] as Number).toLong()
        val pdf = "%PDF-1.7 package test".toByteArray()
        fun upload(label: String) = HttpRequest.POST(
            "/api/isms/documents/$documentId/versions",
            MultipartBody.builder().addPart("file", "policy.pdf", MediaType.of("application/pdf"), pdf).addPart("versionLabel", label).build()
        ).contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        assertThat(status(upload("1.0"), manager)).isEqualTo(HttpStatus.CREATED)
        call(HttpRequest.POST("/api/isms/documents/$documentId/transition", mapOf("action" to "SUBMIT")), manager)
        call(HttpRequest.POST("/api/isms/documents/$documentId/transition", mapOf("action" to "APPROVE")), champion)

        val reviewId = (call(
            HttpRequest.POST("/api/isms/management-reviews", mapOf("title" to "Annual review $suffix", "reviewDate" to "2026-11-30", "decisions" to "Keep scope")),
            manager
        )["id"] as Number).toLong()
        call(HttpRequest.POST("/api/isms/management-reviews/$reviewId/finalize", emptyMap<String, Any>()), manager)

        val (entries, response) = zipEntries(manager, "")
        assertThat(response.header("Content-Disposition")).matches("attachment; filename=\"isms_audit_package_\\d{8}_\\d{4}\\.zip\"")
        assertThat(response.header("X-Content-Type-Options")).isEqualTo("nosniff")
        assertThat(entries.keys).contains("README.txt", "registers/isms_registers.xlsx", "MANIFEST.csv", "documents/$code/1.0/policy.pdf")
        assertThat(entries.keys).contains("management-reviews/${reviewId}_2026-11-30.txt")
        assertThat(String(entries["README.txt"]!!)).contains("Requested by: ${manager.username}")

        XSSFWorkbook(ByteArrayInputStream(entries["registers/isms_registers.xlsx"]!!)).use { wb ->
            val names = (0 until wb.numberOfSheets).map { wb.getSheetName(it) }
            assertThat(names).containsExactly(
                "Scope", "Context issues", "Interested parties", "Responsibilities", "Documents", "Statement of Applicability",
                "Risk treatments", "Objectives", "Awareness", "Audits", "Audit findings", "Management reviews", "Corrective actions",
                "Document AI reviews", "Processes", "Interfaces", "Exclusions", "Compliance obligations", "Scope references",
                "Scope revisions"
            )
        }

        val manifest = String(entries["MANIFEST.csv"]!!).lines().filter { it.isNotBlank() }
        assertThat(manifest.first()).isEqualTo("path,bytes,sha256")
        val listed = manifest.drop(1).associate { line -> line.split(",").let { it[0] to (it[1] to it[2]) } }
        assertThat(listed.keys).isEqualTo(entries.keys - "MANIFEST.csv")
        listed.forEach { (path, meta) ->
            assertThat(meta.first).isEqualTo(entries[path]!!.size.toString())
            assertThat(meta.second).isEqualTo(sha256(entries[path]!!))
        }
        assertThat(entries["documents/$code/1.0/policy.pdf"]).isEqualTo(pdf)
    }

    @Test
    fun `the all option and the access rules`() {
        assertThat(zipEntries(champion, "?documents=all").first.keys).contains("README.txt", "MANIFEST.csv")
        assertThat(status(HttpRequest.GET<Any>("/api/isms/audit-package"), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(HttpRequest.GET<Any>("/api/isms/audit-package?documents=everything"), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
    }
}
