package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.Breakdown
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.LookThroughEntry
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.LookThroughFund
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.MissingFund

/**
 * [PortfolioLookThroughCalc] (POR-13, POR-14, issue #307). Golden-värdena kommer ur
 * `python tools/fondmatte/fondmatte.py golden tools/fondmatte/genomlysning.json` → `look_through.<fall>`;
 * fallens namn står i testnamnen. Påhittade fonder, bolag, vikter och värden.
 */
class PortfolioLookThroughCalcTest {

    private val eps = 1e-9
    private val today = LocalDate.of(2026, 12, 2)

    private fun e(key: String, name: String, weight: Double) = LookThroughEntry(key, name, weight)

    private val glob = LookThroughFund(
        fundId = "GLOB",
        name = "Nordisk Global Index",
        valueKr = 120_000.0,
        holdings = listOf(
            e("5001", "Nordljus Data", 0.045),
            e("5002", "Fjällchip", 0.040),
            e("5003", "Polaris Mjukvara", 0.030),
            e("5004", "Kustbanken", 0.012),
            e("5005", "Älvkraft", 0.010),
            e("5006", "Granit Läkemedel", 0.009),
            e("5007", "Nordljus Data ser. B", 0.006)
        ),
        countries = listOf(
            e("US", "USA", 0.62),
            e("JP", "Japan", 0.06),
            e("GB", "Storbritannien", 0.04),
            e("FR", "Frankrike", 0.03),
            e("CA", "Kanada", 0.03),
            e("SE", "Sverige", 0.02),
            e("DE", "Tyskland", 0.02)
        ),
        sectors = listOf(
            e("IT", "Informationsteknik", 0.26),
            e("FIN", "Finans", 0.16),
            e("HALSA", "Hälsovård", 0.11),
            e("IND", "Industri", 0.10),
            e("KONS", "Sällanköpsvaror", 0.10),
            e("KOMM", "Kommunikation", 0.08),
            e("ENERGI", "Energi", 0.04)
        ),
        portfolioDate = LocalDate.of(2026, 10, 31)
    )

    private val tekn = LookThroughFund(
        fundId = "TEKN",
        name = "Nordisk Teknik 100 UCITS ETF",
        valueKr = 45_000.0,
        holdings = listOf(
            e("5002", "Fjällchip", 0.09),
            e("5001", "Nordljus Data", 0.085),
            e("5003", "Polaris Mjukvara", 0.08),
            e("5008", "Molnväg", 0.05),
            e("5009", "Snöbyte", 0.04),
            e("5001", "Nordljus Data", 0.005)
        ),
        countries = listOf(e("US", "USA", 0.97), e("CA", "Kanada", 0.02), e("NL", "Nederländerna", 0.015)),
        sectors = listOf(
            e("IT", "Informationsteknik", 0.60),
            e("KOMM", "Kommunikation", 0.18),
            e("KONS", "Sällanköpsvaror", 0.14),
            e("HALSA", "Hälsovård", 0.05),
            e("IND", "Industri", 0.03)
        ),
        portfolioDate = LocalDate.of(2026, 11, 28)
    )

    private val till = LookThroughFund(
        fundId = "TILL",
        name = "Nordisk Tillväxtmarknader",
        valueKr = 18_000.0,
        holdings = listOf(e("5010", "Formosa Halvledare", 0.10), e("5011", "Lotus Handel", 0.05), e("5002", "Fjällchip", 0.01)),
        countries = listOf(
            e("TW", "Taiwan", 0.22),
            e("IN", "Indien", 0.20),
            e("CN", "Kina", 0.24),
            e("KR", "Sydkorea", 0.11),
            e("BR", "Brasilien", 0.05),
            e("ZA", "Sydafrika", 0.03)
        ),
        sectors = listOf(
            e("IT", "Informationsteknik", 0.24),
            e("FIN", "Finans", 0.22),
            e("KONS", "Sällanköpsvaror", 0.13),
            e("KOMM", "Kommunikation", 0.10),
            e("ENERGI", "Energi", 0.05)
        ),
        portfolioDate = LocalDate.of(2026, 6, 30)
    )

