package se.kodhast.fonder.data.repository

/** Delad fake för [BackupRepository] i JVM — Inställningar (SET-6). */
class FakeBackupRepository : BackupRepository {

    var exportResult: Result<String> = Result.success("{}")
    var restoreResult: Result<RestoreSummary> = Result.success(RestoreSummary(0, 0, 0))
    var restoredJson: String? = null
        private set

    override suspend fun export(): Result<String> = exportResult

    override suspend fun restore(json: String): Result<RestoreSummary> {
        restoredJson = json
        return restoreResult
    }
}
