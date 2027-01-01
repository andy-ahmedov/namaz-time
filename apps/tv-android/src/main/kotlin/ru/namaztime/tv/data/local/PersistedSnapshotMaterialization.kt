package ru.namaztime.tv.data.local

import androidx.room.Embedded
import androidx.room.Relation
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.namaztime.tv.data.snapshot.SnapshotApproval
import ru.namaztime.tv.data.snapshot.SnapshotAssetReference
import ru.namaztime.tv.data.snapshot.SnapshotCampaign
import ru.namaztime.tv.data.snapshot.SnapshotDateRange
import ru.namaztime.tv.data.snapshot.SnapshotDecoder
import ru.namaztime.tv.data.snapshot.SnapshotIntegrity
import ru.namaztime.tv.data.snapshot.SnapshotIqamahOverride
import ru.namaztime.tv.data.snapshot.SnapshotIqamahRule
import ru.namaztime.tv.data.snapshot.SnapshotIqamahValue
import ru.namaztime.tv.data.snapshot.SnapshotJumuahSession
import ru.namaztime.tv.data.snapshot.SnapshotMosque
import ru.namaztime.tv.data.snapshot.SnapshotPayload
import ru.namaztime.tv.data.snapshot.SnapshotPrayerDay
import ru.namaztime.tv.data.snapshot.SnapshotSource
import ru.namaztime.tv.data.snapshot.SnapshotTheme
import ru.namaztime.tv.data.snapshot.SourceQualificationValidation

/** Room reads this complete aggregate in one transaction before exposing its rows. */
data class SnapshotMaterialization(
    @Embedded val snapshot: SnapshotEntity,
    @Relation(parentColumn = "snapshotId", entityColumn = "snapshotId")
    val prayerDays: List<PrayerDayEntity>,
    @Relation(parentColumn = "snapshotId", entityColumn = "snapshotId")
    val iqamahRules: List<IqamahRuleEntity>,
    @Relation(parentColumn = "snapshotId", entityColumn = "snapshotId")
    val iqamahOverrides: List<IqamahDateOverrideEntity>,
    @Relation(parentColumn = "snapshotId", entityColumn = "snapshotId")
    val jumuahSessions: List<JumuahSessionEntity>,
    @Relation(parentColumn = "snapshotId", entityColumn = "snapshotId")
    val campaigns: List<CampaignEntity>,
    @Relation(parentColumn = "snapshotId", entityColumn = "snapshotId")
    val themes: List<ThemeEntity>,
    @Relation(parentColumn = "snapshotId", entityColumn = "snapshotId")
    val documentChunks: List<SnapshotDocumentChunkEntity> = emptyList(),
    @Relation(parentColumn = "snapshotId", entityColumn = "snapshotId")
    val documentManifests: List<SnapshotDocumentManifestEntity> = emptyList(),
)

