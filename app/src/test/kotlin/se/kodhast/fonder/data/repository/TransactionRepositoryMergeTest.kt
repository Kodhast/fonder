package se.kodhast.fonder.data.repository

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType

/**
 * Sammanslagningsregeln i [TransactionRepository.upsertFund] ([mergedOver]) och kontraktet för
 * [TransactionRepository.setManualFeePercent] (issue #304). Rent JVM-test; samma beteende mot riktig
 * Room prövas i `RoomTransactionRepositoryTest` (instrumenttest).
 */
class TransactionRepositoryMergeTest {

    private val etf = Fund(
        fundId = "IE00BMFKG444",
        name = "Testindex ETF",
        isin = "IE00BMFKG444",
        instrumentType = InstrumentType.ETF,
        manualFeePercent = 0.2
    )

    @Test
    fun `en mager soktraff behaller lagrad avgift och instrumenttyp`() {
        // Sökträffen och importraden bär standardvärdena – de får inte radera användarens avgift
        // eller göra en ETF till en vanlig fond.
        val merged = Fund(fundId = etf.fundId, name = "Testindex ETF").mergedOver(etf)

        assertEquals(InstrumentType.ETF, merged.instrumentType)
        assertEquals(0.2, merged.manualFeePercent!!, 1e-12)
        assertEquals("IE00BMFKG444", merged.isin)
    }

    @Test
    fun `ifyllda varden vinner over de lagrade`() {
        val merged = etf.copy(manualFeePercent = 0.35, name = "Nytt namn").mergedOver(etf.copy(instrumentType = InstrumentType.FUND))

        assertEquals(InstrumentType.ETF, merged.instrumentType)
        assertEquals(0.35, merged.manualFeePercent!!, 1e-12)
        assertEquals("Nytt namn", merged.name)
    }

    @Test
    fun `en ny fond far standardvardena`() {
        val merged = Fund(fundId = "SHB0000442", name = "Fond A").mergedOver(null)

        assertEquals(InstrumentType.FUND, merged.instrumentType)
        assertNull(merged.manualFeePercent)
    }

    @Test
    fun `avgiften satts och rensas utan att rora resten av fonden`() = runTest {
        val repo = FakeTransactionRepository()
        repo.upsertFund(etf.copy(manualFeePercent = null))

        repo.setManualFeePercent(etf.fundId, 0.2)
        assertEquals(etf, repo.funds.value.single())

        repo.setManualFeePercent(etf.fundId, null)
        assertEquals(etf.copy(manualFeePercent = null), repo.funds.value.single())

        // En fond som inte finns skapas inte.
        repo.setManualFeePercent("SE0000000000", 0.5)
        assertEquals(1, repo.funds.value.size)
    }

    @Test
    fun `en avgift utanfor 0 till 100 eller NaN nekas`() {
        requireManualFeePercent(null)
        requireManualFeePercent(0.0)
        requireManualFeePercent(100.0)
        listOf(-0.01, 100.01, Double.NaN, Double.POSITIVE_INFINITY).forEach { percent ->
            assertThrows(IllegalArgumentException::class.java) { requireManualFeePercent(percent) }
        }
    }
}
