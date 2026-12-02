package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Test
import se.kodhast.fonder.domain.usecase.NewMoneyAmount.Parsed

/** Beloppet i kalkylatorn för nya pengar (ANA-16) tolkas som transaktionsformulärets tal. */
class NewMoneyAmountTest {

    @Test
    fun `tomt falt ar inget fel`() {
        assertEquals(Parsed.Empty, NewMoneyAmount.parse(""))
        assertEquals(Parsed.Empty, NewMoneyAmount.parse("   "))
    }

    @Test
    fun `mellanslag och hart mellanslag som tusentalsavgransare`() {
        assertEquals(Parsed.Amount(10_000.0), NewMoneyAmount.parse("10 000"))
        assertEquals(Parsed.Amount(10_000.0), NewMoneyAmount.parse("10 000"))
    }

    @Test
    fun `komma och punkt som decimaltecken`() {
        assertEquals(Parsed.Amount(1_234.5), NewMoneyAmount.parse("1 234,50"))
        assertEquals(Parsed.Amount(1_234.5), NewMoneyAmount.parse("1234.5"))
    }

    @Test
    fun `noll negativt och text ar ogiltigt`() {
        assertEquals(Parsed.Invalid, NewMoneyAmount.parse("0"))
        assertEquals(Parsed.Invalid, NewMoneyAmount.parse("-500"))
        assertEquals(Parsed.Invalid, NewMoneyAmount.parse("tio tusen"))
        assertEquals(Parsed.Invalid, NewMoneyAmount.parse("NaN"))
        assertEquals(Parsed.Invalid, NewMoneyAmount.parse("Infinity"))
    }

    @Test
    fun `orimligt stort belopp sags ut`() {
        assertEquals(Parsed.Amount(NewMoneyAmount.MAX_KR), NewMoneyAmount.parse("100 000 000"))
        assertEquals(Parsed.TooLarge, NewMoneyAmount.parse("100 000 000,01"))
        assertEquals(Parsed.TooLarge, NewMoneyAmount.parse("1e12"))
    }
}
