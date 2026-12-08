package se.kodhast.fonder.data.firestore

import se.kodhast.db.data.CollectionSource
import se.kodhast.db.data.EntityCollection
import se.kodhast.db.data.suspendRunCatching
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.Transaction

/**
 * En användares data i Firestore (ADR-002): samlingarna och `settings/app` – samma gräns som säkerhetskopian, som i
 * `:app` mappas hit och tillbaka. Flytten från Room och importen från fil skriver den (#341 steg D).
 */
data class UserData(
    val funds: List<Fund> = emptyList(),
    val transactions: List<Transaction> = emptyList(),
    val switchWatches: List<SwitchWatch> = emptyList(),
    val suggestionRecords: List<SuggestionRecord> = emptyList(),
    val suggestionDismissals: List<SuggestionDismissal> = emptyList(),
    val settings: AppSettings = AppSettings()
)

/** Fonders samlingar ur en [CollectionSource], öppnade med samlingstabellen [FonderDb]. */
class UserCollections(source: CollectionSource) {
    val funds: EntityCollection<Keyed<Fund>> = FonderDb.FUNDS.open(source)
    val transactions: EntityCollection<Keyed<Transaction>> = FonderDb.TRANSACTIONS.open(source)
    val switchWatches: EntityCollection<Keyed<SwitchWatch>> = FonderDb.SWITCH_WATCHES.open(source)
    val suggestionRecords: EntityCollection<Keyed<SuggestionRecord>> = FonderDb.SUGGESTION_RECORDS.open(source)
    val suggestionDismissals: EntityCollection<Keyed<SuggestionDismissal>> = FonderDb.SUGGESTION_DISMISSALS.open(source)
    val settings: EntityCollection<Keyed<AppSettings>> = FonderDb.SETTINGS.open(source)

    /**
     * Skriver [data] med merge, samling för samling i batchar (atomärt inom varje bit om 500) – okända fält i befintliga
     * dokument står kvar, och samma data skriven två gånger ger samma dokument (dokument-id = Room-id:t). Tar inte bort
     * något som inte finns i [data].
     */
    suspend fun write(data: UserData): Result<Unit> = suspendRunCatching {
        funds.batch(data.funds.map(FundCodec::keyed)).getOrThrow()
        transactions.batch(data.transactions.map(TransactionCodec::keyed)).getOrThrow()
        switchWatches.batch(data.switchWatches.map(SwitchWatchCodec::keyed)).getOrThrow()
        suggestionRecords.batch(data.suggestionRecords.map(SuggestionRecordCodec::keyed)).getOrThrow()
        suggestionDismissals.batch(data.suggestionDismissals.map(SuggestionDismissalCodec::keyed)).getOrThrow()
        settings.upsert(AppSettingsCodec.keyed(data.settings)).getOrThrow()
    }

    /** Allt som ligger lagrat, i dokument-id-ordning; utan `settings/app` gäller inga val ([AppSettings]). */
    suspend fun read(): Result<UserData> = suspendRunCatching {
        UserData(
            funds = funds.getAll().getOrThrow().map { it.value },
            transactions = transactions.getAll().getOrThrow().map { it.value },
            switchWatches = switchWatches.getAll().getOrThrow().map { it.value },
            suggestionRecords = suggestionRecords.getAll().getOrThrow().map { it.value },
            suggestionDismissals = suggestionDismissals.getAll().getOrThrow().map { it.value },
            settings = settings.get(AppSettings.ID).getOrThrow()?.value ?: AppSettings()
        )
    }
}
