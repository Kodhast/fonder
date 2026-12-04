package se.kodhast.fonder.ui.imports

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.ImportSkippedRows
import se.kodhast.fonder.domain.model.ImportedOrderTransaction
import se.kodhast.fonder.domain.usecase.SwitchOption
import se.kodhast.fonder.ui.components.ImportCompleteDialog
import se.kodhast.fonder.ui.transaktioner.SwitchDecisionField
import se.kodhast.fonder.ui.transaktioner.labelRes
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.AppCard
import se.kodhast.ui.components.AppTextField
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.DateField
import se.kodhast.ui.components.LoadingDialog
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing

/**
 * Filtyperna filväljaren erbjuder: avräkningsnotor (PDF) och Avanzas transaktionsexport (xlsx, eller
 * CSV — som enheter rapporterar under flera mime-typer). `application/vnd.ms-excel` finns för CSV-filer
 * som märks så; en gammal binär `.xls` stöds inte och räknas som otolkbar (IMP-7). `octet-stream` för
 * filer utan känd typ — tolken väljs ändå på innehållet.
 */
private val IMPORT_ORDERS_MIME_TYPES = arrayOf(
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.ms-excel",
    "application/octet-stream",
    "text/csv",
    "text/comma-separated-values",
    "text/plain"
)

/** Importera exakta transaktioner från Handelsbankens avräkningsnotor (PDF) och Avanzas transaktionsexport (IMP-6, IMP-10). */
@Composable
fun ImportOrdersScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ImportOrdersViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        viewModel.onEvent(ImportOrdersEvent.FilesSelected(uris))
    }

    if (state.imported) {
        ImportCompleteDialog(
            importedCount = state.rows.count { it.readyToImport },
            onDismiss = onBack,
            notice = state.linkFailedCount.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.format_import_orders_link_failed, it, it) }
        )
        return
    }

    ImportOrdersContent(
        state = state,
        onPick = { filePicker.launch(IMPORT_ORDERS_MIME_TYPES) },
        onBack = onBack,
        onFundOverride = { transaction, fund -> viewModel.onEvent(ImportOrdersEvent.FundOverride(transaction, fund)) },
        onIncludedChange = { transaction, included -> viewModel.onEvent(ImportOrdersEvent.IncludedChange(transaction, included)) },
        onDateChange = { transaction, date -> viewModel.onEvent(ImportOrdersEvent.DateChange(transaction, date)) },
        onSharesTextChange = { transaction, text -> viewModel.onEvent(ImportOrdersEvent.SharesTextChange(transaction, text)) },
        onPriceTextChange = { transaction, text -> viewModel.onEvent(ImportOrdersEvent.PriceTextChange(transaction, text)) },
        onSwitchSelect = { transaction, option -> viewModel.onEvent(ImportOrdersEvent.SwitchSelected(transaction, option)) },
        onImport = { viewModel.onEvent(ImportOrdersEvent.Import) },
        modifier = modifier
    )

    // Läsning/tolkning av flera filer kan ta en stund — spärrande dialog precis som
    // Excel-importen (IMP-4), ingen tom eller ointeraktiv vy under tiden.
    if (state.loading) {
        LoadingDialog(
            title = stringResource(R.string.import_orders_loading_title),
            message = stringResource(R.string.import_orders_loading_body)
        )
    }
}

/**
 * Orderimporten (IMP-6) — tillståndsdriven och testbar, utan ViewModel: filväljaren innan filer valts, läsfelet
 * ("Försök igen" väljer nya filer, NFR-6) och granskningen av de tolkade filerna. Raderna står sälj före
 * köp, var och en med bytesväljaren (BYT-2); en rad som redan finns är bortvald och märkt (IMP-11).
 */
@Composable
fun ImportOrdersContent(
    state: ImportOrdersUiState,
    onFundOverride: (ImportedOrderTransaction, Fund?) -> Unit,
    onIncludedChange: (ImportedOrderTransaction, Boolean) -> Unit,
    onDateChange: (ImportedOrderTransaction, java.time.LocalDate) -> Unit,
    onSharesTextChange: (ImportedOrderTransaction, String) -> Unit,
    onPriceTextChange: (ImportedOrderTransaction, String) -> Unit,
    onSwitchSelect: (ImportedOrderTransaction, SwitchOption) -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
    onPick: () -> Unit = {},
    onBack: () -> Unit = {}
) {
    val header = state.unparsedFileNames.isNotEmpty() || state.skippedRows.isNotEmpty() || state.hasSwitchQuestions
    ImportFrame(
        title = stringResource(R.string.import_orders_title),
        state = importListState(state.filesSelected, state.loading, state.error, state.rows),
        pick = ImportPick(
            icon = UiR.drawable.ic_upload,
            title = stringResource(R.string.import_orders_pick_files_title),
            message = stringResource(R.string.import_orders_pick_files_body),
            button = stringResource(R.string.import_orders_pick_files_button)
        ),
        onPick = onPick,
        onBack = onBack,
        group = stringResource(R.string.import_orders_rows_group),
        commit = stringResource(R.string.import_orders_commit_button, state.rows.count { it.readyToImport }),
        canCommit = state.canImport,
        onCommit = onImport,
        key = { "${it.transaction.isin}-${it.transaction.epochDay}-${it.transaction.shares}-${it.transaction.sourceFileName}-${it.transaction.sourceFileIndex}-${it.transaction.sourceRow}" },
        modifier = modifier,
        header = if (header) ({ ImportOrdersIntro(state, onPick) }) else null
    ) { rowState ->
        ImportOrderRowCard(
            rowState = rowState,
            catalogFunds = state.catalogFunds,
            onFundOverride = { fund -> onFundOverride(rowState.transaction, fund) },
            onIncludedChange = { included -> onIncludedChange(rowState.transaction, included) },
            onDateChange = { date -> onDateChange(rowState.transaction, date) },
            onSharesTextChange = { text -> onSharesTextChange(rowState.transaction, text) },
            onPriceTextChange = { text -> onPriceTextChange(rowState.transaction, text) },
            onSwitchSelect = { option -> onSwitchSelect(rowState.transaction, option) },
            switchSaleRowSkipped = state.switchSaleRowSkipped(rowState)
        )
    }
}

