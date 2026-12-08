package se.kodhast.fonder.ui.imports

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.imports.AvanzaAvrakningsnotaParser
import se.kodhast.fonder.data.imports.AvanzaTransactionsParser
import se.kodhast.fonder.data.imports.AvrakningsnotaPdfParser
import se.kodhast.fonder.data.imports.ImportFileReader
import se.kodhast.fonder.data.imports.PdfTextExtractor
import se.kodhast.fonder.data.imports.XlsxSheetReader
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.data.repository.isPriceStale
import se.kodhast.fonder.data.repository.refreshFund
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCatalog
import se.kodhast.fonder.domain.model.ImportSkippedRows
import se.kodhast.fonder.domain.model.ImportedOrderTransaction
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc
import se.kodhast.fonder.domain.usecase.ImportDuplicates
import se.kodhast.fonder.domain.usecase.ImportFundMatcher
import se.kodhast.fonder.domain.usecase.RecordTransaction
import se.kodhast.fonder.domain.usecase.SwedishNumberFormat
import se.kodhast.fonder.domain.usecase.SwitchChoicesSource
import se.kodhast.fonder.domain.usecase.SwitchDecision
import se.kodhast.fonder.domain.usecase.SwitchImportRow
import se.kodhast.fonder.domain.usecase.SwitchOption
import se.kodhast.fonder.domain.usecase.SwitchQuestion
import se.kodhast.fonder.domain.usecase.SwitchQuestions
import se.kodhast.fonder.ui.transaktioner.SwitchFieldUi
import se.kodhast.ui.common.UiError

/** En parsad transaktion + användarens (eventuellt korrigerade) matchning/fält. */
@Immutable
data class ImportOrderRowUiState(
    val transaction: ImportedOrderTransaction,
    val matchedFund: Fund?,
    val matchConfidence: Double?,
    val date: LocalDate,
    val sharesText: String,
    val priceText: String,
    val included: Boolean = true,
    /** Sant om ett försök att uppdatera fondens kurscache under import misslyckades (issue #19) — importen fortsätter ändå, men markerad, inte tyst. */
    val priceFetchFailed: Boolean = false,
    /** Användarens svar på bytesväljaren (BYT-2) — null = förvalet gäller. Ett köp som avslutar en säljrads bevakning bär i stället [switchSaleRow]. */
    val switchChoice: SwitchOption? = null,
    /** Säljraden vars bevakning köpet avslutar ([SwitchDecision.ClosesWatchOfEntry]) — pekas ut med raden, inte med ett index som flyttar när rader väljs bort. */
    val switchSaleRow: ImportedOrderTransaction? = null,
    /** Bytesväljaren för raden; null för en rad som inte importeras eller medan väljarens indata läses. */
    val switchField: SwitchFieldUi? = null,
    /** Raden finns redan bland de sparade transaktionerna ([ImportDuplicates], IMP-11) — förvald som bortvald och märkt. */
    val alreadyExists: Boolean = false
) {
    val readyToImport: Boolean
        get() = included && matchedFund != null &&
            SwedishNumberFormat.parse(sharesText) != null && SwedishNumberFormat.parse(priceText) != null

    /** Raden importeras men bytesfrågan saknar svar — importen är då släckt (BYT-2). */
    val switchUnanswered: Boolean get() = readyToImport && switchField?.unanswered == true

    /** Med i bytesväljarens beräkning: raden ska importeras och har en fond. */
    internal val switchCandidate: Boolean get() = included && matchedFund != null
}

