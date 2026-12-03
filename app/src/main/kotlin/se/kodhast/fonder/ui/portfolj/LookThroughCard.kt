package se.kodhast.fonder.ui.portfolj

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import java.util.Locale
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.Breakdown
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.Exposure
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.MissingFund
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.Status
import se.kodhast.fonder.ui.components.ExpandableInfoRow
import se.kodhast.fonder.ui.components.PeriodRow
import se.kodhast.fonder.ui.components.ValueAsOfRow
import se.kodhast.fonder.ui.theme.Copper
import se.kodhast.ui.components.AppDivider
import se.kodhast.ui.components.ChoiceChips
import se.kodhast.ui.components.NoticeBanner
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.SectionCard
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing
import se.kodhast.ui.theme.Tone

/** Genomlysningens tre lägen på kortet. Valet är skärmens, det sparas inte (bara över en rotation, UI-9). */
internal enum class LookThroughMode(val label: Int) {
    HOLDINGS(R.string.portfolj_lookthrough_mode_holdings),
    COUNTRIES(R.string.portfolj_lookthrough_mode_countries),
    SECTORS(R.string.portfolj_lookthrough_mode_sectors)
}

private val swedish = Locale.forLanguageTag("sv-SE")

/**
 * "Vad fonderna äger" (POR-13, POR-14, issue #307, mockupen godkänd 2026-12-03): portföljens största bolag,
 * länder och branscher räknat genom fonderna, och hur mycket fonderna äger samma bolag. Under exponeringskortet
 * på Innehav. Byggt av [SectionCard], [ChoiceChips], exponeringskartans [ShareRow], [PeriodRow],
 * [ValueAsOfRow] och [ExpandableInfoRow] – ingen ny komponent. Inget att trycka på utom valet och förklaringen.
 *
 * Bolagen visas med en decimal, länder, branscher och överlapp i hela procent; staplarna skalas mot listans
 * största post och läses inte upp. En fond utan uppgift i valt läge står i en lugn notis överst, och kortet säger
 * med text när uppgifterna inte hämtats än eller saknas för alla fonder; en fond som bara väntar på sin första
 * hämtning står på en egen rad, inte i notisen. Utan innehav med värde visas inget kort.
 */
@Composable
internal fun LookThroughCard(status: Status, stale: Boolean, modifier: Modifier = Modifier) {
    if (status == Status.NoHoldings) return
    SectionCard(title = stringResource(R.string.portfolj_lookthrough_title), modifier = modifier.fillMaxWidth()) {
        when (status) {
            Status.NotFetched -> MutedText(stringResource(R.string.portfolj_lookthrough_not_fetched))
            Status.Unavailable -> MutedText(stringResource(R.string.portfolj_lookthrough_unavailable))
            is Status.Available -> LookThroughContent(status, stale)
            Status.NoHoldings -> Unit
        }
    }
}

@Composable
private fun ColumnScope.LookThroughContent(status: Status.Available, stale: Boolean) {
    val result = status.result
    var mode by rememberSaveable { mutableStateOf(LookThroughMode.HOLDINGS) }
    ChoiceChips(
        options = LookThroughMode.entries,
        selected = mode,
        onSelect = { selected -> selected?.let { mode = it } },
        label = { stringResource(it.label) }
    )
    val breakdown = when (mode) {
        LookThroughMode.HOLDINGS -> result.holdings
        LookThroughMode.COUNTRIES -> result.countries
        LookThroughMode.SECTORS -> result.sectors
    }
    MissingNotice(status.missingFunds(breakdown))
    PendingLine(status.pending)
    when (mode) {
        LookThroughMode.HOLDINGS -> HoldingsSection(result)
        LookThroughMode.COUNTRIES -> WholeBreakdown(breakdown, stringResource(R.string.portfolj_lookthrough_other_countries), ::countryName)
        LookThroughMode.SECTORS -> WholeBreakdown(breakdown, stringResource(R.string.portfolj_lookthrough_other_sectors)) { it.name }
    }
    ValueAsOfRow(
        navEpochDay = result.oldestPortfolioDate?.toEpochDay(),
        format = if (stale) R.string.format_portfolj_lookthrough_as_of_stale else R.string.format_portfolj_lookthrough_as_of,
        modifier = Modifier.padding(top = Spacing.s)
    )
    AppDivider(Modifier.padding(vertical = Spacing.xs))
    HowItIsCounted(result)
}

