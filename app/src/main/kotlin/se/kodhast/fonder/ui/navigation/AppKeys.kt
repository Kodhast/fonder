package se.kodhast.fonder.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.SwitchPlanResolver

/**
 * Alla skärmar i appen (NAV-7). Sparas med kotlinx.serialization i [AppBackStack], så att
 * flikarnas stackar överlever rotation och processdöd. Varje skärm ritar sin egen topprad eller sitt
 * sidhuvud på en av android-ui:s ramar; navigationsramen ritar bara flikraden. En skärm med argument bär dem i nyckeln
 * (t.ex. [FondDetaljKey.fundId]) och skickar dem till sin ViewModel med assisted injection.
 */
@Serializable
sealed interface AppKey : NavKey

/** En flik i den flytande flikraden – roten i en egen bakåtstack ([Screen]). */
@Serializable
sealed interface TabKey : AppKey

/** Översikt – startfliken (NAV-1). */
@Serializable
data object OversiktKey : TabKey

/** Innehav (NAV-1). */
@Serializable
data object InnehavKey : TabKey

/** Beslut (NAV-9). */
@Serializable
data object BeslutKey : TabKey

/** Händelser (NAV-1, NAV-5) – en flik på android-ui:s listram, som ritar sidhuvudet själv. */
@Serializable
data object HandelserKey : TabKey

/** Inställningar — en skärm bakom avatarmenyn, inte en flik (NAV-7). */
@Serializable
data object SettingsKey : AppKey

/** Om appen (SET-9) — avatarmenyns "Om Fonder" (NAV-7). */
@Serializable
data object AboutKey : AppKey

/**
 * Fonddetalj för [fundId] (Handelsbankens fondlista-id, TP-9) – på android-ui:s detaljram med fondens
 * namn i den lilla toppraden.
 */
@Serializable
data class FondDetaljKey(val fundId: String) : AppKey

/** Sök och lägg till en Handelsbanken-fond i bevakningen – på android-ui:s listram. */
@Serializable
data object FundSearchKey : AppKey

/**
 * Registrera en ny fondtransaktion (köp/sälj, NAV-4). Utan argument det tomma formuläret från
 * plusmenyn; med argument förifyllt (BYT-2, issue #144):
 *
 * - **Följ** på Beslut och Fonddetalj: säljet för förslaget [suggestionRecordId] — fond och typ
 *   låsta, andelar ur [prefillAmountKr] (eller förslagets eget belopp) och senaste kursen.
 * - **"Köpte den här"** på Pågående byte: köpet som avslutar bevakningen [watchId].
 * - **Ändra** i Händelsers utfällda rad (TRX-10, issue #312): den sparade transaktionen
 *   [transactionId] — fond och typ låsta, datum, antal, kurs och avgift går att ändra.
 *
 * Fonden pekas ut med [fundId] när den är känd, annars med [fundIsin] — en kandidat i ett byte är
 * sällan en fond appen redan bevakar och slås då upp på ISIN; fondväljaren är reserven när
 * uppslaget inte ger något.
 *
 * På android-ui:s `EntityEditScreen` med egen topprad (UI-15).
 */
