package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class SwedishDateFormatTest {

    @Test
    fun `dag och kort månad utan punkt`() {
        assertEquals("28 nov", SwedishDateFormat.dayMonth(LocalDate.of(2026, 11, 28)))
        assertEquals("1 jan", SwedishDateFormat.dayMonth(LocalDate.of(2026, 1, 1)))
        assertEquals("30 sep", SwedishDateFormat.dayMonth(LocalDate.of(2026, 9, 30)))
    }

    @Test
    fun `korta månadsnamn skrivs ut helt`() {
        assertEquals("3 maj", SwedishDateFormat.dayMonth(LocalDate.of(2026, 5, 3)))
        assertEquals("12 juni", SwedishDateFormat.dayMonth(LocalDate.of(2026, 6, 12)))
        assertEquals("1 juli", SwedishDateFormat.dayMonth(LocalDate.of(2026, 7, 1)))
        assertEquals("4 mars", SwedishDateFormat.dayMonth(LocalDate.of(2026, 3, 4)))
    }

    @Test
    fun `månad och år med versal`() {
        assertEquals("November 2026", SwedishDateFormat.monthYear(LocalDate.of(2026, 11, 28)))
        assertEquals("Maj 2024", SwedishDateFormat.monthYear(LocalDate.of(2024, 5, 10)))
    }

    @Test
    fun `dag och hel månad i en mening`() {
        assertEquals("1 december", SwedishDateFormat.dayMonthLong(LocalDate.of(2026, 12, 1)))
        assertEquals("30 september", SwedishDateFormat.dayMonthLong(LocalDate.of(2026, 9, 30)))
    }

    @Test
    fun `dag kort månad och år`() {
        assertEquals("28 nov 2026", SwedishDateFormat.dayMonthYear(LocalDate.of(2026, 11, 28)))
        assertEquals("12 juni 2025", SwedishDateFormat.dayMonthYear(LocalDate.of(2025, 6, 12)))
    }
}
