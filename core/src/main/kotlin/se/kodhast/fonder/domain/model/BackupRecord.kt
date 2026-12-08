package se.kodhast.fonder.domain.model

/**
 * Den senaste lyckade säkerhetskopian till fil på **den här enheten** (SET-6) — eller den senaste
 * återställningen från fil, som också gör enhetens data lika med en kopia.
 *
 * Enhetsmetadata, inte användardata: ingår medvetet inte i backup-kontraktet (NFR-1), samma
 * kategori som `lastPriceSyncEpochMillis`. En återställd kopia från en annan telefon ska inte ta
 * med sig den telefonens "senast säkerhetskopierad".
 *
 * En kopia till Google Drive från före #341 steg E räknas inte: appen kan inte längre läsa den.
 */
data class BackupRecord(val epochMillis: Long)
