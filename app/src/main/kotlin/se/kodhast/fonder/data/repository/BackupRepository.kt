package se.kodhast.fonder.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.datastore.LegacyUserSettings
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.data.firestore.FonderRules
import se.kodhast.fonder.data.firestore.FonderStore
import se.kodhast.fonder.data.firestore.SharedCollection
import se.kodhast.fonder.data.firestore.UserData
import se.kodhast.fonder.data.room.daos.FundDao
import se.kodhast.fonder.data.room.daos.SuggestionDismissalDao
import se.kodhast.fonder.data.room.daos.SuggestionRecordDao
import se.kodhast.fonder.data.room.daos.SwitchWatchDao
import se.kodhast.fonder.data.room.daos.TransactionDao
import se.kodhast.fonder.data.room.entities.FundEntity
import se.kodhast.fonder.data.room.entities.SuggestionDismissalEntity
import se.kodhast.fonder.data.room.entities.SuggestionRecordWithCandidates
import se.kodhast.fonder.data.room.entities.SwitchWatchWithCandidates
import se.kodhast.fonder.data.room.entities.TransactionEntity
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc

/**
 * Kontrakt för backup/restore av all användardata (regel 1 — datasäkerhet, NFR-1).
 *
 * Kontraktet är en **sträng**, inte en fil eller en `Uri`: transporten hör inte hemma här.
 * [FirestoreBackupRepository] låter UI:t skriva strängen till en användarvald fil via SAF (SET-6),
 * och Drive `appDataFolder` (TP-7 steg 2) kan senare skriva samma sträng till molnet utan att
 * formatet eller den här kedjan ändras.
 *
 * Innehållet definieras av [BackupPayload]; [BackupSerializer] äger formatet.
 */
interface BackupRepository {

    /** Serialiserar hela kontraktet. Fel fångas och returneras, aldrig kastade. */
    suspend fun export(): Result<String>

    /**
     * Kontraktets innehåll just nu, oserialiserat — samma läsning som [export] gör. Underlaget
     * för fingeravtrycket ([BackupFingerprint]) som Hems påminnelse (HEM-12) jämför mot.
     */
    suspend fun snapshot(): BackupPayload

    /**
     * Signalerar (inte nödvändigtvis bara) när något som ingår i kontraktet kan ha ändrats, med
     * en första signal direkt. Grov med flit: anroparen räknar om [snapshot] och avgör själv om
     * innehållet faktiskt skiljer sig — då behövs ingen krok i varje skrivväg.
     */
    fun observeChanges(): Flow<Unit>

    /**
     * Läser in en säkerhetskopia och **ersätter** kontraktets data med den. Ersättning, inte
     * sammanslagning: det här är en återställning, inte en import — merge skulle dubblera
     * transaktioner utan väg tillbaka, och importflödena (IMP-1/IMP-6) täcker redan det fallet.
     */
    suspend fun restore(json: String): Result<RestoreSummary>
}

/**
 * Säkerhetskopian av användardatan i Firestore (SET-6, ADR-002, #341 steg C) – samma [BackupPayload] som före flytten,
 * så att filerna och rundturstestet gäller oförändrade. Läsningen tar samlingarna ur den delade lyssnaren
 * ([FonderStore]); återställningen ersätter dem.
 *
 * Kurs-, metadata- och innehavscachen i Room rörs inte i någon riktning: den ingår inte i filen och töms inte vid
 * återställning. En återställd fond får därmed behålla den kurshistorik som redan finns lokalt.
 */
