package se.kodhast.fonder.data.room

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import se.kodhast.fonder.data.room.entities.FundEntity
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType

/**
 * Migration 22→23 (issue #304): `funds.instrumentType` (`NOT NULL DEFAULT 'FUND'`) och
 * `funds.manualFeePercent` (nullbar, avgiften angiven av användaren i procent).
 *
 * Bevisar att varje befintlig kolumn i fonderna — med icke-defaultvärden: ISIN, fondlista-kod och en
 * annan valuta, och båda nullbara kolumnerna i båda lägena — är orörd, att gamla rader blir vanliga
 * fonder **utan** angiven avgift, att defaulten respektive nullbarheten står i tabellen, och att
 * kolumnerna går att skriva efteråt. Transaktionerna rörs inte. Version 22:s schema läses ur den
 * incheckade, frysta `schemas/…/22.json` ([exportedSchemaStatements]).
 */
@RunWith(AndroidJUnit4::class)
class Migration2223Test {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "migration2223-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun migration_22_23_ger_gamla_fonder_typen_FUND_och_ingen_angiven_avgift() = runTest {
        context.createLegacyDatabase(dbName, version = 22, schema = exportedSchemaStatements(22)) { db ->
            db.execSQL(
                "INSERT INTO funds (fundId, name, currency, isin, fondlistaFundId) VALUES " +
                    "('SHB0000911', 'Testfond Global', 'SEK', 'SE0000709123', 'F911'), " +
                    "('LU0000000017', 'Testfond Guld', 'USD', 'LU0000000017', NULL), " +
                    "('SHB0000912', 'Testfond utan koder', 'EUR', NULL, NULL)"
            )
            db.execSQL(
                "INSERT INTO transactions (id, fundId, type, epochDay, shares, pricePerShare, fee, dateEstimated) VALUES " +
                    "(41, 'SHB0000911', 'KOP', 20120, 14.75, 233.4, 19.0, 1)"
            )
        }

        val db = context.openMigratedDatabase(dbName)
        val dao = db.fundDao()

        val funds = dao.getAll().map { it.toDomain() }.associateBy { it.fundId }
        assertEquals(
            Fund(fundId = "SHB0000911", name = "Testfond Global", currency = "SEK", isin = "SE0000709123", fondlistaFundId = "F911"),
            funds.getValue("SHB0000911")
        )
        assertEquals(
            Fund(fundId = "LU0000000017", name = "Testfond Guld", currency = "USD", isin = "LU0000000017", fondlistaFundId = null),
            funds.getValue("LU0000000017")
        )
        assertEquals(Fund(fundId = "SHB0000912", name = "Testfond utan koder", currency = "EUR"), funds.getValue("SHB0000912"))

        // De nya kolumnerna: vanliga fonder utan angiven avgift — aldrig en påhittad avgift (0).
        assertEquals(List(3) { InstrumentType.FUND }, funds.values.map { it.instrumentType })
        assertEquals(List(3) { null }, funds.values.map { it.manualFeePercent })
        db.openHelper.readableDatabase.query("PRAGMA table_info('funds')").use { cursor ->
            val columns = generateSequence { if (cursor.moveToNext()) cursor.getString(1) to (cursor.getInt(3) to cursor.getString(4)) else null }.toMap()
            assertEquals(1 to "'FUND'", columns["instrumentType"])
            assertEquals(0 to null, columns["manualFeePercent"])
        }

        // Transaktionerna är orörda.
        val tx = db.transactionDao().getAll().single().toDomain()
        assertEquals(41L, tx.id)
        assertEquals("SHB0000911", tx.fundId)
        assertEquals(14.75, tx.shares, 1e-9)
        assertEquals(true, tx.dateEstimated)

        // Kolumnerna går att skriva efter migreringen: en ETF och en angiven avgift som sätts och rensas.
        dao.upsert(FundEntity(fundId = "IE000ETF0001", name = "Testindex ETF", currency = "SEK", isin = "IE000ETF0001", instrumentType = "ETF"))
        dao.setManualFeePercent("IE000ETF0001", 0.2)
        val etf = dao.getByFundId("IE000ETF0001")!!.toDomain()
        assertEquals(InstrumentType.ETF, etf.instrumentType)
        assertEquals(0.2, etf.manualFeePercent!!, 1e-12)
        dao.setManualFeePercent("IE000ETF0001", null)
        assertNull(dao.getByFundId("IE000ETF0001")!!.manualFeePercent)
        assertEquals("F911", dao.getByFundId("SHB0000911")!!.fondlistaFundId)

        db.close()
    }
}
