package se.kodhast.fonder.data.repository

import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.SwitchWatchCandidateSource
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc
import se.kodhast.fonder.testing.TestFonderData

/**
 * Kopplingen mellan en bevakning utan känd transaktion och säljtransaktionen i Firestore (ADR-002,
 * #341 steg C; ersätter `RoomSwitchWatchRepositoryTest`, mot db-bibliotekets fejk) (BYT-1/SLD-5, issue #143): bara **samma** säljdag hittas, och kopplingen rör varken säljdagen
 * eller kandidaternas ankrade nollpunkt — den kan inte återskapas (ANA-12). Utgången eller inte
 * avgör use caset ([se.kodhast.fonder.domain.usecase.RecordTransaction.startWatchForSale]).
 */
class FirestoreSwitchWatchRepositoryTest {

    private val data = TestFonderData()
    private val repository: SwitchWatchRepository = FirestoreSwitchWatchRepository(data.store)

    private val today: LocalDate = LocalDate.of(2026, 10, 12)
    private val soldAt = today.minusDays(2).toEpochDay()

    private fun watch(soldAtEpochDay: Long = soldAt, sellTransactionId: Long? = null) = SwitchWatch(
        sellIsin = "SE_SALJ",
        sellFundName = "Såld fond",
        soldAtEpochDay = soldAtEpochDay,
        proceedsKr = 4_200.0,
        targetLevel = 3,
        sellTransactionId = sellTransactionId,
        candidates = listOf(
            SwitchWatchCandidate(isin = "SE_A", name = "Kandidat A", navAtStart = 101.5, navAtStartEpochDay = soldAtEpochDay),
            SwitchWatchCandidate(isin = "SE_B", name = "Kandidat B"),
            SwitchWatchCandidate(isin = "SE_EGEN", name = "Egen", navAtStart = 33.0, navAtStartEpochDay = soldAtEpochDay, source = SwitchWatchCandidateSource.MANUELL)
        )
    )

    @Test
    fun samma_dag_kopplas_med_likviden_och_kandidaternas_nollpunkt_och_dagen_ror_sig_inte() = runTest {
        val id = repository.start(watch())

        val found = repository.findOpenWithoutTransactionFor("SE_SALJ", soldAt)
        assertEquals(id, found?.id)
        repository.linkSellTransaction(id, transactionId = 42, proceedsKr = 1_475.0)

        val linked = repository.observe(id).first()!!
        assertEquals(42L, linked.sellTransactionId)
        assertEquals(1_475.0, linked.proceedsKr!!, 1e-9)
        assertEquals(soldAt, linked.soldAtEpochDay)
        assertEquals(listOf("SE_A", "SE_B", "SE_EGEN"), linked.candidates.map { it.isin })
        assertEquals(101.5, linked.candidates.first().navAtStart!!, 1e-9)
        assertEquals(soldAt, linked.candidates.first().navAtStartEpochDay)
        assertNull(linked.candidates[1].navAtStart)
        assertEquals(33.0, linked.candidates.last().navAtStart!!, 1e-9)
        // Kopplad: matchar bara på sin transaktion, inte längre som okopplad.
        assertNull(repository.findOpenWithoutTransactionFor("SE_SALJ", soldAt))
        assertEquals(true, repository.hasOpenForTransaction(42))
    }

    @Test
    fun en_annan_dag_en_kopplad_eller_en_stangd_bevakning_hittas_inte_men_en_utgangen_oppen_gor_det() = runTest {
        repository.start(watch(soldAtEpochDay = soldAt + 1))
        repository.start(watch(sellTransactionId = 7))
        val closed = repository.start(watch(soldAtEpochDay = soldAt - 1))
        repository.close(closed, SwitchWatchCloseReason.AVBRUTEN, today)
        val expiredDay = today.minusDays(SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS + 3).toEpochDay()
        val expired = repository.start(watch(soldAtEpochDay = expiredDay))

        assertNull(repository.findOpenWithoutTransactionFor("SE_SALJ", soldAt))
        assertNull(repository.findOpenWithoutTransactionFor("SE_SALJ", soldAt - 1))
        // Utgången men inte stängd: fortfarande öppen i tabellen — use caset avgör att den blockerar.
        assertEquals(expired, repository.findOpenWithoutTransactionFor("SE_SALJ", expiredDay)?.id)
    }