@Immutable
data class ImportOrdersUiState(
    val loading: Boolean = false,
    val filesSelected: Boolean = false,
    val rows: ImmutableList<ImportOrderRowUiState> = persistentListOf(),
    val catalogFunds: ImmutableList<Fund> = persistentListOf(),
    val unparsedFileNames: ImmutableList<String> = persistentListOf(),
    /** Rader i Avanzas export som inte blev transaktioner (insättningar, utdelningar …), per fil (IMP-10). */
    val skippedRows: ImmutableList<ImportSkippedRows> = persistentListOf(),
    /** Ingen av filerna gav en transaktion – [DataError.ImportNoTransactions] via [AppErrors] (NFR-6). */
    val error: UiError? = null,
    val imported: Boolean = false,
    /**
     * Säljrader vars bevakning ([SwitchDecision.LinksWatch]) inte kunde kopplas — den hann kopplas
     * eller stängas av något annat. Transaktionerna är sparade; antalet sägs i kvittot.
     */
    val linkFailedCount: Int = 0,
    /** Importen pågår — knappen ska vara släckt, se [ImportOrdersViewModel.import]. */
    val importing: Boolean = false,
    /** Bytesväljarens indata är lästa — utan dem går ingen fråga att ställa, och importen väntar. */
    val switchReady: Boolean = false
) {
    val canImport: Boolean
        get() = rows.any { it.readyToImport } && rows.none { it.switchUnanswered } &&
            rows.none { it.readyToImport && switchSaleRowSkipped(it) } && switchReady && !importing

    /**
     * Sant när [row]s svar är att avsluta bytet som en säljrad i samma import startar, men den
     * säljraden inte importeras (bortvald eller med ett fält som inte går att tolka) — importen är
     * då släckt i stället för att köpet tyst sparas som "Inget byte".
     */
    fun switchSaleRowSkipped(row: ImportOrderRowUiState): Boolean {
        val entryIndex = ((row.switchField?.option as? SwitchOption.Decide)?.decision as? SwitchDecision.ClosesWatchOfEntry)?.entryIndex
            ?: return false
        val sale = rows.filter { it.switchCandidate }.getOrNull(entryIndex) ?: return true
        return !sale.readyToImport
    }

    /** Filerna lästes men gav inga köp eller sälj, bara överhoppade rader (IMP-7) — skärmen säger det i stället för ett läsfel. */
    val noOrdersOnlySkipped: Boolean get() = filesSelected && !loading && error == null && rows.isEmpty() && skippedRows.isNotEmpty()

    /** Någon rad har en bytesfråga — skärmen förklarar då att säljen importeras före köpen. */
    val hasSwitchQuestions: Boolean get() = rows.any { it.switchField?.hidden == false }
}

/** Användarens handlingar på Importera transaktioner, till [ImportOrdersViewModel.onEvent]. */
sealed interface ImportOrdersEvent {
    /** Filerna användaren valt i filväljaren: avräkningsnotor (PDF) och Avanzas transaktionsexport (xlsx eller CSV). */
    data class FilesSelected(val uris: List<Uri>) : ImportOrdersEvent

    /** Användaren väljer fond för raden själv. */
    data class FundOverride(val transaction: ImportedOrderTransaction, val fund: Fund?) : ImportOrdersEvent

    /** Raden tas med i importen eller inte. */
    data class IncludedChange(val transaction: ImportedOrderTransaction, val included: Boolean) : ImportOrdersEvent

    /** Radens datum. */
    data class DateChange(val transaction: ImportedOrderTransaction, val date: LocalDate) : ImportOrdersEvent

    /** Radens andelar. */
    data class SharesTextChange(val transaction: ImportedOrderTransaction, val text: String) : ImportOrdersEvent

    /** Radens kurs. */
    data class PriceTextChange(val transaction: ImportedOrderTransaction, val text: String) : ImportOrdersEvent

    /** Svaret på radens bytesfråga. */
    data class SwitchSelected(val transaction: ImportedOrderTransaction, val option: SwitchOption) : ImportOrdersEvent

    /** Skriver de importklara raderna. */
    data object Import : ImportOrdersEvent
}

/** En PDF börjar med `%PDF`. */
private val PDF_MAGIC = "%PDF".toByteArray(Charsets.US_ASCII)

