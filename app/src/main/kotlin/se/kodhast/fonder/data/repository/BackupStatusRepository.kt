package se.kodhast.fonder.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.domain.model.BackupRecord

/**
 * Senaste säkerhetskopian till fil på den här enheten (SET-6), som Inställningar visar med datum.
 *
 * Ingen påminnelse räknas längre härifrån: användardatan ligger i kontot i Firestore med krypterad
 * veckobackup (NFR-8), och påminnelsen på Översikt (HEM-12) togs bort efter #341.
 */
@Singleton
class BackupStatusRepository @Inject constructor(
    private val preferences: PreferencesRepository
) {

    /** Senaste kopian eller återställningen på den här enheten, null om ingen gjorts. */
    val lastBackup: Flow<BackupRecord?> = preferences.lastBackup

    /**
     * Antecknar att [json] — **exakt** den sträng som exporterades eller återställdes — nu finns i en
     * säkerhetskopia till fil. Går strängen inte att läsa som en säkerhetskopia antecknas ingenting.
     */
    suspend fun recordBackup(json: String, nowEpochMillis: Long = System.currentTimeMillis()) {
        if (BackupSerializer.decode(json).isFailure) return
        preferences.setLastBackup(BackupRecord(epochMillis = nowEpochMillis))
    }
}