/** The importer and integrity comparison deliberately share one materialization. */
internal fun SnapshotPayload.toMaterialization() = SnapshotMaterialization(
    snapshot = SnapshotEntity(
        snapshotId = snapshotId,
        schemaVersion = schemaVersion,
        dataClassification = dataClassification,
        generatedAt = generatedAt,
        mosqueId = mosque.id,
        mosqueName = mosque.name,
        countryCode = mosque.countryCode,
        region = mosque.region,
        locality = mosque.locality,
        timezoneId = mosque.timezone,
        sourceId = source.sourceId,
        sourceKind = source.kind,
        authorityName = source.authorityName,
        authorityBranch = source.authorityBranch,
        geographicScope = source.geographicScope,
        canonicalUrl = source.canonicalUrl,
        retrievedAt = source.retrievedAt,
        sourceEffectiveFrom = source.effectiveFrom,
        sourceEffectiveTo = source.effectiveTo,
        rawSha256 = source.rawSha256,
        parserVersion = source.parserVersion,
        calculationProfile = source.calculationProfile,
        licenseReference = source.licenseReference,
        attribution = source.attribution,
        approvalId = source.approval?.approvalId,
        approvalStatus = source.approval?.status,
        approvedBy = source.approval?.approvedBy,
        approvedAt = source.approval?.approvedAt,
        approvalScope = source.approval?.approvalScope,
        approvalNote = source.approval?.note,
        qualificationId = source.qualification?.qualificationId,
        qualificationSha256 = source.qualification?.sha256,
        qualificationJson = source.qualification?.let(SourceQualificationValidation::encode),
        coverageFrom = coverage.from,
        coverageTo = coverage.to,
        canonicalSha256 = integrity.canonicalSha256,
        signingKeyId = integrity.signingKeyId,
        signatureEd25519Base64 = integrity.signatureEd25519Base64,
    ),
    prayerDays = prayerDays.map { day ->
        PrayerDayEntity(
            snapshotId, day.date, day.fajr, day.sunrise, day.dhuhr, day.asr, day.maghrib,
            day.isha, day.duha, day.middleOfNight, day.lastThirdOfNight,
            Json.encodeToString(day.flags),
        )
    },
    iqamahRules = iqamahRules.map { rule ->
        IqamahRuleEntity(
            snapshotId, rule.id, rule.prayer, rule.validFrom, rule.validTo,
            rule.weekdays.fold(0) { mask, day -> mask or (1 shl (day - 1)) },
            rule.priority, rule.value.mode, rule.value.fixedTime, rule.value.offsetMinutes,
            rule.reason,
        )
    },
    iqamahOverrides = iqamahDateOverrides.map { override ->
        IqamahDateOverrideEntity(
            snapshotId, override.date, override.prayer, override.value.mode,
            override.value.fixedTime, override.value.offsetMinutes, override.reason,
        )
    },
    jumuahSessions = jumuahSessions.map { session ->
        JumuahSessionEntity(
            snapshotId, session.id, session.label, session.khutbahTime, session.salahTime,
            session.validFrom, session.validTo,
        )
    },
    campaigns = campaigns.map { campaign ->
        CampaignEntity(
            snapshotId, campaign.id, campaign.kind, campaign.url, campaign.title,
            campaign.subtitle, campaign.startsAt, campaign.endsAt, campaign.placement,
        )
    },
    themes = theme?.let { value ->
        listOf(
            ThemeEntity(
                snapshotId, value.themeId, value.overlayOpacity,
                value.landscapeAsset?.let(Json::encodeToString),
                value.portraitAsset?.let(Json::encodeToString),
            ),
        )
    }.orEmpty(),
)

/**
 * Compare every materialized value, independent of Room query ordering and JSON
 * object formatting. Array-valued flags retain their order. Retained document
 * chunks are authenticated separately and never stand in for row comparison.
 */
internal fun SnapshotMaterialization.matchesPayload(payload: SnapshotPayload): Boolean = try {
    normalized() == payload.toMaterialization().normalized()
} catch (_: IllegalArgumentException) {
    false
}

private fun SnapshotMaterialization.normalized() = copy(
    snapshot = snapshot.copy(
        qualificationJson = snapshot.qualificationJson
            ?.let(SourceQualificationValidation::decode)
            ?.let(SourceQualificationValidation::encode),
    ),
    prayerDays = prayerDays.sortedBy { it.localDate }.map { day ->
        day.copy(flagsJson = Json.encodeToString(Json.decodeFromString<List<String>>(day.flagsJson)))
    },
    iqamahRules = iqamahRules.sortedBy { it.ruleId },
    iqamahOverrides = iqamahOverrides.sortedWith(compareBy({ it.localDate }, { it.prayer })),
    jumuahSessions = jumuahSessions.sortedBy { it.sessionId },
    campaigns = campaigns.sortedBy { it.campaignId },
    themes = themes.sortedBy { it.snapshotId }.map { theme ->
        theme.copy(
            // SQLite REAL normalizes signed zero; both represent transparent.
            overlayOpacity = if (theme.overlayOpacity == 0.0) 0.0 else theme.overlayOpacity,
            landscapeAssetJson = theme.landscapeAssetJson?.normalizeAsset(),
            portraitAssetJson = theme.portraitAssetJson?.normalizeAsset(),
        )
    },
    documentChunks = emptyList(),
    documentManifests = emptyList(),
)

private fun String.normalizeAsset(): String =
    Json.encodeToString(Json.decodeFromString<SnapshotAssetReference>(this))

/**
 * A single bounded compatibility candidate for legacy rows that predate raw
 * document retention. This is NOT authentication: the caller must verify the
 * original signature and then compare all rows before retaining these bytes.
 *
 * The old schema loses signed array order, weekdays order and omitted-versus-
 * empty arrays. Only publisher documents matching this conventional ordering
 * can be reconstructed; all other legacy encodings must fail closed unless
 * independently authenticated original bytes are available.
 */
