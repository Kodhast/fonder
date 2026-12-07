package se.kodhast.fonder.data.firestore

import se.kodhast.db.data.CollectionSource
import se.kodhast.db.data.EntityCollection
import se.kodhast.db.data.userCollection
import se.kodhast.db.schema.DbPaths
import se.kodhast.db.schema.SchemaPolicy

/**
 * En av Fonders samlingar under `users/{uid}` (ADR-002): namnet – samma som i `firestore.rules` och
 * `tools/db/db.config.json` – och codecen, som också bär regeln för dokument-id:t.
 */
class FonderCollection<T>(val name: String, val codec: KeyedCodec<T>) {
    /** Samlingen för den inloggade användaren ur [source] (`FirestoreCollections` i appen, `FakeCollections` i testerna). */
    fun open(source: CollectionSource): EntityCollection<Keyed<T>> = source.userCollection(FonderDb.PATHS, codec, name)
}

/**
 * Fonders databas i db-biblioteket, på ett ställe (ADR-002): dataformatet, sökvägarna och samlingstabellen. Testerna
 * håller namnen lika med `tools/db/db.config.json` och fälten lika med `firestore.rules` ([FonderRules]).
 */
object FonderDb {
    /** Databasens namn i projektet (namngiven databas, en per app). */
    const val DATABASE_ID = "fonder"

    /** Dataformatet på `users/{uid}.schemaVersion`. Höjs vid betydelseändring eller nytt enumvärde (`SchemaPolicy`). */
    val SCHEMA = SchemaPolicy(currentVersion = 1)

    /** Allt under `users/{uid}`. */
    val PATHS = DbPaths()

    val FUNDS = FonderCollection("funds", FundCodec)
    val TRANSACTIONS = FonderCollection("transactions", TransactionCodec)
    val SWITCH_WATCHES = FonderCollection("switchWatches", SwitchWatchCodec)
    val SUGGESTION_RECORDS = FonderCollection("suggestionRecords", SuggestionRecordCodec)
    val SUGGESTION_DISMISSALS = FonderCollection("suggestionDismissals", SuggestionDismissalCodec)
    val SETTINGS = FonderCollection("settings", AppSettingsCodec)

    /** Samlingarna i samma ordning som i rules och `db.config.json`. */
    val COLLECTIONS: List<FonderCollection<*>> = listOf(FUNDS, TRANSACTIONS, SWITCH_WATCHES, SUGGESTION_RECORDS, SUGGESTION_DISMISSALS, SETTINGS)

    /** Samlingarna med numeriska dokument-id (`isLongId` i rules, [LongIds]). */
    val LONG_ID_COLLECTIONS: Set<String> = setOf(TRANSACTIONS.name, SWITCH_WATCHES.name, SUGGESTION_RECORDS.name)
}
