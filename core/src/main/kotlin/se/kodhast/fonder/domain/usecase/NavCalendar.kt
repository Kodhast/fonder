package se.kodhast.fonder.domain.usecase

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters
import se.kodhast.fonder.domain.model.FundPrice

/**
 * Vilket datums fond-NAV vi **borde** ha, givet att en fond-NAV sätts högst en gång per
 * handelsdag (kväll efter börsstängning) och aldrig på helger eller svenska röda dagar — kärnan
 * i den handelsdagsmedvetna kursuppdateringen (issue #27, TP-17; röda dagar sedan issue #314). Ersätter den tidigare "senaste kurs < idag"-jämförelsen, som var fel på
 * helger (försökte hämta trots att fredagens NAV redan var det senaste som fanns) och på
 * kvällar (sa "färskt" fast dagens NAV redan kommit). Ren/testbar, inget Android-beroende.
 */
object NavCalendar {

    /**
     * Längsta lucka i kalenderdagar mellan två kurspunkter som fortfarande räknas som
     * "närmast föregående handelsdag": helg plus helgdag, t.ex. påsk (torsdag → tisdag). Den enda
     * gränsen för det i `:core` — periodstarten i [PortfolioPerformanceCalc] (issue #35) och
     * riskmåttens dagsavkastningar och ankare i [FundAnalysisCalc] (issue #195). Längre luckor
     * beror troligen på att kurscachen saknar data, inte på stängda börsdagar.
     */
    internal const val MAX_NAV_GAP_DAYS = 5L

    /** Senaste kurspunkten på eller före [epochDay]; null om ingen finns. Den enda uppslagsregeln för periodslut och referensdag. */
    internal fun latestOnOrBefore(history: List<FundPrice>, epochDay: Long): FundPrice? {
        var best: FundPrice? = null
        for (price in history) {
            if (price.epochDay <= epochDay && (best == null || price.epochDay > best.epochDay)) best = price
        }
        return best
    }

    /**
     * Startkursen för en period som börjar [targetDay]: senaste kurs på eller före dagen, men bara
     * om den ligger högst [MAX_NAV_GAP_DAYS] före (issue #35, #198) — annars null (otillräcklig
     * data) i stället för en månader gammal kurs. Delas av [PortfolioPerformanceCalc] och [FundAnalysisCalc].
     */
    internal fun startPriceOnOrBefore(history: List<FundPrice>, targetDay: Long): FundPrice? = latestOnOrBefore(history, targetDay)?.takeIf { targetDay - it.epochDay <= MAX_NAV_GAP_DAYS }

    /**
     * Ungefärlig klockslag på kvällen då svenska fond-NAV:er brukar vara publicerade för
     * dagen — en approximation (v1, ej per fondbolag), lätt att justera vid behov.
     */
    private const val PUBLISH_HOUR = 18

    /**
     * @return senaste handelsdagen vars NAV borde vara känd, givet [now]: helg eller röd dag →
     *   senaste handelsdagen före, handelsdag före [PUBLISH_HOUR] → föregående handelsdag, annars
     *   dagens datum. Påskens fredag–måndag ger alltså skärtorsdagen ända till tisdag kväll.
     */
    fun expectedLatestNavDay(now: LocalDateTime): LocalDate {
        val today = now.toLocalDate()
        return when {
            !isTradingDay(today) -> latestTradingDayOnOrBefore(today)
            now.hour < PUBLISH_HOUR -> latestTradingDayOnOrBefore(today.minusDays(1))
            else -> today
        }
    }

    /**
     * Sant för en svensk bankdag: en vardag som inte är en av [bankHolidays]. Svenska fonder handlas
     * och får ett NAV bara då; en röd dag sätts inget, så att vänta på det gav en onödig hämtning
     * (och en fond som såg inaktuell ut) varje helgdag.
     */
    fun isTradingDay(date: LocalDate): Boolean = !date.dayOfWeek.isWeekend && date !in bankHolidays(date.year)

    /**
     * Vardagarna då svenska banker och fonder har stängt år [year]: nyårsdagen, trettondedag jul,
     * långfredagen, annandag påsk, första maj, Kristi himmelfärds dag, nationaldagen,
     * midsommarafton, julafton, juldagen, annandag jul och nyårsafton. Påskdagen, pingstdagen,
     * midsommardagen och alla helgons dag faller alltid på en helg och behövs inte här.
     */
    internal fun bankHolidays(year: Int): Set<LocalDate> {
        val easter = easterSunday(year)
        return setOf(
            LocalDate.of(year, 1, 1),
            LocalDate.of(year, 1, 6),
            easter.minusDays(2),
            easter.plusDays(1),
            LocalDate.of(year, 5, 1),
            easter.plusDays(39),
            LocalDate.of(year, 6, 6),
            // Fredagen mellan 19 och 25 juni.
            LocalDate.of(year, 6, 19).with(TemporalAdjusters.nextOrSame(DayOfWeek.FRIDAY)),
            LocalDate.of(year, 12, 24),
            LocalDate.of(year, 12, 25),
            LocalDate.of(year, 12, 26),
            LocalDate.of(year, 12, 31)
        )
    }

    /** Påskdagen år [year] i den gregorianska kalendern (Meeus/Jones/Butchers algoritm). */
    internal fun easterSunday(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = (h + l - 7 * m + 114) % 31 + 1
        return LocalDate.of(year, month, day)
    }

    private val DayOfWeek.isWeekend: Boolean
        get() = this == DayOfWeek.SATURDAY || this == DayOfWeek.SUNDAY

    private fun latestTradingDayOnOrBefore(date: LocalDate): LocalDate {
        var d = date
        while (!isTradingDay(d)) d = d.minusDays(1)
        return d
    }
}
