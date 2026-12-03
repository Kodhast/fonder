package se.kodhast.fonder.domain.usecase

import java.time.LocalDate

/**
 * Datum i löptext på svenska (TRX-1): "28 nov" i en rads undertext och "November 2026" som rubrik för en månad.
 * Egna namn i stället för `DateTimeFormatter` med svensk locale – den ger "nov." med punkt, och vilken form som kommer
 * beror på plattformens CLDR-version. Samma text i appen, i testerna och på alla telefoner.
 */
object SwedishDateFormat {

    private val months = listOf(
        "januari", "februari", "mars", "april", "maj", "juni",
        "juli", "augusti", "september", "oktober", "november", "december"
    )

    /** 2026-11-28 → "28 nov". Maj, juni och juli skrivs ut ("3 maj", "12 juni", "1 juli"), som i svensk text. */
    fun dayMonth(date: LocalDate): String {
        val name = months[date.monthValue - 1]
        val short = if (name.length <= 4) name else name.take(3)
        return "${date.dayOfMonth} $short"
    }

    /** 2026-12-01 → "1 december" — ett datum i en mening, där det korta namnet läses som en förkortning (HEM-19). */
    fun dayMonthLong(date: LocalDate): String = "${date.dayOfMonth} ${months[date.monthValue - 1]}"

    /** 2026-11-28 → "28 nov 2026" — ett datum i löptext där året behövs, t.ex. i ett felmeddelande (TRX-10). */
    fun dayMonthYear(date: LocalDate): String = "${dayMonth(date)} ${date.year}"

    /** 2026-11-28 → "November 2026". */
    fun monthYear(date: LocalDate): String = months[date.monthValue - 1].replaceFirstChar { it.uppercaseChar() } + " " + date.year
}
