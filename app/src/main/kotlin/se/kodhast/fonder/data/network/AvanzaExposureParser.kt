package se.kodhast.fonder.data.network

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import se.kodhast.fonder.domain.model.ExposureKind
import se.kodhast.fonder.domain.model.FundExposure

/**
 * Fondens innehav, länder och branscher ur Avanzas öppna svar (issue #307), normaliserade till
 * [FundExposure] med vikten som **andel 0–1**.
 *
 * Formen verifierad live 2026-12-02 (utan inloggning) – och enheterna skiljer sig **mellan och inom**
 * svaren:
 *
 * | Svar | Fält | Post | Vikt |
 * |---|---|---|---|
 * | `fund-guide/guide/{id}` | `holdingChartData` | `name`, `y`, `isin`, `orderbookId`, `countryCode` | `y` i **procent** (6.52) |
 * | | `countryChartData` | `name`, `y`, `countryCode` | procent |
 * | | `sectorChartData` | `name` (svenska, "Teknik"), `y` | procent |
 * | | `portfolioDate` | `"2026-11-30"` | |
 * | `market-etf/{id}/details` | `fundExposures` | `orderbookId`, `name`, `exposure` | `exposure` som **andel** (0.0818) |
 * | | `countryExposures` | objekt `{updated, exposures: [{countryCode, countryName, weight}]}` | `weight` i **procent** (97.28) |
 * | | `sectorExposures` | objekt `{updated, exposures: [{sector: "TECH", weight}]}` | procent |
 * | | `portfolioDate` | `"2026-10-31"` | |
 *
 * Blandas enheterna blir en post hundra gånger för stor eller för liten, så varje sort har sin fasta
 * enhet här och ett parsertest per enhet. Som skyddsnät stryks en sort vars vikter efter
 * normaliseringen summerar till mer än [MAX_TOTAL_WEIGHT] – då har källan bytt enhet, och en saknad
 * uppgift är bättre än en hundrafaldigt fel.
 *
 * Varje sort tolkas **för sig** och tolerant, som [AvanzaJsonParser.parseGuide]: ett trasigt eller
 * saknat fält tar inte de andra med sig, en post utan namn eller vikt hoppas över, ett tal som sträng
 * godtas, och vikter ≤ 0 stryks. Samma nyckel två gånger i en sort slås ihop (vikterna summeras, första
 * namnet gäller). Svaret saknar ett datum per post; det tas ur sortens `updated` (ETF:ens länder och
 * branscher) eller svarets `portfolioDate`.
 *
 * Null bara när svaret inte är ett JSON-objekt – det är ett fel, och cachen ska behållas. Ett objekt
 * utan någon av sorterna ger en tom lista: fonden redovisar inga innehav (räntefond, fond-i-fond).
 */
object AvanzaExposureParser {

    private val json = Json { ignoreUnknownKeys = true }

    /** Övre gräns för en sorts summerade andelar; över den har källan bytt enhet (procent som andel). */
    internal const val MAX_TOTAL_WEIGHT = 1.5

    private const val PERCENT = 100.0

    /**
     * ETF-svarets branschkoder (`sectorExposures[].sector`) med fondsvarets svenska namn
     * (`sectorChartData[].name`) – samma elva branscher, så en fonds och en ETF:s branscher kopplas ihop
     * på koden. Paren är verifierade mot ett fondsvar och ett ETF-svar 2026-12-02, utom `REAL_ESTATE`
     * (fastigheter), som ETF-svaret då saknade – den koden är en gissning. En okänd kod behålls som
     * nyckel och namn; ett okänt svenskt namn blir sin egen nyckel.
     */
    internal val SECTOR_NAMES: Map<String, String> = linkedMapOf(
        "TECH" to "Teknik",
        "FINANCE" to "Finans",
        "HEALTH_CARE" to "Sjukvård",
        "CONSUMER_CYCLIC" to "Konsument, cyklisk",
        "INDUSTRY" to "Industri",
        "COMMUNICATIONS" to "Kommunikation",
        "CONSUMER_STABLE" to "Konsument, stabil",
        "COMMODITIES" to "Råvaror",
        "REAL_ESTATE" to "Fastigheter",
        "PUBLIC" to "Allmännyttigt",
        "ENERGY" to "Energi"
    )

    private val SECTOR_CODES: Map<String, String> = SECTOR_NAMES.entries.associate { (code, name) -> name.lowercase() to code }