    @Test
    fun koppling_fran_annan_dag_flyttar_dagen_nollar_bara_nollpunkten_och_behaller_aven_manuella_kandidater() = runTest {
        // Issue #144: användaren har svarat att säljet från en annan dag är bevakningens. Dagen
        // flyttas, likviden tas ur säljet, nollpunkten (ankrad på fel dag) nollas — men ingen
        // kandidat försvinner, allra minst de handplockade (ANA-13).
        val id = repository.start(watch())
        val newDay = soldAt - 3

        assertEquals(true, repository.linkSellTransaction(id, transactionId = 42, proceedsKr = 1_475.0, soldAtEpochDay = newDay))

        val linked = repository.observe(id).first()!!
        assertEquals(42L, linked.sellTransactionId)
        assertEquals(1_475.0, linked.proceedsKr!!, 1e-9)
        assertEquals(newDay, linked.soldAtEpochDay)
        assertEquals(listOf("SE_A", "SE_B", "SE_EGEN"), linked.candidates.map { it.isin })
        assertEquals(listOf(SwitchWatchCandidateSource.AUTO, SwitchWatchCandidateSource.AUTO, SwitchWatchCandidateSource.MANUELL), linked.candidates.map { it.source })
        linked.candidates.forEach { candidate ->
            assertNull(candidate.navAtStart)
            assertNull(candidate.navAtStartEpochDay)
        }
        assertEquals(true, repository.hasOpenForTransaction(42))
        assertNull(repository.findOpenWithoutTransactionFor("SE_SALJ", newDay))
    }

    @Test
    fun koppling_med_samma_dag_ror_ingen_nollpunkt_och_en_kopplad_eller_okand_bevakning_kopplas_inte() = runTest {
        val id = repository.start(watch())

        assertEquals(true, repository.linkSellTransaction(id, transactionId = 42, proceedsKr = 1_475.0, soldAtEpochDay = soldAt))
        val sameDay = repository.observe(id).first()!!
        assertEquals(101.5, sameDay.candidates.first().navAtStart!!, 1e-9)
        assertEquals(33.0, sameDay.candidates.last().navAtStart!!, 1e-9)

        // Redan kopplad: ingen flytt, ingen nollning, inget skrivs över.
        assertEquals(false, repository.linkSellTransaction(id, transactionId = 43, proceedsKr = 999.0, soldAtEpochDay = soldAt - 5))
        val unchanged = repository.observe(id).first()!!
        assertEquals(42L, unchanged.sellTransactionId)
        assertEquals(soldAt, unchanged.soldAtEpochDay)
        assertEquals(101.5, unchanged.candidates.first().navAtStart!!, 1e-9)
        assertEquals(false, repository.linkSellTransaction(404, transactionId = 44, proceedsKr = 1.0, soldAtEpochDay = soldAt - 1))
    }

    @Test
    fun close_stanger_bara_en_gang_och_sager_vem_som_gjorde_det() = runTest {
        val id = repository.start(watch())

        assertEquals(true, repository.close(id, SwitchWatchCloseReason.KOPT, today, boughtIsin = "SE_A"))
        assertEquals(false, repository.close(id, SwitchWatchCloseReason.AVBRUTEN, today))
        assertEquals(false, repository.close(404, SwitchWatchCloseReason.AVBRUTEN, today))

        val closed = repository.observe(id).first()!!
        assertEquals(SwitchWatchCloseReason.KOPT, closed.closeReason)
        assertEquals("SE_A", closed.boughtIsin)
    }

    // --- Målnivå och indexfilter på skärmen (ANA-13, issue #150) ---

