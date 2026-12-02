package se.kodhast.fonder.data.room.entities

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Relation
import se.kodhast.fonder.domain.model.ExposureKind
import se.kodhast.fonder.domain.model.FundExposure

/**
 * En post i en fonds innehavsdata ur Avanza (issue #307) – se [FundExposure]. Härledd **cache** som
 * `fund_metadata`: går den förlorad hämtas den om av bakgrundsworkern, och den ingår därför medvetet
 * **inte** i backup-kontraktet (NFR-1, `BackupPayload`) och töms inte av en återställning.
 *
 * Nyckeln (fond, sort, post) gör en post unik per fond; parsern slår redan ihop dubbletter.
 * [weight] är andel 0–1. [kind] lagras som namnet på [ExposureKind].
 */
@Entity(tableName = FundExposureEntity.TABLE_NAME, primaryKeys = ["fundIsin", "kind", "key"])
data class FundExposureEntity(
    val fundIsin: String,
    val kind: String,
    val key: String,
    val name: String,
    val weight: Double,
    val portfolioDateEpochDay: Long?
) {
    /** Null för en sort som den här versionen inte känner – raden hoppas då över, aldrig en krasch. */
    fun toDomain(): FundExposure? = ExposureKind.entries.firstOrNull { it.name == kind }?.let { exposureKind ->
        FundExposure(fundIsin, exposureKind, key, name, weight, portfolioDateEpochDay)
    }

    companion object {
        const val TABLE_NAME = "fund_exposures"

        fun fromDomain(exposure: FundExposure) = FundExposureEntity(
            fundIsin = exposure.fundIsin,
            kind = exposure.kind.name,
            key = exposure.key,
            name = exposure.name,
            weight = exposure.weight,
            portfolioDateEpochDay = exposure.portfolioDateEpochDay
        )
    }
}

/**
 * När innehavsdatan för fonden [fundIsin] senast hämtades (issue #307) – en rad per fond, **även när
 * källan inte gav några poster**. Utan den gick en fond utan innehavsdata (räntefond, fond-i-fond) inte
 * att skilja från en som aldrig hämtats, och den hade frågats vid varje körning. Färskheten prövas mot
 * `FundMetadataFreshness.EXPOSURE_TTL_DAYS`. Cache, som [FundExposureEntity].
 */
@Entity(tableName = FundExposureFetchEntity.TABLE_NAME)
data class FundExposureFetchEntity(
    @PrimaryKey val fundIsin: String,
    val fetchedAtEpochDay: Long
) {
    companion object {
        const val TABLE_NAME = "fund_exposure_fetches"
    }
}

/** En hämtad fond med sina poster – en tom lista är "hämtad, ingen uppgift". Läses i en transaktion. */
data class FundExposureFetchWithRows(
    @Embedded val fetch: FundExposureFetchEntity,
    @Relation(parentColumn = "fundIsin", entityColumn = "fundIsin")
    val rows: List<FundExposureEntity>
)
