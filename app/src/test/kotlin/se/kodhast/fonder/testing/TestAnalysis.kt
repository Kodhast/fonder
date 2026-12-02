package se.kodhast.fonder.testing

import java.time.LocalDate
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc

/**
 * En analys för ett innehav (ANA-1) där varje period gett [fraction] och [amount] kr fram till [navDay], GAV 100 kr
 * mot kursen 120 kr och utan riskmått eller signaler – för tester som bara behöver att fonden *är* ett innehav
 * med analys, eller som läser periodraderna. [stale] märker slutkursen som inaktuell (issue #198).
 */
fun testAnalysis(
    navDay: LocalDate = LocalDate.of(2026, 10, 12),
    stale: Boolean = false,
    amount: Double = 10.0,
    fraction: Double = 0.05,
    status: FundAnalysisCalc.SignalLevel? = null
) = FundAnalysisCalc.Analysis(
    keyFigures = FundAnalysisCalc.KeyFigures(
        periodReturns = FundAnalysisCalc.Period.entries.map {
            FundAnalysisCalc.PeriodReturn(it, amount = amount, fraction = fraction, startEpochDay = navDay.minusYears(1).toEpochDay(), endEpochDay = navDay.toEpochDay(), endIsStale = stale)
        },
        cagr = 0.05,
        currentNav = 120.0,
        currentNavEpochDay = navDay.toEpochDay(),
        currentNavIsStale = stale,
        gavPerShare = 100.0,
        gavFraction = 0.2,
        portfolioShareFraction = 0.25,
        annualizedVolatility = null,
        sharpeRatio = null,
        riskWindowYears = null
    ),
    distanceFromHigh = null,
    trend = null,
    momentum = null,
    status = status,
    profitTake = null
)
