package se.kodhast.fonder.domain.usecase

/**
 * Fonddetaljens innehavskort (POR-6, ANA-10): "Ditt innehav" [valueKr], "+[gainKr] · +[gainFraction] sedan
 * första köpet" och "Köpt för [boughtForKr]".
 *
 * **Köpt för** är innehavets kvarvarande anskaffningsvärde ([se.kodhast.fonder.domain.model.Holding.netInvested]):
 * vad de andelar du äger i dag kostade enligt genomsnittsmetoden, köpavgifter inräknade (TP-15). Efter ett
 * delsälj är det alltså inte allt du någonsin betalat för fonden, och vinsten är vinsten på de andelar som
 * finns kvar – samma tal som Innehavs rad och analysens GAV-rad (ANA-1).
 *
 * Talen ska gå ihop på skärmen, som Översiktens resultatkort ([ResultHeadline], HEM-1): värdet och köpt för
 * avrundas som de visas ([MoneyFormat.displayed]) och vinsten räknas på de avrundade talen, så att två
 * avrundningar aldrig ger en krona fel mellan raderna. Procenten räknas på de exakta talen, som
 * [se.kodhast.fonder.domain.model.Holding.gainLossFraction].
 *
 * @param gainFraction null när köpt för inte är positivt (inget att räkna procent mot).
 */
data class HoldingHeadline(
    val valueKr: Double,
    val boughtForKr: Double,
    val gainKr: Double,
    val gainFraction: Double?
) {
    companion object {
        /**
         * @param value innehavets värde (andelar × senaste kurs).
         * @param boughtFor innehavets kvarvarande anskaffningsvärde, se ovan.
         */
        fun of(value: Double, boughtFor: Double): HoldingHeadline {
            val shownValue = MoneyFormat.displayed(value)
            val shownBoughtFor = MoneyFormat.displayed(boughtFor)
            return HoldingHeadline(
                valueKr = shownValue,
                boughtForKr = shownBoughtFor,
                gainKr = MoneyFormat.displayed(shownValue - shownBoughtFor),
                gainFraction = if (boughtFor > 0.0) (value - boughtFor) / boughtFor else null
            )
        }
    }
}
