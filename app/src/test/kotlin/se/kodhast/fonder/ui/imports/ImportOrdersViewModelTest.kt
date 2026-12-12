package se.kodhast.fonder.ui.imports

import android.net.Uri
import app.cash.turbine.test
import io.mockk.mockk
import java.time.LocalDate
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.imports.FakeImportFileReader
import se.kodhast.fonder.data.imports.ImportFileReader
import se.kodhast.fonder.data.imports.PdfContent
import se.kodhast.fonder.data.imports.PdfTextExtractor
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSuggestionRecordRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCatalog
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc
import se.kodhast.fonder.domain.usecase.RecordTransaction
import se.kodhast.fonder.domain.usecase.SwitchDecision
import se.kodhast.fonder.domain.usecase.SwitchOption
import se.kodhast.fonder.testing.TestDays
import se.kodhast.fonder.testing.awaitItemSkipping
import se.kodhast.fonder.testing.enableSwitchPlan
import se.kodhast.fonder.testing.testFundMetadata
import se.kodhast.fonder.testing.testPreferencesRepository
import se.kodhast.fonder.testing.testSwitchChoicesSource
import se.kodhast.fonder.testing.testTargetLevelPreselection
import se.kodhast.fonder.ui.transaktioner.SwitchOptionLabel
import se.kodhast.fonder.worker.FakeFundPriceRefreshScheduler

private const val NORDEA_TEXT = """
Nordea Fonder AB
Småbolagsfond Sverige
ISIN: SE0003653302
Text Belopp Kurs Andelar Saldo andelar
In Självbetjäning 2020-03-13 5 000.00 294.36 16.9862 16.9862
"""

/** Bytesväljarens "idag": dagen efter notornas köp (2026-10-13). */
private val TODAY: LocalDate = LocalDate.of(2026, 10, 14)

