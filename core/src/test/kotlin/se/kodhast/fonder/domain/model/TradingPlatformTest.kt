package se.kodhast.fonder.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Valet "Handlar hos" (SET-13, issue #308). Namnen sparas i DataStore och i säkerhetskopian (NFR-1), så de
 * låses här: ett omdöpt värde hade tyst gett tillbaka förvalet.
 */
class TradingPlatformTest {

    @Test
    fun `namnen ar lasta`() {
        assertEquals(listOf("HANDELSBANKEN", "AVANZA"), TradingPlatform.entries.map { it.name })
    }

    @Test
    fun `varje val rundturar genom namnet`() {
        TradingPlatform.entries.forEach { assertEquals(it, TradingPlatform.decode(it.name)) }
    }

    @Test
    fun `forvalet ar Handelsbanken, ocksa for ett saknat eller okant varde`() {
        assertEquals(TradingPlatform.HANDELSBANKEN, TradingPlatform.DEFAULT)
        assertEquals(TradingPlatform.HANDELSBANKEN, TradingPlatform.decode(null))
        assertEquals(TradingPlatform.HANDELSBANKEN, TradingPlatform.decode("NORDNET"))
        assertEquals(TradingPlatform.HANDELSBANKEN, TradingPlatform.decode(""))
    }
}
