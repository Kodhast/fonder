package se.kodhast.fonder.domain.usecase

/**
 * Resultatkortets huvudrad på Översikten (HEM-1): "Du har tjänat/tappat [gainKr]. Dina fonder är värda
 * [valueKr]. Du har satt in [depositedKr]."
 *
 * De tre talen ska gå ihop på skärmen: värdet minus det insatta är resultatet (på kronan när det insatta är
 * under 1 000 kr och visas med ören men resultatet visas i hela kronor). "Satt in" är därför
 * [PortfolioTotalCalc.Result.netDepositsKr] – insatt netto, köp med avgift minus sälj efter avgift –
 * eftersom totalresultatet är just värdet minus det nettot. Talen avrundas som de visas
 * ([MoneyFormat.displayed]) och resultatet räknas på de avrundade talen, så att två avrundningar inte
 * ger en krona fel mellan raderna.
 *
 * @param depositedKr null när nettot inte är positivt (mer uttaget än insatt) – då nämns det insatta inte,
 *   i stället för "Du har satt in −5 000 kr".
 */
data class ResultHeadline(
    val valueKr: Double,
    val depositedKr: Double?,
    val gainKr: Double
) {
    /** "Du har tappat" i stället för "Du har tjänat"; exakt noll räknas som tjänat. */
    val isLoss: Boolean get() = gainKr < 0.0

    companion object {
        /**
         * Huvudraden, eller null när resultatet inte är känt – något innehav saknar kurs
         * ([PortfolioTotalCalc.Result.partial]) eller det finns inga transaktioner. Då visas inget
         * påhittat resultat (POR-3).
         *
         * @param totalValue portföljens värde, samma som [PortfolioTotalCalc.compute] räknade resultatet på.
         */
        fun of(totalValue: Double, total: PortfolioTotalCalc.Result): ResultHeadline? {
            val gain = total.totalGainKr ?: return null
            if (total.partial) return null
            val value = MoneyFormat.displayed(totalValue)
            val deposited = total.netDepositsKr.takeIf { it > 0.0 }?.let(MoneyFormat::displayed)
            val shownGain = MoneyFormat.displayed(if (deposited != null) value - deposited else gain)
            return ResultHeadline(valueKr = value, depositedKr = deposited, gainKr = shownGain)
        }
    }
}
