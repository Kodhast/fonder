package se.kodhast.fonder.data.repository

import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.testing.TestFonderData

/**
 * Avstådda bytesförslag (HEM-14) i Firestore (ADR-002, #341 steg C; ersätter `SuggestionDismissalDaoTest`): ett dokument
 * per fondpar och sort, och Ångra tar bort just det.
 */
class FirestoreSuggestionDismissalRepositoryTest {

    private val repository = FirestoreSuggestionDismissalRepository(TestFonderData().store)

    @Test
    fun avsta_igen_skriver_over_datumet_och_angra_tar_bort_bara_det_paret() = runTest {
        val day = LocalDate.of(2026, 10, 1)
        repository.dismiss("SE_A", "SE_B", SuggestionKind.RISK_PLAN, day)
        repository.dismiss("SE_A", "SE_B", SuggestionKind.RISK_PLAN, day.plusDays(3))
        repository.dismiss("SE_B", "SE_A", SuggestionKind.RISK_PLAN, day)
        // Samma par med en annan sort är ett eget val (issue #91).
        repository.dismiss("SE_A", "SE_B", SuggestionKind.FEE, day)

        assertEquals(
            listOf(
                SuggestionDismissal("SE_A", "SE_B", SuggestionKind.FEE, day.toEpochDay()),
                SuggestionDismissal("SE_A", "SE_B", SuggestionKind.RISK_PLAN, day.plusDays(3).toEpochDay()),
                SuggestionDismissal("SE_B", "SE_A", SuggestionKind.RISK_PLAN, day.toEpochDay())
            ),
            repository.observeAll().first()
        )

        repository.undoDismissal("SE_A", "SE_B", SuggestionKind.RISK_PLAN)

        assertEquals(listOf("SE_A" to SuggestionKind.FEE, "SE_B" to SuggestionKind.RISK_PLAN), repository.observeAll().first().map { it.sellIsin to it.kind })
    }
}
