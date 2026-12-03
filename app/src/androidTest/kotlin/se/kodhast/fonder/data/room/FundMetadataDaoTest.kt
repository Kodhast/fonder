package se.kodhast.fonder.data.room

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import se.kodhast.fonder.data.room.daos.FundMetadataDao
import se.kodhast.fonder.data.room.entities.FundMetadataEntity

/** DAO-rundtur för [FundMetadataDao] (KRAVLISTA TP-21, issue #57) — samma mönster som [FxRateDaoTest]. */
@RunWith(AndroidJUnit4::class)
class FundMetadataDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: FundMetadataDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).build()
        dao = db.fundMetadataDao()
    }

    @After
    fun tearDown() = db.close()

    private fun entity(
        isin: String,
        name: String = isin,
        availableAtHandelsbanken: Boolean? = null
    ) = FundMetadataEntity(
        isin = isin, name = name, orderbookId = isin, totalFee = 0.21, managementFee = 0.2,
        category = "Sverige", fundType = "EQUITY_FUND", companyName = "Länsförsäkringar", risk = 4,
        indexFund = true, startDateEpochDay = 12000, minimumBuy = 100.0,
        tagsJson = """[{"title":"Sverige","category":"COMMON_REGION"}]""",
        availableAtHandelsbanken = availableAtHandelsbanken, availabilityResolvedAtEpochDay = null,
        fetchedAtEpochDay = 20000
    )

    @Test
    fun `upsert och getByIsin rundtur`() = runTest {
        dao.upsert(entity("SE1", name = "Fond Ett"))

        val loaded = dao.getByIsin("SE1")

        assertEquals("Fond Ett", loaded?.name)
        assertEquals(0.21, loaded?.totalFee ?: -1.0, 1e-9)
        assertEquals("Sverige", loaded?.category)
        assertTrue(loaded?.indexFund ?: false)
    }

    @Test
    fun `getByIsin ar null for okand isin`() = runTest {
        assertNull(dao.getByIsin("OKAND"))
    }

    @Test
    fun `upsertAll skriver flera rader och getAll laser tillbaka alla`() = runTest {
        dao.upsertAll(listOf(entity("SE1"), entity("SE2")))

        val all = dao.getAll()

        assertEquals(2, all.size)
        assertEquals(setOf("SE1", "SE2"), all.map { it.isin }.toSet())
    }

    @Test
    fun `upsert ersatter befintlig rad for samma isin`() = runTest {
        dao.upsert(entity("SE1", availableAtHandelsbanken = null))
        dao.upsert(entity("SE1", availableAtHandelsbanken = true))

        val all = dao.getAll()

        assertEquals(1, all.size)
        assertEquals(true, all.first().availableAtHandelsbanken)
    }

    @Test
    fun `deleteAll tommer tabellen`() = runTest {
        dao.upsert(entity("SE1"))

        dao.deleteAll()

        assertTrue(dao.getAll().isEmpty())
    }

    // --- Persisterad jämförelse (HEM-6, issue #61) ---

    @Test
    fun `clearComparisons gor alla jamforelser till aldrig sokta och ror inget annat`() = runTest {
        // SET-13 (issue #308): ett byte av bank gör jämförelserna inaktuella; köpbarheten hos Handelsbanken och
        // metadatan står kvar.
        dao.upsert(
            entity("SE1", availableAtHandelsbanken = true).copy(
                cheapestAlternativeIsin = "SE2",
                cheapestAlternativeFee = 0.1,
                shownAlternativeIsinsJson = """["SE2","SE3"]""",
                comparisonResolvedAtEpochDay = 20_100,
                developmentOneYear = 0.08
            )
        )
        dao.upsert(entity("SE2"))

        dao.clearComparisons()

        val row = dao.getByIsin("SE1")!!
        assertNull(row.cheapestAlternativeIsin)
        assertNull(row.cheapestAlternativeFee)
        assertEquals("[]", row.shownAlternativeIsinsJson)
        assertNull(row.comparisonResolvedAtEpochDay)
        assertEquals(true, row.availableAtHandelsbanken)
        assertEquals(0.08, row.developmentOneYear ?: -1.0, 1e-9)
        assertEquals(0.21, row.totalFee ?: -1.0, 1e-9)
        assertEquals(2, dao.getAll().size)
    }

    @Test
    fun `jamforelsefalten ar null som standard - aldrig sokt`() = runTest {
        dao.upsert(entity("SE1"))

        val loaded = dao.getByIsin("SE1")

        assertNull(loaded?.cheapestAlternativeIsin)
        assertNull(loaded?.cheapestAlternativeFee)
        assertNull(loaded?.comparisonResolvedAtEpochDay)
    }

    @Test
    fun `sokt utan traff sparas som datum satt men isin null`() = runTest {
        dao.upsert(entity("SE1").copy(comparisonResolvedAtEpochDay = 20100))

        val loaded = dao.getByIsin("SE1")

        assertNull(loaded?.cheapestAlternativeIsin)
        assertEquals(20100L, loaded?.comparisonResolvedAtEpochDay)
    }

    @Test
    fun `sokt med traff rundtur pa alla tre falten`() = runTest {
        dao.upsert(
            entity("SE1").copy(
                cheapestAlternativeIsin = "SE2",
                cheapestAlternativeFee = 0.21,
                comparisonResolvedAtEpochDay = 20100
            )
        )

        val loaded = dao.getByIsin("SE1")

        assertEquals("SE2", loaded?.cheapestAlternativeIsin)
        assertEquals(0.21, loaded?.cheapestAlternativeFee ?: -1.0, 1e-9)
        assertEquals(20100L, loaded?.comparisonResolvedAtEpochDay)
    }

    @Test
    fun `listan over visade alternativ gar rundturen och defaultar till tom`() = runTest {
        // Issue #93: facit spelar in ett råd per visat alternativ, så ordningen är en del av
        // datat — den är kortets rangordning (störst årsbesparing först), inte en mängd.
        dao.upsert(entity("SE1"))
        assertEquals(emptyList<String>(), dao.getByIsin("SE1")!!.toDomain().shownAlternativeIsins)

        dao.upsert(entity("SE1").copy(shownAlternativeIsinsJson = """["SE2","SE3","SE4"]"""))

        assertEquals(listOf("SE2", "SE3", "SE4"), dao.getByIsin("SE1")!!.toDomain().shownAlternativeIsins)
    }

    @Test
    fun `trasig json i listan lases som tom i stallet for att krascha`() = runTest {
        dao.upsert(entity("SE1").copy(shownAlternativeIsinsJson = "inte json"))

        assertEquals(emptyList<String>(), dao.getByIsin("SE1")!!.toDomain().shownAlternativeIsins)
    }

    // --- Risknivå per fondnamn (UI-10, issue #85) ---

    @Test
    fun `getKnownRisks ger namn och risknniva for rader med kand risk`() = runTest {
        dao.upsertAll(listOf(entity("SE1", name = "Fond Ett"), entity("SE2", name = "Fond Tva")))

        val risks = dao.getKnownRisks()

        assertEquals(setOf("Fond Ett" to 4, "Fond Tva" to 4), risks.map { it.name to it.risk }.toSet())
    }

    @Test
    fun `getKnownRisks utelamnar rader utan risknniva i stallet for att ge noll`() = runTest {
        dao.upsertAll(listOf(entity("SE1", name = "Fond Ett"), entity("SE2", name = "Fond Tva").copy(risk = null)))

        val risks = dao.getKnownRisks()

        assertEquals(listOf("Fond Ett"), risks.map { it.name })
    }
}
