package se.kodhast.fonder.data.repository

import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import se.kodhast.fonder.data.firestore.FonderStore
import se.kodhast.fonder.data.firestore.SuggestionDismissalCodec
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionKind

/** Avstådda bytesförslag (HEM-14) — se [SuggestionDismissal]. */
interface SuggestionDismissalRepository {

    /** Alla avståenden, även utgångna — giltigheten avgörs av [se.kodhast.fonder.domain.usecase.SuggestionDismissals]. */
    fun observeAll(): Flow<List<SuggestionDismissal>>

    /** Avstår från paret från och med [today]; ett tidigare avstående för samma par skrivs över. */
    suspend fun dismiss(sellIsin: String, buyIsin: String, kind: SuggestionKind, today: LocalDate = LocalDate.now())

    /** Ångrar ett avstående — förslaget visas igen om planen ger det. */
    suspend fun undoDismissal(sellIsin: String, buyIsin: String, kind: SuggestionKind)
}

/** Avstådda bytesförslag i Firestore (ADR-002, #341 steg C) – samlingen `suggestionDismissals`, ett dokument per par och sort. */
@Singleton
class FirestoreSuggestionDismissalRepository @Inject constructor(
    private val store: FonderStore
) : SuggestionDismissalRepository {

    override fun observeAll(): Flow<List<SuggestionDismissal>> = store.suggestionDismissals.values.map { list ->
        list.sortedWith(compareBy({ it.sellIsin }, { it.buyIsin }, { it.kind.name }))
    }

    /** Dokument-id:t är paret och sorten (`SuggestionDismissalCodec`), så att avstå igen ersätter datumet – ingen läsning behövs. */
    override suspend fun dismiss(sellIsin: String, buyIsin: String, kind: SuggestionKind, today: LocalDate) {
        store.suggestionDismissals.upsert(SuggestionDismissal(sellIsin = sellIsin, buyIsin = buyIsin, kind = kind, dismissedAtEpochDay = today.toEpochDay()))
    }

    override suspend fun undoDismissal(sellIsin: String, buyIsin: String, kind: SuggestionKind) {
        store.suggestionDismissals.delete(SuggestionDismissalCodec.idOf(SuggestionDismissal(sellIsin = sellIsin, buyIsin = buyIsin, kind = kind, dismissedAtEpochDay = 0)))
    }
}
