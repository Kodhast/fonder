package se.kodhast.fonder.data.imports

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.TransactionType

/**
 * Fälten har samma namn och form som i en riktig köpnota från Avanza (verifierad 2026-12-08, IMP-12),
 * men värdena är påhittade. Notans sidtext har bara rubrikerna; värdena står i formulärfälten.
 */
private val KOPNOTA = mapOf(
    "adress_line_1" to "Avanza Bank AB",
    "instrument_headline" to "Enligt uppdrag har vi för Er räkning köpt följande värdepapper:",
    "instrument_name" to "Exempel Global Index UCITS ETF 1C",
    "isin_number" to "IE0000000307",
    "label_explanation" to "HK=Handelskapacitet, K=kommission, E=Egen räkning, I=Inbördes",
    "misc_1_label" to "Totalt antal",
    "misc_1_value" to "12",
    "sum_1_label" to "Köpeskilling (SEK)",
    "sum_1_value" to "3 702,00",
    "sum_2_label" to "Courtage (SEK)",
    "sum_2_value" to "9,26",
    "sum_3_label" to " ",
    "sum_3_value" to " ",
    "total_sum_label" to "ATT BETALA (SEK)",
    "total_sum_value" to "3 711,26",
    "business_date" to "2026-11-20",
    "payment_date" to "2026-11-24",
    "instrument_1_label" to "Antal",
    "instrument_3_label" to "Kurs",
    "instrument_4_label" to "Valuta",
    "instrument_5_label" to "Tid",
    "instrument_6_label" to "Ordertyp",
    "instrument_7_label" to "MP",
    "instrument_8_label" to "HK",
    "instrument_1_1_value" to "12",
    "instrument_3_1_value" to "308,50",
    "instrument_4_1_value" to "SEK",
    "instrument_5_1_value" to "261120 09:00:27",
    "instrument_6_1_value" to "L",
    "instrument_7_1_value" to "XSTO",
    "instrument_8_1_value" to "K",
    "instrument_1_2_value" to " ",
    "instrument_3_2_value" to " "
)

class AvanzaAvrakningsnotaParserTest {

    @Test
    fun `kopnotan ger ett kop med courtaget som avgift`() {
        val result = AvanzaAvrakningsnotaParser.parse(KOPNOTA, "nota.pdf")!!

        val tx = result.transactions.single()
        assertEquals("IE0000000307", tx.isin)
        assertEquals("Exempel Global Index UCITS ETF 1C", tx.fundName)
        assertEquals("", tx.fundCompanyName)
        assertEquals(TransactionType.KOP, tx.type)
        assertEquals(LocalDate.of(2026, 11, 20).toEpochDay(), tx.epochDay)
        assertEquals(12.0, tx.shares, 1e-9)
        assertEquals(308.5, tx.pricePerShare, 1e-9)
        assertEquals(3702.0, tx.amount, 1e-9)
        assertEquals(9.26, tx.fee, 1e-9)
        assertEquals("nota.pdf", tx.sourceFileName)
        assertTrue(result.skipped.isEmpty)
    }

    @Test
    fun `salt i rubriken ger ett salj`() {
        val fields = KOPNOTA + ("instrument_headline" to "Enligt uppdrag har vi för Er räkning sålt följande värdepapper:")

        assertEquals(TransactionType.SALJ, AvanzaAvrakningsnotaParser.parse(fields, "nota.pdf")!!.transactions.single().type)
    }

    @Test
    fun `flera avslut blir en transaktion vardera och courtaget hamnar pa det forsta`() {
        val fields = KOPNOTA + mapOf(
            "instrument_1_1_value" to "5",
            "instrument_1_2_value" to "7",
            "instrument_3_2_value" to "308,70",
            "instrument_4_2_value" to "SEK",
            "instrument_5_2_value" to "261120 09:00:31"
        )

        val transactions = AvanzaAvrakningsnotaParser.parse(fields, "nota.pdf")!!.transactions

        assertEquals(listOf(5.0, 7.0), transactions.map { it.shares })
        assertEquals(listOf(308.5, 308.7), transactions.map { it.pricePerShare })
        assertEquals(listOf(9.26, 0.0), transactions.map { it.fee })
        assertEquals(listOf(1, 2), transactions.map { it.sourceRow })
    }

    @Test
    fun `kolumnerna hittas pa rubrik och inte pa plats`() {
        val fields = KOPNOTA.filterKeys { !it.startsWith("instrument_") || it == "instrument_headline" || it == "instrument_name" } + mapOf(
            "instrument_1_label" to "Kurs",
            "instrument_2_label" to "Antal",
            "instrument_1_1_value" to "308,50",
            "instrument_2_1_value" to "12"
        )

        val tx = AvanzaAvrakningsnotaParser.parse(fields, "nota.pdf")!!.transactions.single()

        assertEquals(12.0, tx.shares, 1e-9)
        assertEquals(308.5, tx.pricePerShare, 1e-9)
    }

    @Test
    fun `utan affarsdatum anvands radens tid`() {
        val fields = KOPNOTA - "business_date"

        assertEquals(LocalDate.of(2026, 11, 20).toEpochDay(), AvanzaAvrakningsnotaParser.parse(fields, "nota.pdf")!!.transactions.single().epochDay)
    }

    @Test
    fun `ett avslut i annan valuta importeras inte utan raknas`() {
        val fields = KOPNOTA + ("instrument_4_1_value" to "USD")

        val result = AvanzaAvrakningsnotaParser.parse(fields, "nota.pdf")!!

        assertTrue(result.transactions.isEmpty())
        assertEquals(mapOf("Köp" to 1), result.skipped.otherCurrencyByType)
    }

    @Test
    fun `ett avslut som inte gar att lasa raknas som olasbart`() {
        val fields = KOPNOTA + ("instrument_3_1_value" to "okänd")

        val result = AvanzaAvrakningsnotaParser.parse(fields, "nota.pdf")!!

        assertTrue(result.transactions.isEmpty())
        assertEquals(1, result.skipped.unreadable)
    }

    @Test
    fun `utan isin eller utan kopt eller salt ar det ingen avanzanota`() {
        assertNull(AvanzaAvrakningsnotaParser.parse(emptyMap(), "nota.pdf"))
        assertNull(AvanzaAvrakningsnotaParser.parse(KOPNOTA - "isin_number", "nota.pdf"))
        assertNull(AvanzaAvrakningsnotaParser.parse(KOPNOTA + ("instrument_headline" to "Utdelning"), "nota.pdf"))
    }
}
