package se.kodhast.fonder.ui.settings

import androidx.annotation.StringRes
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.model.TradingPlatform

/** "Handelsbanken"/"Avanza" — en gång för Inställningars val och texterna som säger var en fond går att köpa (SET-13). */
@StringRes
fun TradingPlatform.labelRes(): Int = when (this) {
    TradingPlatform.HANDELSBANKEN -> R.string.trading_platform_handelsbanken
    TradingPlatform.AVANZA -> R.string.trading_platform_avanza
}
