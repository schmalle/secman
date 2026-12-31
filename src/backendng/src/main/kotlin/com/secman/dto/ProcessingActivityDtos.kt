package com.secman.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.secman.domain.ProcessingStatus
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.time.LocalDate

/** Create/update body of a processing activity; an omitted status means DRAFT. */
@Serdeable
data class ProcessingActivityRequest(
    val name: String? = null,
    val department: String? = null,
    val contact: String? = null,
    val jointController: String? = null,
    val purpose: String? = null,
    val legalBasis: String? = null,
    val dataSubjects: String? = null,
    val dataCategories: String? = null,
    val recipients: String? = null,
    val thirdCountryTransfer: Boolean = false,
    val thirdCountries: String? = null,
    val transferSafeguards: String? = null,
    val retention: String? = null,
    val securityMeasures: String? = null,
    val status: ProcessingStatus? = null,
    val nextReviewOn: LocalDate? = null,
    val applicationIds: List<Long>? = null
)

/** A processing activity with its linked applications and whether its review is overdue. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class ProcessingActivityDto(
    val id: Long,
    val name: String,
    val department: String?,
    val contact: String?,
    val jointController: String?,
    val purpose: String?,
    val legalBasis: String?,
    val dataSubjects: String?,
    val dataCategories: String?,
    val recipients: String?,
    val thirdCountryTransfer: Boolean,
    val thirdCountries: String?,
    val transferSafeguards: String?,
    val retention: String?,
    val securityMeasures: String?,
    val status: ProcessingStatus,
    val nextReviewOn: LocalDate?,
    val reviewOverdue: Boolean,
    val applications: List<IsmsLookupItem>,
    val updatedAt: Instant?
)

/** One changed field, newest first in the list. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class ProcessingHistoryDto(
    val id: Long,
    val changedAt: Instant,
    val changedBy: String,
    val field: String,
    val oldValue: String?,
    val newValue: String?
)

/** Controller, representative and data protection officer; used as request and response. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class ProcessingSettingsDto(
    val controller: String? = null,
    val representative: String? = null,
    val dataProtectionOfficer: String? = null
)
