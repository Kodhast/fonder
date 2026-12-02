package se.kodhast.fonder.domain.usecase

/** Delad tolkning av svenskt talformat (kommatecken som decimalavgränsare, mellanslag som tusentalsavgränsare). */
object SwedishNumberFormat {

    /** Icke-brytande mellanslag (U+00A0) — vanligt i talformatering på webbsidor, t.ex. Handelsbankens kurstabell. */
    private const val NON_BREAKING_SPACE = ' '

    fun parse(raw: String): Double? {
        val cleaned = raw.trim()
            .replace(" ", "")
            .replace(NON_BREAKING_SPACE.toString(), "")
            .replace(",", ".")
        return cleaned.toDoubleOrNull()
    }

    /**
     * [value] med exakt [decimals] decimaler och decimalkomma, utan tusentalsavgränsare — så
     * texten går att redigera och tolkas tillbaka av [parse] ("38,4615").
     */
    fun format(value: Double, decimals: Int): String = java.math.BigDecimal.valueOf(value).setScale(decimals, java.math.RoundingMode.HALF_UP).toPlainString().replace('.', ',')

    /** Flest decimaler ett antal andelar visas med — fler än bankernas avräkningsnotor har, så hela innehavet får plats. */
    const val SHARE_MAX_DECIMALS = 6

    /** Flest decimaler en kurs visas med i ett redigerbart fält — lika många som andelar, så en sparad förifylld kurs förlorar ingen precision. */
    const val PRICE_MAX_DECIMALS = 6

    /**
     * Ett antal andelar med alla sina decimaler (högst [SHARE_MAX_DECIMALS], nollor på slutet
     * strukna) och decimalkomma, utan tusentalsavgränsare — redigerbart och tolkas tillbaka av
     * [parse] ("37,5214"). Avrundningen tar bort flyttalsbrus från summerade köp och sälj.
     */
    fun formatShares(value: Double): String = trimmed(value, SHARE_MAX_DECIMALS, minDecimals = 0)

    /**
     * En kurs för ett redigerbart fält: minst två och högst [PRICE_MAX_DECIMALS] decimaler, med
     * decimalkomma och utan tusentalsavgränsare ("325,00", "12,3456") — tolkas tillbaka av [parse].
     * Ersätter `Double.toString()`, som ger decimalpunkt ("325.0") och ibland exponent ("1.0E-4").
     */
    fun formatPrice(value: Double): String = trimmed(value, PRICE_MAX_DECIMALS, minDecimals = 2)

    private fun trimmed(value: Double, maxDecimals: Int, minDecimals: Int): String = java.math.BigDecimal.valueOf(value)
        .setScale(maxDecimals, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .let { if (it.scale() < minDecimals) it.setScale(minDecimals) else it }
        .toPlainString()
        .replace('.', ',')
}
