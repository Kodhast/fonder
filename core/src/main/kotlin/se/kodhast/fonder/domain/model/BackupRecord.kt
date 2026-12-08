package se.kodhast.fonder.domain.model

/**
 * Den senaste lyckade säkerhetskopian till fil på **den här enheten** (SET-6, HEM-12) — eller den
 * senaste återställningen från fil, som också gör enhetens data lika med en kopia.
 *
 * Enhetsmetadata, inte användardata: ingår medvetet inte i backup-kontraktet (NFR-1), samma
 * kategori som `lastPriceSyncEpochMillis`. En återställd kopia från en annan telefon ska inte ta
 * med sig den telefonens "senast säkerhetskopierad".
 *
 * En kopia till Google Drive från före #341 steg E räknas inte: appen kan inte längre läsa den.
 *
 * @param fingerprint [se.kodhast.fonder.data.repository.BackupFingerprint] för innehållet då;
 *   null om värdet saknas i DataStore (skrivs alltid sedan HEM-12) — Hem påminner då tills nästa
 *   kopia tagits.
 * @param transactionCount antalet transaktioner då, null av samma skäl.
 */
data class BackupRecord(
    val epochMillis: Long,
    val fingerprint: String?,
    val transactionCount: Int?
)