    private val rant = LookThroughFund("RANT", "Nordisk Korträntefond", 40_000.0, null, null, null, null)

    private fun assertEntries(expected: List<Pair<String, Double>>, breakdown: Breakdown) {
        assertEquals(expected.map { it.first }, breakdown.entries.map { it.key })
        expected.zip(breakdown.entries) { (_, fraction), actual -> assertEquals(fraction, actual.fraction, eps) }
    }

    private fun assertMissing(expected: List<Pair<String, Double>>, breakdown: Breakdown) {
        assertEquals(expected.map { it.first }, breakdown.missingFunds.map { it.fundId })
        expected.zip(breakdown.missingFunds) { (_, fraction), actual -> assertEquals(fraction, actual.portfolioFraction, eps) }
    }

    @Test
    fun `kontrollexempel - bolag viktade pa fonderna med uppgift, aktieslag som tva bolag, dubblett ihopslagen`() {
        val r = PortfolioLookThroughCalc.compute(listOf(glob, tekn, till, rant))

        assertEquals(223_000.0, r.totalValueKr, eps)
        assertEntries(
            listOf(
                "5001" to 0.051639344262295085, "5002" to 0.049344262295081966, "5003" to 0.03934426229508197,
                "5008" to 0.012295081967213115, "5009" to 0.009836065573770493, "5010" to 0.009836065573770493,
                "5004" to 0.007868852459016393, "5005" to 0.006557377049180328, "5006" to 0.005901639344262295,
                "5011" to 0.004918032786885246, "5007" to 0.003934426229508197
            ),
            r.holdings
        )
        assertEquals(9450.0, r.holdings.entries[0].valueKr, eps)
        assertEquals("Nordljus Data", r.holdings.entries[0].name)
        assertEquals(listOf("5001", "5002", "5003", "5008", "5009"), r.holdings.top.map { it.key })
        assertEquals(0.20147540983606557, r.holdings.knownFraction, eps)
        assertEquals(183_000.0, r.holdings.coveredValueKr, eps)
        assertEquals(0.820627802690583, r.holdings.coveredFraction, eps)
        assertEquals(listOf(MissingFund("RANT", "Nordisk Korträntefond", 0.17937219730941703)), r.holdings.missingFunds)
    }

    @Test
    fun `kontrollexempel - lander topp fem plus Ovriga, lander over 100 procent skalas`() {
        val r = PortfolioLookThroughCalc.compute(listOf(glob, tekn, till, rant))

        assertEntries(
            listOf(
                "US" to 0.6438952777098117, "JP" to 0.03934426229508197, "GB" to 0.02622950819672131,
                "CA" to 0.024565696109615856, "CN" to 0.02360655737704918, "TW" to 0.021639344262295083,
                "FR" to 0.019672131147540985, "IN" to 0.019672131147540985, "DE" to 0.013114754098360656,
                "SE" to 0.013114754098360656, "KR" to 0.010819672131147541, "BR" to 0.004918032786885246,
                "NL" to 0.003670173721556154, "ZA" to 0.0029508196721311475
            ),
            r.countries
        )
        assertEquals(117_832.83582089553, r.countries.entries[0].valueKr, 1e-6)
        assertEquals(0.24235869831171997, r.countries.otherFraction, eps)
        assertEquals(0.8672131147540985, r.countries.knownFraction, eps)
        assertMissing(listOf("RANT" to 0.17937219730941703), r.countries)
    }

    @Test
    fun `kontrollexempel - branscher topp fem plus Ovriga`() {
        val r = PortfolioLookThroughCalc.compute(listOf(glob, tekn, till, rant))

        assertEntries(
            listOf(
                "IT" to 0.3416393442622951,
                "FIN" to 0.12655737704918033,
                "KONS" to 0.11278688524590164,
                "KOMM" to 0.10655737704918032,
                "HALSA" to 0.08442622950819673,
                "IND" to 0.07295081967213114,
                "ENERGI" to 0.03114754098360656
            ),
            r.sectors
        )
        assertEquals(0.22803278688524586, r.sectors.otherFraction, eps)
        assertMissing(listOf("RANT" to 0.17937219730941703), r.sectors)
    }

