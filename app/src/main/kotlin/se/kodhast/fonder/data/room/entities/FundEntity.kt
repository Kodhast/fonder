package se.kodhast.fonder.data.room.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType

@Entity(tableName = FundEntity.TABLE_NAME)
data class FundEntity(
    @PrimaryKey val fundId: String,
    val name: String,
    val currency: String,
    val isin: String? = null,
    /** Fondlista-plattformens kod när [fundId] är ett ISIN — se [Fund.fondlistaFundId] (issue #39). */
    val fondlistaFundId: String? = null,
    /**
     * [InstrumentType] som text (issue #304) — lagrad som `String`, inte via en `TypeConverter`, av
     * samma skäl som `SuggestionRecordEntity.kind`. Defaulten står också i migreringen 22→23, så Rooms
     * schemavalidering prövar den. Okänt värde läses som [InstrumentType.FUND].
     */
    @ColumnInfo(defaultValue = "FUND") val instrumentType: String = InstrumentType.FUND.name,
    /**
     * Avgiften angiven av användaren i procent (0,20 % = `0.2`), null = inte angiven — se
     * [Fund.manualFeePercent]. Nullbar utan default i SQL (migreringen 22→23).
     */
    val manualFeePercent: Double? = null
) {
    fun toDomain() = Fund(
        fundId = fundId,
        name = name,
        currency = currency,
        isin = isin,
        fondlistaFundId = fondlistaFundId,
        instrumentType = runCatching { InstrumentType.valueOf(instrumentType) }.getOrDefault(InstrumentType.FUND),
        manualFeePercent = manualFeePercent
    )

    companion object {
        /** Tabellnamnet — ett ställe, så backup-kontraktets ändringssignal (HEM-12) inte kan glida isär från schemat. */
        const val TABLE_NAME = "funds"

        fun fromDomain(fund: Fund) = FundEntity(
            fundId = fund.fundId,
            name = fund.name,
            currency = fund.currency,
            isin = fund.isin,
            fondlistaFundId = fund.fondlistaFundId,
            instrumentType = fund.instrumentType.name,
            manualFeePercent = fund.manualFeePercent
        )
    }
}