@Serializable
data class TransactionFormKey(
    val fundId: String? = null,
    val fundIsin: String? = null,
    // "type" är JSON-diskriminatorn när stacken sparas (polymorf AppKey); med samma namn gick formulärets
    // nyckel inte att spara, och appen kraschade när läget sparades med formuläret öppet.
    @SerialName("transactionType") val type: TransactionType? = null,
    val suggestionRecordId: Long? = null,
    val watchId: Long? = null,
    val prefillAmountKr: Double? = null,
    val transactionId: Long? = null
) : AppKey {
    /** Förifyllt från ett förslag eller en bevakning — formuläret registrerar då en redan gjord affär. */
    val prefilled: Boolean get() = type != null && (fundId != null || fundIsin != null)

    /** Ändrar den sparade transaktionen [transactionId] (TRX-10) i stället för att registrera en ny. */
    val editing: Boolean get() = transactionId != null

    companion object {
        /** **Följ** på ett förslag (Beslut, Fonddetalj, HEM-14/ANA-10): säljet av säljfonden för förslaget. */
        fun follow(suggestion: SwitchPlanResolver.Suggestion) = TransactionFormKey(
            fundIsin = suggestion.sellIsin,
            type = TransactionType.SALJ,
            suggestionRecordId = suggestion.recordId,
            prefillAmountKr = suggestion.switchValueKr
        )

        /** **Följ** på ett inspelat billigare alternativ i Fonddetalj (ANA-9/ANA-10): säljet av fonden [fundId]; beloppet tas ur förslaget. */
        fun follow(fundId: String, recordId: Long) = TransactionFormKey(fundId = fundId, type = TransactionType.SALJ, suggestionRecordId = recordId)

        /** **"Köpte den här"** på Pågående byte (ANA-12): köpet av kandidaten [isin] som avslutar bevakningen [watchId]. */
        fun bought(watchId: Long, isin: String) = TransactionFormKey(fundIsin = isin, type = TransactionType.KOP, watchId = watchId)

        /** **Ändra** i Händelsers utfällda rad (TRX-10, issue #312): den sparade transaktionen [transactionId]. */
        fun edit(transactionId: Long) = TransactionFormKey(transactionId = transactionId)
    }
}

/** Importera befintliga innehav från en Handelsbanken-Excel-export. */
@Serializable
data object ImportHoldingsKey : AppKey

/** Importera exakta transaktioner från Handelsbanken-PDF-avräkningsnotor. */
@Serializable
data object ImportOrdersKey : AppKey

/**
 * Riskprofil — engångsenkät och målfördelning, från Beslut och Inställningar (SET-3), på android-ui:s
 * `EntityEditScreen` med egen topprad (UI-15).
 */
@Serializable
data object RiskProfileKey : AppKey

/**
 * Målportfölj — mål mot nuläge per fond (SET-12, HEM-18), från Inställningar och Beslut, på android-ui:s
 * detaljram med egen topprad.
 */
@Serializable
data object TargetPortfolioKey : AppKey

/** Ändra andelar — vikterna per fond (SET-12), på android-ui:s `EntityEditScreen` (UI-15). */
@Serializable
data object EditTargetPortfolioKey : AppKey

/**
 * Nya pengar — kalkylatorn som fördelar ett belopp mot målportföljen (ANA-16), från plusmenyn (NAV-8),
 * Målportfölj och Beslut. Sparar ingenting.
 */
@Serializable
data object NewMoneyKey : AppKey

/** Fondsök i valläge för Jämförelsens egna val (issue #102, #359) – samma skärm som [FundSearchKey]. */
@Serializable
data object BenchmarkPickerKey : AppKey

/**
 * Jämförelse — portföljen mot ränta, Stockholmsbörsen, världsindex och ett eget val, plus Facits
 * sammanfattning (issue #359); en skärm i stacken från Översikt och Inställningar (NAV-7), på android-ui:s
 * detaljram med egen topprad.
 */
@Serializable
data object JamforelseKey : AppKey

/**
 * Facit — utfallet av bytesplanens inspelade förslag (SET-5); en skärm i stacken från Jämförelse och från
 * Beslut vid ett kvitterat byte (NAV-9).
 */
@Serializable
data object FacitKey : AppKey

/** Pågående byte [watchId] — perioden mellan sälj och köp med de bevakade alternativen (ANA-12). */
@Serializable
data class SwitchWatchKey(val watchId: Long) : AppKey

/**
 * Fondsök i valläge för att lägga till ett eget alternativ i bevakningen [watchId] (ANA-13) — samma
 * mönster som [BenchmarkPickerKey], men nyckeln bär bevakningens id så den valda fonden hamnar i
 * rätt bevakning även om skärmen återskapas.
 */
@Serializable
data class SwitchWatchPickerKey(val watchId: Long) : AppKey

/**
 * Komponentgalleriet – alla delade komponenter med påhittad data. Nås från Inställningar, men bara
 * i debug-bygget (skill shared-ui-components), med egen topprad.
 */
@Serializable
data object ComponentGalleryKey : AppKey
