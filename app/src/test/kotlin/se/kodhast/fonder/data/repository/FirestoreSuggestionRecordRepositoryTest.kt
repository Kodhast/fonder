package se.kodhast.fonder.data.repository

import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import se.kodhast.db.data.DataError
import se.kodhast.fonder.domain.model.SuggestionCandidate
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.testing.SilentAndroidLog
import se.kodhast.fonder.testing.TestFonderData

/**
 * [FirestoreSuggestionRecordRepository] mot db-bibliotekets fejk (ADR-002, #341 steg C) – ersätter
 * `RoomSuggestionRecordRepositoryTest`: flytt och inspelning av en omräknad plan är **en** skrivning (HEM-8, issue #143),
 * antingen hela körningen eller ingenting.
 */
class FirestoreSuggestionRecordRepositoryTest {

    @get:Rule
    val log = SilentAndroidLog()

    private val data = TestFonderData()
    private val repository = FirestoreSuggestionRecordRepository(data.store)

    private fun record(id: Long = 0, planIndex: Int, buyIsin: String, batchEpochMillis: Long, day: Long = 20_000) = SuggestionRecord(
        id = id, suggestedAtEpochDay = day, planIndex = planIndex, sellIsin = "SE_SALJ", buyIsin = buyIsin,
        sellNavAtSuggestion = 100.0, buyNavAtSuggestion = 50.0, switchValueKr = 1_000.0, batchEpochMillis = batchEpochMillis
    )

    private fun candidates(vararg isins: String) = isins.mapIndexed { position, isin -> SuggestionCandidate(isin = isin, name = "Fond $isin", position = position, totalFee = 0.2, risk = 4) }

    @Test
    fun commitBatch_flyttar_och_spelar_in_som_en_korning() = runTest {
        repository.record(record(planIndex = 0, buyIsin = "SE_A", batchEpochMillis = 1_000))
        val existing = repository.observeHistory().first().single()

        repository.commitBatch(
            moves = listOf(SuggestionRecordRepository.BatchMove(existing.id, batchEpochMillis = 2_000, planIndex = 1, switchValueKr = 2_500.0)),
            records = listOf(record(planIndex = 0, buyIsin = "SE_B", batchEpochMillis = 2_000))
        )

        val latest = repository.observeLatestBatch().first()
        assertEquals(listOf("SE_B", "SE_A"), latest.map { it.buyIsin })
        assertEquals(listOf(0, 1), latest.map { it.planIndex })
        assertEquals(existing.id, latest.last().id)
        assertEquals(2_500.0, latest.last().switchValueKr!!, 1e-9)
        assertEquals(2, repository.observeHistory().first().size)
    }

    @Test
    fun commitBatch_skriver_ingenting_nar_skrivningen_nekas() = runTest {
        // En halv körning utan sitt steg 0 hade visat ingen plan alls: nekas skrivningen (här av spärren) står den
        // förra körningen kvar orörd.
        repository.record(record(planIndex = 0, buyIsin = "SE_A", batchEpochMillis = 1_000))
        val existing = repository.observeHistory().first().single()
        data.tripBrake()

        try {
            repository.commitBatch(
                moves = listOf(SuggestionRecordRepository.BatchMove(existing.id, batchEpochMillis = 2_000, planIndex = 1, switchValueKr = 2_500.0)),
                records = listOf(record(planIndex = 0, buyIsin = "SE_B", batchEpochMillis = 2_000))
            )
            fail("skrivningen skulle ha nekats")
        } catch (expected: DataError) {
            assertEquals(DataError.TooManyCalls, expected)
        }

        data.brake.reset()
        val kept = repository.observeHistory().first().single()
        assertEquals(1_000L, kept.batchEpochMillis)
        assertEquals(0, kept.planIndex)
        assertEquals(1_000.0, kept.switchValueKr!!, 1e-9)
    }

    @Test
    fun en_ny_rad_skriver_aldrig_over_en_befintlig_med_samma_id() = runTest {
        // Room avvisade id-krocken; i Firestore hade samma id skrivit över raden. Den nya raden får ett eget id.
        repository.record(record(planIndex = 0, buyIsin = "SE_A", batchEpochMillis = 1_000))
        val existing = repository.observeHistory().first().single()

        repository.commitBatch(moves = emptyList(), records = listOf(record(id = existing.id, planIndex = 0, buyIsin = "SE_B", batchEpochMillis = 2_000)))
        repository.record(record(id = existing.id, planIndex = 0, buyIsin = "SE_C", batchEpochMillis = 3_000))

        val stored = repository.observeHistory().first()
        assertEquals(setOf("SE_A", "SE_B", "SE_C"), stored.map { it.buyIsin }.toSet())
        assertEquals(3, stored.map { it.id }.toSet().size)
        assertEquals(existing, stored.single { it.buyIsin == "SE_A" })
    }

