package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.ExposureKind
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundExposure
import se.kodhast.fonder.domain.model.Holding
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.Status

/**
 * Innehaven mot innehavsdatan: [PortfolioLookThroughCalc.fundsOf], [PortfolioLookThroughCalc.status] och
 * [PortfolioLookThroughCalc.Result.shownOverlaps] (POR-13, POR-14, issue #307). Påhittade fonder och vikter.
 */
class PortfolioLookThroughStatusTest {

    private val date = LocalDate.of(2026, 10, 31).toEpochDay()

    private fun holding(id: String, isin: String?, value: Double?) = Holding(fund = Fund(fundId = id, name = "Fond $id", isin = isin), netShares = 1.0, netInvested = 100.0, currentValue = value)

    private fun exposure(isin: String, kind: ExposureKind, key: String, weight: Double, day: Long? = date) = FundExposure(fundIsin = isin, kind = kind, key = key, name = key.uppercase(), weight = weight, portfolioDateEpochDay = day)

    @Test
    fun `fundsOf ger varje sort for sig, null for saknad sort och aldsta datumet`() {
        val funds = PortfolioLookThroughCalc.fundsOf(
            listOf(holding("A", "SE01", 1_000.0)),
            mapOf(
                "SE01" to listOf(
                    exposure("SE01", ExposureKind.HOLDING, "nvidia", 0.05),
                    exposure("SE01", ExposureKind.COUNTRY, "US", 0.6, day = date - 30)
                )
            )
        )
        val fund = funds.single()
        assertEquals(1_000.0, fund.valueKr, 0.0)
        assertEquals(listOf(PortfolioLookThroughCalc.LookThroughEntry("nvidia", "NVIDIA", 0.05)), fund.holdings)
        assertEquals("US", fund.countries?.single()?.key)
        assertNull(fund.sectors)
        assertEquals(LocalDate.ofEpochDay(date - 30), fund.portfolioDate)
    }

    @Test
    fun `fundsOf - aldrig hamtad, tom lista och fond utan ISIN saknar uppgift, utan kurs ar vardet 0`() {
        val funds = PortfolioLookThroughCalc.fundsOf(
            listOf(holding("A", "SE01", 1_000.0), holding("B", "SE02", 500.0), holding("C", null, 200.0), holding("D", "SE04", null)),
            mapOf("SE02" to emptyList())
        )
        funds.forEach { fund ->
            assertNull(fund.holdings)
            assertNull(fund.countries)
            assertNull(fund.sectors)
            assertNull(fund.portfolioDate)
        }
        assertEquals(0.0, funds.last().valueKr, 0.0)
    }

    @Test
    fun `status - inga innehav med varde ger NoHoldings`() {
        assertEquals(Status.NoHoldings, PortfolioLookThroughCalc.status(emptyList(), emptyMap()))
        assertEquals(Status.NoHoldings, PortfolioLookThroughCalc.status(listOf(holding("A", "SE01", null)), emptyMap()))
    }

    @Test
    fun `status - ingen fond hamtad ger NotFetched, hamtad utan uppgift ger Unavailable`() {
        val holdings = listOf(holding("A", "SE01", 1_000.0), holding("B", "SE02", 500.0))
        assertEquals(Status.NotFetched, PortfolioLookThroughCalc.status(holdings, mapOf("SE99" to emptyList())))
        assertEquals(Status.Unavailable, PortfolioLookThroughCalc.status(holdings, mapOf("SE01" to emptyList(), "SE02" to emptyList())))
    }

    @Test
    fun `status - ingen fond med ISIN kan aldrig hamtas och ger Unavailable, inte NotFetched for alltid`() {
        val holdings = listOf(holding("A", null, 1_000.0), holding("B", null, 500.0))
        assertEquals(Status.Unavailable, PortfolioLookThroughCalc.status(holdings, emptyMap()))
    }

    @Test
    fun `status - rantefond hamtad tom och aktiefond ej hamtad ger NotFetched, inte Unavailable`() {
        val holdings = listOf(holding("RANTA", "SE01", 1_000.0), holding("AKTIE", "SE02", 500.0))
        assertEquals(Status.NotFetched, PortfolioLookThroughCalc.status(holdings, mapOf("SE01" to emptyList())))
    }

    @Test
    fun `status - en vantande fond star i pending, inte bland de som saknar uppgift`() {
        val holdings = listOf(holding("A", "SE01", 600.0), holding("B", "SE02", 300.0), holding("C", null, 100.0))
        val status = PortfolioLookThroughCalc.status(
            holdings,
            mapOf("SE01" to listOf(exposure("SE01", ExposureKind.HOLDING, "apple", 0.05)))
        ) as Status.Available
        assertEquals(listOf("B"), status.pending.map { it.fundId })
        assertEquals(0.3, status.pending.single().portfolioFraction, 1e-9)
        assertEquals(listOf("B", "C"), status.result.holdings.missingFunds.map { it.fundId })
        assertEquals(listOf("C"), status.missingFunds(status.result.holdings).map { it.fundId })
    }

    @Test
    fun `status - en fond med uppgift ger Available med den andra som saknad`() {
        val holdings = listOf(holding("A", "SE01", 800.0), holding("B", "SE02", 200.0))
        val status = PortfolioLookThroughCalc.status(holdings, mapOf("SE01" to listOf(exposure("SE01", ExposureKind.COUNTRY, "US", 1.0))))
        assertTrue(status is Status.Available)
        val countries = (status as Status.Available).result.countries
        assertEquals(1.0, countries.entries.single().fraction, 1e-9)
        assertEquals("B", countries.missingFunds.single().fundId)
        assertEquals(0.2, countries.missingFunds.single().portfolioFraction, 1e-9)
    }

    @Test
    fun `shownOverlaps utelamnar par under en halv procent`() {
        val holdings = listOf(holding("A", "SE01", 500.0), holding("B", "SE02", 500.0), holding("C", "SE03", 500.0))
        val status = PortfolioLookThroughCalc.status(
            holdings,
            mapOf(
                "SE01" to listOf(exposure("SE01", ExposureKind.HOLDING, "apple", 0.04), exposure("SE01", ExposureKind.HOLDING, "tsmc", 0.004)),
                "SE02" to listOf(exposure("SE02", ExposureKind.HOLDING, "apple", 0.10)),
                "SE03" to listOf(exposure("SE03", ExposureKind.HOLDING, "tsmc", 0.02))
            )
        ) as Status.Available
        assertEquals(2, status.result.overlaps.size)
        val shown = status.result.shownOverlaps.single()
        assertEquals("A" to "B", shown.fundIdA to shown.fundIdB)
        assertEquals(0.04, shown.fraction, 1e-9)
    }
}