/**
 * Importerar exakta fondtransaktioner från Handelsbankens och Avanzas PDF-avräkningsnotor (order-
 * bekräftelser, IMP-12) och Avanzas transaktionsexport (IMP-10), en eller flera filer samtidigt (issue
 * #8-uppföljning). Filtypen avgörs av innehållet, se [parseFile]. Till skillnad från
 * [ImportHoldingsViewModel] (en aggregerad innehavssnapshot med uppskattat inköpsdatum) är
 * datum/kurs/antal här redan exakta — bara fondmatchningen kan behöva bekräftas/rättas.
 *
 * Varje rad har **bytesväljaren** (BYT-2, issue #144) med samma regler som formuläret
 * ([SwitchQuestions.forImport]). Raderna visas och skrivs **sälj före köp**, så ett köp kan avsluta
 * den bevakning en säljrad i samma import startar ([SwitchDecision.ClosesWatchOfEntry]).
 */
@HiltViewModel
class ImportOrdersViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val fundPriceRepository: FundPriceRepository,
    private val pdfTextExtractor: PdfTextExtractor,
    private val recordTransaction: RecordTransaction,
    switchChoicesSource: SwitchChoicesSource,
    private val fileReader: ImportFileReader
) : ViewModel() {

    private val _uiState = MutableStateFlow(ImportOrdersUiState())
    val uiState: StateFlow<ImportOrdersUiState> = _uiState.asStateFlow()

    private var switchInputs: SwitchChoicesSource.Inputs? = null

    /** De sparade transaktionerna när filerna lästes — dubblettkontrollens jämförelse (IMP-11). */
    private var existingTransactions: List<Transaction> = emptyList()

    init {
        switchChoicesSource.observe().onEach { inputs ->
            switchInputs = inputs
            _uiState.update { it.withSwitchFields() }
        }.launchIn(viewModelScope)
    }

    /** Pågående import — se [import]. */
    private var importJob: Job? = null

    fun onEvent(event: ImportOrdersEvent) {
        when (event) {
            is ImportOrdersEvent.FilesSelected -> onFilesSelected(event.uris)
            is ImportOrdersEvent.FundOverride -> onFundOverride(event.transaction, event.fund)
            is ImportOrdersEvent.IncludedChange -> onIncludedChange(event.transaction, event.included)
            is ImportOrdersEvent.DateChange -> onDateChange(event.transaction, event.date)
            is ImportOrdersEvent.SharesTextChange -> onSharesTextChange(event.transaction, event.text)
            is ImportOrdersEvent.PriceTextChange -> onPriceTextChange(event.transaction, event.text)
            is ImportOrdersEvent.SwitchSelected -> onSwitchSelected(event.transaction, event.option)
            ImportOrdersEvent.Import -> import()
        }
    }

    /** Filerna användaren valt i filväljaren (SAF). Filer som inte går att öppna hoppas över; går ingen att öppna händer inget. */
    private fun onFilesSelected(uris: List<Uri>) {
        viewModelScope.launch {
            val files = uris.mapNotNull { uri -> fileReader.readNamed(uri) }
            if (files.isNotEmpty()) onFilesRead(files)
        }
    }

    /** En fil tolkad: dess transaktioner, och för Avanzas export de rader som hoppades över. Null = filen gick inte att tolka. */
    private class ParsedFile(val transactions: List<ImportedOrderTransaction>, val skipped: ImportSkippedRows?)

    /** [files] är (filnamn, filinnehåll) för varje vald fil, lästa av [onFilesSelected]. */
    internal fun onFilesRead(files: List<Pair<String, ByteArray>>) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    loading = true,
                    filesSelected = true,
                    error = null,
                    rows = persistentListOf(),
                    unparsedFileNames = persistentListOf(),
                    skippedRows = persistentListOf()
                )
            }

            val parsedByFile = files.map { (name, bytes) ->
                // En trasig fil kan få PdfBox eller XML-tolken att kasta ett Error, inte bara ett Exception:
                // filen räknas då som oläslig. Bara avbrottet släpps igenom.
                name to try {
                    parseFile(name, bytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            }
            // En fil som inte gav någonting alls — varken transaktioner eller överhoppade rader — räknas upp (IMP-7).
            val unparsedFileNames = parsedByFile.filter { (_, parsed) -> parsed == null || (parsed.transactions.isEmpty() && parsed.skipped?.isEmpty != false) }.map { it.first }
            val skippedRows = parsedByFile.mapNotNull { (_, parsed) -> parsed?.skipped?.takeUnless { it.isEmpty } }
            // Filens plats bland de valda skiljer två filer med samma namn åt, och avgör vilken som är dubbletten (IMP-11).
            val transactions = parsedByFile.flatMapIndexed { fileIndex, (_, parsed) -> parsed?.transactions.orEmpty().map { it.copy(sourceFileIndex = fileIndex) } }

            if (transactions.isEmpty()) {
                // Bara överhoppade rader (t.ex. en export med enbart insättningar): inget läsfel, raderna redovisas (IMP-7).
                val error = if (skippedRows.isEmpty()) AppErrors.map(DataError.ImportNoTransactions) else null
                _uiState.update {
                    it.copy(loading = false, unparsedFileNames = unparsedFileNames.toImmutableList(), skippedRows = skippedRows.toImmutableList(), error = error)
                }
                return@launch
            }

            // Tom katalog vid hämtningsfel — se motsvarande kommentar i ImportHoldingsViewModel.
            val catalog = fundPriceRepository.fetchFundCatalog() ?: FundCatalog(companies = emptyList(), funds = emptyList())
            // Läsningar som kastar (spärren, utloggad) i stället för att vänta för evigt: felet visas som ett läsfel (NFR-6).
            val (trackedFunds, existing) = suspendRunCatching { transactionRepository.funds() to transactionRepository.transactions() }
                .getOrElse { error ->
                    _uiState.update { it.copy(loading = false, error = AppErrors.map(error)) }
                    return@launch
                }
            existingTransactions = existing
            // Sälj före köp (IMP-6): ett köp kan bara avsluta en bevakning som en säljrad före den startar.
            val rows = transactions
                .sortedWith(compareBy({ it.type != TransactionType.SALJ }, { it.epochDay }))
                .map { tx -> buildRowState(tx, catalog, trackedFunds) }
                .withDuplicates(preselect = true)

            _uiState.update {
                it.copy(
                    loading = false,
                    rows = rows.toImmutableList(),
                    catalogFunds = catalog.funds.toImmutableList(),
                    unparsedFileNames = unparsedFileNames.toImmutableList(),
                    skippedRows = skippedRows.toImmutableList()
                ).withSwitchFields()
            }
        }
    }

    /**
     * Tolken väljs på innehållet, inte på filnamnet: en zip är Avanzas `.xlsx`, `%PDF` en avräkningsnota, och
     * annars avgör rubrikraden om det är Avanzas export som text (CSV) – utan den prövas PDF-läsaren.
     */
    private suspend fun parseFile(name: String, bytes: ByteArray): ParsedFile? = when {
        XlsxSheetReader.isZip(bytes) -> avanza(name, bytes)
        isPdf(bytes) -> pdf(name, bytes)
        else -> avanza(name, bytes) ?: pdf(name, bytes)
    }

    private fun avanza(name: String, bytes: ByteArray): ParsedFile? = AvanzaTransactionsParser.parse(bytes, name)?.let { ParsedFile(it.transactions, it.skipped) }

    /** Handelsbankens nota har värdena i sidtexten, Avanzas i formulärfält (IMP-12). */
    private suspend fun pdf(name: String, bytes: ByteArray): ParsedFile {
        val content = pdfTextExtractor.extract(bytes)
        AvanzaAvrakningsnotaParser.parse(content.formFields, name)?.let { return ParsedFile(it.transactions, it.skipped) }
        return ParsedFile(AvrakningsnotaPdfParser.parse(content.text, name), skipped = null)
    }

    private fun isPdf(bytes: ByteArray): Boolean = bytes.size >= PDF_MAGIC.size && bytes.copyOfRange(0, PDF_MAGIC.size).contentEquals(PDF_MAGIC)

    /**
     * Märker raderna som redan finns bland de sparade transaktionerna eller i en tidigare vald fil (IMP-11).
     * Med [preselect] väljs de dessutom bort — bara när filerna läses; en senare ändring av fond, datum,
     * antal eller kurs flyttar märkningen men rör inte användarens kryss.
     */
    private fun List<ImportOrderRowUiState>.withDuplicates(preselect: Boolean): List<ImportOrderRowUiState> {
        val candidates = map { row ->
            val fund = row.matchedFund ?: return@map null
            val shares = SwedishNumberFormat.parse(row.sharesText) ?: return@map null
            val price = SwedishNumberFormat.parse(row.priceText) ?: return@map null
            Transaction(fundId = fund.fundId, type = row.transaction.type, epochDay = row.date.toEpochDay(), shares = shares, pricePerShare = price)
        }
        val duplicates = ImportDuplicates.find(candidates, existingTransactions, map { it.transaction.sourceFileIndex })
        return mapIndexed { index, row ->
            val exists = index in duplicates
            if (preselect && exists) row.copy(alreadyExists = true, included = false) else row.copy(alreadyExists = exists)
        }
    }

    private suspend fun buildRowState(
        transaction: ImportedOrderTransaction,
        catalog: FundCatalog,
        trackedFunds: List<Fund>
    ): ImportOrderRowUiState {
        val match = ImportFundMatcher.match(
            isin = transaction.isin,
            fundName = transaction.fundName,
            fundCompanyName = transaction.fundCompanyName,
            catalogFunds = catalog.funds,
            trackedFunds = trackedFunds,
            findFundByIsin = fundPriceRepository::findFundByIsin,
            lookupIsin = fundPriceRepository::lookupIsin
        )

        // Till skillnad från ImportHoldingsViewModel hämtade det här flödet tidigare aldrig
        // någon kurs alls vid import (issue #19) — en importerad fond saknade därför cachad
        // kurs helt tills något annat (Fonddetaljs init-block, eller nästa dagliga
        // FundPriceUpdateWorker-körning) råkade hämta den, så Portfölj/Hem inte visade något
        // förrän fonden öppnats separat. Samma "bara om inaktuell"-princip och käll-gren
        // (ISIN vs Handelsbanken-FundId) som Excel-flödet nu använder.
        var priceFetchFailed = false
        if (match != null && fundPriceRepository.isPriceStale(match.fund.fundId)) {
            // Analysens horisont (issue #214): köpdagen eller tre år bakåt, det som ligger tidigast.
            val since = FundAnalysisCalc.analysisHistoryStart(LocalDate.ofEpochDay(transaction.epochDay), LocalDate.now())
            priceFetchFailed = !fundPriceRepository.refreshFund(match.fund, since)
        }

        return ImportOrderRowUiState(
            transaction = transaction,
            matchedFund = match?.fund,
            matchConfidence = match?.confidence,
            date = LocalDate.ofEpochDay(transaction.epochDay),
            sharesText = SwedishNumberFormat.formatShares(transaction.shares),
            priceText = SwedishNumberFormat.formatPrice(transaction.pricePerShare),
            priceFetchFailed = priceFetchFailed
        )
    }

    private fun onFundOverride(transaction: ImportedOrderTransaction, fund: Fund?) {
        updateRow(transaction, recheckDuplicates = true) { it.copy(matchedFund = fund, matchConfidence = null) }
    }

    private fun onIncludedChange(transaction: ImportedOrderTransaction, included: Boolean) {
        updateRow(transaction) { it.copy(included = included) }
    }

    private fun onDateChange(transaction: ImportedOrderTransaction, date: LocalDate) {
        updateRow(transaction, recheckDuplicates = true) { it.copy(date = date) }
    }

    // Andelar och kurs påverkar inte bytesfrågorna — de räknas inte om vid varje tangenttryck. Dubbletterna
    // kontrolleras om bara när texten ger ett nytt tal ("17" → "17," gör det inte, och inte en halvskriven text).
    private fun onSharesTextChange(transaction: ImportedOrderTransaction, text: String) {
        updateRow(transaction, recomputeSwitch = false, recheckDuplicates = newNumber(transaction, text) { it.sharesText }) { it.copy(sharesText = text) }
    }

    private fun onPriceTextChange(transaction: ImportedOrderTransaction, text: String) {
        updateRow(transaction, recomputeSwitch = false, recheckDuplicates = newNumber(transaction, text) { it.priceText }) { it.copy(priceText = text) }
    }

    /** Sant när [text] går att tolka och ger ett annat tal än radens nuvarande [field]. */
    private fun newNumber(transaction: ImportedOrderTransaction, text: String, field: (ImportOrderRowUiState) -> String): Boolean {
        val value = SwedishNumberFormat.parse(text) ?: return false
        val current = _uiState.value.rows.firstOrNull { it.transaction == transaction }?.let(field)?.let(SwedishNumberFormat::parse)
        return value != current
    }

    /** Svaret på radens bytesfråga. Ett köp som avslutar en säljrads bevakning sparas som en pekare på säljraden. */
    private fun onSwitchSelected(transaction: ImportedOrderTransaction, option: SwitchOption) {
        val candidates = _uiState.value.rows.filter { it.switchCandidate }
        val saleRow = ((option as? SwitchOption.Decide)?.decision as? SwitchDecision.ClosesWatchOfEntry)
            ?.let { candidates.getOrNull(it.entryIndex)?.transaction }
        updateRow(transaction) {
            if (saleRow != null) it.copy(switchChoice = null, switchSaleRow = saleRow) else it.copy(switchChoice = option, switchSaleRow = null)
        }
    }

    /**
     * [recomputeSwitch] bara när det som frågorna beror på ändrats: med/utan, fond, datum eller ett svar.
     * [recheckDuplicates] när det dubblettkontrollen jämför ändrats: fond, datum, antal eller kurs (IMP-11).
     */
    private fun updateRow(
        transaction: ImportedOrderTransaction,
        recomputeSwitch: Boolean = true,
        recheckDuplicates: Boolean = false,
        transform: (ImportOrderRowUiState) -> ImportOrderRowUiState
    ) {
        _uiState.update { state ->
            val rows = state.rows.map { if (it.transaction == transaction) transform(it) else it }
            val updated = state.copy(rows = (if (recheckDuplicates) rows.withDuplicates(preselect = false) else rows).toImmutableList())
            if (recomputeSwitch) updated.withSwitchFields() else updated
        }
    }

    /** Bytesväljarens frågor för [rows] (i importordningen), med användarens val översatta till index i just den listan. */
    private fun switchQuestions(inputs: SwitchChoicesSource.Inputs, rows: List<ImportOrderRowUiState>): List<SwitchQuestion> = SwitchQuestions.forImport(
        inputs,
        rows.map { SwitchImportRow(it.transaction.type, it.transaction.isin, it.date.toEpochDay()) },
        rows.map { row -> chosenFor(row, rows) }
    )

    private fun chosenFor(row: ImportOrderRowUiState, rows: List<ImportOrderRowUiState>): SwitchOption? = row.switchSaleRow
        ?.let { sale -> rows.indexOfFirst { it.transaction == sale }.takeIf { it >= 0 } }
        ?.let { SwitchOption.Decide(SwitchDecision.ClosesWatchOfEntry(it)) }
        ?: row.switchChoice

    /** Ett avslut av en säljrads bevakning pekar på raden bland [candidates]; i skrivningen på dess plats bland [ready]. */
    private fun toEntryIndices(
        decision: SwitchDecision,
        candidates: List<ImportOrderRowUiState>,
        ready: List<ImportOrderRowUiState>
    ): SwitchDecision {
        if (decision !is SwitchDecision.ClosesWatchOfEntry) return decision
        val sale = candidates.getOrNull(decision.entryIndex) ?: return SwitchDecision.None
        val entryIndex = ready.indexOfFirst { it.transaction == sale.transaction }
        return if (entryIndex >= 0) SwitchDecision.ClosesWatchOfEntry(entryIndex) else SwitchDecision.None
    }

    /** Räknar om varje rads bytesväljare — ett köps alternativ beror på vad säljraderna före det svarat. */
    private fun ImportOrdersUiState.withSwitchFields(): ImportOrdersUiState {
        val inputs = switchInputs ?: return this
        val candidates = rows.filter { it.switchCandidate }
        val questions = switchQuestions(inputs, candidates)
        val fields = candidates.mapIndexed { index, row ->
            row.transaction to SwitchFieldUi.of(row.transaction.type, questions[index], chosenFor(row, candidates), inputs, followed = null) { saleIndex ->
                candidates.getOrNull(saleIndex)?.transaction?.fundName
            }
        }.toMap()
        return copy(switchReady = true, rows = rows.map { it.copy(switchField = fields[it.transaction]) }.toImmutableList())
    }

    /**
     * Idempotent under pågående import — se [ImportHoldingsViewModel.import] för varför. Raderna
     * skrivs via [RecordTransaction] (BYT-2) i **ett** anrop (fonderna läses en gång, inte per
     * rad, och planen räknas om en gång), sälj före köp, var och en med sitt svar på
     * bytesväljaren. Frågorna räknas över samma rader som skärmen visar, och ett köps
     * [SwitchDecision.ClosesWatchOfEntry] översätts till säljradens plats i anropet. Ett "ja" på frågan om en
     * okopplad bevakning ([SwitchDecision.LinksWatch]) skrivs i samma pass, så ett köp efter raden ser
     * länken; en koppling som inte gjordes räknas i [ImportOrdersUiState.linkFailedCount].
     */
    private fun import() {
        if (importJob?.isActive == true || !_uiState.value.canImport) return
        val inputs = switchInputs ?: return
        _uiState.update { it.copy(importing = true) }
        importJob = viewModelScope.launch {
            // Frågorna räknas över samma rader som skärmen visar dem för; ett köps
            // ClosesWatchOfEntry översätts sedan till säljradens plats bland de rader som skrivs.
            // canImport har redan släckt importen om en sådan säljrad inte skrivs.
            val rows = _uiState.value.rows
            val candidates = rows.filter { it.switchCandidate }
            val questions = switchQuestions(inputs, candidates)
            val ready = rows.filter { it.readyToImport }
            val options = ready.map { row ->
                val index = candidates.indexOfFirst { it.transaction == row.transaction }
                questions[index].resolve(chosenFor(row, candidates))
            }
            val entries = ready.mapIndexed { index, rowState ->
                val fund = requireNotNull(rowState.matchedFund)
                transactionRepository.upsertFund(fund.copy(isin = rowState.transaction.isin))
                RecordTransaction.Entry(
                    Transaction(
                        fundId = fund.fundId,
                        type = rowState.transaction.type,
                        epochDay = rowState.date.toEpochDay(),
                        shares = requireNotNull(SwedishNumberFormat.parse(rowState.sharesText)),
                        pricePerShare = requireNotNull(SwedishNumberFormat.parse(rowState.priceText)),
                        fee = rowState.transaction.fee
                    ),
                    options[index]?.decision?.let { decision -> toEntryIndices(decision, candidates, ready) } ?: SwitchDecision.None
                )
            }
            val recorded = recordTransaction.recordAll(entries, inputs.today)
            val linkFailed = entries.indices.count { entries[it].decision is SwitchDecision.LinksWatch && recorded[it].watchId == null }
            _uiState.update { it.copy(imported = true, importing = false, linkFailedCount = linkFailed) }
        }
    }
}
