package se.kodhast.fonder.domain.usecase

/**
 * Beloppet i kalkylatorn för nya pengar (ANA-16, issue #306), tolkat som transaktionsformulärets tal
 * ([SwedishNumberFormat.parse]: mellanslag och hårt mellanslag som tusentalsavgränsare, komma eller
 * punkt som decimaltecken). Ett tomt fält är inget fel – kalkylatorn väntar bara på ett belopp.
 */
object NewMoneyAmount {

    /**
     * Största belopp kalkylatorn räknar på: 100 miljoner kronor. Ett större tal är nästan alltid en
     * felskrivning (en nolla för mycket, ett klistrat kontonummer), och svaret vore meningslöst.
     */
    const val MAX_KR = 100_000_000.0

    /** Tolkningen av fältets text. */
    sealed interface Parsed {
        /** Fältet är tomt. */
        data object Empty : Parsed

        /** Texten är inget tal, eller talet är 0 eller negativt. */
        data object Invalid : Parsed

        /** Talet är större än [MAX_KR]. */
        data object TooLarge : Parsed

        /** Ett belopp att räkna på, i kronor. */
        data class Amount(val kr: Double) : Parsed
    }

    fun parse(text: String): Parsed {
        if (text.isBlank()) return Parsed.Empty
        val value = SwedishNumberFormat.parse(text) ?: return Parsed.Invalid
        return when {
            !value.isFinite() || value <= 0.0 -> Parsed.Invalid
            value > MAX_KR -> Parsed.TooLarge
            else -> Parsed.Amount(value)
        }
    }
}