internal fun SnapshotMaterialization.legacyPayloadCandidate(): String? = try {
    require(themes.size <= 1)
    val source = snapshot
    val approvalValues = listOf(
        source.approvalId, source.approvalStatus, source.approvedBy, source.approvedAt,
        source.approvalScope, source.approvalNote,
    )
    val approval = if (approvalValues.all { it == null }) null else SnapshotApproval(
        status = requireNotNull(source.approvalStatus),
        approvalId = requireNotNull(source.approvalId),
        approvedBy = requireNotNull(source.approvedBy),
        approvedAt = requireNotNull(source.approvedAt),
        approvalScope = requireNotNull(source.approvalScope),
        note = source.approvalNote,
    )
    val payload = SnapshotPayload(
        schemaVersion = source.schemaVersion,
        snapshotId = source.snapshotId,
        dataClassification = source.dataClassification,
        generatedAt = source.generatedAt,
        mosque = SnapshotMosque(
            source.mosqueId, source.mosqueName, source.countryCode, source.region,
            source.locality, source.timezoneId,
        ),
        source = SnapshotSource(
            sourceId = source.sourceId,
            kind = source.sourceKind,
            authorityName = source.authorityName,
            authorityBranch = source.authorityBranch,
            geographicScope = source.geographicScope,
            canonicalUrl = source.canonicalUrl,
            retrievedAt = source.retrievedAt,
            effectiveFrom = source.sourceEffectiveFrom,
            effectiveTo = source.sourceEffectiveTo,
            rawSha256 = source.rawSha256,
            parserVersion = source.parserVersion,
            calculationProfile = source.calculationProfile,
            licenseReference = source.licenseReference,
            attribution = source.attribution,
            approval = approval,
            qualification = source.qualificationJson?.let(SourceQualificationValidation::decode),
        ),
        coverage = SnapshotDateRange(source.coverageFrom, source.coverageTo),
        prayerDays = prayerDays.sortedBy { it.localDate }.map { day ->
            SnapshotPrayerDay(
                day.localDate, day.fajr, day.sunrise, day.dhuhr, day.asr, day.maghrib,
                day.isha, day.duha, day.middleOfNight, day.lastThirdOfNight,
                Json.decodeFromString(day.flagsJson),
            )
        },
        iqamahRules = iqamahRules.sortedWith(
            compareBy({ LEGACY_PRAYER_ORDER.indexOf(it.prayer) }, { it.ruleId }),
        ).map { rule ->
            require(rule.weekdaysMask in 1..127)
            SnapshotIqamahRule(
                rule.ruleId, rule.prayer, rule.validFrom, rule.validTo,
                (1..7).filter { day -> rule.weekdaysMask and (1 shl (day - 1)) != 0 },
                rule.priority, SnapshotIqamahValue(rule.mode, rule.fixedTime, rule.offsetMinutes),
                rule.reason,
            )
        },
        iqamahDateOverrides = iqamahOverrides.sortedWith(
            compareBy({ it.localDate }, { LEGACY_PRAYER_ORDER.indexOf(it.prayer) }),
        ).map { override ->
            SnapshotIqamahOverride(
                override.localDate, override.prayer,
                SnapshotIqamahValue(override.mode, override.fixedTime, override.offsetMinutes),
                override.reason,
            )
        },
        jumuahSessions = jumuahSessions.sortedWith(
            compareBy({ it.validFrom }, { it.salahTime }, { it.sessionId }),
        ).map { session ->
            SnapshotJumuahSession(
                session.sessionId, session.label, session.khutbahTime, session.salahTime,
                session.validFrom, session.validTo,
            )
        },
        campaigns = campaigns.sortedWith(compareBy({ it.startsAt }, { it.campaignId })).map { campaign ->
            SnapshotCampaign(
                campaign.campaignId, campaign.kind, campaign.httpsUrl, campaign.title,
                campaign.subtitle, requireNotNull(campaign.startsAt), requireNotNull(campaign.endsAt),
                campaign.placement,
            )
        },
        theme = themes.singleOrNull()?.let { theme ->
            SnapshotTheme(
                theme.themeId, theme.landscapeAssetJson?.let(Json::decodeFromString),
                theme.portraitAssetJson?.let(Json::decodeFromString), theme.overlayOpacity,
            )
        },
        integrity = SnapshotIntegrity(source.canonicalSha256, source.signingKeyId, source.signatureEd25519Base64),
    )
    SnapshotDecoder.validate(payload)
    Json.encodeToString(payload)
} catch (_: IllegalArgumentException) {
    null
}

private val LEGACY_PRAYER_ORDER = listOf("fajr", "dhuhr", "asr", "maghrib", "isha")
