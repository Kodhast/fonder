package se.kodhast.fonder.domain.model

import kotlinx.serialization.Serializable

/**
 * Användarens temaval (SET-1). Ett val, inte cache, och därför med i säkerhetskopian (`BackupPayload.themeMode`) och i
 * dokumentet `settings/app` (ADR-002). Ligger i `:core` sedan #341 steg B, så att codecen för inställningarna och
 * `FonderRules` ser samma lista som appen.
 */
@Serializable
enum class ThemeMode : StoredByName { LIGHT, DARK, AUTO }