/** Bolagen med en decimal och, när fonderna äger samma bolag, raden per fondpar (POR-14). */
@Composable
private fun ColumnScope.HoldingsSection(result: PortfolioLookThroughCalc.Result) {
    val top = result.holdings.top
    if (top.isNotEmpty()) {
        MutedText(stringResource(R.string.portfolj_lookthrough_holdings_intro))
        val largest = top.first().fraction
        top.forEach { ShareRow(label = it.name, fraction = it.fraction, barFraction = it.fraction / largest) }
    }
    val overlaps = result.shownOverlaps
    if (overlaps.isEmpty()) return
    AppDivider(Modifier.padding(top = Spacing.s))
    DimensionTitle(stringResource(R.string.portfolj_lookthrough_overlap_title))
    overlaps.forEach { overlap ->
        PeriodRow(
            label = stringResource(R.string.format_portfolj_lookthrough_and, overlap.nameA, overlap.nameB),
            amount = null,
            fraction = null,
            valueText = stringResource(R.string.format_portfolj_lookthrough_at_least, MoneyFormat.percentWhole(overlap.fraction))
        )
    }
}

/** Länder eller branscher: de fem största och "Övriga", i hela procent (hela bilden, inte bara de största). */
@Composable
private fun ColumnScope.WholeBreakdown(breakdown: Breakdown, otherLabel: String, nameOf: (Exposure) -> String) {
    val top = breakdown.top
    if (top.isEmpty()) return
    val other = breakdown.otherFraction
    val largest = maxOf(top.first().fraction, other)
    top.forEach { ShareRow(label = nameOf(it), fraction = it.fraction, value = MoneyFormat.percentWhole(it.fraction), barFraction = it.fraction / largest) }
    if (other > 0.0) ShareRow(label = otherLabel, fraction = other, value = MoneyFormat.percentWhole(other), barFraction = other / largest)
}

/** "Uppgift saknas för X (18 % av portföljen). Den räknas inte med." – lugn notis utan knapp. Fonder som väntar står inte här. */
@Composable
private fun MissingNotice(missing: List<MissingFund>) {
    if (missing.isEmpty()) return
    val names = missing.map { it.name }
    val joined = joinedNames(names)
    val share = MoneyFormat.percentWhole(missing.sumOf { it.portfolioFraction })
    NoticeBanner(
        text = stringResource(
            if (names.size == 1) R.string.format_portfolj_lookthrough_missing_one else R.string.format_portfolj_lookthrough_missing_many,
            joined,
            share
        ),
        icon = UiR.drawable.ic_info,
        onClick = null,
        tone = Tone.Copper
    )
}

/** "Uppgifter för X är inte hämtade än." – fonder som väntar på sin första hämtning räknas inte, men saknar inget. */
@Composable
private fun PendingLine(pending: List<MissingFund>) {
    if (pending.isEmpty()) return
    MutedText(stringResource(R.string.format_portfolj_lookthrough_pending, joinedNames(pending.map { it.name })))
}

/** "A", "A och B", "A, B och C". */
@Composable
private fun joinedNames(names: List<String>): String = if (names.size == 1) {
    names.single()
} else {
    stringResource(R.string.format_portfolj_lookthrough_and, names.dropLast(1).joinToString(", "), names.last())
}

/** Hopfälld förklaring: viktningen, hur stor del av varje fond bolagen täcker och hur bolag kopplas ihop. */
@Composable
private fun HowItIsCounted(result: PortfolioLookThroughCalc.Result) {
    val coverage = result.coverage.map { stringResource(R.string.format_portfolj_lookthrough_coverage_item, it.name, MoneyFormat.percentWhole(it.holdingsFraction)) }
    val paragraphs = listOfNotNull(
        stringResource(R.string.portfolj_lookthrough_how_weighting),
        coverage.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.format_portfolj_lookthrough_how_coverage, it.joinToString(", ")) },
        stringResource(R.string.portfolj_lookthrough_how_matching)
    )
    ExpandableInfoRow(explanation = paragraphs.joinToString("\n\n")) {
        Text(stringResource(R.string.portfolj_lookthrough_how), style = AppTheme.typography.itemSubtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MutedText(text: String) {
    Text(text, style = AppTheme.typography.itemSubtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * Landets svenska namn ur landskoden (ISO 3166-1 alfa-2, nyckeln datalagret ger) – källans namn kan vara
 * på engelska i ETF-svaret. Okänd kod eller ingen kod: källans namn.
 */
private fun countryName(exposure: Exposure): String {
    val key = exposure.key
    if (key.length != 2 || !key.all { it in 'A'..'Z' }) return exposure.name
    val display = Locale.Builder().setRegion(key).build().getDisplayCountry(swedish)
    return display.takeIf { it.isNotBlank() && it != key } ?: exposure.name
}
