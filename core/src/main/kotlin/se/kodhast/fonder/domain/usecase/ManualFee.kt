package se.kodhast.fonder.domain.usecase

/**
 * Avgiften användaren anger för en fond där källan saknar avgift (issue #304, POR-11) – i praktiken en
 * börshandlad fond. Samma enhet som källans `totalFee` och `Fund.manualFeePercent`: en procentsiffra,
 * så 0,20 % är `0.2`.
 */
object ManualFee {

    /** Högsta rimliga årliga avgift i procent – samma gräns som lagringen kräver. */
    const val MAX_PERCENT = 100.0

    /** Utfallet av att tolka dialogens textfält. */
    sealed interface Input {
        /** Giltigt: [percent] sparas, null rensar en angiven avgift. */
        data class Valid(val percent: Double?) : Input

        /** Otolkbart eller utanför 0–[MAX_PERCENT] – sparas inte. */
        data object Invalid : Input
    }

    /**
     * Tolkar [text] med svenskt talformat ([SwedishNumberFormat]: komma eller punkt som decimaltecken,
     * mellanslag ignoreras) och ett avslutande "%". Tomt fält = rensa avgiften.
     */
    fun parse(text: String): Input {
        val trimmed = text.trim().removeSuffix("%").trim()
        if (trimmed.isEmpty()) return Input.Valid(null)
        val value = SwedishNumberFormat.parse(trimmed) ?: return Input.Invalid
        if (value.isNaN() || value < 0.0 || value > MAX_PERCENT) return Input.Invalid
        return Input.Valid(value)
    }

    /** Dialogens förifyllda text för en redan angiven avgift ("0,2"), tom när ingen angivits. */
    fun editText(manualFeePercent: Double?): String = manualFeePercent?.let { SwedishNumberFormat.formatShares(it) }.orEmpty()

    /** Vad Fonddetalj visar om avgiften. */
    sealed interface Status {
        /** Källan har avgiften – ingen avgiftsrad (den står i källans fakta). */
        data object FromSource : Status

        /** Varken källan eller användaren har en avgift: "Avgift okänd". */
        data object Unknown : Status

        /**
         * Användarens avgift [percent]; [annualFeeKr] = avgift × innehavets aktuella värde
         * ([FeeComparisonCalc.annualFeeKr]), null när värdet inte är känt.
         */
        data class Manual(val percent: Double, val annualFeeKr: Double?) : Status
    }

    /** Källans avgift ([sourceFeePercent]) går alltid före den angivna, samma regel som [PortfolioFeeCalc]. */
    fun status(sourceFeePercent: Double?, manualFeePercent: Double?, holdingValue: Double?): Status = when {
        sourceFeePercent != null -> Status.FromSource
        manualFeePercent == null -> Status.Unknown
        else -> Status.Manual(manualFeePercent, holdingValue?.let { FeeComparisonCalc.annualFeeKr(manualFeePercent, it) })
    }
}
