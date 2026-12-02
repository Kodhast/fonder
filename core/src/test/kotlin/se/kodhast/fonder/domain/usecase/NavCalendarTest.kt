package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavCalendarTest {

    @Test
    fun `lordag ger senaste fredagen`() {
        val saturday = LocalDateTime.of(2026, 7, 11, 12, 0) // lördag
        assertEquals(LocalDate.of(2026, 7, 10), NavCalendar.expectedLatestNavDay(saturday))
    }

    @Test
    fun `sondag ger senaste fredagen`() {
        val sunday = LocalDateTime.of(2026, 7, 12, 9, 0) // söndag
        assertEquals(LocalDate.of(2026, 7, 10), NavCalendar.expectedLatestNavDay(sunday))
    }

    @Test
    fun `mandag morgon fore publicering ger fredagen (inte sondag)`() {
        val mondayMorning = LocalDateTime.of(2026, 7, 13, 8, 0) // måndag, 08:00
        assertEquals(LocalDate.of(2026, 7, 10), NavCalendar.expectedLatestNavDay(mondayMorning))
    }

    @Test
    fun `mandag kvall efter publicering ger mandagen`() {
        val mondayEvening = LocalDateTime.of(2026, 7, 13, 19, 0) // måndag, 19:00
        assertEquals(LocalDate.of(2026, 7, 13), NavCalendar.expectedLatestNavDay(mondayEvening))
    }

    @Test
    fun `vardag fore publicering ger foregaende vardag`() {
        val wednesdayMorning = LocalDateTime.of(2026, 7, 15, 10, 0) // onsdag, 10:00
        assertEquals(LocalDate.of(2026, 7, 14), NavCalendar.expectedLatestNavDay(wednesdayMorning)) // tisdag
    }

    @Test
    fun `vardag exakt vid publiceringstimmen raknas som efter`() {
        val exactlyAtPublishHour = LocalDateTime.of(2026, 7, 15, 18, 0) // onsdag, 18:00
        assertEquals(LocalDate.of(2026, 7, 15), NavCalendar.expectedLatestNavDay(exactlyAtPublishHour))
    }

    @Test
    fun `vardag en minut fore publiceringstimmen raknas som fore`() {
        val justBeforePublishHour = LocalDateTime.of(2026, 7, 15, 17, 59) // onsdag, 17:59
        assertEquals(LocalDate.of(2026, 7, 14), NavCalendar.expectedLatestNavDay(justBeforePublishHour))
    }

    // --- Röda dagar (issue #314) ---

    @Test
    fun `paskdagen raknas ratt for flera ar`() {
        assertEquals(LocalDate.of(2024, 3, 31), NavCalendar.easterSunday(2024))
        assertEquals(LocalDate.of(2025, 4, 20), NavCalendar.easterSunday(2025))
        assertEquals(LocalDate.of(2026, 4, 5), NavCalendar.easterSunday(2026))
        assertEquals(LocalDate.of(2027, 3, 28), NavCalendar.easterSunday(2027))
        assertEquals(LocalDate.of(2038, 4, 25), NavCalendar.easterSunday(2038))
    }

    @Test
    fun `svenska roda vardagar 2026 ar inga handelsdagar`() {
        listOf(
            LocalDate.of(2026, 1, 1), // nyårsdagen
            LocalDate.of(2026, 1, 6), // trettondedag jul
            LocalDate.of(2026, 4, 3), // långfredagen
            LocalDate.of(2026, 4, 6), // annandag påsk
            LocalDate.of(2026, 5, 1), // första maj
            LocalDate.of(2026, 5, 14), // Kristi himmelfärds dag
            LocalDate.of(2026, 6, 19), // midsommarafton
            LocalDate.of(2026, 12, 24), // julafton
            LocalDate.of(2026, 12, 25), // juldagen
            LocalDate.of(2026, 12, 31) // nyårsafton
        ).forEach { assertFalse("$it", NavCalendar.isTradingDay(it)) }
    }

    @Test
    fun `vanliga vardagar runt helgdagarna ar handelsdagar`() {
        listOf(
            LocalDate.of(2026, 4, 2), // skärtorsdagen
            LocalDate.of(2026, 4, 7), // tisdagen efter påsk
            LocalDate.of(2026, 6, 18), // dagen före midsommarafton
            LocalDate.of(2026, 12, 23),
            LocalDate.of(2026, 12, 28)
        ).forEach { assertTrue("$it", NavCalendar.isTradingDay(it)) }
    }

    @Test
    fun `midsommarafton ar fredagen mellan 19 och 25 juni`() {
        assertTrue(LocalDate.of(2027, 6, 25) in NavCalendar.bankHolidays(2027))
        assertTrue(LocalDate.of(2028, 6, 23) in NavCalendar.bankHolidays(2028))
        assertTrue(LocalDate.of(2032, 6, 25) in NavCalendar.bankHolidays(2032))
    }

    @Test
    fun `nationaldagen pa en vardag ar ingen handelsdag`() {
        assertFalse(NavCalendar.isTradingDay(LocalDate.of(2025, 6, 6))) // fredag
    }

    @Test
    fun `langfredagen ger skartorsdagen`() {
        val goodFriday = LocalDateTime.of(2026, 4, 3, 20, 0)
        assertEquals(LocalDate.of(2026, 4, 2), NavCalendar.expectedLatestNavDay(goodFriday))
    }

    @Test
    fun `annandag pask kvall ger skartorsdagen`() {
        val easterMonday = LocalDateTime.of(2026, 4, 6, 19, 0)
        assertEquals(LocalDate.of(2026, 4, 2), NavCalendar.expectedLatestNavDay(easterMonday))
    }

    @Test
    fun `tisdagen efter pask fore publicering ger skartorsdagen`() {
        val tuesdayMorning = LocalDateTime.of(2026, 4, 7, 8, 0)
        assertEquals(LocalDate.of(2026, 4, 2), NavCalendar.expectedLatestNavDay(tuesdayMorning))
    }

    @Test
    fun `tisdagen efter pask efter publicering ger tisdagen`() {
        val tuesdayEvening = LocalDateTime.of(2026, 4, 7, 18, 0)
        assertEquals(LocalDate.of(2026, 4, 7), NavCalendar.expectedLatestNavDay(tuesdayEvening))
    }

    @Test
    fun `mellandagarna hoppar over jul`() {
        val monday = LocalDateTime.of(2026, 12, 28, 10, 0) // måndag före publicering
        assertEquals(LocalDate.of(2026, 12, 23), NavCalendar.expectedLatestNavDay(monday))
    }

    @Test
    fun `nyarsdagen hoppar over nyarsafton`() {
        val newYearsDay = LocalDateTime.of(2027, 1, 1, 12, 0)
        assertEquals(LocalDate.of(2026, 12, 30), NavCalendar.expectedLatestNavDay(newYearsDay))
    }
}
