package se.kodhast.fonder.data.room

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import se.kodhast.fonder.data.room.entities.FundExposureEntity
import se.kodhast.fonder.domain.model.ExposureKind
import se.kodhast.fonder.domain.model.InstrumentType

/**
 * Migration 23→24 (issue #307): `fund_exposures` och `fund_exposure_fetches` — fondernas innehav,
 * länder och branscher ur Avanza, cache utanför backupen.
 *
 * Bevisar att befintlig data — fonden med ISIN och en ETF med angiven avgift, köpet, kursen, växelkursen
 * och fondmetadatans `orderbookId` (som innehavsuppslaget läser) — är orörd, att de nya tabellerna är
 * tomma (ingen fond ser hämtad ut), och att de går att skriva och läsa efteråt. Version 23:s schema läses
 * ur den incheckade, frysta `schemas/…/23.json` ([exportedSchemaStatements]).
 */
@RunWith(AndroidJUnit4::class)
class Migration2324Test {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "migration2324-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun migration_23_24_skapar_tomma_innehavstabeller_utan_att_rora_befintlig_data() = runTest {
        context.createLegacyDatabase(dbName, version = 23, schema = exportedSchemaStatements(23)) { db ->
            insertFundWithPriceAndFxRate(db)
            db.execSQL(
                "INSERT INTO funds (fundId, name, currency, isin, fondlistaFundId, instrumentType, manualFeePercent) VALUES " +
                    "('IE0000000003', 'Testindex ETF', 'SEK', 'IE0000000003', NULL, 'ETF', 0.2)"
            )
            db.execSQL(
                "INSERT INTO fund_metadata (isin, name, orderbookId, totalFee, managementFee, category, fundType, companyName, risk, " +
                    "indexFund, startDateEpochDay, minimumBuy, tagsJson, availableAtHandelsbanken, availabilityResolvedAtEpochDay, " +
                    "fetchedAtEpochDay, shownAlternativeIsinsJson) VALUES " +
                    "('SE0000582033', 'Testfond Amerika', '878733', 0.6, 0.5, 'USA', 'EQUITY_FUND', 'Fondbolaget AB', 5, 0, 12000, 100.0, " +
                    "'[]', 1, 20600, 20650, '[]')"
            )
        }

        val db = context.openMigratedDatabase(dbName)

        db.assertFundWithPriceAndFxRateUntouched()
        val etf = db.fundDao().getByFundId("IE0000000003")!!.toDomain()
        assertEquals(InstrumentType.ETF, etf.instrumentType)
        assertEquals(0.2, etf.manualFeePercent!!, 1e-12)
        val metadata = db.fundMetadataDao().getByIsin("SE0000582033")!!
        assertEquals("878733", metadata.orderbookId)
        assertEquals(true, metadata.availableAtHandelsbanken)

        // De nya tabellerna är tomma: ingen fond ser hämtad ut, så workern hämtar alla.
        val dao = db.fundExposureDao()
        assertTrue(dao.observeAll().first().isEmpty())
        assertTrue(dao.getFetches(listOf("SE0000582033", "IE0000000003")).isEmpty())

        // De går att skriva och läsa efter migreringen.
        dao.replaceForFund(
            "SE0000582033",
            listOf(FundExposureEntity("SE0000582033", ExposureKind.HOLDING.name, "3323", "Apple", 0.0652, 20_787)),
            fetchedAtEpochDay = 20_789
        )
        dao.replaceForFund("IE0000000003", emptyList(), fetchedAtEpochDay = 20_789)
        val stored = dao.getByIsins(listOf("SE0000582033", "IE0000000003")).associateBy { it.fetch.fundIsin }
        assertEquals(0.0652, stored.getValue("SE0000582033").rows.single().weight, 1e-12)
        assertTrue(stored.getValue("IE0000000003").rows.isEmpty())
        assertEquals(20_789L, stored.getValue("IE0000000003").fetch.fetchedAtEpochDay)

        // Försöksspårningen: hämtdagen nullbar, försöken NOT NULL DEFAULT 0, försöksdagen nullbar.
        db.openHelper.readableDatabase.query("PRAGMA table_info('fund_exposure_fetches')").use { cursor ->
            val columns = generateSequence { if (cursor.moveToNext()) cursor.getString(1) to (cursor.getInt(3) to cursor.getString(4)) else null }.toMap()
            assertEquals(0 to null, columns["fetchedAtEpochDay"])
            assertEquals(1 to "0", columns["failedAttempts"])
            assertEquals(0 to null, columns["lastAttemptEpochDay"])
        }
        dao.recordFailedAttempt("SE0000000005", attemptEpochDay = 20_790)
        val failed = dao.getFetches(listOf("SE0000000005")).single()
        assertEquals(null, failed.fetchedAtEpochDay)
        assertEquals(1, failed.failedAttempts)
        assertEquals(20_790L, failed.lastAttemptEpochDay)

        db.close()
    }
}
