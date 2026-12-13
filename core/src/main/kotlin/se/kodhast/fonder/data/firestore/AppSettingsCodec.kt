package se.kodhast.fonder.data.firestore

import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.ValueCodec
import se.kodhast.db.schema.asDoc
import se.kodhast.db.schema.bool
import se.kodhast.db.schema.docs
import se.kodhast.db.schema.double
import se.kodhast.db.schema.doubleOrNull
import se.kodhast.db.schema.encodeWire
import se.kodhast.db.schema.intOrNull
import se.kodhast.db.schema.longOrNull
import se.kodhast.db.schema.nested
import se.kodhast.db.schema.string
import se.kodhast.db.schema.stringList
import se.kodhast.db.schema.stringOrNull
import se.kodhast.db.schema.unknownWire
import se.kodhast.db.schema.wireOrNull
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.DownturnReaction
import se.kodhast.fonder.domain.model.PrimaryGoal
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.RiskProfileAnswers
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.domain.model.TimeHorizon

/** Fältnamnen i `settings/app` – ett ställe för codecen och appens skrivning av ett enskilt val (merge). */
object AppSettingsFields {
    const val RISK_PROFILE = "riskProfile"
    const val ACCOUNT_TYPE = "accountType"
    const val THEME_MODE = "themeMode"
    const val CHOSEN_BENCHMARK_ISIN = "chosenBenchmarkIsin"
    const val SWITCH_WATCH_TTL_DAYS = "switchWatchTtlDays"
    const val TARGET_PORTFOLIO = "targetPortfolio"
    const val NOTIFICATIONS_ENABLED = "notificationsEnabled"
    const val FUND_SEARCH_CHOICE = "fundSearchChoice"
    const val TRADING_PLATFORM = "tradingPlatform"
    const val SWITCH_PLAN_ENABLED = "switchPlanEnabled"
    const val REBALANCE_DISMISSED_AT_EPOCH_DAY = "rebalanceDismissedAtEpochDay"
    const val KEPT_OUTSIDE_TARGET_FUND_IDS = "keptOutsideTargetFundIds"

    /** Alla fält codecen skriver – en återställning ersätter dem alla. */
    val ALL = setOf(
        RISK_PROFILE, ACCOUNT_TYPE, THEME_MODE, CHOSEN_BENCHMARK_ISIN, SWITCH_WATCH_TTL_DAYS, TARGET_PORTFOLIO,
        NOTIFICATIONS_ENABLED, FUND_SEARCH_CHOICE, TRADING_PLATFORM, SWITCH_PLAN_ENABLED, REBALANCE_DISMISSED_AT_EPOCH_DAY,
        KEPT_OUTSIDE_TARGET_FUND_IDS
    )
}

/** `settings/app` (ADR-002): [AppSettings], fält för fält som i `BackupPayload`. */
object AppSettingsCodec : KeyedCodec<AppSettings>() {
    override fun idOf(value: AppSettings): String = AppSettings.ID

    override fun encodeValue(value: AppSettings): Doc = mapOf(
        AppSettingsFields.RISK_PROFILE to RiskProfileCodec.encode(value.riskProfile),
        AppSettingsFields.ACCOUNT_TYPE to value.accountType.encodeWire(value.unknownAccountType),
        AppSettingsFields.THEME_MODE to value.themeMode.encodeWire(value.unknownThemeMode),
        AppSettingsFields.CHOSEN_BENCHMARK_ISIN to value.chosenBenchmarkIsin,
        AppSettingsFields.SWITCH_WATCH_TTL_DAYS to value.switchWatchTtlDays,
        AppSettingsFields.TARGET_PORTFOLIO to TargetPortfolioCodec.encode(value.targetPortfolio),
        AppSettingsFields.NOTIFICATIONS_ENABLED to value.notificationsEnabled,
        AppSettingsFields.FUND_SEARCH_CHOICE to value.fundSearchChoice,
        AppSettingsFields.TRADING_PLATFORM to value.tradingPlatform,
        AppSettingsFields.SWITCH_PLAN_ENABLED to value.switchPlanEnabled,
        AppSettingsFields.REBALANCE_DISMISSED_AT_EPOCH_DAY to value.rebalanceDismissedAtEpochDay,
        AppSettingsFields.KEPT_OUTSIDE_TARGET_FUND_IDS to value.keptOutsideTargetFundIds
    )

