package se.kodhast.fonder.domain.usecase

import java.util.Locale

/**
 * Ren, testbar formatering av belopp och avkastning på svenska.
 * Ingen Android-beroende → körs som JVM-enhetstest.
 */
object MoneyFormat {

    private val locale = Locale("sv", "SE")

    /**
     * Formaterar ett kronbelopp för visning: med ören under 1 000 kr, i hela kronor från 1 000 kr, t.ex.
     * 834.5 → "834,50 kr", 1234.5 → "1 235 kr", -2140.0 → "-2 140 kr". Mats beslut 2026-12-02 (plan för
     * nybörjarvänligare app, beslut 4): ören på stora belopp är brus. Gränsen gäller beloppet avrundat till
     * ören, så 999,996 kr blir "1 000 kr" och aldrig "1 000,00 kr". Kurser per andel visar
     * alltid ören, se [krExact].
     */
    fun kr(amount: Double): String {
        if (!amount.isFinite()) return krExact(amount)
        val exact = java.math.BigDecimal.valueOf(amount)
        val cents = exact.setScale(2, java.math.RoundingMode.HALF_UP)
        // Örenavrundningen avgör bara gränsen; kronorna avrundas från det exakta beloppet, så 1 234,495 blir 1 234 kr.
        return if (cents.abs() >= WHOLE_KRONOR_FROM) {
            String.format(locale, "%,.0f kr", exact.setScale(0, java.math.RoundingMode.HALF_UP))
        } else {
            String.format(locale, "%,.2f kr", cents)
        }
    }

    /**
     * Beloppet avrundat så som [kr] visar det: till ören under 1 000 kr, till hela kronor därifrån – så att
     * belopp som ska gå ihop på skärmen (HEM-1: värdet minus det insatta är resultatet) kan räknas på de
     * visade talen. `kr(displayed(x)) == kr(x)`.
     */
    fun displayed(amount: Double): Double {
        if (!amount.isFinite()) return amount
        val cents = java.math.BigDecimal.valueOf(amount).setScale(2, java.math.RoundingMode.HALF_UP)
        return if (cents.abs() >= WHOLE_KRONOR_FROM) java.math.BigDecimal.valueOf(amount).setScale(0, java.math.RoundingMode.HALF_UP).toDouble() else cents.toDouble()
    }

    /**
     * Formaterar ett kronbelopp alltid med ören, t.ex. 1234.5 → "1 234,50 kr" — för kurser per andel
     * (NAV, GAV, köpkurs), där kronan inte är upplösningen.
     */
    fun krExact(amount: Double): String = String.format(locale, "%,.2f kr", amount)

    /** Från och med det här beloppet (avrundat till ören) visar [kr] hela kronor. */
    private val WHOLE_KRONOR_FROM = java.math.BigDecimal(1000)

    /**
     * Formaterar ett kronbelopp med tecken, t.ex. 2140.0 → "+2 140 kr", -50.0 → "−50,00 kr" (ören som i [kr])
     * (äkta minustecken) — för in- och utflöden och realiserat resultat i Händelser (TRX-1, SLD-1).
     */
    fun krSigned(amount: Double): String {
        val sign = if (amount >= 0.0) "+" else "−" // äkta minustecken
        return sign + kr(kotlin.math.abs(amount))
    }

    /**
     * Formaterar ett ungefärligt belopp i hela kronor med äkta minustecken, t.ex. -2129.6 → "−2 130 kr"
     * — för skatter som bara visar storleksordningen (issue #199), där ören vore falsk precision.
     */
    fun krWhole(amount: Double): String {
        val rounded = kotlin.math.round(amount)
        val sign = if (rounded < 0.0) "−" else "" // äkta minustecken
        return sign + String.format(locale, "%,.0f kr", kotlin.math.abs(rounded))
    }

    /**
     * Formaterar en skattesats eller ränta med högst två decimaler och utan avslutande nollor, t.ex.
     * 0.0355 → "3,55 %", 0.004 → "0,4 %", 0.3 → "30 %" (issue #199).
     */
    fun rate(fraction: Double): String = rateNumber(fraction) + " %"

    private fun rateNumber(fraction: Double): String = java.math.BigDecimal.valueOf(fraction * 100.0).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('.', ',')

    /** Formaterar en avkastning med tecken, t.ex. 0.1234 → "+12,3 %", -0.05 → "−5,0 %". */
    fun percentSigned(fraction: Double): String {
        val pct = fraction * 100.0
        val sign = if (pct >= 0.0) "+" else "−" // äkta minustecken
        return String.format(locale, "%s%.1f %%", sign, kotlin.math.abs(pct))
    }

    /**
     * En skillnad mellan två avkastningar i procentenheter med tecken, utan enhet, t.ex. 0.055 → "+5,5",
     * -0.007 → "−0,7" (Jämförelse, issue #359). Enheten står i texten runt omkring – "procent" vore fel ord.
     */
    fun pointsSigned(fraction: Double): String = percentSigned(fraction).removeSuffix(" %")

    /** Formaterar en osignerad procentandel, t.ex. 0.182 → "18,2 %" — för mått som aldrig är negativa (volatilitet). */
    fun percent(fraction: Double): String = String.format(locale, "%.1f %%", fraction * 100.0)

    /**
     * Formaterar en andel i hela procent, t.ex. 0.62 → "62 %", 0.025 → "3 %" (avrundat halvt uppåt) –
     * för andelar där en decimal är falsk precision: genomlysningens länder, branscher och överlapp (POR-13, POR-14).
     */
    fun percentWhole(fraction: Double): String = java.math.BigDecimal.valueOf(fraction * 100.0).setScale(0, java.math.RoundingMode.HALF_UP).toPlainString() + " %"

    /** Ett intervall av två andelar som [rate], t.ex. 0.65 och 0.75 → "65–75 %" – ombalanseringens band (ANA-17). */
    fun percentRange(lowFraction: Double, highFraction: Double): String = "${rateNumber(lowFraction)}–${rate(highFraction)}"

    /** Formaterar ett rent decimaltal med två decimaler och äkta minustecken, t.ex. 0.83 → "0,83", -0.4 → "−0,40" (Sharpe-kvot). */
    fun decimal(value: Double): String {
        val sign = if (value < 0.0) "−" else "" // äkta minustecken
        return String.format(locale, "%s%.2f", sign, kotlin.math.abs(value))
    }

    /**
     * Formaterar en fondavgift med två decimaler, t.ex. 0.73 → "0,73 %" (issue #59). Till
     * skillnad från [percent], som tar emot en *fraction* (0..1), är källans `totalFee`
     * redan en procentsiffra (0,73 betyder 0,73 %, inte 73 %) — en egen formatterare
     * undviker att den skillnaden blandas ihop. Två decimaler i stället för [percent]s en,
     * eftersom avgiftsskillnader ofta ligger under en tiondels procentenhet (0,73 % mot
     * 0,21 % — en decimal hade avrundat bort just den skillnaden).
     */
    fun feePercent(totalFeePercent: Double): String = String.format(locale, "%.2f %%", totalFeePercent)
}
