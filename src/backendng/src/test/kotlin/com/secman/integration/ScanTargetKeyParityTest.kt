package com.secman.integration

import com.secman.domain.IntegrationScanner
import com.secman.domain.IntegrationSubject
import com.secman.domain.WebExposure
import com.secman.repository.AssetRepository
import com.secman.repository.IntegrationRepository
import com.secman.repository.ScanTargetQuery
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestDataFactory
import com.secman.util.targetKey
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/**
 * The scan-target list computes URL keys in SQL; they must equal the keys a direct run stores. The list
 * finds a subject only when both agree, so each URL gets a subject keyed by Kotlin and the list is asked for it.
 */
@MicronautTest(environments = ["test"], transactional = false)
class ScanTargetKeyParityTest : BaseIntegrationTest() {
    @Inject lateinit var assets: AssetRepository
    @Inject lateinit var repository: IntegrationRepository
    @Inject lateinit var transactions: io.micronaut.transaction.TransactionOperations<org.hibernate.Session>

    private val urls = listOf(
        "https://parity.example.test", "https://PARITY.Example.Test/", "HTTPS://parity.example.test:443/App",
        "https://parity.example.test:8443/a/b", "https://parity.example.test/a/?q=1", "https://parity.example.test/a#part",
        "https://parity.example.test?q=/x", "https://parity.example.test#/x", "http://parity.example.test",
        "http://Parity.example.test:80/a", "HTTP://parity.example.test/a?b=c#d", "http://parity.example.test:8080/a",
        "http://parity.example.test:8000", "https://parity.example.test:80/", "http://parity.example.test:443/"
    )

    /** One asset and subject per URL; [key] is what the subject stores and [recorded] its exposure URL. */
    private fun matched(endpoint: Boolean, key: (String) -> String, recorded: (String) -> String?): List<String> {
        val scanner = transactions.executeWrite<Long> { _ ->
            IntegrationScanner(name = "parity-" + UUID.randomUUID(), source = "WEB_SECURITY", serviceUserId = 1)
                .also(repository::persist).id!!
        }
        val expected = urls.associate { url ->
            val asset = assets.save(TestDataFactory.createAsset("parity-" + UUID.randomUUID()).apply { uri = url }).id!!
            val subject = transactions.executeWrite<Long> { _ ->
                val subject = IntegrationSubject(scannerId = scanner, assetId = asset, targetKey = key(url))
                repository.persist(subject)
                recorded(url)?.let {
                    repository.persist(WebExposure(subjectId = subject.id!!, configuredUrl = it,
                        reachability = "REACHABLE", vantagePoint = "test", observedAt = Instant.now()))
                }
                subject.id!!
            }
            asset to (url to subject)
        }
        val query = ScanTargetQuery(false, expected.keys, scanner, endpoint, 192, Instant.now())
        val rows = transactions.executeRead<Map<Long, Long?>> { _ ->
            repository.scanTargetRows(query, "", 0, 100).associate { it.assetId to it.subjectId }
        }
        return expected.filter { (asset, value) -> rows[asset] == value.second }.map { it.value.first }
    }

    @Test
    fun `asset urls have the same key in sql and kotlin`() {
        listOf(true, false).forEach { endpoint ->
            assertThat(matched(endpoint, { targetKey(it, endpoint)!! }, { null }))
                .`as`("endpoint=%s", endpoint).containsExactlyInAnyOrderElementsOf(urls)
        }
    }

    @Test
    fun `recorded exposure urls have the same key in sql and kotlin`() {
        listOf(true, false).forEach { endpoint ->
            assertThat(matched(endpoint, { "" }, { it }))
                .`as`("endpoint=%s", endpoint).containsExactlyInAnyOrderElementsOf(urls)
            assertThat(matched(endpoint, { "" }, { "https://other.example.test/" })).isEmpty()
        }
    }
}