@Singleton
class FirestoreBackupRepository @Inject constructor(
    private val store: FonderStore,
    private val tradingPlatformSwitch: TradingPlatformSwitch,
    private val preferences: PreferencesRepository
) : BackupRepository {

    override suspend fun export(): Result<String> = suspendRunCatching { BackupSerializer.encode(snapshot()) }

    override suspend fun snapshot(): BackupPayload = UserData(
        funds = store.funds.all().map { it.value },
        transactions = store.transactions.all().map { it.value },
        switchWatches = store.switchWatches.all().map { it.value },
        suggestionRecords = store.suggestionRecords.all().map { it.value },
        suggestionDismissals = store.suggestionDismissals.all().map { it.value },
        settings = store.settings.get(AppSettings.ID) ?: AppSettings()
    ).toBackupPayload(exportedAtEpochMillis = System.currentTimeMillis())

    /** En signal per samling (den delade lyssnaren) och per inställning i fingeravtrycket ([contractSettingChanges]). */
    override fun observeChanges(): Flow<Unit> = merge(
        *store.userLists.map { collection -> collection.keyed.map { } }.toTypedArray(),
        contractSettingChanges(preferences)
    )

    /**
     * Samlingarna ersätts en i taget under appens skrivlås, var och en i batchar om 500 (atomärt inom varje): det som
     * finns i filen skrivs med sina id:n och det som inte finns där tas bort. Firestore har ingen transaktion som
     * fungerar offline och spänner över flera samlingar, så ett avbrott mitt i kan lämna några samlingar återställda
     * och andra inte – att återställa samma fil igen ger då rätt resultat, eftersom varje dokument har filens id.
     * Valen skrivs efter samlingarna, som förut: misslyckas de har användaren kvar sin data och behöver bara sätta om
     * ett par val.
     *
     * Id:n bevaras: bevakningarnas `sellTransactionId`/`buyTransactionId` och målportföljens `fundId` pekar då rätt,
     * och en öppen skärms "ta bort rad" blir inte tvetydig.
     */
    override suspend fun restore(json: String): Result<RestoreSummary> {
        val payload = BackupSerializer.decode(json).getOrElse { return Result.failure(it) }
        val data = payload.toUserData().let { it.copy(switchWatches = withSafeIds(it.switchWatches)) }
        // Allt prövas innan något skrivs: ett id eller fält som rules inte släpper in hade annars fällt återställningen
        // mitt i, med några samlingar ersatta och andra inte (Room rullade tillbaka hela).
        if (!writable(data)) return Result.failure(BackupFormatException(BackupFormatException.Reason.UNREADABLE))

        return suspendRunCatching {
            store.locked {
                store.funds.replaceAll(data.funds)
                store.transactions.replaceAll(data.transactions)
                store.suggestionRecords.replaceAll(data.suggestionRecords)
                store.switchWatches.replaceAll(data.switchWatches)
                store.suggestionDismissals.replaceAll(data.suggestionDismissals)
            }

            // "Handlar hos" (SET-13, issue #308) går via bytet, som tömmer cachens jämförelser om banken ändras – före
            // valen, så att bytet jämför mot bankvalet som det var. En fil utan val, eller med ett okänt, ger förvalet.
            val platform = payload.tradingPlatform?.let(TradingPlatform::decode)
            tradingPlatformSwitch.switchTo(platform)
            // Alla val i en skrivning: en återställning **ersätter**, den slår inte ihop (SET-6). Ett värde som den här
            // versionen inte kan spara (en bevakningstid som inte är tillåten, en ogiltig målportfölj, en okänd "Sök
            // hos") blir förvalet i stället för att fälla återställningen.
            // Riskprofilen och kontotypen skrevs bara när filen hade dem (som före ADR-002): en fil från före enkäten tar
            // inte bort en profil användaren gjort sedan.
            val current = store.settings.get(AppSettings.ID) ?: AppSettings()
            val keepAccountType = data.settings.accountType == null && data.settings.unknownAccountType == null
            preferences.replaceUserSettings(
                data.settings.copy(
                    riskProfile = data.settings.riskProfile ?: current.riskProfile,
                    accountType = if (keepAccountType) current.accountType else data.settings.accountType,
                    unknownAccountType = if (keepAccountType) current.unknownAccountType else data.settings.unknownAccountType,
                    switchWatchTtlDays = data.settings.switchWatchTtlDays?.takeIf { it in SwitchWatchCalc.ALLOWED_WATCH_TTL_DAYS },
                    targetPortfolio = data.settings.targetPortfolio?.takeIf { it.isValid },
                    fundSearchChoice = data.settings.fundSearchChoice?.let { FundSearchChoice.decode(it).encoded },
                    tradingPlatform = platform?.name
                )
            )
            // Tom-plan-markören är den här enhetens skanningsstatus, inte en del av filen: en markör nyare än den
            // återställda planens körning hade dolt en plan som aldrig räknats bort.
            preferences.clearSwitchPlanEmptiedAt()

            RestoreSummary(
                funds = payload.funds.size,
                transactions = payload.transactions.size,
                suggestionRecords = payload.suggestionRecords.size,
                switchWatches = payload.switchWatches.size
            )
        }
    }

    /** Om varje dokument i [data] har ett id som är unikt i sin samling och som rules ([FonderRules]) släpper in. */
    private fun writable(data: UserData): Boolean = writable(store.funds, data.funds) && writable(store.transactions, data.transactions) &&
        writable(store.suggestionRecords, data.suggestionRecords) && writable(store.switchWatches, data.switchWatches) &&
        writable(store.suggestionDismissals, data.suggestionDismissals)

    private fun <T> writable(collection: SharedCollection<T>, items: List<T>): Boolean {
        val codec = collection.codec
        val ids = items.map { item -> runCatching { codec.idOf(item) }.getOrNull() ?: return false }
        return ids.toSet().size == ids.size &&
            items.zip(ids).all { (item, id) -> FonderRules.validate(collection.definition.name, id, codec.encode(codec.keyed(item))).isEmpty() }
    }
}

