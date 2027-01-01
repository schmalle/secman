package com.secman.integration

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.dto.DirectIntegrationRunRequest
import com.secman.dto.IntegrationRunRequest
import com.secman.service.IntegrationRunValidator
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Pins the replay digest of the version-1 fixtures: a queued run key only replays while an old
 * request still hashes exactly as it did before a contract change.
 */
@MicronautTest(environments = ["test"], transactional = false)
class IntegrationContractDigestTest {
    @Inject lateinit var mapper: ObjectMapper
    @Inject lateinit var validator: IntegrationRunValidator

    private fun fixture(name: String) = File("../../docs/contracts/$name").readText()

    @Test
    fun `version 1 run fixture keeps its digest`() {
        val request = mapper.readValue(fixture("integration-run-v1.json"), IntegrationRunRequest::class.java)
        assertThat(validator.digest(request)).isEqualTo("c8eee7b90659a9394970f6a89bb8612e10b2bde790f5e3ca54a8f4a47ac73bc1")
    }

    @Test
    fun `version 1 direct fixture keeps its digest`() {
        val r = mapper.readValue(fixture("integration-direct-run-v1.json"), DirectIntegrationRunRequest::class.java)
        val request = r.toRun(1, 2)
        assertThat(validator.digest(request)).isEqualTo("da0f619dc3b2153128a87302a23136156c9f4641c155ba05ff09e50144281784")
    }
}
