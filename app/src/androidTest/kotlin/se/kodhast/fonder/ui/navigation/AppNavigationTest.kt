package se.kodhast.fonder.ui.navigation

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import se.kodhast.fonder.MainActivity
import se.kodhast.fonder.data.repository.SwitchWatchRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.testing.NetworkGuard

/**
 * Navigeringen på enhet med appens riktiga Hilt-graf (NAV-7, ANA-12): `MainActivity` startas med
 * en fond i Innehav och en pågående bevakning i Beslut, med minnesbaserad lagring
 * (`InMemoryStorageModule`) och utan nätverk (`OfflineNetworkModule` – varje anrop besvaras som
 * ett nätverksfel, och testet fälls om en riktig anslutning ändå görs). Bevisar att skärmarna med
 * navigationsargument får dem via assisted injection – Fonddetalj sin fond (`FondDetaljViewModel`)
 * och Pågående byte sin bevakning (`SwitchWatchViewModel`) – och att bakåt leder tillbaka till
 * fliken man kom från.
 */
@HiltAndroidTest
class AppNavigationTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var transactions: TransactionRepository

    @Inject
    lateinit var switchWatches: SwitchWatchRepository

    @Before
    fun setUp() {
        NetworkGuard.reset()
        // HiltTestApplication är ingen Configuration.Provider – appens WorkManager-statusflöde
        // (NAV-6) behöver en initierad WorkManager.
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        hiltRule.inject()
        val today = LocalDate.now().toEpochDay()
        runBlocking {
            transactions.upsertFund(Fund(fundId = FUND_ID, name = FUND_NAME))
            transactions.addTransaction(
                Transaction(
                    fundId = FUND_ID,
                    type = TransactionType.KOP,
                    epochDay = today - 30,
                    shares = 10.0,
                    pricePerShare = 100.0
                )
            )
            switchWatches.start(
                SwitchWatch(sellIsin = SELL_ISIN, sellFundName = SOLD_FUND_NAME, soldAtEpochDay = today)
            )
        }
    }

    @Test
    fun innehav_oppnar_fonddetalj_och_bakat_leder_tillbaka() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor(hasContentDescription("Innehav"))
            composeRule.onNodeWithContentDescription("Innehav").performClick()
            // Fondraden är en lazy-rad i listramen under korten och komponeras inte förrän listan
            // rullats dit (issue #66, #266 F3) – rulla listan till raden i stället för att vänta på den.
            // Bara Innehavs lista har ScrollToIndex (Översikten är en vanlig rullande kolumn), och den finns
            // först när innehaven lästs – "Fonder" duger inte, appens namn står också i sidhuvudet.
            waitFor(hasScrollToNodeAction())
            composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(FUND_NAME))
            composeRule.onAllNodesWithText(FUND_NAME).onFirst().performClick()

            // Fonddetalj på detaljramen: liten topprad med bakåtpil och fondens namn (NAV-2). När
            // övergången är klar är Innehav borta, så namnet i toppraden kommer från
            // FondDetaljViewModel – som fick fundId ur nyckeln.
            waitFor(hasContentDescription("Tillbaka"))
            composeRule.waitForIdle()
            waitFor(hasText(FUND_NAME))
            composeRule.onNodeWithText("Fond").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Tillbaka").performClick()

            waitFor(hasContentDescription("Innehav"))
            composeRule.onNodeWithContentDescription("Innehav").assertIsSelected()
            composeRule.onNodeWithContentDescription("Tillbaka").assertDoesNotExist()
        }
    }

    @Test
    fun beslut_oppnar_pagaende_byte_och_bakat_leder_tillbaka() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor(beslutTab)
            composeRule.onNode(beslutTab).performClick()
            waitFor(hasText(SOLD_FUND_NAME, substring = true))
            // Klicket går genom knappens semantik: med 16 mellan korten kan knappen efter rullningen ligga
            // under den flytande verktygsraden, och då träffar ett tryck i mitten raden i stället.
            composeRule.onNodeWithText("Välj köpfond").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

            // Pågående byte. När övergången är klar är Beslut borta, så säljfondens namn kommer från
            // SwitchWatchViewModel – som fick bevakningens id ur nyckeln.
            waitFor(hasContentDescription("Tillbaka"))
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Pågående byte").assertExists()
            waitFor(hasText(SOLD_FUND_NAME, substring = true))
            composeRule.onNodeWithContentDescription("Tillbaka").performClick()

            waitFor(hasText("Välj köpfond"))
            composeRule.onNodeWithContentDescription("Tillbaka").assertDoesNotExist()
        }
    }

    /** Flikens namn, med eller utan kopparmärkets antal (NAV-9). */
    private val beslutTab = hasContentDescription("Beslut") or hasContentDescription("Beslut, 1 nya")

    @After
    fun ingetRiktigtNatverk() {
        assertEquals("riktiga nätverksanrop", 0, NetworkGuard.realConnectionAttempts.get())
    }

    private fun waitFor(matcher: SemanticsMatcher) = composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private companion object {
        const val FUND_ID = "TEST0000001"
        const val FUND_NAME = "Navigeringsfonden Test"
        const val SELL_ISIN = "SE0000000001"
        const val SOLD_FUND_NAME = "Såld testfond"
        const val TIMEOUT_MS = 10_000L
    }
}
