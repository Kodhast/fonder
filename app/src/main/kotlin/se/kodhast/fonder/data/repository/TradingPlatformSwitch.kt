package se.kodhast.fonder.data.repository

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.room.daos.FundMetadataDao
import se.kodhast.fonder.domain.model.TradingPlatform

/**
 * Bankvalet "Handlar hos" (SET-13, issue #308) och de sparade jämförelserna mot billigare alternativ, som
 * prövades mot bankens utbud, ändras bara under ett gemensamt lås. Ett byte av bank ([switchTo]: Inställningar
 * och återställningen) och sparandet av en jämförelse ([whileStill]: [AvanzaFundMetadataRepository]) kan då
 * inte flätas in i varandra. Annars kunde en jämförelse mot den gamla banken sparas efter att bytet tömt
 * jämförelserna, eller en jämförelse mot den nya banken tömmas av ett byte som hann före.
 */
@Singleton
class TradingPlatformSwitch @Inject constructor(
    private val preferences: PreferencesRepository,
    private val fundMetadataDao: FundMetadataDao
) {
    private val mutex = Mutex()

    /**
     * Sparar [platform] som bankval, där null tar bort valet så att förvalet gäller (en säkerhetskopia utan val,
     * SET-6). Byter det bank töms de sparade jämförelserna i samma kritiska avsnitt och före skrivningen. En
     * jämförelse som startar när det nya valet syns kan alltså inte tömmas av det här bytet. Sant när banken
     * faktiskt byttes; samma bank igen sparar valet men tömmer inget.
     *
     * Jämförelserna är härledd cache: går tömningen fel loggas det, och valet sparas ändå. En sparad bank
     * eller en återställning får inte falla på en cache. I värsta fall visas gamla jämförelser tills de
     * räknas om.
     */
    suspend fun switchTo(platform: TradingPlatform?): Boolean = mutex.withLock {
        val changed = (platform ?: TradingPlatform.DEFAULT) != preferences.tradingPlatform.first()
        if (changed) {
            suspendRunCatching { fundMetadataDao.clearComparisons() }
                .onFailure { Log.w(TAG, "Kunde inte tömma jämförelserna efter bankbytet", it) }
        }
        if (platform != null) preferences.setTradingPlatform(platform) else preferences.clearTradingPlatform()
        changed
    }

    /**
     * Kör [block] bara om banken fortfarande är [platform], utan att ett byte hinner emellan. Null när banken
     * bytts, och då körs inte [block].
     */
    suspend fun <T> whileStill(platform: TradingPlatform, block: suspend () -> T): T? = mutex.withLock {
        if (preferences.tradingPlatform.first() == platform) block() else null
    }

    private companion object {
        const val TAG = "TradingPlatformSwitch"
    }
}