/**
 * Användardatan som den låg på telefonen före ADR-002 – Room-tabellerna och valen i DataStore ([LegacyUserSettings]) –
 * som en säkerhetskopia. Källan för flytten till Firestore (#341 steg D): exportfilen skrivs härifrån innan något
 * skrivs till Firestore. Bara läsning; tabellerna lämnas orörda tills de tas bort (steg F).
 */
@Singleton
class RoomUserData @Inject constructor(
    private val fundDao: FundDao,
    private val transactionDao: TransactionDao,
    private val suggestionRecordDao: SuggestionRecordDao,
    private val switchWatchDao: SwitchWatchDao,
    private val suggestionDismissalDao: SuggestionDismissalDao,
    private val legacySettings: LegacyUserSettings
) {
    suspend fun snapshot(): BackupPayload = UserData(
        funds = fundDao.getAll().map(FundEntity::toDomain),
        transactions = transactionDao.getAll().map(TransactionEntity::toDomain),
        switchWatches = switchWatchDao.getAll().map(SwitchWatchWithCandidates::toDomain),
        suggestionRecords = suggestionRecordDao.getAllWithCandidates().map(SuggestionRecordWithCandidates::toDomain),
        suggestionDismissals = suggestionDismissalDao.getAll().map(SuggestionDismissalEntity::toDomain),
        settings = legacySettings.read()
    ).toBackupPayload(exportedAtEpochMillis = System.currentTimeMillis())
}

/**
 * Inställningshalvan av [FirestoreBackupRepository.observeChanges]: en signal när en inställning som räknas i
 * fingeravtrycket ([BackupFingerprint]) ändras, med en första signal per inställning. Bara de – inte valet
 * "Sök hos", som ingår i kopian men inte i fingeravtrycket – och bara vid en verklig ändring: DataStore ger ett
 * nytt värde i varje flöde vid varje skrivning, också av driftstatus som senaste kursuppdatering. Banken (SET-13)
 * läses rå, som i kopian: ett första uttryckligt val av förvalet ändrar fingeravtrycket.
 */
internal fun contractSettingChanges(preferences: PreferencesRepository): Flow<Unit> = merge(
    preferences.riskProfile.distinctUntilChanged().map { },
    preferences.accountType.distinctUntilChanged().map { },
    preferences.themeMode.distinctUntilChanged().map { },
    preferences.chosenBenchmarkIsin.distinctUntilChanged().map { },
    preferences.switchWatchTtlDaysSetting.distinctUntilChanged().map { },
    preferences.targetPortfolio.distinctUntilChanged().map { },
    preferences.notificationsEnabled.distinctUntilChanged().map { },
    preferences.tradingPlatformSetting.distinctUntilChanged().map { }
)
