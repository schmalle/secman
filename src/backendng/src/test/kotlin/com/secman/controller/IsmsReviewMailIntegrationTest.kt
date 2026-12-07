package com.secman.controller

import com.secman.repository.IsmsReviewParticipantRepository
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Review mail over HTTP. There is no SMTP in tests, so every mail ends as delivered=false. */
@MicronautTest(environments = ["test"], transactional = false)
class IsmsReviewMailIntegrationTest : IsmsHttpTestBase("rm") {

    @Inject
    lateinit var participantRepository: IsmsReviewParticipantRepository

    private fun list(path: String, user: com.secman.domain.User): List<Map<*, *>> =
        client.toBlocking().retrieve(HttpRequest.GET<Any>(path).bearerAuth(token(user)), Argument.listOf(Map::class.java))

    private fun createReview(): Long {
        val created = call(
            HttpRequest.POST("/api/isms/management-reviews", mapOf("title" to "Review $suffix", "reviewDate" to "2026-12-01", "decisions" to "Fund MFA rollout")),
            manager
        )
        return (created["id"] as Number).toLong()
    }

    @Test
    fun `literal routes are not swallowed by the review id route`() {
        val recipients = list("/api/isms/management-reviews/recipients", manager)
        assertThat(recipients.map { (it["userId"] as Number).toLong() }).contains(manager.id).doesNotContain(champion.id)
        assertThat(list("/api/isms/management-reviews/my-invitations", manager)).isEmpty()
        assertThat(status(HttpRequest.GET<Any>("/api/isms/management-reviews/recipients"), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `an invitation records participants and the response rules hold`() {
        val reviewId = createReview()
        fun invite(ids: List<Long>?) =
            HttpRequest.POST("/api/isms/management-reviews/$reviewId/email", mapOf("kind" to "INVITATION", "recipientUserIds" to ids, "responseDueDate" to "2026-12-20"))

        assertThat(status(invite(listOf(champion.id!!)), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status(invite(listOf(manager.id!!, 999_999_999L)), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status(HttpRequest.POST("/api/isms/management-reviews/$reviewId/email", mapOf("kind" to "MINUTES")), manager))
            .isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status(invite(listOf(manager.id!!)), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)

        val sent = call(invite(listOf(manager.id!!)), manager)
        assertThat(sent["sent"]).isEqualTo(0)
        assertThat(sent["failed"]).isEqualTo(1)

        val participants = list("/api/isms/management-reviews/$reviewId/participants", champion)
        assertThat(participants).hasSize(1)
        assertThat(participants.single()["delivered"]).isEqualTo(false)
        assertThat(participants.single()["lastMailKind"]).isEqualTo("INVITATION")

        val mine = list("/api/isms/management-reviews/my-invitations", manager)
        assertThat(mine.map { (it["reviewId"] as Number).toLong() }).contains(reviewId)
        assertThat(list("/api/isms/management-reviews/my-invitations", champion)).isEmpty()

        fun respond() = HttpRequest.POST("/api/isms/management-reviews/$reviewId/response", mapOf("decision" to "ACKNOWLEDGED", "comment" to "ok"))
        assertThat(status(respond(), champion)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(respond(), plainUser)).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(status(respond(), manager)).isEqualTo(HttpStatus.NO_CONTENT)
        assertThat(list("/api/isms/management-reviews/$reviewId/participants", champion).single()["decision"]).isEqualTo("ACKNOWLEDGED")

        call(HttpRequest.POST("/api/isms/management-reviews/$reviewId/finalize", emptyMap<String, Any>()), manager)
        assertThat(status(respond(), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status(invite(listOf(manager.id!!)), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(list("/api/isms/management-reviews/my-invitations", manager).map { (it["reviewId"] as Number).toLong() })
            .doesNotContain(reviewId)
        assertThat(status(HttpRequest.POST("/api/isms/management-reviews/$reviewId/email", mapOf("kind" to "MINUTES")), manager))
            .isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `deleting a review deletes its participants`() {
        val reviewId = createReview()
        call(HttpRequest.POST("/api/isms/management-reviews/$reviewId/email", mapOf("kind" to "INVITATION", "recipientUserIds" to listOf(manager.id))), manager)
        assertThat(participantRepository.findByReviewIdOrderByIdAsc(reviewId)).hasSize(1)
        assertThat(status(HttpRequest.DELETE<Any>("/api/isms/management-reviews/$reviewId"), manager)).isEqualTo(HttpStatus.NO_CONTENT)
        assertThat(participantRepository.findByReviewIdOrderByIdAsc(reviewId)).isEmpty()
    }
}
