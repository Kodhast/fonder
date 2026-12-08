package se.kodhast.fonder.ui.imports

import android.net.Uri
import app.cash.turbine.test
import io.mockk.mockk
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.imports.FakeImportFileReader
import se.kodhast.fonder.data.imports.ImportFileReader
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSuggestionRecordRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCatalog
import se.kodhast.fonder.domain.model.FundCompany
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.RecordTransaction
import se.kodhast.fonder.testing.testTargetLevelPreselection
import se.kodhast.fonder.worker.FakeFundPriceRefreshScheduler

@OptIn(ExperimentalCoroutinesApi::class)
class ImportHoldingsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val addedFunds = mutableListOf<Fund>()
    private val addedTransactions = mutableListOf<Transaction>()
    private var refreshedFundId: String? = null
    private var refreshSinceCall: Triple<String, String, LocalDate>? = null
    private var findFundByIsinResult: Fund? = null

    private val handelsbankenFund = Fund(fundId = "SHB0000442", name = "Handelsbanken Sverige (A1 SEK)")
    private val catalog = FundCatalog(companies = emptyList(), funds = listOf(handelsbankenFund))

    private val fakeTransactionRepo = object : TransactionRepository by FakeTransactionRepository() {
        override suspend fun upsertFund(fund: Fund) {
            addedFunds.add(fund)
        }
        override suspend fun addTransaction(tx: Transaction): Long {
            addedTransactions.add(tx)
            return 1
        }
    }

    private val fakePriceRepo = object : FundPriceRepository by FakeCachedPriceRepository() {
        override suspend fun priceHistory(fundId: String, fromEpochDay: Long, toEpochDay: Long): List<FundPrice> = listOf(FundPrice(fundId = fundId, epochDay = fromEpochDay, nav = 950.0, currency = "SEK"))
        override suspend fun refresh(fundId: String, since: LocalDate?): Boolean {
            refreshedFundId = fundId
            return true
        }
        override suspend fun refreshSince(fundId: String, isin: String, since: LocalDate): Boolean {
            refreshSinceCall = Triple(fundId, isin, since)
            return true
        }
        override suspend fun findFundByIsin(isin: String): Fund? = findFundByIsinResult
        override suspend fun fetchFundCatalog(): FundCatalog = catalog
    }

    private val scheduler = FakeFundPriceRefreshScheduler()
    private val switchWatchRepo = FakeSwitchWatchRepository()
    private fun recordTransaction(transactionRepo: TransactionRepository = fakeTransactionRepo) = RecordTransaction(
        transactionRepo,
        switchWatchRepo,
        FakeSuggestionRecordRepository(),
        FakeFundMetadataRepository(),
        scheduler,
        testTargetLevelPreselection(transactionRepo, switchWatchRepo)
    )

    private fun viewModel(
        priceRepo: FundPriceRepository = fakePriceRepo,
        transactionRepo: TransactionRepository = fakeTransactionRepo,
        fileReader: ImportFileReader = FakeImportFileReader()
    ) = ImportHoldingsViewModel(transactionRepo, priceRepo, recordTransaction(transactionRepo), fileReader)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun xlsxBytes(sheetXml: String): ByteArray {
        val bytes = java.io.ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write(sheetXml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return bytes.toByteArray()
    }

    private val sampleSheetXml = """
        <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <sheetData>
            <row r="5"><c r="A5" t="inlineStr"><is><t>ISIN</t></is></c></row>
            <row r="6"><c r="A6" t="inlineStr"><is><t>SE0000582033</t></is></c><c r="B6" t="inlineStr"><is><t>Handelsbanken Fonder AB</t></is></c><c r="C6" t="inlineStr"><is><t>Handelsbanken Sverige (A1 SEK)</t></is></c><c r="D6" t="inlineStr"><is><t>1,9378</t></is></c><c r="E6"><v>3949.49</v></c><c r="F6" t="inlineStr"><is><t>SEK</t></is></c><c r="G6" t="inlineStr"><is><t>2026-07-03</t></is></c><c r="H6"><v>7653.32</v></c><c r="I6"><v>1841.0</v></c></row>
            </sheetData>
        </worksheet>
    """.trimIndent()

    @Test
    fun `parsar och matchar fond automatiskt`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            assertFalse(awaitItem().fileSelected)
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(1, state.rows.size)
            assertEquals(handelsbankenFund, state.rows.first().matchedFund)
            assertEquals(1, state.rows.first().occasions.size)
            assertEquals(1.9378, state.rows.first().occasions.first().shares!!, 1e-9)
            assertNull(state.error)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `vald fil lases via filelasaren och tolkas`() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        val vm = viewModel(fileReader = FakeImportFileReader(mapOf(uri to ("innehav.xlsx" to xlsxBytes(sampleSheetXml)))))
        vm.uiState.test {
            assertFalse(awaitItem().fileSelected)
            vm.onEvent(ImportHoldingsEvent.FileSelected(uri))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertTrue(state.fileSelected)
            assertEquals(handelsbankenFund, state.rows.single().matchedFund)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `fil som inte gar att oppna lamnar skarmen orord`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            val initial = awaitItem()
            vm.onEvent(ImportHoldingsEvent.FileSelected(mockk<Uri>()))
            advanceUntilIdle()
            expectNoEvents()
            assertEquals(ImportHoldingsUiState(), initial)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `matchar mot redan bevakad fond via ISIN, fore fondnamnsmatchning`() = runTest(dispatcher) {
        // Radens ISIN (SE0000582033) motsvarar redan en bevakad fond under ett annat
        // fundId/namn än katalogens "handelsbankenFund" — den bevakade fonden ska vinna
        // (undviker dubbletter vid upprepad import, KRAVLISTA TP-13/TP-14).
        val trackedFund = Fund(fundId = "SE0000582033", name = "Min egen Handelsbanken-fond", currency = "SEK", isin = "SE0000582033")
        val transactionRepoMedBevakadFond = object : TransactionRepository by fakeTransactionRepo {
            override fun observeFunds(): Flow<List<Fund>> = MutableStateFlow(listOf(trackedFund))
            override suspend fun funds(): List<Fund> = listOf(trackedFund)
        }
        val vm = viewModel(transactionRepo = transactionRepoMedBevakadFond)
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(trackedFund, state.rows.first().matchedFund)
            assertEquals(1.0, state.rows.first().matchConfidence)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `matchar exakt via Avanza-ISIN nar Handelsbankens katalog saknar fonden`() = runTest(dispatcher) {
        val franklinSheetXml = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                <sheetData>
                <row r="5"><c r="A5" t="inlineStr"><is><t>ISIN</t></is></c></row>
                <row r="6"><c r="A6" t="inlineStr"><is><t>LU0496367417</t></is></c><c r="B6" t="inlineStr"><is><t>Franklin Templeton</t></is></c><c r="C6" t="inlineStr"><is><t>Franklin Templeton Franklin Gold and Precious Metals Fund</t></is></c><c r="D6" t="inlineStr"><is><t>116,2080</t></is></c><c r="E6"><v>175.12</v></c><c r="F6" t="inlineStr"><is><t>SEK</t></is></c><c r="G6" t="inlineStr"><is><t>2026-07-02</t></is></c><c r="H6"><v>20350.34</v></c><c r="I6"><v>15000.0</v></c></row>
                </sheetData>
            </worksheet>
        """.trimIndent()
        // Fondlista-katalogen (fakePriceRepo.fetchFundCatalog) innehåller bara
        // handelsbankenFund — namnmatchningen skulle ge INGEN träff för Franklin Templeton,
        // och därmed inget att ISIN-verifiera. Avanza (findFundByIsin) känner däremot till
        // fonden exakt.
        val avanzaFund = Fund(fundId = "LU0496367417", name = "Franklin Gold and Prec Mtls A(acc)USD", currency = "USD", isin = "LU0496367417")
        findFundByIsinResult = avanzaFund

        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(franklinSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(avanzaFund, state.rows.first().matchedFund)
            assertEquals(1.0, state.rows.first().matchConfidence)
            // Fonden saknar fondlista-FundId (isin != null) — historik ska hämtas via
            // refreshSince, inte refresh(). Sökfönstret är numera 30 år för alla importrader
            // (fondlista har ingen femårsgräns, TP-18), inte bara de ISIN-matchade.
            assertEquals(Triple("LU0496367417", "LU0496367417", LocalDate.now().minusYears(30)), refreshSinceCall)
            assertNull(refreshedFundId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `hoppar over kursuppdatering nar fonden redan har en aktuell cachad kurs`() = runTest(dispatcher) {
        // Regression för issue #19: en fond som redan bevakas och har en färsk (dagens)
        // cachad kurs ska inte trigga en ny, långsam nätverksuppdatering av hela historiken
        // vid import — annars blir import onödigt långsamt för redan bevakade fonder.
        val priceRepoMedFarskKurs = object : FundPriceRepository by fakePriceRepo {
            override suspend fun latestPrice(fundId: String): FundPrice = FundPrice(fundId = fundId, epochDay = LocalDate.now().toEpochDay(), nav = 950.0, currency = "SEK")
        }
        val vm = viewModel(priceRepoMedFarskKurs)
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertNull(refreshedFundId)
            assertNull(refreshSinceCall)
            assertFalse(state.rows.first().priceFetchFailed)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `hamtar kurs nar fonden helt saknar cachad kurs`() = runTest(dispatcher) {
        // fakePriceRepo.latestPrice returnerar null som standard — helt obevakad fond.
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(handelsbankenFund.fundId, refreshedFundId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `hamtar kurs nar cachad kurs ar aldre an idag`() = runTest(dispatcher) {
        // 10 dagar gammal är otvetydigt inaktuellt oavsett veckodag/klockslag (till skillnad
        // från "igår", se NavCalendar, issue #27) — deterministiskt oavsett när CI kör testet.
        val priceRepoMedInaktuellKurs = object : FundPriceRepository by fakePriceRepo {
            override suspend fun latestPrice(fundId: String): FundPrice = FundPrice(fundId = fundId, epochDay = LocalDate.now().minusDays(10).toEpochDay(), nav = 950.0, currency = "SEK")
        }
        val vm = viewModel(priceRepoMedInaktuellKurs)
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(handelsbankenFund.fundId, refreshedFundId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `misslyckad kurshamtning markerar raden i stallet for att tystas ner`() = runTest(dispatcher) {
        val priceRepoMedMisslyckadHamtning = object : FundPriceRepository by fakePriceRepo {
            override suspend fun refresh(fundId: String, since: LocalDate?): Boolean {
                refreshedFundId = fundId
                return false
            }
        }
        val vm = viewModel(priceRepoMedMisslyckadHamtning)
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertTrue(state.rows.first().priceFetchFailed)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `kurshistorik hamtas for hela sokfonstret tillbaka`() = runTest(dispatcher) {
        var capturedFrom: Long? = null
        var capturedTo: Long? = null
        val priceRepoMedFangst = object : FundPriceRepository by fakePriceRepo {
            override suspend fun priceHistory(fundId: String, fromEpochDay: Long, toEpochDay: Long): List<FundPrice> {
                capturedFrom = fromEpochDay
                capturedTo = toEpochDay
                return fakePriceRepo.priceHistory(fundId, fromEpochDay, toEpochDay)
            }
        }
        val vm = viewModel(priceRepoMedFangst)
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            cancelAndIgnoreRemainingEvents()
        }

        // Ett enda sökfönster för alla rader sedan issue #37: femårsvarianten fanns bara för
        // att Handelsbanken troddes ha ett fast femårstak, vilket källan aldrig haft (TP-18).
        val today = LocalDate.now()
        assertEquals(today.minusYears(30).toEpochDay(), capturedFrom)
        assertEquals(today.toEpochDay(), capturedTo)
    }

    @Test
    fun `standarddatum blir sokfonstrets borjan om ingen kurshistorik finns`() = runTest(dispatcher) {
        val priceRepoUtanHistorik = object : FundPriceRepository by fakePriceRepo {
            override suspend fun priceHistory(fundId: String, fromEpochDay: Long, toEpochDay: Long): List<FundPrice> = emptyList()
        }
        val vm = viewModel(priceRepoUtanHistorik)
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            // Gissningen får aldrig hamna utanför sökfönstret — och fönstret är sedan #37
            // 30 år för alla rader, inte fem (TP-18).
            val occasion = state.rows.first().occasions.first()
            assertEquals(LocalDate.now().minusYears(30), occasion.date)
            assertFalse(occasion.dateConfident)
            // Reservdatumet är också en uppskattning (IMP-2, #222).
            assertTrue(occasion.dateEstimated)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `fondbolagsledtrad hjalper vid tvetydig namnmatchning`() = runTest(dispatcher) {
        val fundA = Fund(fundId = "A", name = "Aktiebolag Ett Fond Sverige")
        val fundB = Fund(fundId = "B", name = "Aktiebolag Tva Fond Sverige")
        val ambiguousCatalog = FundCatalog(
            companies = listOf(
                FundCompany(id = "2", name = "Aktiebolag Ett AB"),
                FundCompany(id = "3", name = "Aktiebolag Tva AB")
            ),
            funds = listOf(fundA, fundB)
        )
        val ambiguousSheetXml = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                <sheetData>
                <row r="5"><c r="A5" t="inlineStr"><is><t>ISIN</t></is></c></row>
                <row r="6"><c r="A6" t="inlineStr"><is><t>SE0009999999</t></is></c><c r="B6" t="inlineStr"><is><t>Aktiebolag Ett AB</t></is></c><c r="C6" t="inlineStr"><is><t>Fond Sverige</t></is></c><c r="D6" t="inlineStr"><is><t>1,0000</t></is></c><c r="E6"><v>100.0</v></c><c r="F6" t="inlineStr"><is><t>SEK</t></is></c><c r="G6" t="inlineStr"><is><t>2026-01-01</t></is></c><c r="H6"><v>100.0</v></c><c r="I6"><v>100.0</v></c></row>
                </sheetData>
            </worksheet>
        """.trimIndent()
        val priceRepoMedTvetydigKatalog = object : FundPriceRepository by fakePriceRepo {
            override suspend fun lookupIsin(fundId: String): String? = null
            override suspend fun fetchFundsForCompany(companyId: String): List<Fund>? = emptyList()
            override suspend fun fetchFundCatalog(): FundCatalog = ambiguousCatalog
        }
        val vm = viewModel(priceRepoMedTvetydigKatalog)
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(ambiguousSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(fundA, state.rows.first().matchedFund)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `filen ar varken en xlsx-zip eller giltig XML ger PARSE_FAILED`() = runTest(dispatcher) {
        // Filen är varken zippad (för kort/fel magibyte) eller giltig XML — det ska
        // fortfarande ge ett tydligt fel, inte krascha appen.
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(byteArrayOf(1, 2, 3))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(DataError.ImportUnreadable, state.error?.cause)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `giltig XML utan ISIN-headerrad ger EMPTY_FILE`() = runTest(dispatcher) {
        val xmlUtanHeader = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                <sheetData>
                <row r="1"><c r="A1" t="inlineStr"><is><t>Ingen rubrikrad har</t></is></c></row>
                </sheetData>
            </worksheet>
        """.trimIndent()
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xmlUtanHeader.toByteArray(Charsets.UTF_8))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(DataError.ImportEmpty, state.error?.cause)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `trasig xml i arbetsbladet ger PARSE_FAILED`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes("<worksheet><sheetData><row>"))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(DataError.ImportUnreadable, state.error?.cause)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ozippad ra-XML (verklig exportform) parsas direkt utan zip-uppackning`() = runTest(dispatcher) {
        // Handelsbankens faktiska export är inte en riktig zip-baserad .xlsx — bara det
        // inre kalkylbladets råa XML. onFileSelected ska hantera den utan att zippa den.
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(sampleSheetXml.toByteArray(Charsets.UTF_8))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertEquals(1, state.rows.size)
            assertEquals(handelsbankenFund, state.rows.first().matchedFund)
            assertNull(state.error)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `fondval och inkopstillfalle kan overridas per rad`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            val row = state.rows.first().row
            // Datumet ur kurshistoriken är importens uppskattning tills användaren väljer (IMP-2, #222).
            assertTrue(state.rows.first().occasions.first().dateEstimated)

            vm.onEvent(ImportHoldingsEvent.FundOverride(row, null))
            state = awaitItem()
            assertNull(state.rows.first().matchedFund)

            vm.onEvent(ImportHoldingsEvent.FundOverride(row, handelsbankenFund))
            state = awaitItem()
            assertEquals(handelsbankenFund, state.rows.first().matchedFund)

            val newDate = LocalDate.of(2025, 1, 1)
            vm.onEvent(ImportHoldingsEvent.OccasionDateChange(row, 0, newDate))
            state = awaitItem()
            assertEquals(newDate, state.rows.first().occasions.first().date)
            assertTrue(state.rows.first().occasions.first().dateConfident)
            assertFalse(state.rows.first().occasions.first().dateEstimated)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `rad kan delas i flera inkopstillfallen`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            val row = state.rows.first().row

            vm.onEvent(ImportHoldingsEvent.AddOccasion(row))
            state = awaitItem()
            assertEquals(2, state.rows.first().occasions.size)
            // Ett tillagt tillfälle har dagens datum som platshållare — inte valt, alltså uppskattat.
            assertTrue(state.rows.first().occasions[1].dateEstimated)
            // Nya tillfället saknar andelar tills användaren fyller i — blockerar import trots att
            // summan (0 + ursprungliga andelarna) råkar matcha totalt.
            assertFalse(state.rows.first().readyToImport)

            vm.onEvent(ImportHoldingsEvent.OccasionSharesChange(row, 0, "1"))
            state = awaitItem()
            // Nu är summan (1) för låg jämfört med totalt (1,9378) — riktig avvikelse.
            assertTrue(state.rows.first().sharesMismatch)

            vm.onEvent(ImportHoldingsEvent.OccasionSharesChange(row, 1, "0,9378"))
            state = awaitItem()
            assertFalse(state.rows.first().sharesMismatch)
            assertTrue(state.rows.first().readyToImport)

            vm.onEvent(ImportHoldingsEvent.OccasionDateChange(row, 1, LocalDate.of(2024, 6, 1)))
            state = awaitItem()

            vm.onEvent(ImportHoldingsEvent.RemoveOccasion(row, 1))
            state = awaitItem()
            assertEquals(1, state.rows.first().occasions.size)
            assertTrue(state.rows.first().sharesMismatch)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `import skapar fond och transaktion for bekraftade rader`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            vm.onEvent(ImportHoldingsEvent.Import)
            state = awaitItem()
            while (!state.imported) state = awaitItem()

            assertEquals(1, addedFunds.size)
            assertEquals(handelsbankenFund.copy(isin = "SE0000582033"), addedFunds.first())
            assertEquals(1, addedTransactions.size)
            assertEquals(1.9378, addedTransactions.first().shares, 1e-9)
            assertTrue(addedTransactions.first().dateEstimated)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `tva snabba tryck pa importera ger inte dubbla transaktioner`() = runTest(dispatcher) {
        // Regression (issue #75): importen gav ingen synlig återkoppling förrän `imported` slog
        // om, så ett andra tryck under skrivningarna startade en andra genomkörning av samma
        // lista — dubbla andelar och dubbelt investerat belopp för varje importerad fond.
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            assertTrue(state.canImport)

            vm.onEvent(ImportHoldingsEvent.Import)
            // Knappen är släckt medan importen pågår, och ett andra tryck är verkningslöst.
            assertFalse(vm.uiState.value.canImport)
            vm.onEvent(ImportHoldingsEvent.Import)

            state = awaitItem()
            while (!state.imported) state = awaitItem()

            assertEquals(1, addedTransactions.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `import sparar exportradens ISIN pa den matchade fonden`() = runTest(dispatcher) {
        // Exportens ISIN (kolumn A i sampleSheetXml, "SE0000582033") ska sparas på fonden
        // vid import — inte kasseras — så full kurshistorik sedan köpdatum kan hämtas från
        // ISIN-baserade källor (KRAVLISTA TP-14).
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            vm.onEvent(ImportHoldingsEvent.Import)
            state = awaitItem()
            while (!state.imported) state = awaitItem()

            assertEquals("SE0000582033", addedFunds.first().isin)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `import skapar en transaktion per inkopstillfalle`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            val row = state.rows.first().row
            val expectedPrice = state.rows.first().row.averageCostPerShare

            vm.onEvent(ImportHoldingsEvent.AddOccasion(row))
            state = awaitItem()
            vm.onEvent(ImportHoldingsEvent.OccasionSharesChange(row, 0, "1"))
            state = awaitItem()
            vm.onEvent(ImportHoldingsEvent.OccasionSharesChange(row, 1, "0,9378"))
            state = awaitItem()
            val secondDate = LocalDate.of(2024, 6, 1)
            vm.onEvent(ImportHoldingsEvent.OccasionDateChange(row, 1, secondDate))
            state = awaitItem()

            vm.onEvent(ImportHoldingsEvent.Import)
            state = awaitItem()
            while (!state.imported) state = awaitItem()

            assertEquals(2, addedTransactions.size)
            assertEquals(1.0, addedTransactions[0].shares, 1e-9)
            assertEquals(0.9378, addedTransactions[1].shares, 1e-9)
            assertEquals(secondDate.toEpochDay(), addedTransactions[1].epochDay)
            // Det uppskattade datumet märks på transaktionen, det användaren valde gör det inte (IMP-2, #222).
            assertEquals(listOf(true, false), addedTransactions.map { it.dateEstimated })
            assertEquals(expectedPrice, addedTransactions[0].pricePerShare, 1e-9)
            assertEquals(expectedPrice, addedTransactions[1].pricePerShare, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `rad med felaktig andelssumma importeras inte`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            val row = state.rows.first().row

            vm.onEvent(ImportHoldingsEvent.AddOccasion(row))
            state = awaitItem()
            assertFalse(state.rows.first().readyToImport)
            assertFalse(state.canImport)

            vm.onEvent(ImportHoldingsEvent.Import)
            advanceUntilIdle()

            assertEquals(0, addedTransactions.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `inkopstillfalle markerat som salj skapar en saljtransaktion vid import`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            val row = state.rows.first().row

            vm.onEvent(ImportHoldingsEvent.OccasionTypeChange(row, 0, TransactionType.SALJ))
            state = awaitItem()
            assertEquals(TransactionType.SALJ, state.rows.first().occasions.first().type)

            vm.onEvent(ImportHoldingsEvent.Import)
            state = awaitItem()
            while (!state.imported) state = awaitItem()

            assertEquals(1, addedTransactions.size)
            assertEquals(TransactionType.SALJ, addedTransactions.first().type)
            // Excel-importen har ingen bytesväljare (BYT-2): säljet sparas som "Inget byte" och
            // startar ingen bevakning — planen räknas ändå om, en gång.
            assertTrue(switchWatchRepo.watches.value.isEmpty())
            assertEquals(1, scheduler.switchPlanScans)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `avmarkerad rad importeras inte`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            vm.onFileRead(xlsxBytes(sampleSheetXml))
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            val row = state.rows.first().row

            vm.onEvent(ImportHoldingsEvent.IncludedChange(row, false))
            state = awaitItem()
            assertFalse(state.canImport)

            vm.onEvent(ImportHoldingsEvent.Import)
            advanceUntilIdle()

            assertEquals(0, addedTransactions.size)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
