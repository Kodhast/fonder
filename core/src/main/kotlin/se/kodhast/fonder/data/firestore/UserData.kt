package se.kodhast.fonder.data.firestore

import se.kodhast.db.data.CollectionSource
import se.kodhast.db.data.EntityCollection
import se.kodhast.db.data.suspendRunCatching
import se.kodhast.db.schema.Doc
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

/**
 * Ett dokument ur [UserData] som det lagras: samlingens namn, dokument-id:t och fälten ur samlingstabellens codec
 * ([FonderDb]). Flytten från Room skriver dem som råa dokument (#341 steg D), och importen prövar dem mot rules
 * ([violations]) innan något skrivs.
 */
class UserDocument(val collection: String, val id: String, val doc: Doc) {
    /** Modellen tillbaka ur [stored] (ett dokument som lästs) med samlingens codec – för att jämföra innehåll, inte format. */
    fun decode(stored: Doc): Any? = FonderDb.COLLECTIONS.first { it.name == collection }.codec.decode(id, stored).value
}

/**
 * Varje dokument i [this], samling för samling i samlingstabellens ordning, med `settings/app` sist när [withSettings].
 * Kastar [IllegalArgumentException] för ett id som rules aldrig släpper in (t.ex. 0, se [LongIds.text]).
 */
fun UserData.documents(withSettings: Boolean = true): List<UserDocument> = FonderDb.FUNDS.documents(funds) + FonderDb.TRANSACTIONS.documents(transactions) + FonderDb.SWITCH_WATCHES.documents(switchWatches) +
    FonderDb.SUGGESTION_RECORDS.documents(suggestionRecords) + FonderDb.SUGGESTION_DISMISSALS.documents(suggestionDismissals) +
    if (withSettings) FonderDb.SETTINGS.documents(listOf(settings)) else emptyList()

private fun <T> FonderCollection<T>.documents(items: List<T>): List<UserDocument> = items.map { item ->
    val keyed = codec.keyed(item)
    UserDocument(name, keyed.id, codec.encode(keyed))
}

/**
 * Det som hindrar [this] från att skrivas: ett id som förekommer två gånger i samma samling (det ena dokumentet hade
 * skrivit över det andra) och varje brott mot rules ([FonderRules.validate]). Tom lista = allt kan skrivas. Texterna
 * nämner bara samling och fält (`funds.name`, `transactions.id`) – aldrig id:n eller värden (persondata), så att de kan
 * loggas.
 */
fun List<UserDocument>.violations(): List<String> {
    val duplicates = groupBy { it.collection to it.id }.filterValues { it.size > 1 }.keys
        .groupingBy { (collection, _) -> collection }.eachCount()
        .map { (collection, count) -> "$collection.id (dubblett ×$count)" }
    val rules = flatMap { document ->
        FonderRules.validate(document.collection, document.id, document.doc).map { "${document.collection}.${it.field.ifEmpty { "id" }}" }
    }
    return duplicates + rules
}