@OptIn(ExperimentalCoroutinesApi::class)
class ImportOrdersViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val addedFunds: List<Fund> get() = fakeTransactionRepo.funds.value
    private val addedTransactions: List<Transaction> get() = fakeTransactionRepo.transactions.value
    private val handelsbankenFund = Fund(fundId = "SHB0000442", name = "Handelsbanken Sverige (A1 SEK)")

    /** Fonden i [NORDEA_TEXT]-notan, som källan hittar på ISIN. */
    private val nordeaFund = Fund(fundId = "SE0003653302", name = "Nordea Småbolagsfond Sverige", currency = "SEK", isin = "SE0003653302")
    private val catalog = FundCatalog(companies = emptyList(), funds = listOf(handelsbankenFund))
    private var findFundByIsinResult: Fund? = null
    private var refreshedFundId: String? = null
    private var refreshSinceCall: Triple<String, String, LocalDate>? = null

    private val fundsByIsin = mutableMapOf<String, Fund>()

    /** Den delade fake:n — bevakade fonder och skrivna transaktioner (med id 1, 2, … i skrivordning). */
    private val fakeTransactionRepo = FakeTransactionRepository()

    private val fakePriceRepo = object : FundPriceRepository by FakeCachedPriceRepository() {
        override suspend fun refresh(fundId: String, since: LocalDate?): Boolean {
            refreshedFundId = fundId
            return true
        }
        override suspend fun refreshSince(fundId: String, isin: String, since: LocalDate): Boolean {
            refreshSinceCall = Triple(fundId, isin, since)
            return true
        }
        override suspend fun findFundByIsin(isin: String): Fund? = fundsByIsin[isin] ?: findFundByIsinResult
        override suspend fun fetchFundCatalog(): FundCatalog = catalog
    }

    @get:Rule
    val tempFolder = TemporaryFolder()
    private lateinit var preferences: PreferencesRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        preferences = testPreferencesRepository(dispatcher, tempFolder, "import_orders_test").also { it.enableSwitchPlan() }
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private val scheduler = FakeFundPriceRefreshScheduler()
    private val suggestionRepo = FakeSuggestionRecordRepository()
    private val switchWatchRepo = FakeSwitchWatchRepository()
    private val metadataRepo = FakeFundMetadataRepository()
    private val recordTransaction = RecordTransaction(
        fakeTransactionRepo,
        switchWatchRepo,
        suggestionRepo,
        metadataRepo,
        scheduler,
        testTargetLevelPreselection(fakeTransactionRepo, switchWatchRepo)
    )

    private fun viewModel(
        extractor: PdfTextExtractor,
        priceRepo: FundPriceRepository = fakePriceRepo,
        fileReader: ImportFileReader = FakeImportFileReader()
    ) = ImportOrdersViewModel(
        fakeTransactionRepo,
        priceRepo,
        extractor,
        recordTransaction,
        // Fast "idag" dagen efter notornas köp: bevakningen från 2026-10-10 gick ut efter 14 dagar
        // och testerna föll från 2026-10-25, när de räknade mot den riktiga dagen.
        testSwitchChoicesSource(preferences, suggestionRepo, switchWatchRepo, metadataRepo = metadataRepo, today = { TODAY }),
        fileReader
    )

    @Test
    fun `parsar och matchar fond via ISIN fran en PDF`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            assertTrue(awaitItem().rows.isEmpty())
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertEquals(1, state.rows.size)
            val row = state.rows.first()
            assertEquals("SE0003653302", row.matchedFund?.fundId)
            assertEquals(1.0, row.matchConfidence)
            assertEquals("16,9862", row.sharesText)
            assertEquals("294,36", row.priceText)
            assertEquals(LocalDate.of(2020, 3, 13), row.date)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `bevakade fonder som inte gar att lasa visas som ett lasfel i stallet for att importen star still`() = runTest(dispatcher) {
        // Som Firestore när spärren stängt lyssnaren innan den visat fonderna: förr väntade `first()` för evigt.
        fakeTransactionRepo.readError = se.kodhast.db.data.DataError.TooManyCalls
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            val state = awaitItemSkipping { it.loading || it.error == null }

            assertEquals(DataError.Database, state.error?.cause)
            assertTrue(state.rows.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `fallback till namnmatchning mot Handelsbankens katalog om ISIN inte kanns igen`() = runTest(dispatcher) {
        val text = """
            Handelsbanken Fonder AB
            Handelsbanken Sverige (A1 SEK)
            ISIN: SE0000582033
            Text Belopp Kurs Andelar Saldo andelar
            In Självbetjäning 2020-03-13 5 000.00 294.36 16.9862 16.9862
        """.trimIndent()
        val vm = viewModel(PdfTextExtractor { text })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertEquals(handelsbankenFund, state.rows.first().matchedFund)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `valda filer lases via filelasaren och de som inte gar att oppna hoppas over`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        val readable = mockk<Uri>()
        val unreadable = mockk<Uri>()
        val vm = viewModel(
            PdfTextExtractor { NORDEA_TEXT },
            fileReader = FakeImportFileReader(mapOf(readable to ("nota.pdf" to ByteArray(0))))
        )

        vm.uiState.test {
            awaitItem()
            vm.onEvent(ImportOrdersEvent.FilesSelected(listOf(unreadable, readable)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertTrue(state.filesSelected)
            assertEquals("SE0003653302", state.rows.single().transaction.isin)
            assertTrue(state.unparsedFileNames.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ingen fil gar att oppna lamnar skarmen orord`() = runTest(dispatcher) {
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            var initial = awaitItemSkipping { !it.switchReady }
            vm.onEvent(ImportOrdersEvent.FilesSelected(listOf(mockk<Uri>())))
            advanceUntilIdle()
            expectNoEvents()
            assertFalse(initial.filesSelected)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `fil som inte kan tolkas alls ger felstate`() = runTest(dispatcher) {
        val vm = viewModel(PdfTextExtractor { "inte en avräkningsnota" })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("skrap.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertEquals(DataError.ImportNoTransactions, state.error?.cause)
            assertTrue(state.rows.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `nya filer efter ett lasfel nollstaller felet`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        val vm = viewModel(PdfTextExtractor { bytes -> if (bytes.isEmpty()) "inte en avräkningsnota" else NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("skrap.pdf" to ByteArray(0)))
            assertEquals(DataError.ImportNoTransactions, awaitItemSkipping { it.loading || !it.switchReady }.error?.cause)

            vm.onFilesRead(listOf("nota.pdf" to ByteArray(1)))
            val state = awaitItemSkipping { it.loading || !it.switchReady || it.rows.isEmpty() }

            assertNull(state.error)
            assertEquals("SE0003653302", state.rows.single().transaction.isin)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `flera filer samtidigt ger en rad per parsad transaktion`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        val extractorPerFile: (String) -> String = { fileName ->
            if (fileName == "unparsable.pdf") "ingen avräkningsnota" else NORDEA_TEXT
        }
        val vm = viewModel(PdfTextExtractor { bytes -> extractorPerFile(String(bytes)) })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(
                listOf(
                    "nota1.pdf" to "nota1.pdf".toByteArray(),
                    "nota2.pdf" to "nota2.pdf".toByteArray(),
                    "unparsable.pdf" to "unparsable.pdf".toByteArray()
                )
            )
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertEquals(2, state.rows.size)
            assertEquals(listOf("unparsable.pdf"), state.unparsedFileNames)
            assertNull(state.error)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `manuellt rattad andel med svenskt decimalkomma importeras korrekt`() = runTest(dispatcher) {
        // Regression: fälten redigeras med KeyboardType.Decimal, som på ett svenskt
        // tangentbord ofta bara erbjuder komma — en rättelse med komma ska inte tyst göra
        // raden ej importerbar.
        findFundByIsinResult = nordeaFund
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            val transaction = state.rows.first().transaction
            vm.onEvent(ImportOrdersEvent.SharesTextChange(transaction, "17,5"))
            state = awaitItem()
            assertTrue(state.rows.first().readyToImport)

            vm.onEvent(ImportOrdersEvent.Import)
            state = awaitItem()
            while (!state.imported) state = awaitItem()

            assertEquals(17.5, addedTransactions.first().shares, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `import skapar fond och transaktion fran bekraftade rader`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            vm.onEvent(ImportOrdersEvent.Import)
            state = awaitItem()
            while (!state.imported) state = awaitItem()

            assertEquals(1, addedFunds.size)
            assertEquals("SE0003653302", addedFunds.first().isin)
            assertEquals(1, addedTransactions.size)
            val tx = addedTransactions.first()
            assertEquals(TransactionType.KOP, tx.type)
            assertEquals(16.9862, tx.shares, 1e-9)
            assertEquals(294.36, tx.pricePerShare, 1e-9)
            assertEquals(LocalDate.of(2020, 3, 13).toEpochDay(), tx.epochDay)
            // Avräkningsnotans datum är känt, aldrig en uppskattning (IMP-2, #222).
            assertFalse(tx.dateEstimated)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `nyligen kopt rad hamtar analyshistoriken tre ar bakat (issue 214)`() = runTest(dispatcher) {
        val days = TestDays()
        val purchase = days.today.minusDays(30)
        findFundByIsinResult = nordeaFund
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT.replace("2020-03-13", purchase.toString()) })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            awaitItemSkipping { it.loading || !it.switchReady }
            cancelAndIgnoreRemainingEvents()
        }
        days.assertForTestDay(refreshSinceCall) { today -> Triple("SE0003653302", "SE0003653302", FundAnalysisCalc.analysisHistoryStart(purchase, today)) }
    }

    @Test
    fun `matchad rad via ISIN triggar refreshSince, inte refresh`() = runTest(dispatcher) {
        // Regression för issue #19: till skillnad från ImportHoldingsViewModel hämtade det
        // här flödet tidigare aldrig någon kurs alls — en importerad fond fick ingen cachad
        // kurs förrän något annat råkade hämta den. fakePriceRepo.latestPrice returnerar
        // null som standard, dvs. fonden har ingen kurs sedan tidigare.
        findFundByIsinResult = nordeaFund
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertEquals(Triple("SE0003653302", "SE0003653302", LocalDate.of(2020, 3, 13)), refreshSinceCall)
            assertNull(refreshedFundId)
            assertFalse(state.rows.first().priceFetchFailed)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `matchad rad via Handelsbanken-katalogen triggar refresh, inte refreshSince`() = runTest(dispatcher) {
        val text = """
            Handelsbanken Fonder AB
            Handelsbanken Sverige (A1 SEK)
            ISIN: SE0000582033
            Text Belopp Kurs Andelar Saldo andelar
            In Självbetjäning 2020-03-13 5 000.00 294.36 16.9862 16.9862
        """.trimIndent()
        val vm = viewModel(PdfTextExtractor { text })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertEquals(handelsbankenFund.fundId, refreshedFundId)
            assertNull(refreshSinceCall)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `hoppar over kursuppdatering nar fonden redan har en aktuell cachad kurs`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        val priceRepoMedFarskKurs = object : FundPriceRepository by fakePriceRepo {
            override suspend fun latestPrice(fundId: String): FundPrice = FundPrice(fundId = fundId, epochDay = LocalDate.now().toEpochDay(), nav = 294.36, currency = "SEK")
        }
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT }, priceRepoMedFarskKurs)

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertNull(refreshedFundId)
            assertNull(refreshSinceCall)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `misslyckad kurshamtning markerar raden`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        val priceRepoMedMisslyckadHamtning = object : FundPriceRepository by fakePriceRepo {
            override suspend fun refreshSince(fundId: String, isin: String, since: LocalDate): Boolean {
                refreshSinceCall = Triple(fundId, isin, since)
                return false
            }
        }
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT }, priceRepoMedMisslyckadHamtning)

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertTrue(state.rows.first().priceFetchFailed)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `importen raknar om bytesplanen en gang, inte per rad`() = runTest(dispatcher) {
        // Varje skanning kostar en forcerad kursuppdatering plus källfrågor — en import med många
        // rader ska koalesceras till en (BYT-2).
        findFundByIsinResult = nordeaFund
        // Tre olika köp — likadana notor vore dubbletter av varandra och förvalda som bortvalda (IMP-11).
        val vm = viewModel(PdfTextExtractor { bytes -> String(bytes) })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(
                listOf("16", "17", "18").mapIndexed { index, shares ->
                    "nota${index + 1}.pdf" to NORDEA_TEXT.replace("16.9862 16.9862", "$shares.9862 $shares.9862").toByteArray()
                }
            )
            var state = awaitItemSkipping { it.loading || !it.switchReady }
            assertEquals(3, state.rows.size)
            assertTrue(state.rows.all { it.included })

            vm.onEvent(ImportOrdersEvent.Import)
            state = awaitItem()
            while (!state.imported) state = awaitItem()

            assertEquals(3, addedTransactions.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Bytesväljaren per rad (BYT-2/IMP-6, issue #144) ---

    private fun nota(fundName: String, isin: String, line: String) = """
        Fonder AB
        $fundName
        ISIN: $isin
        Text Belopp Kurs Andelar Saldo andelar
        $line
    """.trimIndent()

    private val saleNota = nota("Sverige Småbolag", "SE0004297927", "Ut Självbetjäning 2026-10-10 18 400.00 810.00 22.7160 0.0000")
    private val buyNota = nota("Global Indexnära", "SE0000581434", "In Självbetjäning 2026-10-13 18 400.00 438.46 41.9649 41.9649")
    private val otherBuyNota = nota("Annan fond", "SE0000000018", "In Självbetjäning 2026-10-13 5 000.00 100.00 50.0000 50.0000")

    private fun meta(isin: String, name: String, risk: Int) = testFundMetadata(isin = isin, name = name, totalFee = 0.5, managementFee = 0.5, risk = risk)

    private suspend fun setUpPlanAndFunds() {
        listOf(
            Fund(fundId = "SE0004297927", name = "Sverige Småbolag", isin = "SE0004297927"),
            Fund(fundId = "SE0000581434", name = "Global Indexnära", isin = "SE0000581434"),
            Fund(fundId = "SE0000000018", name = "Annan fond", isin = "SE0000000018")
        ).forEach { fundsByIsin[it.isin!!] = it }
        metadataRepo.metadataByIsin = mapOf(
            "SE0004297927" to meta("SE0004297927", "Sverige Småbolag", 5),
            "SE0000581434" to meta("SE0000581434", "Global Indexnära", 3)
        )
        preferences.setAccountType(AccountType.ISK_KF)
        suggestionRepo.records.value = listOf(
            SuggestionRecord(
                id = 42,
                suggestedAtEpochDay = LocalDate.now().toEpochDay(),
                planIndex = 0,
                sellIsin = "SE0004297927",
                buyIsin = "SE0000581434",
                sellNavAtSuggestion = 800.0,
                buyNavAtSuggestion = 430.0,
                switchValueKr = 18_400.0
            )
        )
    }

    /** Filerna som (namn, innehåll) — extraktorn ger tillbaka innehållet som text. */
    private fun files(vararg texts: String) = texts.mapIndexed { index, text -> "nota$index.pdf" to text.toByteArray() }

    @Test
    fun `saljen star fore kopen och kopet av forslagets kopfond avslutar bytet som saljraden startar`() = runTest(dispatcher) {
        setUpPlanAndFunds()
        val vm = viewModel(PdfTextExtractor { bytes -> String(bytes) })

        vm.uiState.test {
            awaitItem()
            // Köpet först i filordningen — importen visar och skriver ändå sälj före köp.
            vm.onFilesRead(files(buyNota, saleNota))
            var state = awaitItemSkipping { it.loading || !it.switchReady || it.rows.any { it.switchField == null } }

            assertEquals(listOf(TransactionType.SALJ, TransactionType.KOP), state.rows.map { it.transaction.type })
            assertEquals(SwitchOption.Decide(SwitchDecision.ForSuggestion(42, 3)), state.rows[0].switchField?.option)
            assertEquals(SwitchOption.Decide(SwitchDecision.ClosesWatchOfEntry(0)), state.rows[1].switchField?.option)
            assertEquals(
                SwitchOptionLabel.SaleRow("Sverige Småbolag"),
                state.rows[1].switchField?.selected?.label
            )
            assertTrue(state.hasSwitchQuestions)
            assertTrue(state.canImport)

            vm.onEvent(ImportOrdersEvent.Import)
            while (!state.imported) state = awaitItem()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(listOf(TransactionType.SALJ, TransactionType.KOP), addedTransactions.map { it.type })
        val watch = switchWatchRepo.watches.value.single()
        assertEquals(42L, watch.sourceRecordId)
        assertEquals(1L, watch.sellTransactionId)
        assertEquals(2L, watch.buyTransactionId)
        assertFalse(watch.isOpen)
        // Köpet var den föreslagna fonden — förslaget räknas som följt i Facit (SET-5).
        assertEquals(true, suggestionRepo.records.value.single().followed)
        assertEquals("en import, en omräkning", 1, scheduler.switchPlanScans)
    }

    @Test
    fun `ett kop av en annan fond efter en fristaende saljrad kraver svar innan importen tands`() = runTest(dispatcher) {
        setUpPlanAndFunds()
        suggestionRepo.records.value = emptyList()
        val vm = viewModel(PdfTextExtractor { bytes -> String(bytes) })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(files(saleNota, otherBuyNota))
            var state = awaitItemSkipping { it.loading || !it.switchReady || it.rows.any { it.switchField == null } }

            // Säljet utan planrad: "Inget byte" förvalt, köpet har inget att koppla till.
            assertEquals(SwitchOption.Decide(SwitchDecision.None), state.rows[0].switchField?.option)
            assertTrue(state.rows[1].switchField!!.hidden)

            vm.onEvent(ImportOrdersEvent.SwitchSelected(state.rows[0].transaction, SwitchOption.Decide(SwitchDecision.Standalone)))
            state = awaitItem()
            assertTrue(state.rows[1].switchField!!.unanswered)
            assertFalse(state.canImport)

            vm.onEvent(ImportOrdersEvent.SwitchSelected(state.rows[1].transaction, SwitchOption.Decide(SwitchDecision.ClosesWatchOfEntry(0))))
            state = awaitItem()
            assertTrue(state.canImport)

            vm.onEvent(ImportOrdersEvent.Import)
            while (!state.imported) state = awaitItem()
            cancelAndIgnoreRemainingEvents()
        }

        val watch = switchWatchRepo.watches.value.single()
        assertEquals(1L, watch.sellTransactionId)
        assertEquals(2L, watch.buyTransactionId)
        assertEquals("SE0000000018", watch.boughtIsin)
    }

    @Test
    fun `ja pa fragan om en okopplad bevakning kopplas i samma skrivning sa kopet i importen kan avsluta den`() = runTest(dispatcher) {
        // Bevakningen startades ur förslaget på Beslut; nu importeras säljet och köpet. Kopplingen
        // måste göras före köpet i samma pass — efteråt hade köpet redan stängt bevakningen.
        setUpPlanAndFunds()
        val watchId = switchWatchRepo.start(
            SwitchWatch(
                sellIsin = "SE0004297927",
                sellFundName = "Sverige Småbolag",
                soldAtEpochDay = LocalDate.of(2026, 10, 10).toEpochDay(),
                targetLevel = 3,
                sourceRecordId = 42,
                candidates = listOf(SwitchWatchCandidate(isin = "SE0000581434", name = "Global Indexnära"))
            )
        )
        val vm = viewModel(PdfTextExtractor { bytes -> String(bytes) })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(files(saleNota, buyNota))
            var state = awaitItemSkipping { it.loading || !it.switchReady || it.rows.any { it.switchField == null } }

            assertTrue(state.rows[0].switchField!!.unanswered)
            vm.onEvent(ImportOrdersEvent.SwitchSelected(state.rows[0].transaction, SwitchOption.LinkOtherDay(watchId)))
            state = awaitItem()
            assertEquals(SwitchOption.Decide(SwitchDecision.ClosesWatch(watchId)), state.rows[1].switchField?.option)
            assertTrue(state.canImport)

            vm.onEvent(ImportOrdersEvent.Import)
            while (!state.imported) state = awaitItem()
            assertEquals(0, state.linkFailedCount)
            cancelAndIgnoreRemainingEvents()
        }

        val watch = switchWatchRepo.watches.value.single()
        assertEquals(1L, watch.sellTransactionId)
        assertEquals(2L, watch.buyTransactionId)
        assertFalse(watch.isOpen)
        assertEquals(1, scheduler.switchPlanScans)
    }

    @Test
    fun `en koppling som inte kunde goras raknas i kvittot`() = runTest(dispatcher) {
        setUpPlanAndFunds()
        suggestionRepo.records.value = emptyList()
        val watchId = switchWatchRepo.start(
            SwitchWatch(sellIsin = "SE0004297927", sellFundName = "Sverige Småbolag", soldAtEpochDay = LocalDate.of(2026, 10, 10).toEpochDay(), targetLevel = 3)
        )
        switchWatchRepo.linkResult = false
        val vm = viewModel(PdfTextExtractor { bytes -> String(bytes) })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(files(saleNota))
            var state = awaitItemSkipping { it.loading || !it.switchReady || it.rows.any { it.switchField == null } }
            vm.onEvent(ImportOrdersEvent.SwitchSelected(state.rows[0].transaction, SwitchOption.LinkOtherDay(watchId)))
            state = awaitItem()

            vm.onEvent(ImportOrdersEvent.Import)
            while (!state.imported) state = awaitItem()
            assertEquals(1, state.linkFailedCount)
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(1, addedTransactions.size)
        assertEquals(null, switchWatchRepo.watches.value.single().sellTransactionId)
    }

    @Test
    fun `ett kop som pekar pa en bortvald saljrad blir inget byte`() = runTest(dispatcher) {
        setUpPlanAndFunds()
        val vm = viewModel(PdfTextExtractor { bytes -> String(bytes) })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(files(saleNota, buyNota))
            var state = awaitItemSkipping { it.loading || !it.switchReady || it.rows.any { it.switchField == null } }

            vm.onEvent(ImportOrdersEvent.IncludedChange(state.rows[0].transaction, false))
            state = awaitItem()
            assertNull(state.rows[0].switchField)
            assertTrue(state.rows[1].switchField!!.hidden)

            vm.onEvent(ImportOrdersEvent.Import)
            while (!state.imported) state = awaitItem()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(listOf(TransactionType.KOP), addedTransactions.map { it.type })
        assertTrue(switchWatchRepo.watches.value.isEmpty())
    }

    @Test
    fun `ett kop som pekar pa en saljrad som inte kan importeras slacker importen tills raden ratts`() = runTest(dispatcher) {
        // Frågorna och importen räknas över samma rader — ett besvarat avslut får aldrig tyst bli
        // "Inget byte" för att säljraden hoppas över (granskning #144).
        setUpPlanAndFunds()
        val vm = viewModel(PdfTextExtractor { bytes -> String(bytes) })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(files(saleNota, buyNota))
            var state = awaitItemSkipping { it.loading || !it.switchReady || it.rows.any { it.switchField == null } }
            val sale = state.rows[0].transaction
            assertEquals(SwitchOption.Decide(SwitchDecision.ClosesWatchOfEntry(0)), state.rows[1].switchField?.option)

            vm.onEvent(ImportOrdersEvent.SharesTextChange(sale, ""))
            state = awaitItem()
            assertFalse(state.canImport)
            assertTrue(state.switchSaleRowSkipped(state.rows[1]))

            vm.onEvent(ImportOrdersEvent.SharesTextChange(sale, "22,716"))
            state = awaitItem()
            assertTrue(state.canImport)
            assertFalse(state.switchSaleRowSkipped(state.rows[1]))
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Avanzas transaktionsexport (IMP-10) och dubbletter (IMP-11), issue #305 ---

    /** Påhittad export med Avanzas struktur, se AvanzaTransactionsParserTest. */
    private val avanzaXlsx: ByteArray = checkNotNull(javaClass.getResource("/imports/avanza-transaktioner.xlsx")).readBytes()

    private val testfond = Fund(fundId = "SE0000000301", name = "Testfond Global Index A", isin = "SE0000000301")
    private val exempelbolaget = Fund(fundId = "SE0000000302", name = "Exempelbolaget B", isin = "SE0000000302")

    /** Avanzas export ska aldrig gå till PDF-läsaren. */
    private val noPdf = PdfTextExtractor { error("inte en PDF") }

    private val csvHeader = "Datum;Konto;Typ av transaktion;Värdepapper/beskrivning;Antal;Kurs;Belopp;Transaktionsvaluta;Courtage;Valutakurs;Instrumentvaluta;ISIN;Resultat"

    @Test
    fun `avanzas xlsx ger kopen och saljet och redovisar overhoppade rader per typ`() = runTest(dispatcher) {
        fundsByIsin += listOf(testfond, exempelbolaget).associateBy { it.isin!! }
        val vm = viewModel(noPdf)

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("transaktioner.xlsx" to avanzaXlsx))
            val state = awaitItemSkipping { it.loading || !it.switchReady }

            assertNull(state.error)
            assertEquals(listOf(TransactionType.SALJ, TransactionType.KOP, TransactionType.KOP), state.rows.map { it.transaction.type })
            assertEquals(listOf(testfond, testfond, exempelbolaget), state.rows.map { it.matchedFund })
            assertEquals("87,2519", state.rows[1].sharesText)
            assertEquals(LocalDate.of(2026, 11, 3), state.rows[1].date)
            assertTrue(state.unparsedFileNames.isEmpty())
            val skipped = state.skippedRows.single()
            assertEquals("transaktioner.xlsx", skipped.fileName)
            assertEquals(mapOf("Insättning" to 2, "Utdelning" to 1), skipped.countsByType)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `csv och pdf i samma val ger rader ur bada och courtaget sparas som avgift`() = runTest(dispatcher) {
        fundsByIsin += listOf(nordeaFund, exempelbolaget).associateBy { it.isin!! }
        val csv = "$csvHeader\n2026-11-05;9100002;Köp;Exempelbolaget B;10;250,5;-2 506,50;SEK;1,50;;SEK;SE0000000302;\n"
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0), "transaktioner.csv" to csv.toByteArray()))
            var state = awaitItemSkipping { it.loading || !it.switchReady }
            assertEquals(setOf("SE0003653302", "SE0000000302"), state.rows.map { it.transaction.isin }.toSet())
            assertTrue(state.skippedRows.isEmpty())

            vm.onEvent(ImportOrdersEvent.Import)
            state = awaitItem()
            while (!state.imported) state = awaitItem()

            val avanzaBuy = addedTransactions.single { it.fundId == "SE0000000302" }
            assertEquals(1.5, avanzaBuy.fee, 1e-9)
            assertEquals(10.0, avanzaBuy.shares, 1e-9)
            assertEquals(0.0, addedTransactions.single { it.fundId == "SE0003653302" }.fee, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** Avanzas avräkningsnota: sidtexten har bara rubrikerna, värdena står i formulärfälten (IMP-12). Påhittade värden. */
    private val avanzaNota = object : PdfTextExtractor {
        override suspend fun extractText(bytes: ByteArray): String = "Avanza Bank AB\nAvräkningsnota\nVärdepapper ISIN"
        override suspend fun extract(bytes: ByteArray) = PdfContent(
            extractText(bytes),
            mapOf(
                "instrument_headline" to "Enligt uppdrag har vi för Er räkning köpt följande värdepapper:",
                "instrument_name" to "Exempelbolaget B",
                "isin_number" to "SE0000000302",
                "business_date" to "2026-11-05",
                "sum_2_label" to "Courtage (SEK)",
                "sum_2_value" to "1,50",
                "instrument_1_label" to "Antal",
                "instrument_3_label" to "Kurs",
                "instrument_4_label" to "Valuta",
                "instrument_1_1_value" to "10",
                "instrument_3_1_value" to "250,50",
                "instrument_4_1_value" to "SEK"
            )
        )
    }

    @Test
    fun `avanzas avrakningsnota ger kopet med courtaget som avgift`() = runTest(dispatcher) {
        fundsByIsin += exempelbolaget.isin!! to exempelbolaget
        val vm = viewModel(avanzaNota)

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to "%PDF-1.7".toByteArray()))
            var state = awaitItemSkipping { it.loading || !it.switchReady }
            val row = state.rows.single()
            assertEquals(exempelbolaget, row.matchedFund)
            assertEquals(LocalDate.of(2026, 11, 5), row.date)
            assertEquals("10", row.sharesText)
            assertEquals("250,50", row.priceText)
            assertTrue(state.unparsedFileNames.isEmpty())

            vm.onEvent(ImportOrdersEvent.Import)
            state = awaitItem()
            while (!state.imported) state = awaitItem()

            assertEquals(1.5, addedTransactions.single { it.fundId == "SE0000000302" }.fee, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett kop som redan skrivits in for hand ar forvalt som bortvalt och markt`() = runTest(dispatcher) {
        fundsByIsin += listOf(testfond, exempelbolaget).associateBy { it.isin!! }
        fakeTransactionRepo.funds.value = listOf(testfond)
        // Inskrivet för hand med två decimaler — exporten har fyra.
        fakeTransactionRepo.addTransaction(
            Transaction(fundId = testfond.fundId, type = TransactionType.KOP, epochDay = LocalDate.of(2026, 11, 3).toEpochDay(), shares = 87.25, pricePerShare = 123.45)
        )
        val vm = viewModel(noPdf)

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("transaktioner.xlsx" to avanzaXlsx))
            val state = awaitItemSkipping { it.loading || !it.switchReady }

            val buy = state.rows.single { it.transaction.type == TransactionType.KOP && it.transaction.isin == "SE0000000301" }
            assertTrue(buy.alreadyExists)
            assertFalse(buy.included)
            assertEquals(listOf(true, true), state.rows.filter { it !== buy }.map { it.included })
            assertTrue(state.rows.filter { it !== buy }.none { it.alreadyExists })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `samma fil importerad igen ar helt forvald som bortvald och kan kryssas i`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        val first = viewModel(PdfTextExtractor { NORDEA_TEXT })
        first.uiState.test {
            awaitItem()
            first.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }
            assertFalse(state.rows.single().alreadyExists)
            first.onEvent(ImportOrdersEvent.Import)
            while (!state.imported) state = awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(1, addedTransactions.size)

        val again = viewModel(PdfTextExtractor { NORDEA_TEXT })
        again.uiState.test {
            awaitItem()
            again.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }
            val row = state.rows.single()
            assertTrue(row.alreadyExists)
            assertFalse(row.included)
            assertFalse(state.canImport)

            // Ett verkligt köp till samma dag, antal och kurs: användaren kryssar i raden.
            again.onEvent(ImportOrdersEvent.IncludedChange(row.transaction, true))
            state = awaitItemSkipping { !it.canImport }
            assertTrue(state.rows.single().alreadyExists)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `byte av fond flyttar markningen utan att andra krysset`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        fakeTransactionRepo.addTransaction(
            Transaction(fundId = nordeaFund.fundId, type = TransactionType.KOP, epochDay = LocalDate.of(2020, 3, 13).toEpochDay(), shares = 16.9862, pricePerShare = 294.36)
        )
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }
            val row = state.rows.single()
            assertTrue(row.alreadyExists)

            vm.onEvent(ImportOrdersEvent.FundOverride(row.transaction, handelsbankenFund))
            state = awaitItemSkipping { it.rows.single().alreadyExists }
            assertFalse(state.rows.single().included)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en avanza-fil med bara overhoppade rader ger inget lasfel utan redovisar raderna`() = runTest(dispatcher) {
        val csv = "$csvHeader\n2026-11-02;9100001;Insättning;Insättning;;;50000;SEK;;;;;\n"
        val vm = viewModel(noPdf)

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("transaktioner.csv" to csv.toByteArray()))
            val state = awaitItemSkipping { it.loading || !it.switchReady }

            assertNull(state.error)
            assertTrue(state.noOrdersOnlySkipped)
            assertEquals(mapOf("Insättning" to 1), state.skippedRows.single().countsByType)
            assertTrue(state.unparsedFileNames.isEmpty())
            assertFalse(state.canImport)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en csv utan csv-andelse kanns igen pa rubrikraden`() = runTest(dispatcher) {
        fundsByIsin += exempelbolaget.isin!! to exempelbolaget
        val csv = "$csvHeader\n2026-11-05;9100002;Köp;Exempelbolaget B;10;250,5;-2 506,50;SEK;1,50;;SEK;SE0000000302;\n"
        val vm = viewModel(noPdf)

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("transaktioner" to csv.toByteArray()))
            val state = awaitItemSkipping { it.loading || !it.switchReady }

            assertEquals("SE0000000302", state.rows.single().transaction.isin)
            assertTrue(state.unparsedFileNames.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en andrad rad kontrolleras igen utan att krysset andras`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        fakeTransactionRepo.addTransaction(
            Transaction(fundId = nordeaFund.fundId, type = TransactionType.KOP, epochDay = LocalDate.of(2020, 3, 13).toEpochDay(), shares = 17.5, pricePerShare = 294.36)
        )
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }
            val row = state.rows.single()
            assertFalse(row.alreadyExists)
            assertTrue(row.included)

            // Antalet rättas till det sparade köpets: raden märks, men förblir ikryssad.
            vm.onEvent(ImportOrdersEvent.SharesTextChange(row.transaction, "17,5"))
            state = awaitItemSkipping { !it.rows.single().alreadyExists }
            assertTrue(state.rows.single().included)

            vm.onEvent(ImportOrdersEvent.PriceTextChange(row.transaction, "300"))
            state = awaitItemSkipping { it.rows.single().alreadyExists }
            assertTrue(state.rows.single().included)

            vm.onEvent(ImportOrdersEvent.PriceTextChange(row.transaction, "294,36"))
            awaitItemSkipping { !it.rows.single().alreadyExists }
            vm.onEvent(ImportOrdersEvent.DateChange(row.transaction, LocalDate.of(2020, 3, 16)))
            state = awaitItemSkipping { it.rows.single().alreadyExists }
            assertTrue(state.rows.single().included)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `samma nota vald tva ganger ar en dubblett och filerna med samma namn kolliderar inte`() = runTest(dispatcher) {
        findFundByIsinResult = nordeaFund
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("nota.pdf" to ByteArray(0), "nota.pdf" to ByteArray(0)))
            var state = awaitItemSkipping { it.loading || !it.switchReady }

            assertEquals(2, state.rows.size)
            assertEquals(listOf(0, 1), state.rows.map { it.transaction.sourceFileIndex })
            assertTrue(state.rows[0].transaction != state.rows[1].transaction)
            assertEquals(listOf(false, true), state.rows.map { it.alreadyExists })
            assertEquals(listOf(true, false), state.rows.map { it.included })

            // Ett kryss på den andra raden rör bara den.
            vm.onEvent(ImportOrdersEvent.IncludedChange(state.rows[1].transaction, true))
            state = awaitItemSkipping { !it.rows[1].included }
            assertEquals(listOf(true, true), state.rows.map { it.included })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en xlsx utan avanzas rubriker raknas som otolkbar`() = runTest(dispatcher) {
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write("<worksheet><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>ISIN</t></is></c></row></sheetData></worksheet>".toByteArray())
            zip.closeEntry()
        }
        findFundByIsinResult = nordeaFund
        val vm = viewModel(PdfTextExtractor { NORDEA_TEXT })

        vm.uiState.test {
            awaitItem()
            vm.onFilesRead(listOf("innehav.xlsx" to bytes.toByteArray(), "nota.pdf" to ByteArray(0)))
            val state = awaitItemSkipping { it.loading || !it.switchReady }

            assertEquals(listOf("innehav.xlsx"), state.unparsedFileNames)
            assertEquals(1, state.rows.size)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
