package se.kodhast.fonder.data.common

import android.database.sqlite.SQLiteException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import se.kodhast.fonder.data.auth.SignInException
import se.kodhast.fonder.data.repository.BackupFormatException
import se.kodhast.fonder.data.repository.DriveResult

/**
 * Alla fel från datalagret, mappade en gång: Room, Firestore (ADR-002), de externa källorna (Handelsbanken, Avanza,
 * Riksbanken), importerna, inloggningen, säkerhetskopian och Drive. UI visar dem via [AppErrors]
 * och `DataError.toMessage()` i `ui/common` (NFR-6).
 */
sealed class DataError : Exception() {
    /** Appens databas (Room) gick inte att läsa eller skriva. */
    data object Database : DataError()

    /** En extern källa gick inte att nå, eller svarade inte som den ska (HTTP-fel, tomt svar). */
    data object Network : DataError()

    /**
     * En extern källa svarade, men med något som inte går att tolka (t.ex. Avanzas sök i ett nytt format,
     * TP-22). Skilt från [Network]: uppkopplingen är inte problemet.
     */
    data object SourceUnreadable : DataError()

    /** Innehavsfilen gick inte att tolka som en Handelsbanken-export (IMP-1). */
    data object ImportUnreadable : DataError()

    /** Innehavsfilen gick att läsa men hade inga rader (IMP-1). */
    data object ImportEmpty : DataError()

    /** Ingen av de valda avräkningsnotorna gav någon transaktion (IMP-6, IMP-7). */
    data object ImportNoTransactions : DataError()

    /** Inget Google-konto på enheten, eller Play-tjänster saknas/är för gamla ([SignInException.Reason.NO_CREDENTIAL], TP-6). */
    data object SignInNoCredential : DataError()

    /** Inloggningen misslyckades av något annat skäl — nätverk, Firebase-avslag eller okänt (TP-6). */
    data object SignInFailed : DataError()

    /** Säkerhetskopian kommer från en nyare app ([BackupFormatException.Reason.UNSUPPORTED_VERSION], SET-6). */
    data object BackupUnsupportedVersion : DataError()

    /** Säkerhetskopian gick inte att läsa eller tolka ([BackupFormatException.Reason.UNREADABLE], SET-6). */
    data object BackupUnreadable : DataError()

    /** Säkerhetskopian gick inte att skapa eller skriva dit användaren valt (SET-6, SET-7). */
    data object BackupExportFailed : DataError()

    /** Ingen är inloggad, så Drive går inte att nå ([DriveResult.NoAccount], SET-7). */
    data object DriveSignedOut : DataError()

    /** Drive svarade med ett fel ([DriveResult.Error], SET-7). */
    data object DriveFailed : DataError()

    /** Det som efterfrågas finns inte (längre). Ett nytt försök hjälper inte. */
    data object NotFound : DataError()

    data object Unknown : DataError()

    companion object {
        /**
         * Den enda översättningen från ett fel i datalagret till [DataError]: SQLite (Room) och
         * Firestore (db-biblioteket) blir [Database] eller, utan nät, [Network], ett I/O-fel från en
         * källa [Network], inloggningens och säkerhetskopians fel efter sin orsak, allt annat [Unknown]. Felets meddelande följer aldrig med – det kan bära
         * innehav eller belopp.
         */
        fun of(error: Throwable): DataError = when (error) {
            is DataError -> error

            is SQLiteException -> Database

            // db-biblioteket (Firestore, ADR-002): utan nät som en källa utan nät, det som saknas som saknat, och resten
            // (rules, spärren, nyare dataformat, utloggad) som att appens databas inte gick att läsa eller skriva.
            is se.kodhast.db.data.DataError -> when (error) {
                se.kodhast.db.data.DataError.Offline -> Network
                se.kodhast.db.data.DataError.NotFound -> NotFound
                else -> Database
            }

            is IOException -> Network

            is BackupFormatException -> when (error.reason) {
                BackupFormatException.Reason.UNSUPPORTED_VERSION -> BackupUnsupportedVersion
                BackupFormatException.Reason.UNREADABLE -> BackupUnreadable
            }

            // Ett avbrutet kontoval är inget fel — anroparen visar det aldrig (TP-6).
            is SignInException -> when (error.reason) {
                SignInException.Reason.NO_CREDENTIAL -> SignInNoCredential
                SignInException.Reason.FAILED, SignInException.Reason.CANCELLED -> SignInFailed
            }

            else -> Unknown
        }

        /** Drives svar som fel, eller `null` för ett svar som inte är ett fel (SET-7). */
        fun of(result: DriveResult<*>): DataError? = when (result) {
            DriveResult.NoAccount -> DriveSignedOut
            is DriveResult.Error -> DriveFailed
            is DriveResult.Success, DriveResult.NoBackupFound, is DriveResult.NeedsAuthorization -> null
        }
    }
}

/**
 * Kör [block] och fångar ett fel som ett misslyckat [Result] med en [DataError] – för läsningar och
 * skrivningar vars fel ska visas (via [AppErrors]) i stället för att krascha. [mapError] väljer
 * orsaken, som standard [DataError.of]. Avbrott av korutinen släpps igenom.
 */
suspend fun <T> suspendRunCatching(mapError: (Throwable) -> DataError = DataError::of, block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(mapError(e))
}
