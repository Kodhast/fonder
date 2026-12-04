package se.kodhast.fonder.data.imports

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.TransactionType

/**
 * Avanzas transaktionsexport (IMP-10, TP-13). Fixturen `imports/avanza-transaktioner.xlsx` är
 * påhittad men har exportens struktur: ett blad "in", delade strängar, datum som serienummer och
 * tomma celler som saknas helt.
 */
class AvanzaTransactionsParserTest {

    private val fixture: ByteArray = checkNotNull(javaClass.getResource("/imports/avanza-transaktioner.xlsx")).readBytes()

    private fun parseFixture() = checkNotNull(AvanzaTransactionsParser.parse(fixture, "transaktioner.xlsx"))

    private val csvHeader = "Datum;Konto;Typ av transaktion;Värdepapper/beskrivning;Antal;Kurs;Belopp;Transaktionsvaluta;Courtage;Valutakurs;Instrumentvaluta;ISIN;Resultat"

    private fun parseCsv(text: String) = AvanzaTransactionsParser.parse(text.toByteArray(Charsets.UTF_8), "transaktioner.csv")

    @Test
    fun `xlsx-exporten ger kopen och saljet med datum ur serienumret`() {
        val result = parseFixture()

        assertEquals(listOf(TransactionType.KOP, TransactionType.KOP, TransactionType.SALJ), result.transactions.map { it.type })
        val first = result.transactions.first()
        assertEquals("SE0000000301", first.isin)
        assertEquals("Testfond Global Index A", first.fundName)
        assertEquals(LocalDate.of(2026, 11, 3).toEpochDay(), first.epochDay)
        assertEquals(87.2519, first.shares, 1e-9)
        assertEquals(123.45, first.pricePerShare, 1e-9)
        assertEquals(10771.25, first.amount, 1e-9)
        assertEquals(0.0, first.fee, 1e-9)
        assertEquals("transaktioner.xlsx", first.sourceFileName)
    }

    @Test
    fun `courtage foljer med kopet`() {
        val withFee = parseFixture().transactions[1]

        assertEquals("SE0000000302", withFee.isin)
        assertEquals(1.5, withFee.fee, 1e-9)
        assertEquals(2506.5, withFee.amount, 1e-9)
    }

    @Test
    fun `saljets negativa antal sparas som magnitud`() {
        val sale = parseFixture().transactions[2]

        assertEquals(TransactionType.SALJ, sale.type)
        assertEquals(20.5, sale.shares, 1e-9)
        assertEquals(130.1, sale.pricePerShare, 1e-9)
        assertEquals(LocalDate.of(2026, 11, 20).toEpochDay(), sale.epochDay)
    }

    @Test
    fun `ovriga typer raknas per typ i filens ordning`() {
        val skipped = parseFixture().skipped

        assertEquals("transaktioner.xlsx", skipped.fileName)
        assertEquals(mapOf("Insättning" to 2, "Utdelning" to 1), skipped.countsByType)
        assertEquals(listOf("Insättning", "Utdelning"), skipped.countsByType.keys.toList())
        assertEquals(0, skipped.unreadable)
    }

    @Test
    fun `kolumnerna hittas pa rubriknamn i annan ordning och med extra kolumner`() {
        val csv = """
            ISIN;Extra;Kurs;Antal;Typ av transaktion;Datum;Värdepapper/beskrivning
            SE0000000301;x;123,45;87,2519;Köp;2026-11-03;Testfond Global Index A
        """.trimIndent()

        val tx = checkNotNull(parseCsv(csv)).transactions.single()

        assertEquals("SE0000000301", tx.isin)
        assertEquals(87.2519, tx.shares, 1e-9)
        assertEquals(123.45, tx.pricePerShare, 1e-9)
    }

    @Test
    fun `en fil utan Avanzas rubrikrad ar ingen transaktionsexport`() {
        assertNull(parseCsv("Datum;Belopp\n2026-11-03;100"))
        assertNull(AvanzaTransactionsParser.parse(ByteArray(0), "tom.csv"))
    }