    @Test
    fun commitBatch_skriver_nya_radens_kandidater_och_byter_den_flyttades() = runTest {
        // Issue #239: en flyttad rad får den nya körningens alternativ, inte de den spelades in med.
        repository.record(record(planIndex = 0, buyIsin = "SE_A", batchEpochMillis = 1_000).copy(candidates = candidates("SE_GAMMAL1", "SE_GAMMAL2")))
        val existing = repository.observeHistory().first().single()
        assertEquals(listOf("SE_GAMMAL1", "SE_GAMMAL2"), existing.candidates.map { it.isin })
        assertEquals(existing.id, existing.candidates.first().recordId)

        repository.commitBatch(
            moves = listOf(
                SuggestionRecordRepository.BatchMove(existing.id, batchEpochMillis = 2_000, planIndex = 1, switchValueKr = 2_500.0, candidates = candidates("SE_NY"))
            ),
            records = listOf(record(planIndex = 0, buyIsin = "SE_B", batchEpochMillis = 2_000).copy(candidates = candidates("SE_B1", "SE_B2", "SE_B3")))
        )

        val latest = repository.observeLatestBatch().first()
        assertEquals(listOf(listOf("SE_B1", "SE_B2", "SE_B3"), listOf("SE_NY")), latest.map { row -> row.candidates.map { it.isin } })
        assertEquals(listOf(0, 1, 2), latest.first().candidates.map { it.position })
        assertEquals(listOf(existing.id), latest.last().candidates.map { it.recordId })
    }

    @Test
    fun commitBatch_hoppar_over_en_flyttad_rad_som_forsvunnit_utan_att_falla() = runTest {
        // Raden lästes före skrivningen och kan ha gallrats eller ersatts av en återställning sedan – den återuppstår inte.
        repository.commitBatch(
            moves = listOf(SuggestionRecordRepository.BatchMove(id = 999, batchEpochMillis = 2_000, planIndex = 1, switchValueKr = 2_500.0, candidates = candidates("SE_X"))),
            records = listOf(record(planIndex = 0, buyIsin = "SE_B", batchEpochMillis = 2_000).copy(candidates = candidates("SE_B1")))
        )

        val stored = repository.observeHistory().first().single()
        assertEquals("SE_B", stored.buyIsin)
        assertEquals(listOf("SE_B1"), stored.candidates.map { it.isin })
    }

    @Test
    fun senaste_korningen_ar_riskplanens_senaste_dygn_och_korning_i_planordning() = runTest {
        repository.record(record(planIndex = 0, buyIsin = "SE_GAMMAL", batchEpochMillis = 1_000, day = 19_999))
        repository.record(record(planIndex = 1, buyIsin = "SE_B", batchEpochMillis = 2_000))
        repository.record(record(planIndex = 0, buyIsin = "SE_A", batchEpochMillis = 2_000))
        repository.record(record(planIndex = 0, buyIsin = "SE_TIDIG", batchEpochMillis = 1_500))
        // Ett avgiftsbyte samma dygn ingår aldrig i planen (issue #91).
        repository.record(record(planIndex = 0, buyIsin = "SE_AVGIFT", batchEpochMillis = 3_000).copy(kind = SuggestionKind.FEE))

        assertEquals(listOf("SE_A", "SE_B"), repository.observeLatestBatch().first().map { it.buyIsin })
    }

    @Test
    fun setFollowed_andrar_bara_flaggan_och_prune_tar_bort_det_som_ar_for_gammalt() = runTest {
        val today = LocalDate.ofEpochDay(20_000)
        repository.record(record(planIndex = 0, buyIsin = "SE_NY", batchEpochMillis = 1_000))
        repository.record(record(planIndex = 0, buyIsin = "SE_GAMMAL", batchEpochMillis = 1_000, day = 20_000 - SuggestionRecordRepository.RETENTION_DAYS - 1))
        val fresh = repository.observeHistory().first().first { it.buyIsin == "SE_NY" }

        repository.setFollowed(fresh.id, true)
        repository.prune(today)

        val stored = repository.observeHistory().first().single()
        assertEquals(fresh.copy(followed = true), stored)
        assertTrue(repository.hasRecordedToday("SE_SALJ", "SE_NY", 20_000, SuggestionKind.RISK_PLAN))
    }
}
