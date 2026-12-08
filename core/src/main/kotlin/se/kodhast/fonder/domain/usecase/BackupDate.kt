package se.kodhast.fonder.domain.usecase

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Datumet för senaste säkerhetskopian som Inställningar visar det (SET-6) — samma format som appens övriga datum. */
object BackupDate {
    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    fun format(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(epochMillis).atZone(zone).format(dateFormat)
}