    @Test
    fun `csv med BOM, CRLF, citattecken, decimalkomma och tusentalsavgransare`() {
        val csv = "${Char(0xFEFF)}$csvHeader\r\n" +
            "2026-11-03;9100001;Köp;\"Testfond; Global \"\"A\"\"\";1 087,2519;1 234,50;-1 434 000,00;SEK;-;;SEK;SE0000000301;-\r\n" +
            "2026-11-04;9100002;Sälj;Exempelbolaget B;-10;250,5;2 504,00;SEK;1,00;;SEK;SE0000000302;12,3\r\n"

        val result = checkNotNull(parseCsv(csv))

        val buy = result.transactions[0]
        assertEquals("Testfond; Global \"A\"", buy.fundName)
        assertEquals(1087.2519, buy.shares, 1e-9)
        assertEquals(1234.5, buy.pricePerShare, 1e-9)
        assertEquals(1_434_000.0, buy.amount, 1e-9)
        assertEquals(0.0, buy.fee, 1e-9)
        val sale = result.transactions[1]
        assertEquals(TransactionType.SALJ, sale.type)
        assertEquals(10.0, sale.shares, 1e-9)
        assertEquals(1.0, sale.fee, 1e-9)
    }

    @Test
    fun `kop och salj fran flera konton tas med och kontot lases inte`() {
        val csv = "$csvHeader\n" +
            "2026-11-03;1111111;Köp;Fond A;1;100;-100;SEK;;;SEK;SE0000000301;\n" +
            "2026-11-03;2222222;Köp;Fond A;1;100;-100;SEK;;;SEK;SE0000000301;\n"

        val result = checkNotNull(parseCsv(csv))

        assertEquals(2, result.transactions.size)
        // Två annars likadana rader skiljs åt av sin plats i filen.
        assertTrue(result.transactions[0] != result.transactions[1])
    }

    @Test
    fun `kop utan ISIN eller kurs raknas som olasbara`() {
        val csv = "$csvHeader\n" +
            "2026-11-03;1;Köp;Fond A;1;100;-100;SEK;;;SEK;;\n" +
            "2026-11-03;1;Köp;Fond A;1;-;-100;SEK;;;SEK;SE0000000301;\n" +
            "2026-11-03;1;Uttag;Uttag;;;-100;SEK;;;;;\n" +
            ";;;;;;;;;;;;\n"

        val result = checkNotNull(parseCsv(csv))

        assertTrue(result.transactions.isEmpty())
        assertEquals(2, result.skipped.unreadable)
        assertEquals(mapOf("Uttag" to 1), result.skipped.countsByType)
    }

    @Test
    fun `csv som inte ar UTF-8 lases som Windows-1252`() {
        val csv = "$csvHeader\n2026-11-03;1;Köp;Fond Å;1;100;-100;SEK;;;SEK;SE0000000301;\n"

        val result = AvanzaTransactionsParser.parse(csv.toByteArray(charset("windows-1252")), "latin.csv")

        assertEquals("Fond Å", checkNotNull(result).transactions.single().fundName)
    }

    @Test
    fun `kop och salj i annan valuta an kronor importeras inte utan raknas per typ`() {
        val csv = "$csvHeader\n" +
            "2026-11-03;1;Köp;US-fonden;2;10,5;-21;USD;;10,9;USD;US0000000001;\n" +
            "2026-11-04;1;Köp;Kronfond i dollar;2;100;-200;SEK;;;USD;SE0000000304;\n" +
            "2026-11-05;1;Sälj;Eurofonden;2;100;200;EUR;;;;SE0000000305;\n" +
            "2026-11-06;1;Köp;Kronfonden;2;100;-200;SEK;;;SEK;SE0000000306;\n"

        val result = checkNotNull(parseCsv(csv))

        assertEquals(listOf("SE0000000306"), result.transactions.map { it.isin })
        assertEquals(mapOf("Köp" to 2, "Sälj" to 1), result.skipped.otherCurrencyByType)
        assertTrue(result.skipped.countsByType.isEmpty())
    }

    @Test
    fun `en tom valutacell raknas som kronor`() {
        val csv = "$csvHeader\n" +
            "2026-11-05;1;Sälj;Fond utan valuta;2;100;200;;;;;SE0000000305;\n" +
            "2026-11-06;1;Köp;Fond med en valuta;2;100;-200;SEK;;;;SE0000000306;\n"

        val result = checkNotNull(parseCsv(csv))

        assertEquals(listOf("SE0000000305", "SE0000000306"), result.transactions.map { it.isin })
        assertTrue(result.skipped.otherCurrencyByType.isEmpty())
    }
}
