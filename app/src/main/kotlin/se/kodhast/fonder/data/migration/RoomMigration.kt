package se.kodhast.fonder.data.migration

import kotlinx.coroutines.flow.StateFlow

/**
 * Antal poster per del av användardatan i flytten från Room (#341 steg D) – samma delar som markören
 * `users/{uid}.roomMigration.counts` i `firestore.rules`. [settings] är 1 när valen (`settings/app`) flyttas.
 */
data class MigrationCounts(
    val funds: Int = 0,
    val transactions: Int = 0,
    val switchWatches: Int = 0,
    val suggestionRecords: Int = 0,
    val suggestionDismissals: Int = 0,
    val settings: Int = 0
) {
    val total: Int get() = funds + transactions + switchWatches + suggestionRecords + suggestionDismissals + settings
}

/**
 * Var flytten från Room står för den inloggade användaren (ADR-002 beslut 7). Skärmen före flikarna visar det; flikarna
 * visas först vid [NotNeeded].
 */
sealed interface MigrationState {
    /** Utloggad, eller kontrollen av om något ska flyttas pågår. */
    data object Checking : MigrationState

    /** Inget att flytta (ny installation, redan flyttat på den här telefonen, eller redan gjort i kontot). */
    data object NotNeeded : MigrationState

    /** Room har användardata som inte flyttats; väntar på "Spara kopia och flytta". */
    data class Needed(val counts: MigrationCounts) : MigrationState

    /** Flytten pågår: kopian sparas först (då är [written] 0), sedan är [written] av `counts.total` poster skrivna. */
    data class Running(val counts: MigrationCounts, val written: Int) : MigrationState

    /** Allt är skrivet, läst tillbaka och räknat ([verified]); [fileName] är kopian i Hämtade filer. */
    data class Done(val counts: MigrationCounts, val verified: MigrationCounts, val fileName: String) : MigrationState

    /**
     * Flytten eller kontrollen stannade. [copySaved]: kopian hann sparas. [written]: så många poster var redan skrivna
     * (en ny körning skriver om dem utan dubbletter). [counts] är `null` om felet kom innan Room lästs.
     */
    data class Failed(val reason: Reason, val counts: MigrationCounts?, val written: Int, val copySaved: Boolean) : MigrationState

    enum class Reason {
        /** Ingen anslutning: kontrollen, skrivningen eller läsningen tillbaka behöver nät. */
        OFFLINE,

        /** Kopian kunde inte sparas eller läsas tillbaka; inget är skrivet i kontot. */
        COPY_FAILED,

        /** Det som lästes tillbaka stämde inte med det som skrevs (antal eller innehåll). */
        VERIFY_FAILED,

        /** Allt annat (rules nekade, spärren, okänt fel). */
        FAILED,

        /**
         * Kontot har redan andra dokument på de sökvägar flytten skulle skriva (appen har använts på en annan telefon
         * utan flytt): inget är skrivet, kopian är sparad. [RoomMigration.finish] öppnar appen utan att flytta.
         */
        ACCOUNT_HAS_DATA
    }
}

/**
 * Engångsflytten av användardatan från Room och DataStore till Firestore (ADR-002 beslut 7, #341 steg D). Följer
 * inloggningen själv; [start] och [retry] körs i appens scope, så att en rotation inte avbryter flytten.
 */
interface RoomMigration {
    val state: StateFlow<MigrationState>

    /** "Spara kopia och flytta" (från [MigrationState.Needed]). */
    fun start()

    /** "Försök igen" (från [MigrationState.Failed]): kontrollen om felet kom före start, annars hela flytten igen. */
    fun retry()

    /**
     * "Öppna Fonder" (från [MigrationState.Done]) → [MigrationState.NotNeeded]. Från [MigrationState.Failed] med
     * [MigrationState.Reason.ACCOUNT_HAS_DATA]: "Öppna Fonder utan att flytta" – telefonens data finns i kopian, och den
     * här telefonen flyttar inte igen.
     */
    fun finish()

    /**
     * Gör om kontrollen om den stannade ([MigrationState.Failed] i kontrollen, t.ex. offline), annars ingenting – för
     * bakgrundskörningen, så att ett fel en natt utan nät inte står kvar tills någon trycker "Försök igen". En flytt som
     * stannat görs aldrig om härifrån, bara på användarens begäran ([retry]).
     */
    fun recheck() {}
}
