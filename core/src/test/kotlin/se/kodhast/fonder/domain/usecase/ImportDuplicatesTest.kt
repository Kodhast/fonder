package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/** Dubblettkontrollen i orderimporten (IMP-11). Påhittade fonder och belopp. */
class ImportDuplicatesTest {

    private fun tx(
        fundId: String = "SE0000000201",
        type: TransactionType = TransactionType.KOP,
        epochDay: Long = 20_000,
        shares: Double = 87.2519,
        price: Double = 198.76
    ) = Transaction(fundId = fundId, type = type, epochDay = epochDay, shares = shares, pricePerShare = price)

    @Test
    fun `samma fond, dag, typ, antal och kurs ar en dubblett`() {
        assertEquals(setOf(0), ImportDuplicates.find(listOf(tx()), listOf(tx())))
    }

    @Test
    fun `ett kop inskrivet for hand med tva decimaler kanns igen`() {
        val manual = tx(shares = 87.25, price = 198.76)

        assertTrue(ImportDuplicates.same(tx(shares = 87.2519), manual))
        assertTrue(ImportDuplicates.same(tx(price = 198.755), tx(price = 198.76)))
    }

    @Test
    fun `utanfor avrundningen ar det ingen dubblett`() {
        assertFalse(ImportDuplicates.same(tx(shares = 87.2519), tx(shares = 87.26)))
        assertFalse(ImportDuplicates.same(tx(price = 198.76), tx(price = 198.78)))
    }

    @Test
    fun `annan fond, dag eller typ ar ingen dubblett`() {
        val imported = listOf(
            tx(fundId = "SE0000000202"),
            tx(epochDay = 20_001),
            tx(type = TransactionType.SALJ)
        )

        assertEquals(emptySet<Int>(), ImportDuplicates.find(imported, listOf(tx())))
    }

    @Test
    fun `en sparad transaktion matchar hogst en rad`() {
        // Två likadana köp samma dag i filen, ett sparat: bara det första är en dubblett.
        assertEquals(setOf(0), ImportDuplicates.find(listOf(tx(), tx()), listOf(tx())))
        assertEquals(setOf(0, 1), ImportDuplicates.find(listOf(tx(), tx()), listOf(tx(), tx())))
    }

    @Test
    fun `en rad utan fond ar aldrig en dubblett`() {
        assertEquals(setOf(1), ImportDuplicates.find(listOf(null, tx()), listOf(tx())))
    }

    @Test
    fun `utan sparade transaktioner finns inga dubbletter`() {
        assertEquals(emptySet<Int>(), ImportDuplicates.find(listOf(tx()), emptyList()))
    }

    @Test
    fun `en rad lika med en rad ur en tidigare vald fil ar en dubblett`() {
        val imported = listOf(tx(), tx(), tx(shares = 1.0))

        // Fil 0: raderna 0 och 2; fil 1: rad 1. Bara rad 1 – samma som rad 0 ur en tidigare fil – är en dubblett.
        assertEquals(setOf(1), ImportDuplicates.find(imported, emptyList(), fileIndices = listOf(0, 1, 0)))
    }

    @Test
    fun `likadana rader i samma fil ar inga dubbletter av varandra`() {
        assertEquals(emptySet<Int>(), ImportDuplicates.find(listOf(tx(), tx()), emptyList(), fileIndices = listOf(0, 0)))
    }

    @Test
    fun `ordningen i listan spelar ingen roll, filordningen avgor`() {
        // Raden ur den senare filen står först (sälj före köp i granskningen) – den är ändå dubbletten.
        assertEquals(setOf(0), ImportDuplicates.find(listOf(tx(), tx()), emptyList(), fileIndices = listOf(1, 0)))
    }

    @Test
    fun `en rad ur en tidigare fil forbrukas av hogst en rad i en senare fil`() {
        // Fil 0: ett köp; fil 1: två likadana köp. Bara ett av dem är en dubblett.
        assertEquals(1, ImportDuplicates.find(listOf(tx(), tx(), tx()), emptyList(), fileIndices = listOf(0, 1, 1)).size)
        assertEquals(setOf(1), ImportDuplicates.find(listOf(tx(), tx(), tx()), emptyList(), fileIndices = listOf(0, 1, 1)))
    }

    @Test
    fun `svaret beror inte pa listordningen`() {
        // Samma rader i omvänd ordning: fil 0 förbrukar det sparade köpet, fil 1:s rad blir dubblett mot fil 0.
        val forward = ImportDuplicates.find(listOf(tx(), tx(), tx()), listOf(tx()), fileIndices = listOf(0, 1, 1))
        val reversed = ImportDuplicates.find(listOf(tx(), tx(), tx()), listOf(tx()), fileIndices = listOf(1, 1, 0))

        assertEquals(setOf(0, 1), forward)
        assertEquals(setOf(2, 0), reversed)
    }
}
