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

/** `settings/app` (ADR-002): [AppSettings], fält för fält som i `BackupPayload`. */
object AppSettingsCodec : KeyedCodec<AppSettings>() {
    override fun idOf(value: AppSettings): String = AppSettings.ID

    override fun encodeValue(value: AppSettings): Doc = mapOf(
        "riskProfile" to RiskProfileCodec.encode(value.riskProfile),
        "accountType" to value.accountType.encodeWire(value.unknownAccountType),
        "themeMode" to value.themeMode.encodeWire(value.unknownThemeMode),
        "chosenBenchmarkIsin" to value.chosenBenchmarkIsin,
        "switchWatchTtlDays" to value.switchWatchTtlDays,
        "targetPortfolio" to TargetPortfolioCodec.encode(value.targetPortfolio),
        "notificationsEnabled" to value.notificationsEnabled,
        "fundSearchChoice" to value.fundSearchChoice,
        "tradingPlatform" to value.tradingPlatform
    )

    override fun decodeValue(id: String, doc: Doc): AppSettings = AppSettings(
        riskProfile = doc.nested("riskProfile", RiskProfileCodec),
        accountType = doc.wireOrNull<AccountType>("accountType"),
        themeMode = doc.wireOrNull<ThemeMode>("themeMode"),
        chosenBenchmarkIsin = doc.stringOrNull("chosenBenchmarkIsin"),
        switchWatchTtlDays = doc.longOrNull("switchWatchTtlDays"),
        targetPortfolio = doc.nested("targetPortfolio", TargetPortfolioCodec),
        notificationsEnabled = doc.bool("notificationsEnabled"),
        fundSearchChoice = doc.stringOrNull("fundSearchChoice"),
        tradingPlatform = doc.stringOrNull("tradingPlatform"),
        unknownAccountType = doc.unknownWire<AccountType>("accountType"),
        unknownThemeMode = doc.unknownWire<ThemeMode>("themeMode")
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