    @Test
    fun nivabyte_tar_bort_appens_forslag_behaller_de_handplockade_och_ett_inaktuellt_svar_laggs_inte_till() = runTest {
        val id = repository.start(watch())

        assertEquals(true, repository.setTargetLevel(id, 5))
        // Samma nivå igen är ingen ändring.
        assertEquals(false, repository.setTargetLevel(id, 5))

        val changed = repository.observe(id).first()!!
        assertEquals(5, changed.targetLevel)
        assertEquals(listOf("SE_EGEN"), changed.candidates.map { it.isin })
        assertEquals(33.0, changed.candidates.single().navAtStart!!, 1e-9)

        val fresh = listOf(SwitchWatchCandidate(isin = "SE_NY", name = "Ny"))
        // Ett svar på en sökning för den gamla nivån — eller utan filtret som nu gäller — skrivs aldrig.
        assertEquals(0, repository.addAutoCandidates(id, targetLevel = 3, indexOnly = false, candidates = fresh))
        assertEquals(true, repository.setIndexOnly(id, true))
        assertEquals(0, repository.addAutoCandidates(id, targetLevel = 5, indexOnly = false, candidates = fresh))
        assertEquals(1, repository.addAutoCandidates(id, targetLevel = 5, indexOnly = true, candidates = fresh))

        val filled = repository.observe(id).first()!!
        assertEquals(true, filled.indexOnly)
        assertEquals(listOf("SE_EGEN", "SE_NY"), filled.candidates.map { it.isin })
        assertEquals(listOf(SwitchWatchCandidateSource.MANUELL, SwitchWatchCandidateSource.AUTO), filled.candidates.map { it.source })

        // En stängd bevakning byter varken nivå eller filter, och får inga förslag.
        repository.close(id, SwitchWatchCloseReason.AVBRUTEN, today)
        assertEquals(false, repository.setTargetLevel(id, 2))
        assertEquals(false, repository.setIndexOnly(id, false))
        assertEquals(0, repository.addAutoCandidates(id, targetLevel = 5, indexOnly = true, candidates = listOf(SwitchWatchCandidate(isin = "SE_X", name = "X"))))
        assertEquals(5, repository.observe(id).first()!!.targetLevel)
    }

    // --- Kandidaterna har inget eget id i Firestore: de pekas ut med ISIN (steg C) ---

    @Test
    fun en_kandidat_tas_bort_och_far_sin_nollpunkt_med_sitt_isin() = runTest {
        val id = repository.start(watch())

        repository.setNavAtStart(id, "SE_B", nav = 77.0, epochDay = soldAt)
        repository.removeCandidate(id, "SE_A")
        // Ett ISIN som inte finns i bevakningen rör ingenting.
        repository.removeCandidate(id, "SE_OKAND")
        repository.setNavAtStart(id, "SE_OKAND", nav = 1.0, epochDay = soldAt)

        val stored = repository.observe(id).first()!!
        assertEquals(listOf("SE_B", "SE_EGEN"), stored.candidates.map { it.isin })
        assertEquals(77.0, stored.candidates.first().navAtStart!!, 1e-9)
        assertEquals(soldAt, stored.candidates.first().navAtStartEpochDay)
        assertEquals(33.0, stored.candidates.last().navAtStart!!, 1e-9)
    }

    @Test
    fun tva_samtidiga_stangningar_stanger_en_gang() = runTest {
        // Utan Firestore-transaktioner (de kräver nät) skyddar appens lås läs–ändra–skriv: bara den ena får stänga.
        val id = repository.start(watch())

        val results = listOf(
            async { repository.close(id, SwitchWatchCloseReason.KOPT, today, boughtIsin = "SE_A") },
            async { repository.close(id, SwitchWatchCloseReason.AVBRUTEN, today) }
        ).awaitAll()

        assertEquals(1, results.count { it })
        val closed = repository.observe(id).first()!!
        assertEquals(if (results.first()) SwitchWatchCloseReason.KOPT else SwitchWatchCloseReason.AVBRUTEN, closed.closeReason)
    }
}
