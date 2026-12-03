package se.kodhast.fonder.data.room

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import se.kodhast.fonder.data.room.daos.FundExposureDao
import se.kodhast.fonder.data.room.entities.FundExposureEntity
import se.kodhast.fonder.domain.model.ExposureKind

/** DAO-rundtur för [FundExposureDao] (issue #307) — samma mönster som [FundMetadataDaoTest]. */
@RunWith(AndroidJUnit4::class)
class FundExposureDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: FundExposureDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).build()
        dao = db.fundExposureDao()
    }

    @After
    fun tearDown() = db.close()

    private fun row(isin: String, kind: ExposureKind, key: String, weight: Double, date: Long? = 20_787) = FundExposureEntity(isin, kind.name, key, "Post $key", weight, date)

    @Test
    fun replaceForFund_skriver_poster_och_hamtdag_och_lases_per_fond() = runTest {
        dao.replaceForFund("SE1", listOf(row("SE1", ExposureKind.HOLDING, "3323", 0.0652), row("SE1", ExposureKind.COUNTRY, "US", 0.72, date = null)), 20_789)
        dao.replaceForFund("SE2", emptyList(), 20_780)

        val all = dao.observeAll().first().associateBy { it.fetch.fundIsin }
        assertEquals(setOf("SE1", "SE2"), all.keys)
        assertEquals(20_789L, all.getValue("SE1").fetch.fetchedAtEpochDay)
        val us = all.getValue("SE1").rows.single { it.key == "US" }
        assertEquals(0.72, us.weight, 1e-12)
        assertNull(us.portfolioDateEpochDay)
        assertEquals(ExposureKind.COUNTRY, us.toDomain()!!.kind)
        // Hämtad utan uppgift: fonden finns, utan poster.
        assertTrue(all.getValue("SE2").rows.isEmpty())
        assertEquals(listOf(20_780L), dao.getFetches(listOf("SE2", "SE9")).map { it.fetchedAtEpochDay })
    }

    @Test
    fun replaceForFund_ersatter_bara_den_fondens_poster() = runTest {
        dao.replaceForFund("SE1", listOf(row("SE1", ExposureKind.HOLDING, "3323", 0.06), row("SE1", ExposureKind.HOLDING, "3873", 0.05)), 20_700)
        dao.replaceForFund("SE2", listOf(row("SE2", ExposureKind.HOLDING, "3323", 0.08)), 20_700)

        dao.replaceForFund("SE1", listOf(row("SE1", ExposureKind.HOLDING, "3323", 0.07)), 20_789)

        val byFund = dao.getByIsins(listOf("SE1", "SE2")).associateBy { it.fetch.fundIsin }
        assertEquals(listOf("3323"), byFund.getValue("SE1").rows.map { it.key })
        assertEquals(0.07, byFund.getValue("SE1").rows.single().weight, 1e-12)
        assertEquals(20_789L, byFund.getValue("SE1").fetch.fetchedAtEpochDay)
        assertEquals(0.08, byFund.getValue("SE2").rows.single().weight, 1e-12)
    }

    @Test
    fun recordFailedAttempt_raknar_upp_och_behaller_poster_tills_en_lyckad_hamtning_nollstaller() = runTest {
        dao.replaceForFund("SE1", listOf(row("SE1", ExposureKind.HOLDING, "apple", 0.06)), 20_700)

        dao.recordFailedAttempt("SE1", 20_788)
        dao.recordFailedAttempt("SE1", 20_789)

        val failed = dao.getByIsins(listOf("SE1")).single()
        assertEquals(2, failed.fetch.failedAttempts)
        assertEquals(20_789L, failed.fetch.lastAttemptEpochDay)
        assertEquals(20_700L, failed.fetch.fetchedAtEpochDay)
        assertEquals(listOf("apple"), failed.rows.map { it.key })

        dao.replaceForFund("SE1", emptyList(), 20_790)
        val reset = dao.getFetches(listOf("SE1")).single()
        assertEquals(0, reset.failedAttempts)
        assertEquals(20_790L, reset.lastAttemptEpochDay)
    }

    @Test
    fun en_okand_sort_i_tabellen_hoppas_over_vid_lasning() = runTest {
        dao.replaceForFund("SE1", listOf(FundExposureEntity("SE1", "FRAMTIDA_SORT", "X", "X", 0.1, null)), 20_789)

        assertNull(dao.getByIsins(listOf("SE1")).single().rows.single().toDomain())
    }
}