/**
 * Överst i granskningen: filer som inte gick att tolka, rader som hoppades över (IMP-7) och hur bytesfrågorna läses.
 * Blev ingenting importerbart erbjuds "Välj andra filer" ([onPick]), som läsfelets "Försök igen".
 */
@Composable
private fun ImportOrdersIntro(state: ImportOrdersUiState, onPick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        if (state.unparsedFileNames.isNotEmpty()) {
            Text(
                stringResource(
                    R.string.format_import_orders_unparsed,
                    state.unparsedFileNames.size,
                    state.unparsedFileNames.joinToString(", ")
                ),
                style = AppTheme.typography.itemSubtitle,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (state.noOrdersOnlySkipped) {
            Text(
                stringResource(R.string.import_orders_no_orders),
                style = AppTheme.typography.itemSubtitle,
                color = MaterialTheme.colorScheme.error
            )
        }
        state.skippedRows.forEach { skipped ->
            Text(
                skippedRowsText(skipped),
                style = AppTheme.typography.itemSubtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (state.noOrdersOnlySkipped) {
            AppButton(stringResource(R.string.import_orders_pick_other_files), onPick, variant = ButtonVariant.Secondary)
        }
        if (state.hasSwitchQuestions) {
            Text(
                stringResource(R.string.import_orders_switch_intro),
                style = AppTheme.typography.itemSubtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** "Hoppades över i fil.xlsx: Insättning (2), Köp i annan valuta (1), 1 köp eller sälj som inte gick att läsa". */
@Composable
private fun skippedRowsText(skipped: ImportSkippedRows): String {
    val types = skipped.countsByType.map { (type, count) -> stringResource(R.string.format_import_orders_skipped_type, type, count) } +
        skipped.otherCurrencyByType.map { (type, count) -> stringResource(R.string.format_import_orders_skipped_other_currency, type, count) }
    val unreadable = skipped.unreadable.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.format_import_orders_skipped_unreadable, it, it) }
    return stringResource(R.string.format_import_orders_skipped, skipped.fileName, (types + listOfNotNull(unreadable)).joinToString(", "))
}

@Composable
private fun ImportOrderRowCard(
    rowState: ImportOrderRowUiState,
    catalogFunds: List<Fund>,
    onFundOverride: (Fund?) -> Unit,
    onIncludedChange: (Boolean) -> Unit,
    onDateChange: (java.time.LocalDate) -> Unit,
    onSharesTextChange: (String) -> Unit,
    onPriceTextChange: (String) -> Unit,
    onSwitchSelect: (SwitchOption) -> Unit,
    switchSaleRowSkipped: Boolean
) {
    val tx = rowState.transaction
    AppCard(modifier = Modifier.fillMaxWidth()) {
        ImportRowHeader(
            included = rowState.included,
            onIncludedChange = onIncludedChange,
            fundName = tx.fundName,
            supportingText = stringResource(R.string.format_import_order_isin, tx.isin, tx.sourceFileName),
            detail = stringResource(tx.type.labelRes()),
            catalogFunds = catalogFunds,
            matchedFund = rowState.matchedFund,
            matchConfidence = rowState.matchConfidence,
            priceFetchFailed = rowState.priceFetchFailed,
            onFundOverride = onFundOverride,
            alreadyExists = rowState.alreadyExists
        )

        DateField(
            label = stringResource(R.string.import_date_label),
            date = rowState.date.toKotlinLocalDate(),
            onDateChange = { onDateChange(it.toJavaLocalDate()) },
            modifier = Modifier.padding(top = Spacing.s)
        )
        AppTextField(
            value = rowState.sharesText,
            onValueChange = onSharesTextChange,
            label = stringResource(R.string.import_order_shares_label),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().padding(top = Spacing.s)
        )
        AppTextField(
            value = rowState.priceText,
            onValueChange = onPriceTextChange,
            label = stringResource(R.string.import_order_price_label),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().padding(top = Spacing.s)
        )
        // Bytesväljaren (BYT-2) — samma fält och texter som i transaktionsformuläret.
        rowState.switchField?.let { field ->
            SwitchDecisionField(
                field = field,
                fundName = rowState.matchedFund?.name ?: tx.fundName,
                onSelect = onSwitchSelect,
                modifier = Modifier.padding(top = Spacing.s)
            )
        }
        if (switchSaleRowSkipped) {
            Text(
                stringResource(R.string.import_orders_switch_sale_row_skipped),
                style = AppTheme.typography.itemSubtitle,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}
