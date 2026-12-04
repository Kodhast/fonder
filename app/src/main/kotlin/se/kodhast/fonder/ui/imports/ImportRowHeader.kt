package se.kodhast.fonder.ui.imports

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.ui.theme.MonoAmountStyle
import se.kodhast.ui.components.CheckRow
import se.kodhast.ui.components.SelectField
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing

/** Under denna träffsäkerhet visas "osäker matchning" under fondvalet (IMP-serien). */
private const val UNCERTAIN_MATCH_CONFIDENCE = 0.75

/**
 * Början av en importrad, gemensam för innehavs- och orderimporten: android-ui:s kryssrad med fondnamn,
 * radens detaljtext, fondvalet ur katalogen och varningarna för osäker matchning, misslyckad
 * kurshämtning och en rad som redan finns bland transaktionerna (IMP-11). Resten av kortet (datum, andelar, tillfällen) är importens eget.
 */
@Composable
internal fun ColumnScope.ImportRowHeader(
    included: Boolean,
    onIncludedChange: (Boolean) -> Unit,
    fundName: String,
    supportingText: String,
    detail: String,
    catalogFunds: List<Fund>,
    matchedFund: Fund?,
    matchConfidence: Double?,
    priceFetchFailed: Boolean,
    onFundOverride: (Fund?) -> Unit,
    alreadyExists: Boolean = false
) {
    // Kryss betyder "ta med", inte "klar": ingen överstruken eller tonad rad (bibliotekets done/tinted).
    CheckRow(
        title = fundName,
        checked = included,
        onCheckedChange = onIncludedChange,
        subtitle = supportingText,
        done = false,
        tinted = false
    )
    Text(
        detail,
        style = MonoAmountStyle.merge(AppTheme.typography.body),
        modifier = Modifier.padding(top = Spacing.s)
    )

    SelectField(
        label = stringResource(R.string.import_match_label),
        options = catalogFunds,
        selected = matchedFund,
        optionLabel = { it.name },
        onSelect = onFundOverride,
        placeholder = stringResource(R.string.import_match_none),
        modifier = Modifier.padding(top = Spacing.s)
    )
    if (matchConfidence != null && matchConfidence < UNCERTAIN_MATCH_CONFIDENCE) {
        ImportRowWarning(stringResource(R.string.import_match_uncertain))
    }
    if (priceFetchFailed) {
        ImportRowWarning(stringResource(R.string.import_price_fetch_failed))
    }
    if (alreadyExists) {
        ImportRowWarning(stringResource(R.string.import_already_exists))
    }
}

@Composable
private fun ImportRowWarning(text: String) {
    Text(
        text,
        style = AppTheme.typography.itemSubtitle,
        color = MaterialTheme.colorScheme.error
    )
}
