package se.kodhast.fonder.domain.usecase

import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * Portföljen mot en referens under en vald period (Jämförelse, issue #359): hur mycket mer eller mindre
 * portföljen hade varit värd i dag med pengarna i referensen, i kronor och i procentenheter.
 *
 * **Kronorna** kommer ur en skuggportfölj som startar periodens första dag ([PortfolioReturnSeriesCalc.Opening]):
 * portföljens värde den dagen läggs i referensen, och varje köp och sälj under perioden görs med samma
 * belopp samma dag i referensen i stället. Skillnaden är portföljens värde sista dagen minus skuggans. Samma
 * startvärde och samma flöden på båda sidor, så skillnaden är fondvalen under perioden och inget annat; för
 * "Allt" är startvärdet det första köpet och skuggan densamma som Översiktens tidigare jämförelse (HEM-10).
 *
 * **Procentenheterna** är skillnaden mellan de två tidsviktade avkastningarna över samma fönster – samma tal
 * som kurvornas slutpunkter i diagrammet. De kan ha olika tecken mot kronorna när en stor insättning kom mitt
 * i perioden: kronorna väger in när pengarna kom, procenten inte.
 *
 * Courtage och skatt ingår inte, på någon sida av jämförelsen i skuggan (fee 0), och inte heller courtaget i
 * portföljens värde – det är ett värde, inte ett resultat.
 */
object ReferenceComparisonCalc {

    /**
     * Portföljkurvans fönster för perioden: punkterna nollställda mot periodens första dag, första och
     * sista dagen och portföljens avkastning över fönstret.
     */
    data class Window(
        val points: List<Pair<Long, Double>>,
        val startEpochDay: Long,
        val endEpochDay: Long,
        val portfolioReturn: Double
    )

    sealed interface Outcome {
        /**
         * @param points referensens kurva i samma fönster, nollställd mot periodens första dag.
         * @param referenceReturn referensens tidsviktade avkastning över fönstret.
         * @param differenceFraction portföljens avkastning minus referensens (0,055 = 5,5 procentenheter).
         * @param differenceKr portföljens värde sista dagen minus skuggportföljens; plus = portföljen gick bättre.
         * @param partial något innehav saknade kurs en av dagarna som värderades (HEM-2:s "delvis osäker").
         */
        data class Available(
            val points: List<Pair<Long, Double>>,
            val referenceReturn: Double,
            val differenceFraction: Double,
            val differenceKr: Double,
            val partial: Boolean
        ) : Outcome

        /** Referensens kurser når inte periodens första dag (eller ett köp under perioden) – ingen siffra, ingen kurva. */
        data object MissingHistory : Outcome
    }

    /**
     * Fönstret [period] ur portföljens kurva, räknat bakåt från senaste punkten som i diagrammet
     * ([ChartPeriodFilter.apply]). Null med färre än två punkter – då finns ingen period att jämföra.
     */
    fun window(series: PortfolioReturnSeriesCalc.Result, period: ChartPeriodFilter.Period): Window? {
        val cut = ChartPeriodFilter.apply(series.points, period).sortedBy { it.first }
        if (cut.size < 2) return null
        val rebased = rebase(cut) ?: return null
        return Window(points = rebased, startEpochDay = cut.first().first, endEpochDay = cut.last().first, portfolioReturn = rebased.last().second)
    }

    /**
     * Portföljen mot referensen [components] i [window]. [historyByFundId] är portföljfondernas kurser och
     * måste nå [Window.startEpochDay]; komponenternas historik behöver nå samma dag.
     */
    fun compare(
        funds: List<Fund>,
        transactions: List<Transaction>,
        historyByFundId: Map<String, List<FundPrice>>,
        window: Window,
        components: List<PortfolioReturnSeriesCalc.BenchmarkComponent>
    ): Outcome {
        val start = window.startEpochDay
        val end = window.endEpochDay
        val opening = valueOn(funds, transactions.filter { it.epochDay <= start }, historyByFundId, start)
        val shadow = PortfolioReturnSeriesCalc.shadow(
            transactions = transactions.filter { it.epochDay <= end },
            components = components,
            opening = PortfolioReturnSeriesCalc.Opening(start, opening.valueKr)
        ) ?: return Outcome.MissingHistory

        val series = PortfolioReturnSeriesCalc.compute(shadow.funds, shadow.transactions, shadow.historyByFundId)
            .points
            .filter { it.first in start..end }
        val points = rebase(series)?.takeIf { it.isNotEmpty() } ?: return Outcome.MissingHistory
        val referenceReturn = points.last().second

        val actualEnd = valueOn(funds, transactions.filter { it.epochDay <= end }, historyByFundId, end)
        val shadowEnd = shadowValueOn(shadow, end)
        return Outcome.Available(
            points = points,
            referenceReturn = referenceReturn,
            differenceFraction = window.portfolioReturn - referenceReturn,
            differenceKr = actualEnd.valueKr - shadowEnd,
            partial = opening.partial || actualEnd.partial
        )
    }

    /**
     * Om [window] täcker hela [period]: fönstrets första NAV-dag får ligga [slackDays] efter periodens början
     * (helger, helgdagar) utan att perioden räknas som kortare. "Allt" täcker alltid.
     */
    fun coversPeriod(window: Window, period: ChartPeriodFilter.Period, slackDays: Long = PERIOD_SLACK_DAYS): Boolean {
        val days = period.days ?: return true
        return window.startEpochDay <= window.endEpochDay - days + slackDays
    }

    /**
     * Varje ISIN:s andel av portföljens värde till senast kända kurs – för upplysningen att en referens är ett
     * eget innehav. Samma värdering som kronorna ([valueOn]); fonder utan ISIN eller kurs räknas inte.
     */
    fun valueShareByIsin(funds: List<Fund>, transactions: List<Transaction>, historyByFundId: Map<String, List<FundPrice>>): Map<String, Double> {
        val values = PortfolioCalc.computeHoldings(funds, transactions).mapNotNull { holding ->
            val isin = holding.fund.isin ?: return@mapNotNull null
            val nav = latestNav(historyByFundId[holding.fund.fundId].orEmpty(), Long.MAX_VALUE) ?: return@mapNotNull null
            isin to holding.netShares * nav
        }
        val total = values.sumOf { it.second }
        if (total <= 0.0) return emptyMap()
        return values.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() / total }
    }

    private const val PERIOD_SLACK_DAYS = 7L

    private fun latestNav(history: List<FundPrice>, day: Long): Double? = history.filter { it.epochDay <= day }.maxByOrNull { it.epochDay }?.nav

    private data class Valuation(val valueKr: Double, val partial: Boolean)

    /** Innehaven efter [transactions] värderade till senast kända kurs på eller före [day]; ett innehav utan kurs räknas inte men markeras. */
    private fun valueOn(funds: List<Fund>, transactions: List<Transaction>, historyByFundId: Map<String, List<FundPrice>>, day: Long): Valuation {
        var value = 0.0
        var partial = false
        for (holding in PortfolioCalc.computeHoldings(funds, transactions)) {
            val nav = latestNav(historyByFundId[holding.fund.fundId].orEmpty(), day)
            if (nav == null) {
                partial = true
            } else {
                value += holding.netShares * nav
            }
        }
        return Valuation(value, partial)
    }

    /**
     * Skuggans värde [day] med andelarna summerade med tecken, utan att ett sälj kapas vid innehavet. Har
     * portföljen gått bättre än referensen säljer ett byte (sälj A, köp B samma dag) fler kronor än skuggan har;
     * kapat skulle skuggan tömmas och sedan fyllas med hela köpet, och skillnaden nollställas. Med tecken tar
     * sälj och köp ut varandra och skuggan behåller sitt värde.
     */
    private fun shadowValueOn(shadow: PortfolioReturnSeriesCalc.Shadow, day: Long): Double = shadow.transactions
        .filter { it.epochDay <= day }
        .groupBy { it.fundId }
        .entries
        .sumOf { (fundId, txs) ->
            val units = txs.sumOf { if (it.type == TransactionType.SALJ) -it.shares else it.shares }
            val nav = shadow.historyByFundId[fundId].orEmpty().lastOrNull { it.epochDay <= day }?.nav ?: 0.0
            units * nav
        }

    /** Nollställer [points] mot den första punkten med diagrammets egen regel ([ChartSeriesNormalizer.rebaseReturns]); null när basen inte går att dela med. */
    private fun rebase(points: List<Pair<Long, Double>>): List<Pair<Long, Double>>? {
        if (points.isEmpty()) return emptyList()
        val result = ChartSeriesNormalizer.rebaseReturns(listOf(points))
        return if (result.baseEpochDay == null) null else result.series.single()
    }
}
