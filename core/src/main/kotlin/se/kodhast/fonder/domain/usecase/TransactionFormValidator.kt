package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/** Ren, testbar validering av transaktionsformuläret (issue #4, avgiftsfält issue #10). */
object TransactionFormValidator {

    /**
     * Hur mycket ett sälj får gå över innehavet: halva den sista decimalen i en förifylld andel
     * ([TransactionPrefill.SHARE_DECIMALS]) — andelar ur ett belopp som är hela innehavet kan
     * avrundas upp så mycket, och det är inget översälj.
     */
    const val HOLDING_TOLERANCE = 0.5e-4

    fun isValid(fundId: String?, shares: Double?, pricePerShare: Double?, date: LocalDate?, fee: Double? = 0.0): Boolean = fundId != null &&
        date != null &&
        isValidShares(shares) &&
        isValidPrice(pricePerShare) &&
        isValidFee(fee)

    fun isValidShares(shares: Double?): Boolean = shares != null && shares > 0.0

    fun isValidPrice(pricePerShare: Double?): Boolean = pricePerShare != null && pricePerShare > 0.0

    fun isValidFee(fee: Double?): Boolean = fee != null && fee >= 0.0

    /** Ett sälj av [shares] andelar är fler än de [owned] som ägs (TRX-5) — inom [HOLDING_TOLERANCE] är det hela innehavet. */
    fun exceedsHolding(shares: Double, owned: Double): Boolean = shares > owned + HOLDING_TOLERANCE

    /**
     * Punkten där en ändring ger negativt innehav: säljet [transactionId] på [epochDay] säljer
     * [overshootShares] andelar fler än som fanns i fonden just då.
     */
    data class NegativeHolding(val epochDay: Long, val transactionId: Long, val overshootShares: Double)

    /**
     * Prövar en ändrad transaktion (TRX-10, issue #312) mot fondens **hela** historik, inte bara
     * dagens innehav: ett minskat köp eller ett köp flyttat framåt kan göra ett **senare** sälj
     * omöjligt fast innehavet i dag ser rimligt ut. [edited] ersätter raden med samma id i
     * [history] (finns ingen sådan läggs den till); bara [edited]s fond prövas. Historiken gås
     * igenom i samma ordning som `RealizedGainCalculator` (handelsdag, sedan id), och ett översälj
     * nollar innehavet som där.
     *
     * Bara översälj som **ändringen** orsakar räknas: ett sälj som redan före ändringen var
     * översålt (ofullständig import, data från före TRX-5) får vara det med samma eller mindre
     * överskott — annars hade en rättad avgift på en sådan rad varit omöjlig att spara. Inom
     * [HOLDING_TOLERANCE] är det hela innehavet, som i [exceedsHolding].
     *
     * @return första säljet i tidsordning som ändringen gör översålt (eller mer översålt), null när ändringen går att spara.
     */
    fun firstNegativeHolding(history: List<Transaction>, edited: Transaction): NegativeHolding? {
        val fundHistory = history.filter { it.fundId == edited.fundId }
        val overshootBefore = saleOvershoots(fundHistory).associate { (sale, overshoot) -> sale.id to overshoot }
        return saleOvershoots(fundHistory.filterNot { it.id == edited.id } + edited)
            .firstOrNull { (sale, overshoot) -> overshoot > HOLDING_TOLERANCE && overshoot > (overshootBefore[sale.id] ?: 0.0) + HOLDING_TOLERANCE }
            ?.let { (sale, overshoot) -> NegativeHolding(sale.epochDay, sale.id, overshoot) }
    }

    /** Varje sälj i tidsordning med hur många andelar det säljer utöver innehavet (0 när det fanns). */
    private fun saleOvershoots(transactions: List<Transaction>): List<Pair<Transaction, Double>> {
        var held = 0.0
        return transactions.sortedWith(compareBy({ it.epochDay }, { it.id })).mapNotNull { tx ->
            when (tx.type) {
                TransactionType.KOP -> {
                    held += tx.shares
                    null
                }

                TransactionType.SALJ -> {
                    val overshoot = (tx.shares - held).coerceAtLeast(0.0)
                    held = (held - tx.shares).coerceAtLeast(0.0)
                    tx to overshoot
                }
            }
        }
    }
}

/**
 * Förifyllningen av säljformuläret från Följ (BYT-2, issue #144): andelar = förslagets belopp ÷
 * senaste kursen, avrundat till fyra decimaler som bankens avräkningsnotor. Ett förslag i
 * Fonders storlek ger aldrig fler decimaler än så; användaren rättar till det banken bokförde.
 */
object TransactionPrefill {

    const val SHARE_DECIMALS = 4

    /** Null utan belopp eller kurs, eller när de inte ger ett positivt antal — då lämnas fältet tomt. */
    fun sharesForAmount(amountKr: Double?, nav: Double?): Double? {
        if (amountKr == null || nav == null || amountKr <= 0.0 || nav <= 0.0) return null
        return java.math.BigDecimal.valueOf(amountKr / nav).setScale(SHARE_DECIMALS, java.math.RoundingMode.HALF_UP).toDouble()
    }
}
