package com.secman.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.secman.domain.IsmsKpiSource
import com.secman.domain.IsmsObjectiveDirection
import com.secman.domain.IsmsObligationKind
import io.micronaut.serde.annotation.Serdeable

/*
 * AI helpers of the scope document (docs/ISMS.md, "Scope document"). Every helper only proposes:
 * nothing is stored until the user adds a suggestion through the normal register endpoint.
 */

/** What the user tells the model; at most 4000 characters. */
@Serdeable
data class IsmsAiScopeRequest(val description: String? = null)

/** A drafted chapter text; it replaces nothing until the user saves it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAiSectionSuggestion(val text: String, val model: String)

/** A proposed process; `reason` says why it fits this organisation. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAiProcessSuggestion(val area: String, val name: String, val purpose: String?, val owner: String?, val reason: String?)

/** The proposed processes with the model that wrote them. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAiProcessSuggestions(val items: List<IsmsAiProcessSuggestion>, val model: String)

/** A proposed exclusion; `controlIds` are Annex A controls found in the register, unknown references are dropped. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAiExclusionSuggestion(val item: String, val justification: String, val controlIds: List<Long>, val controlRefs: List<String>)

/** The proposed exclusions with the model that wrote them. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAiExclusionSuggestions(val items: List<IsmsAiExclusionSuggestion>, val model: String)

/** A proposed legal or contractual obligation; applicability is always TO_CONFIRM because only a person can decide it. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAiComplianceSuggestion(val name: String, val kind: IsmsObligationKind, val note: String?)

/** The proposed obligations with the model that wrote them. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAiComplianceSuggestions(val items: List<IsmsAiComplianceSuggestion>, val model: String)

/** A proposed KPI wording for an existing objective; the target stays a hint for the person to decide. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAiKpiSuggestion(
    val objectiveId: Long, val metric: String?, val kpiSource: IsmsKpiSource, val unit: String?,
    val direction: IsmsObjectiveDirection, val targetHint: String?
)

/** The proposed KPIs with the model that wrote them. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAiKpiSuggestions(val items: List<IsmsAiKpiSuggestion>, val model: String)

/** One asset type with the number of assets of that type the caller may see. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAssetTypeCount(val type: String, val count: Long)

/** A proposed system category for chapter 4.4. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAssetCategorySuggestion(val name: String, val description: String)

/** Aggregate figures from the asset inventory within the caller's own access; no asset names or addresses. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAssetSuggestions(
    val assetCount: Long, val byType: List<IsmsAssetTypeCount>, val cloudAccountCount: Int, val adDomainCount: Int,
    val categories: List<IsmsAssetCategorySuggestion>
)