    /** Fondens guide (`fund-guide/guide/{orderbookId}`) för fonden [fundIsin]. */
    fun parseFundGuide(responseJson: String, fundIsin: String): List<FundExposure>? {
        val root = parseObject(responseJson) ?: return null
        val date = root.date("portfolioDate")
        return listOf(
            root.entries(fundIsin, ExposureKind.HOLDING, "holdingChartData", date) { item ->
                Raw(item.text("orderbookId") ?: item.text("isin") ?: item.text("name"), item.text("name"), item.number("y")?.div(PERCENT))
            },
            root.entries(fundIsin, ExposureKind.COUNTRY, "countryChartData", date) { item ->
                Raw(item.text("countryCode")?.uppercase() ?: item.text("name"), item.text("name"), item.number("y")?.div(PERCENT))
            },
            root.entries(fundIsin, ExposureKind.SECTOR, "sectorChartData", date) { item ->
                val name = item.text("name")
                Raw(name?.let { SECTOR_CODES[it.lowercase()] ?: it }, name, item.number("y")?.div(PERCENT))
            }
        ).flatten()
    }

    /** ETF:ens detaljvy (`market-etf/{orderbookId}/details`) för ETF:en [fundIsin]. */
    fun parseEtfDetails(responseJson: String, fundIsin: String): List<FundExposure>? {
        val root = parseObject(responseJson) ?: return null
        val date = root.date("portfolioDate")
        return listOf(
            root.entries(fundIsin, ExposureKind.HOLDING, "fundExposures", date) { item ->
                Raw(item.text("orderbookId") ?: item.text("name"), item.text("name"), item.number("exposure"))
            },
            root.entries(fundIsin, ExposureKind.COUNTRY, "countryExposures", date) { item ->
                Raw(item.text("countryCode")?.uppercase() ?: item.text("countryName"), item.text("countryName"), item.number("weight")?.div(PERCENT))
            },
            root.entries(fundIsin, ExposureKind.SECTOR, "sectorExposures", date) { item ->
                val code = item.text("sector")?.uppercase()
                Raw(code, code?.let { SECTOR_NAMES[it] ?: it }, item.number("weight")?.div(PERCENT))
            }
        ).flatten()
    }

    /** En post som den lästes, innan den prövats: null i något fält gör att posten hoppas över. */
    private class Raw(val key: String?, val name: String?, val weight: Double?)

    private fun parseObject(responseJson: String): JsonObject? = runCatching { json.parseToJsonElement(responseJson) as? JsonObject }.getOrNull()

    /**
     * Sorten [field] som poster. Fältet får vara en lista eller (ETF:ens länder och branscher) ett objekt
     * med listan i `exposures` och sortens datum i `updated`. Allt annat – och ett fel i tolkningen – ger
     * en tom lista för just den här sorten.
     */
    private fun JsonObject.entries(
        fundIsin: String,
        kind: ExposureKind,
        field: String,
        fallbackDate: Long?,
        read: (JsonObject) -> Raw
    ): List<FundExposure> = runCatching {
        val value = this[field]
        val (items, date) = when (value) {
            is JsonArray -> value to fallbackDate
            is JsonObject -> (value["exposures"] as? JsonArray ?: JsonArray(emptyList())) to (value.date("updated") ?: fallbackDate)
            else -> JsonArray(emptyList()) to fallbackDate
        }
        val merged = linkedMapOf<String, Pair<String, Double>>()
        items.forEach { element ->
            val raw = (element as? JsonObject)?.let(read) ?: return@forEach
            val key = raw.key ?: return@forEach
            val name = raw.name ?: return@forEach
            val weight = raw.weight?.takeIf { it.isFinite() && it > 0.0 } ?: return@forEach
            val previous = merged[key]
            merged[key] = (previous?.first ?: name) to ((previous?.second ?: 0.0) + weight)
        }
        if (merged.values.sumOf { it.second } > MAX_TOTAL_WEIGHT) return@runCatching emptyList()
        merged.map { (key, value) -> FundExposure(fundIsin, kind, key, value.first, value.second, date) }
    }.getOrDefault(emptyList())

    /** Fältets värde som trimmad text när det är ett tal eller en sträng, annars null. */
    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)
        ?.takeUnless { it is JsonNull }
        ?.content
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    /** Fältets värde som tal – ett tal eller en sträng med ett tal (`"6.52"`), annars null. */
    private fun JsonObject.number(key: String): Double? = text(key)?.toDoubleOrNull()

    /** Ett ISO-datum (`2026-11-30`, även med en tid efter) som epokdag, annars null. */
    private fun JsonObject.date(key: String): Long? = text(key)?.take(ISO_DATE_LENGTH)
        ?.let { runCatching { LocalDate.parse(it).toEpochDay() }.getOrNull() }

    private const val ISO_DATE_LENGTH = 10
}
