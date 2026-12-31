package com.secman.service

import com.secman.domain.ProcessingActivity
import com.secman.domain.ProcessingActivityHistory
import com.secman.domain.ProcessingRegisterSettings
import com.secman.domain.ProcessingStatus
import com.secman.dto.IsmsLookupItem
import com.secman.dto.IsmsPage
import com.secman.dto.ProcessingActivityDto
import com.secman.dto.ProcessingActivityRequest
import com.secman.dto.ProcessingHistoryDto
import com.secman.dto.ProcessingSettingsDto
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.ApplicationRegisterRepository
import com.secman.repository.ProcessingActivityHistoryRepository
import com.secman.repository.ProcessingActivityRepository
import com.secman.repository.ProcessingRegisterSettingsRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.LocalDate

/** Records of processing activities (GDPR Art. 30(1)): entries, change history, settings and Excel export. */
@Singleton
open class ProcessingActivityService(
    private val repository: ProcessingActivityRepository,
    private val historyRepository: ProcessingActivityHistoryRepository,
    private val settingsRepository: ProcessingRegisterSettingsRepository,
    private val applicationRepository: ApplicationRegisterRepository,
    private val exportService: IsmsExportService
) {
    private val log = LoggerFactory.getLogger(ProcessingActivityService::class.java)

    companion object {
        const val MAX_TEXT = 10_000
        /** Below the 32,767-character limit of an Excel cell. */
        private const val MAX_CELL = 32_000
    }

    /** One page of entries, by name. */
    @Transactional
    open fun list(status: ProcessingStatus?, search: String?, page: Int?, size: Int?): IsmsPage<ProcessingActivityDto> {
        val result = repository.search(status, IsmsInput.likePattern(search), IsmsInput.pageable(page, size))
        val names = applicationNames(result.content.flatMap { it.applicationIds })
        return IsmsPage.of(result) { toDto(it, names) }
    }

    /** Creates or updates an entry and records every changed field. */
    @Transactional
    open fun save(id: Long?, request: ProcessingActivityRequest, actor: String): ProcessingActivityDto {
        val activity = if (id == null) ProcessingActivity() else find(id)
        val applicationIds = IsmsInput.ids(request.applicationIds, "applications")
        val names = applicationNames(activity.applicationIds + applicationIds)
        if (!names.keys.containsAll(applicationIds)) throw IsmsValidationException("Unknown application")
        val before = if (id == null) emptyMap() else fields(toDto(activity, names))

        val status = request.status ?: ProcessingStatus.DRAFT
        if (status == ProcessingStatus.DRAFT && activity.status != ProcessingStatus.DRAFT) {
            throw IsmsValidationException("An entry that was active cannot return to draft. Retire it instead.")
        }
        apply(activity, request)
        activity.status = status
        activity.applicationIds = applicationIds.toMutableSet()
        if (status == ProcessingStatus.ACTIVE) requireComplete(activity)

        val saved = if (id == null) repository.save(activity) else repository.update(activity)
        val dto = toDto(saved, names)
        recordChanges(dto.id, before, fields(dto), actor)
        log.info("Processing activity {} saved with status {} by {} (outcome=success)", dto.id, status, IsmsInput.forLog(actor))
        return dto
    }

    /** Deletes a draft with its history; anything that was ever active can only be retired. */
    @Transactional
    open fun delete(id: Long, actor: String) {
        val activity = find(id)
        if (activity.status != ProcessingStatus.DRAFT) {
            log.warn("Processing activity {} not deleted for {} (outcome=refused, status={})", id, IsmsInput.forLog(actor), activity.status)
            throw IsmsValidationException("Only drafts can be deleted. Retire this entry instead.")
        }
        repository.delete(activity)
        log.info("Processing activity {} deleted by {} (outcome=success)", id, IsmsInput.forLog(actor))
    }

    /** Changed fields of one entry, newest first. */
    @Transactional
    open fun history(id: Long, page: Int?, size: Int?): IsmsPage<ProcessingHistoryDto> {
        find(id)
        return IsmsPage.of(historyRepository.findByActivityIdOrderByIdDesc(id, IsmsInput.pageable(page, size))) {
            ProcessingHistoryDto(it.id!!, it.changedAt, it.changedBy, it.field, it.oldValue, it.newValue)
        }
    }

    @Transactional
    open fun settings(): ProcessingSettingsDto = settingsRepository.findFirstOrderById()
        .map { ProcessingSettingsDto(it.controller, it.representative, it.dataProtectionOfficer) }
        .orElseGet { ProcessingSettingsDto() }

    @Transactional
    open fun saveSettings(request: ProcessingSettingsDto, actor: String): ProcessingSettingsDto {
        val row = settingsRepository.findFirstOrderById().orElseGet { ProcessingRegisterSettings() }
        row.controller = text(request.controller, "Controller")
        row.representative = text(request.representative, "Representative")
        row.dataProtectionOfficer = text(request.dataProtectionOfficer, "Data protection officer")
        if (row.id == null) settingsRepository.save(row) else settingsRepository.update(row)
        log.info("Processing register settings saved by {} (outcome=success)", IsmsInput.forLog(actor))
        return settings()
    }

    /** The whole register as a workbook, Art. 30(4): controller details first, then every entry. */
    @Transactional
    open fun export(actor: String): ByteArray {
        val entries = mutableListOf<ProcessingActivityDto>()
        do {
            val page = list(null, null, entries.size / IsmsInput.MAX_PAGE_SIZE, IsmsInput.MAX_PAGE_SIZE)
            entries += page.items
        } while (page.items.size == IsmsInput.MAX_PAGE_SIZE && entries.size < IsmsExportService.MAX_ROWS)

        val settings = settings()
        val headers = fields(toDto(ProcessingActivity(id = 0), emptyMap())).keys.toList()
        val bytes = exportService.workbook(
            listOf(
                IsmsExportService.Sheet(
                    "Controller", listOf("Item", "Details"),
                    listOf(
                        listOf("Controller", settings.controller),
                        listOf("Representative", settings.representative),
                        listOf("Data protection officer", settings.dataProtectionOfficer)
                    )
                ),
                IsmsExportService.Sheet("Processing activities", headers, entries.map { e -> fields(e).values.map { it?.take(MAX_CELL) } })
            )
        )
        log.info("Processing register export with {} rows by {} (outcome=success)", entries.size, IsmsInput.forLog(actor))
        return bytes
    }

    private fun find(id: Long) = repository.findById(id).orElseThrow { IsmsNotFoundException("Processing activity") }

    private fun text(value: String?, field: String) = IsmsInput.optional(value, field, MAX_TEXT)

    private fun apply(activity: ProcessingActivity, request: ProcessingActivityRequest) {
        activity.name = IsmsInput.required(request.name, "Name")
        activity.department = IsmsInput.optional(request.department, "Department")
        activity.contact = IsmsInput.optional(request.contact, "Contact")
        activity.jointController = text(request.jointController, "Joint controller")
        activity.purpose = text(request.purpose, "Purpose")
        activity.legalBasis = text(request.legalBasis, "Legal basis")
        activity.dataSubjects = text(request.dataSubjects, "Data subjects")
        activity.dataCategories = text(request.dataCategories, "Data categories")
        activity.recipients = text(request.recipients, "Recipients")
        activity.thirdCountryTransfer = request.thirdCountryTransfer
        activity.thirdCountries = if (request.thirdCountryTransfer) text(request.thirdCountries, "Third countries") else null
        activity.transferSafeguards = if (request.thirdCountryTransfer) text(request.transferSafeguards, "Safeguards") else null
        activity.retention = text(request.retention, "Retention")
        activity.securityMeasures = text(request.securityMeasures, "Security measures")
        activity.nextReviewOn = request.nextReviewOn
    }

    private fun requireComplete(activity: ProcessingActivity) {
        val missing = buildList {
            if (activity.purpose == null) add("purpose")
            if (activity.dataSubjects == null) add("data subjects")
            if (activity.dataCategories == null) add("data categories")
            if (activity.recipients == null) add("recipients")
            if (activity.thirdCountryTransfer && activity.thirdCountries == null) add("third countries")
            if (activity.thirdCountryTransfer && activity.transferSafeguards == null) add("safeguards")
        }
        if (missing.isNotEmpty()) throw IsmsValidationException("An active entry needs: ${missing.joinToString(", ")}")
    }

    private fun applicationNames(ids: Collection<Long>): Map<Long, String> =
        if (ids.isEmpty()) emptyMap()
        else applicationRepository.findByIdIn(ids.toSet()).associate { it.id!! to "${it.name} (${it.carId})" }

    private fun recordChanges(id: Long, before: Map<String, String?>, after: Map<String, String?>, actor: String) {
        val now = Instant.now()
        val rows = after.filter { (field, value) -> before[field] != value }.map { (field, value) ->
            ProcessingActivityHistory(
                activityId = id, changedAt = now, changedBy = actor, field = field, oldValue = before[field], newValue = value
            )
        }
        if (rows.isNotEmpty()) historyRepository.saveAll(rows)
    }

    /** Label to value for one entry: the single source for both the change history and the export columns. */
    private fun fields(a: ProcessingActivityDto): Map<String, String?> = linkedMapOf(
        "Name" to a.name,
        "Status" to a.status.name,
        "Department" to a.department,
        "Contact" to a.contact,
        "Joint controller" to a.jointController,
        "Purpose" to a.purpose,
        "Legal basis" to a.legalBasis,
        "Data subjects" to a.dataSubjects,
        "Data categories" to a.dataCategories,
        "Recipients" to a.recipients,
        "Third-country transfer" to if (a.thirdCountryTransfer) "Yes" else "No",
        "Third countries" to a.thirdCountries,
        "Safeguards" to a.transferSafeguards,
        "Retention" to a.retention,
        "Security measures" to a.securityMeasures,
        "Applications" to a.applications.joinToString(", ") { it.label }.ifEmpty { null },
        "Next review" to a.nextReviewOn?.toString()
    )

    private fun toDto(a: ProcessingActivity, names: Map<Long, String>) = ProcessingActivityDto(
        id = a.id!!, name = a.name, department = a.department, contact = a.contact, jointController = a.jointController,
        purpose = a.purpose, legalBasis = a.legalBasis, dataSubjects = a.dataSubjects, dataCategories = a.dataCategories,
        recipients = a.recipients, thirdCountryTransfer = a.thirdCountryTransfer, thirdCountries = a.thirdCountries,
        transferSafeguards = a.transferSafeguards, retention = a.retention, securityMeasures = a.securityMeasures,
        status = a.status, nextReviewOn = a.nextReviewOn,
        reviewOverdue = a.status == ProcessingStatus.ACTIVE && a.nextReviewOn?.isBefore(LocalDate.now()) == true,
        applications = a.applicationIds.map { IsmsLookupItem(it, names[it] ?: "#$it") }.sortedBy { it.label },
        updatedAt = a.updatedAt
    )
}