    @Test
    fun `kontrollexempel - overlapp per fondpar fallande, tackning per fond, aldsta datum gammalt`() {
        val r = PortfolioLookThroughCalc.compute(listOf(glob, tekn, till, rant))

        assertEquals(listOf("GLOB/TEKN", "GLOB/TILL", "TEKN/TILL"), r.overlaps.map { "${it.fundIdA}/${it.fundIdB}" })
        listOf(0.115, 0.01, 0.01).zip(r.overlaps) { e, o -> assertEquals(e, o.fraction, eps) }
        assertEquals(listOf(3, 1, 1), r.overlaps.map { it.commonCount })
        assertEquals("Nordisk Teknik 100 UCITS ETF", r.overlaps[0].nameB)

        assertEquals(listOf("GLOB", "TEKN", "TILL"), r.coverage.map { it.fundId })
        listOf(0.152, 0.35, 0.16).zip(r.coverage) { e, c -> assertEquals(e, c.holdingsFraction, eps) }

        assertEquals(LocalDate.of(2026, 6, 30), r.oldestPortfolioDate)
        assertTrue(r.isStale(today))
    }

    @Test
    fun `ingen_uppgift - inga poster, alla fonder saknas med andel av portfoljen, tom lista som saknad`() {
        val tillUtan = LookThroughFund("TILL", "Nordisk Tillväxtmarknader", 10_000.0, emptyList(), null, null, LocalDate.of(2026, 6, 30))
        val r = PortfolioLookThroughCalc.compute(listOf(rant, tillUtan))

        for (b in listOf(r.holdings, r.countries, r.sectors)) {
            assertTrue(b.entries.isEmpty())
            assertEquals(0.0, b.otherFraction, eps)
            assertEquals(0.0, b.coveredFraction, eps)
            assertMissing(listOf("RANT" to 0.8, "TILL" to 0.2), b)
        }
        assertTrue(r.overlaps.isEmpty())
        assertTrue(r.coverage.isEmpty())
        assertNull(r.oldestPortfolioDate)
        assertFalse(r.isStale(today))
    }

    @Test
    fun `en_fond - fondens egna vikter, inget overlapp, exakt 100 dagar ar inte gammalt`() {
        val one = glob.copy(
            holdings = listOf(e("5001", "Nordljus Data", 0.045), e("5002", "Fjällchip", 0.040)),
            countries = listOf(e("US", "USA", 0.62), e("JP", "Japan", 0.06)),
            sectors = listOf(e("IT", "Informationsteknik", 0.26)),
            portfolioDate = LocalDate.of(2026, 8, 24)
        )
        val r = PortfolioLookThroughCalc.compute(listOf(one))

        assertEntries(listOf("5001" to 0.045, "5002" to 0.04), r.holdings)
        assertEquals(0.915, r.holdings.otherFraction, eps)
        assertEntries(listOf("US" to 0.62, "JP" to 0.06), r.countries)
        assertEquals(0.32000000000000006, r.countries.otherFraction, eps)
        assertEquals(0.74, r.sectors.otherFraction, eps)
        assertEquals(1.0, r.holdings.coveredFraction, eps)
        assertTrue(r.overlaps.isEmpty())
        assertEquals(0.085, r.coverage.single().holdingsFraction, eps)
        assertFalse(r.isStale(today))
        assertTrue(r.isStale(today.plusDays(1)))
    }