    override fun decodeValue(id: String, doc: Doc): AppSettings = AppSettings(
        riskProfile = doc.nested(AppSettingsFields.RISK_PROFILE, RiskProfileCodec),
        accountType = doc.wireOrNull<AccountType>(AppSettingsFields.ACCOUNT_TYPE),
        themeMode = doc.wireOrNull<ThemeMode>(AppSettingsFields.THEME_MODE),
        chosenBenchmarkIsin = doc.stringOrNull(AppSettingsFields.CHOSEN_BENCHMARK_ISIN),
        switchWatchTtlDays = doc.longOrNull(AppSettingsFields.SWITCH_WATCH_TTL_DAYS),
        targetPortfolio = doc.nested(AppSettingsFields.TARGET_PORTFOLIO, TargetPortfolioCodec),
        notificationsEnabled = doc.bool(AppSettingsFields.NOTIFICATIONS_ENABLED),
        fundSearchChoice = doc.stringOrNull(AppSettingsFields.FUND_SEARCH_CHOICE),
        tradingPlatform = doc.stringOrNull(AppSettingsFields.TRADING_PLATFORM),
        switchPlanEnabled = doc.bool(AppSettingsFields.SWITCH_PLAN_ENABLED),
        rebalanceDismissedAtEpochDay = doc.longOrNull(AppSettingsFields.REBALANCE_DISMISSED_AT_EPOCH_DAY),
        keptOutsideTargetFundIds = doc.stringList(AppSettingsFields.KEPT_OUTSIDE_TARGET_FUND_IDS),
        unknownAccountType = doc.unknownWire<AccountType>(AppSettingsFields.ACCOUNT_TYPE),
        unknownThemeMode = doc.unknownWire<ThemeMode>(AppSettingsFields.THEME_MODE)
    )
}

/**
 * Riskprofilen (SET-3) i `settings/app`: målfördelningen med risknivån som text (`"1"`–`"7"`, ADR-002 punkt 3), svaren
 * och legacy-fältet `targetRiskLevel`. Saknas eller är något annat än ett objekt: ingen profil. Svar där något av de
 * tre värdena saknas eller är okänt läses som inga svar – rules släpper bara in de kända namnen.
 */
object RiskProfileCodec : ValueCodec<RiskProfile?> {
    /** Risknivåerna (SRI 1–7) – nycklarna i målfördelningen, som rules `isAllocation`. */
    val LEVELS = 1..7

    override fun encode(value: RiskProfile?): Any? = value?.let { profile ->
        mapOf(
            "targetAllocation" to profile.targetAllocation.mapKeys { (level, _) -> level.toString() },
            "answers" to profile.answers?.let(::encodeAnswers),
            "targetRiskLevel" to profile.targetRiskLevel?.toLong()
        )
    }

    override fun decode(raw: Any?): RiskProfile? = (raw as? Map<*, *>)?.let(::asDoc)?.let { doc ->
        val allocation = asDoc(doc["targetAllocation"])
        RiskProfile(
            targetAllocation = LEVELS.mapNotNull { level -> allocation.doubleOrNull(level.toString())?.let { level to it } }.toMap(),
            answers = (doc["answers"] as? Map<*, *>)?.let { decodeAnswers(asDoc(it)) },
            targetRiskLevel = doc.intOrNull("targetRiskLevel")
        )
    }

    private fun encodeAnswers(answers: RiskProfileAnswers): Doc = mapOf(
        "horizon" to answers.horizon.encodeWire(),
        "reaction" to answers.reaction.encodeWire(),
        "goal" to answers.goal.encodeWire()
    )

    private fun decodeAnswers(doc: Doc): RiskProfileAnswers? {
        val horizon = doc.wireOrNull<TimeHorizon>("horizon")
        val reaction = doc.wireOrNull<DownturnReaction>("reaction")
        val goal = doc.wireOrNull<PrimaryGoal>("goal")
        return if (horizon != null && reaction != null && goal != null) RiskProfileAnswers(horizon, reaction, goal) else null
    }
}

/** Målportföljen (SET-12) i `settings/app`: vikterna per `fundId` i sparad ordning. Saknas eller annat än ett objekt: inget mål. */
object TargetPortfolioCodec : ValueCodec<TargetPortfolio?> {
    override fun encode(value: TargetPortfolio?): Any? = value?.let { portfolio ->
        mapOf("weights" to portfolio.weights.map { mapOf("fundId" to it.fundId, "weight" to it.weight) })
    }

    override fun decode(raw: Any?): TargetPortfolio? = (raw as? Map<*, *>)?.let(::asDoc)?.let { doc ->
        TargetPortfolio(doc.docs("weights").map { TargetWeight(fundId = it.string("fundId"), weight = it.double("weight")) })
    }
}
