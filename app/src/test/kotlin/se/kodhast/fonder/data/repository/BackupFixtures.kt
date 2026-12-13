package se.kodhast.fonder.data.repository

import se.kodhast.fonder.data.firestore.FundCodec
import se.kodhast.fonder.data.firestore.SuggestionDismissalCodec
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.DownturnReaction
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.PrimaryGoal
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.RiskProfileAnswers
import se.kodhast.fonder.domain.model.SuggestionCandidate
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.SwitchWatchCandidateSource
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.domain.model.TimeHorizon
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * En payload där **varje** fält är ifyllt med ett värde som skiljer sig från defaulten, och
 * där de nullbara fälten dessutom förekommer i båda lägena. Ett fält som tappas i
 * serialiseringen – till fil eller till Firestore-dokument – syns då som en skillnad, inte som ett råkat likadant
 * defaultvärde. Delad av filformatets test ([BackupSerializerTest]) och Firestore-rundturen ([BackupDocumentsTest]).
 */
internal fun fullBackupPayload() = BackupPayload(
    exportedAtEpochMillis = 1_754_300_000_000,
    chosenBenchmarkIsin = "SE0011527613",
    switchWatchTtlDays = 60L,
    notificationsEnabled = true,
    fundSearchChoice = FundSearchChoice.Company("4711").encoded,
    tradingPlatform = TradingPlatform.AVANZA.name,
    switchPlanEnabled = true,
    rebalanceDismissedAtEpochDay = 20_790L,
    keptOutsideTargetFundIds = listOf("SE0000000005"),
    funds = listOf(
        Fund(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033", fondlistaFundId = "SHB0000442"),
        // Issue #304: en börshandlad fond med avgiften angiven av användaren (0,20 %). Fond A har
        // standardvärdena, så båda lägena finns i filen.
        Fund(
            fundId = "LU0055631609",
            name = "Fond utan koder",
            currency = "USD",
            isin = null,
            fondlistaFundId = null,
            instrumentType = InstrumentType.ETF,
            manualFeePercent = 0.2
        )
    ),
    transactions = listOf(
        Transaction(id = 7, fundId = "SHB0000442", type = TransactionType.KOP, epochDay = 19_000, shares = 12.5, pricePerShare = 178.25, fee = 25.0, dateEstimated = true),
        Transaction(id = 8, fundId = "SHB0000442", type = TransactionType.SALJ, epochDay = 19_500, shares = 4.0, pricePerShare = 201.5, fee = 0.0)
    ),
    suggestionRecords = listOf(
        SuggestionRecord(
            id = 3, suggestedAtEpochDay = 19_800, planIndex = 0,
            sellIsin = "SE0000582033", buyIsin = "SE0001466368",
            sellNavAtSuggestion = 201.5, buyNavAtSuggestion = 95.25,
            switchValueKr = 4_200.0, followed = true, batchEpochMillis = 1_754_200_000_000,
            navEpochDay = 19_798,
            candidates = listOf(
                SuggestionCandidate(
                    id = 21, recordId = 3, isin = "SE0000709123", name = "Alternativ Global", position = 0,
                    totalFee = 0.25, risk = 4, category = "Globalfond", fundType = "Aktiefond",
                    companyName = "Fondbolaget AB", developmentOneYear = 0.083
                ),
                SuggestionCandidate(id = 22, recordId = 3, isin = "SE0000709124", name = "Alternativ utan fakta", position = 1)
            )
        ),
        SuggestionRecord(
            id = 4, suggestedAtEpochDay = 19_800, planIndex = 1,
            sellIsin = "SE0000582033", buyIsin = "SE0004617590",
            sellNavAtSuggestion = 201.5, buyNavAtSuggestion = 55.0,
            switchValueKr = null, followed = false, batchEpochMillis = 1_754_200_000_000
        ),
        SuggestionRecord(
            id = 5, suggestedAtEpochDay = 19_400, planIndex = 0,
            sellIsin = "SE0000582033", buyIsin = "SE0005991445",
            sellNavAtSuggestion = 190.0, buyNavAtSuggestion = 70.0,
            switchValueKr = 1_000.0, followed = null, batchEpochMillis = 0,
            kind = SuggestionKind.FEE
        )
    ),
    switchWatches = listOf(
        SwitchWatch(
            id = 2,
            sellIsin = "SE0000582033",
            sellFundName = "Fond A",
            soldAtEpochDay = 19_900,
            proceedsKr = 12_500.0,
            targetLevel = 4,
            sourceRecordId = 3,
            // Startad ur säljtransaktion 8 (BYT-1); inget köp än.
            sellTransactionId = 8,
            buyTransactionId = null,
            // Användaren har valt bara indexfonder (ANA-13, issue #150).
            indexOnly = true,
            candidates = listOf(
                SwitchWatchCandidate(
                    id = 5,
                    watchId = 2,
                    isin = "SE0001466368",
                    name = "Kandidat A",
                    navAtStart = 95.25,
                    navAtStartEpochDay = 19_900,
                    source = SwitchWatchCandidateSource.AUTO,
                    position = 0
                ),
                SwitchWatchCandidate(
                    id = 6,
                    watchId = 2,
                    isin = "SE0004617590",
                    name = "Kandidat B",
                    navAtStart = null,
                    navAtStartEpochDay = null,
                    source = SwitchWatchCandidateSource.MANUELL,
                    position = 1
                )
            )
        ),
        SwitchWatch(
            id = 3,
            sellIsin = "SE0005991445",
            sellFundName = "Fond C",
            soldAtEpochDay = 19_500,
            proceedsKr = null,
            targetLevel = null,
            sourceRecordId = null,
            closedAtEpochDay = 19_505,
            boughtIsin = "SE0001466368",
            closeReason = SwitchWatchCloseReason.KOPT,
            // Från före 0.67.0: säljet okänt, köpet kvitterat med transaktion 7.
            sellTransactionId = null,
            buyTransactionId = 7
        )
    ),
    suggestionDismissals = listOf(
        SuggestionDismissal(sellIsin = "SE0000582033", buyIsin = "SE0001466368", dismissedAtEpochDay = 19_810),
        SuggestionDismissal(sellIsin = "SE0000582033", buyIsin = "SE0005991445", kind = SuggestionKind.FEE, dismissedAtEpochDay = 19_420)
    ),
    riskProfile = RiskProfile(
        targetAllocation = mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25),
        answers = RiskProfileAnswers(
            horizon = TimeHorizon.SJU_TILL_15_AR,
            reaction = DownturnReaction.KOPER_MER,
            goal = PrimaryGoal.MAXIMAL_TILLVAXT
        ),
        targetRiskLevel = 4
    ),
    accountType = AccountType.ISK_KF,
    themeMode = ThemeMode.DARK,
    // Issue #306: den tredje vikten pekar på en fond som inte finns i filen (borttagen) — målet
    // ska ändå följa med som användaren sparade det.
    targetPortfolio = TargetPortfolio(
        listOf(
            TargetWeight(fundId = "SHB0000442", weight = 0.7),
            TargetWeight(fundId = "LU0055631609", weight = 0.15),
            TargetWeight(fundId = "SE0009999999", weight = 0.15)
        )
    )
)

/**
 * Payloaden som Firestore bär den: listorna i dokument-id-ordning och kandidaterna utan Room-radid – samma skillnader
 * som en återställning från fil redan ger. Delad av
 * Firestore-rundturen ([BackupDocumentsTest]) och flytten från Room (`RoomMigrationRoundTripTest`).
 */
internal fun BackupPayload.asStoredInFirestore() = copy(
    funds = funds.sortedBy(FundCodec::idOf),
    transactions = transactions.sortedBy { it.id.toString() },
    switchWatches = switchWatches.sortedBy { it.id.toString() }.map { watch -> watch.copy(candidates = watch.candidates.map { it.copy(id = 0) }) },
    suggestionRecords = suggestionRecords.sortedBy { it.id.toString() }.map { record -> record.copy(candidates = record.candidates.map { it.copy(id = 0) }) },
    suggestionDismissals = suggestionDismissals.sortedBy(SuggestionDismissalCodec::idOf)
)