    @Test
    fun `varde_noll - fond med varde 0 eller negativt raknas inte och saknas inte`() {
        val zero = glob.copy(
            valueKr = 0.0,
            holdings = listOf(e("5001", "Nordljus Data", 0.045), e("5002", "Fjällchip", 0.040)),
            countries = listOf(e("US", "USA", 0.62)),
            sectors = listOf(e("IT", "Informationsteknik", 0.26)),
            portfolioDate = LocalDate.of(2026, 1, 31)
        )
        val etf = tekn.copy(
            holdings = listOf(e("5002", "Fjällchip", 0.09), e("5001", "Nordljus Data", 0.085)),
            countries = listOf(e("US", "USA", 0.97), e("CA", "Kanada", 0.03)),
            sectors = listOf(e("IT", "Informationsteknik", 0.60))
        )
        val r = PortfolioLookThroughCalc.compute(listOf(zero, etf, rant.copy(valueKr = -500.0)))

        assertEquals(45_000.0, r.totalValueKr, eps)
        assertEntries(listOf("5002" to 0.09, "5001" to 0.085), r.holdings)
        assertEquals(0.825, r.holdings.otherFraction, eps)
        assertEquals(0.0, r.countries.otherFraction, eps)
        assertEquals(0.4, r.sectors.otherFraction, eps)
        assertTrue(r.holdings.missingFunds.isEmpty())
        assertTrue(r.overlaps.isEmpty())
        assertEquals(listOf("TEKN"), r.coverage.map { it.fundId })
        assertEquals(0.175, r.coverage.single().holdingsFraction, eps)
        assertEquals(LocalDate.of(2026, 11, 28), r.oldestPortfolioDate)
    }

    @Test
    fun `vikter_utanfor - over 1 skalas, negativa och noll stryks, saknad sort per fond`() {
        val a = LookThroughFund(
            "GLOB",
            "Nordisk Global Index",
            30_000.0,
            holdings = listOf(e("5001", "Nordljus Data", 0.6), e("5002", "Fjällchip", 0.7), e("5003", "Polaris Mjukvara", -0.1), e("5004", "Kustbanken", 0.0)),
            countries = listOf(e("US", "USA", 0.62), e("SE", "Sverige", -0.02)),
            sectors = null,
            portfolioDate = LocalDate.of(2026, 10, 31)
        )
        val b = LookThroughFund(
            "TEKN",
            "Nordisk Teknik 100 UCITS ETF",
            10_000.0,
            holdings = listOf(e("5002", "Fjällchip", 0.3), e("5001", "Nordljus Data", 0.2)),
            countries = null,
            sectors = listOf(e("IT", "Informationsteknik", 0.60), e("KOMM", "Kommunikation", 0.18)),
            portfolioDate = LocalDate.of(2026, 11, 28)
        )
        val r = PortfolioLookThroughCalc.compute(listOf(a, b))

        assertEntries(listOf("5002" to 0.4788461538461539, "5001" to 0.39615384615384625), r.holdings)
        assertEquals(0.12499999999999978, r.holdings.otherFraction, eps)
        assertEntries(listOf("US" to 0.62), r.countries)
        assertEquals(0.75, r.countries.coveredFraction, eps)
        assertMissing(listOf("TEKN" to 0.25), r.countries)
        assertEntries(listOf("IT" to 0.6, "KOMM" to 0.18), r.sectors)
        assertEquals(0.21999999999999997, r.sectors.otherFraction, eps)
        assertMissing(listOf("GLOB" to 0.75), r.sectors)
        assertEquals(0.5, r.overlaps.single().fraction, eps)
        assertEquals(2, r.overlaps.single().commonCount)
        listOf(1.0, 0.5).zip(r.coverage) { e, c -> assertEquals(e, c.holdingsFraction, eps) }
        assertEquals(LocalDate.of(2026, 10, 31), r.oldestPortfolioDate)
        assertFalse(r.isStale(today))
    }

    @Test
    fun `tom_portfolj - tomt resultat`() {
        val r = PortfolioLookThroughCalc.compute(emptyList())

        assertEquals(Breakdown.EMPTY, r.holdings)
        assertEquals(Breakdown.EMPTY, r.countries)
        assertEquals(Breakdown.EMPTY, r.sectors)
        assertTrue(r.overlaps.isEmpty())
        assertTrue(r.coverage.isEmpty())
        assertEquals(0.0, r.totalValueKr, eps)
        assertNull(r.oldestPortfolioDate)
        assertFalse(r.isStale(today))
    }
}
