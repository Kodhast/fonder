package se.kodhast.fonder.domain.usecase

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupDateTest {
    @Test
    fun `datumet visas som aaaa-mm-dd i given tidszon`() {
        assertEquals("2023-11-14", BackupDate.format(1_700_000_000_000L, ZoneOffset.UTC))
        assertEquals("2023-11-15", BackupDate.format(1_700_000_000_000L, ZoneOffset.ofHours(10)))
    }
}
