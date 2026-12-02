package se.kodhast.fonder.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.TransactionFormValidator

class TransactionFormValidatorTest {

    private val date = LocalDate.of(2026, 7, 1)

    @Test
    fun `giltig nar allt ar ifyllt och positivt`() {
        assertTrue(TransactionFormValidator.isValid("SHB0000442", 1.0, 100.0, date))
    }

    @Test
    fun `ogiltig utan vald fond`() {
        assertFalse(TransactionFormValidator.isValid(null, 1.0, 100.0, date))
    }

    @Test
    fun `ogiltig utan datum`() {
        assertFalse(TransactionFormValidator.isValid("SHB0000442", 1.0, 100.0, null))
    }

    @Test
    fun `ogiltig med noll eller negativt antal`() {
        assertFalse(TransactionFormValidator.isValid("SHB0000442", 0.0, 100.0, date))
        assertFalse(TransactionFormValidator.isValid("SHB0000442", -1.0, 100.0, date))
        assertFalse(TransactionFormValidator.isValid("SHB0000442", null, 100.0, date))
    }

    @Test
    fun `ogiltig med noll eller negativ kurs`() {
        assertFalse(TransactionFormValidator.isValid("SHB0000442", 1.0, 0.0, date))
        assertFalse(TransactionFormValidator.isValid("SHB0000442", 1.0, -5.0, date))
        assertFalse(TransactionFormValidator.isValid("SHB0000442", 1.0, null, date))
    }

    @Test
    fun `giltig med noll avgift (default) eller ospecificerad avgift`() {
        assertTrue(TransactionFormValidator.isValid("SHB0000442", 1.0, 100.0, date, fee = 0.0))
        assertTrue(TransactionFormValidator.isValid("SHB0000442", 1.0, 100.0, date))
    }

    @Test
    fun `giltig med positiv avgift`() {
        assertTrue(TransactionFormValidator.isValid("SHB0000442", 1.0, 100.0, date, fee = 25.0))
    }

    @Test
    fun `ogiltig med negativ eller okand avgift`() {
        assertFalse(TransactionFormValidator.isValid("SHB0000442", 1.0, 100.0, date, fee = -1.0))
        assertFalse(TransactionFormValidator.isValid("SHB0000442", 1.0, 100.0, date, fee = null))
    }

    @Test
    fun `ett salj over innehavet ar oversalj men avrundningen av en forifylld andel ar det inte`() {
        // TRX-5
        assertFalse(TransactionFormValidator.exceedsHolding(10.0, 10.0))
        assertFalse(TransactionFormValidator.exceedsHolding(38.4616, 38.46156))
        assertTrue(TransactionFormValidator.exceedsHolding(10.001, 10.0))
        assertTrue(TransactionFormValidator.exceedsHolding(1.0, 0.0))
    }

    // --- En ändrad transaktion prövas mot fondens hela historik (TRX-10, issue #312) ---

    private fun buy(id: Long, day: Long, shares: Double, fundId: String = "F") = Transaction(id = id, fundId = fundId, type = TransactionType.KOP, epochDay = day, shares = shares, pricePerShare = 100.0)

    private fun sell(id: Long, day: Long, shares: Double, fundId: String = "F") = Transaction(id = id, fundId = fundId, type = TransactionType.SALJ, epochDay = day, shares = shares, pricePerShare = 110.0)

    @Test
    fun `ett minskat kop gor ett senare salj omojligt fast dagens innehav ser rimligt ut`() {
        // Köp 10, sälj 8, köp 20: i dag ägs 22 andelar. Minskas det första köpet till 5 räcker det
        // inte till säljet dagen efter — innehavet i dag (17) avslöjar det inte.
        val history = listOf(buy(1, day = 100, shares = 10.0), sell(2, day = 101, shares = 8.0), buy(3, day = 200, shares = 20.0))

        val negative = TransactionFormValidator.firstNegativeHolding(history, buy(1, day = 100, shares = 5.0))

        assertNotNull(negative)
        assertEquals(101L, negative!!.epochDay)
        assertEquals(2L, negative.transactionId)
        assertEquals(3.0, negative.overshootShares, 1e-9)
    }

    @Test
    fun `ett andrat salj inom toleransen ar hela innehavet`() {
        val history = listOf(buy(1, day = 100, shares = 38.46156), sell(2, day = 101, shares = 10.0))

        assertNull(TransactionFormValidator.firstNegativeHolding(history, sell(2, day = 101, shares = 38.4616)))
        assertNotNull(TransactionFormValidator.firstNegativeHolding(history, sell(2, day = 101, shares = 38.47)))
    }

    @Test
    fun `ett salj flyttat fore kopet ar ett oversalj`() {
        val history = listOf(buy(1, day = 100, shares = 10.0), sell(2, day = 150, shares = 10.0))

        val negative = TransactionFormValidator.firstNegativeHolding(history, sell(2, day = 99, shares = 10.0))

        assertEquals(TransactionFormValidator.NegativeHolding(epochDay = 99, transactionId = 2, overshootShares = 10.0), negative)
    }

    @Test
    fun `ett kop flyttat efter saljet det finansierade ar ett oversalj`() {
        val history = listOf(buy(1, day = 100, shares = 10.0), sell(2, day = 150, shares = 10.0))

        val negative = TransactionFormValidator.firstNegativeHolding(history, buy(1, day = 151, shares = 10.0))

        assertEquals(2L, negative?.transactionId)
    }

    @Test
    fun `samma dag gar historiken i id-ordning som RealizedGainCalculator`() {
        // Köpet (id 1) och säljet (id 2) samma dag: köpet räknas först, så säljet täcks.
        val history = listOf(buy(1, day = 100, shares = 10.0), sell(2, day = 101, shares = 10.0))

        assertNull(TransactionFormValidator.firstNegativeHolding(history, sell(2, day = 100, shares = 10.0)))
    }

    @Test
    fun `andra fonders transaktioner paverkar inte provningen`() {
        val history = listOf(buy(1, day = 100, shares = 10.0, fundId = "ANNAN"), buy(2, day = 100, shares = 5.0), sell(3, day = 101, shares = 5.0))

        assertNotNull(TransactionFormValidator.firstNegativeHolding(history, buy(2, day = 100, shares = 4.0)))
        assertNull(TransactionFormValidator.firstNegativeHolding(history, buy(2, day = 100, shares = 6.0)))
    }

    @Test
    fun `ett sedan tidigare oversalt salj stoppar inte en andring som inte gor det varre`() {
        // Ett sälj utan köp före (ofullständig import): avgiften måste ändå gå att rätta.
        val history = listOf(sell(1, day = 100, shares = 5.0), buy(2, day = 200, shares = 10.0))

        assertNull(TransactionFormValidator.firstNegativeHolding(history, sell(1, day = 100, shares = 5.0).copy(fee = 9.0)))
        assertNull(TransactionFormValidator.firstNegativeHolding(history, sell(1, day = 100, shares = 4.0)))
        // Mer översålt än förut nekas.
        assertEquals(6.0, TransactionFormValidator.firstNegativeHolding(history, sell(1, day = 100, shares = 6.0))!!.overshootShares, 1e-9)
    }

    @Test
    fun `en okand rad laggs till i historiken`() {
        val history = listOf(buy(1, day = 100, shares = 10.0))

        assertNull(TransactionFormValidator.firstNegativeHolding(history, sell(9, day = 101, shares = 10.0)))
        assertNotNull(TransactionFormValidator.firstNegativeHolding(history, sell(9, day = 101, shares = 11.0)))
    }
}
