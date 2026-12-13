package se.kodhast.fonder.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import se.kodhast.fonder.BuildConfig
import se.kodhast.fonder.R
import se.kodhast.fonder.data.auth.AuthUser
import se.kodhast.fonder.ui.beslut.BeslutScreen
import se.kodhast.fonder.ui.bytesfonster.SwitchWatchScreen
import se.kodhast.fonder.ui.components.ComponentGallery
import se.kodhast.fonder.ui.facit.FacitScreen
import se.kodhast.fonder.ui.fond.FondDetaljScreen
import se.kodhast.fonder.ui.fondsok.FundSearchScreen
import se.kodhast.fonder.ui.hem.HemScreen
import se.kodhast.fonder.ui.imports.ImportHoldingsScreen
import se.kodhast.fonder.ui.imports.ImportOrdersScreen
import se.kodhast.fonder.ui.jamforelse.JamforelseScreen
import se.kodhast.fonder.ui.malportfolj.AndraMalportfoljScreen
import se.kodhast.fonder.ui.malportfolj.MalportfoljScreen
import se.kodhast.fonder.ui.malportfolj.NyaPengarScreen
import se.kodhast.fonder.ui.portfolj.PortfoljScreen
import se.kodhast.fonder.ui.riskprofil.RiskProfilScreen
import se.kodhast.fonder.ui.settings.AboutScreen
import se.kodhast.fonder.ui.settings.AccountViewModel
import se.kodhast.fonder.ui.settings.SettingsScreen
import se.kodhast.fonder.ui.start.StartEvent
import se.kodhast.fonder.ui.start.StartViewModel
import se.kodhast.fonder.ui.theme.Copper
import se.kodhast.fonder.ui.transaktioner.TransactionFormScreen
import se.kodhast.fonder.ui.transaktioner.TransaktionerScreen
import se.kodhast.ui.common.SyncUiState
import se.kodhast.ui.common.UiError
import se.kodhast.ui.common.UpdateChecker
import se.kodhast.ui.components.AccountInfo
import se.kodhast.ui.components.AccountMenuAvatar
import se.kodhast.ui.components.AppMenuItem
import se.kodhast.ui.components.AppSnackbarHost
import se.kodhast.ui.components.AppUpdateNotice
import se.kodhast.ui.components.ErrorSnackbar
import se.kodhast.ui.components.FloatingToolbarClearance
import se.kodhast.ui.components.LocalAppUpdate
import se.kodhast.ui.components.NoticeBanner
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.ToolbarAction
import se.kodhast.ui.components.ToolbarItem
import se.kodhast.ui.components.rememberAppUpdate
import se.kodhast.ui.navigation.AppNavHost
import se.kodhast.ui.theme.Spacing
import se.kodhast.ui.theme.Tone

/**
 * Appens navigering: android-ui:s navigationsram ([AppNavHost]) med Fonders flikar, plusmenyn och
 * skärmarna ([fonderEntries]). Bakgrundsjobbet (kursuppdateringen, NAV-6) får prickarna i sidhuvudet att
 * hoppa; antalet väntande beslut står på Beslut (NAV-9).
 */
@Composable
fun AppNavigation(
    modifier: Modifier = Modifier,
    openBeslut: Boolean = false,
    onOpenBeslutHandle: () -> Unit = {},
    workerStatusViewModel: WorkerStatusViewModel = hiltViewModel(),
    decisionBadgeViewModel: DecisionBadgeViewModel = hiltViewModel(),
    accountViewModel: AccountViewModel = hiltViewModel(),
    startViewModel: StartViewModel = hiltViewModel()
) {
    val isRunning by workerStatusViewModel.isRunning.collectAsStateWithLifecycle()
    val beslutBadgeCount by decisionBadgeViewModel.count.collectAsStateWithLifecycle()
    val user by accountViewModel.user.collectAsStateWithLifecycle()
    val online by accountViewModel.online.collectAsStateWithLifecycle()
    val accountError by accountViewModel.error.collectAsStateWithLifecycle()
    val signedOut by accountViewModel.signedOut.collectAsStateWithLifecycle()
    val brakeTripped by startViewModel.brakeTripped.collectAsStateWithLifecycle()

    // Engångsbegäran från den tomma Översiktens "Återställ från säkerhetskopia" (HEM-15): Inställningar skrollar fram säkerhetskopieringen
    // och kvitterar. Sparad så den överlever rotation mellan trycket och skrollningen.
    val scrollSettingsToBackup = rememberSaveable { mutableStateOf(false) }
    // Ett val i Fondsöks valläge, på väg till skärmen under (FundPick).
    val fundPick = rememberFundPick()
    val backStack = rememberAppBackStack()
    val tabOwner = checkNotNull(LocalViewModelStoreOwner.current) { "AppNavigation kräver en ViewModelStoreOwner" }
    val entries = remember(backStack, tabOwner) { fonderEntries(backStack, scrollSettingsToBackup, fundPick, tabOwner) }
    OpenBeslutEffect(openBeslut, backStack, onOpenBeslutHandle)

    val context = LocalContext.current
    FonderNavHost(
        backStack = backStack,
        entryProvider = entries,
        modifier = modifier,
        isWorkerRunning = isRunning,
        beslutBadgeCount = beslutBadgeCount,
        accountError = accountError,
        onAccountErrorShow = accountViewModel::onErrorShown,
        signedOut = signedOut,
        onSignedOutShow = accountViewModel::onSignedOutShown,
        brakeTripped = brakeTripped,
        onResetBrake = { startViewModel.onEvent(StartEvent.ResetBrake) },
        // Samma lambda tills kontot eller anslutningen ändras, så att flikarnas sidhuvud inte ritas om i onödan.
        account = remember(user, online, backStack) {
            {
                FonderAccountMenu(
                    user = user,
                    backStack = backStack,
                    online = online,
                    onSignIn = { accountViewModel.signIn(context) },
                    onSignOut = accountViewModel::signOut
                )
            }
        }
    )
}

/**
 * Avatarmenyn i flikarnas sidhuvud (NAV-7): bibliotekets [AccountMenuAvatar] med Fonders mål – Inställningar, Om Fonder
 * och i debug-bygget komponentgalleriet ([showGallery]). [online] är pluppen på avataren (bara inloggad). Egen funktion
 * så att testerna prövar samma koppling som appen.
 */
@Composable
fun FonderAccountMenu(
    user: AuthUser?,
    backStack: AppBackStack,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    online: Boolean? = null,
    showGallery: Boolean = BuildConfig.DEBUG
) {
    AccountMenuAvatar(
        user?.toAccountInfo(),
        stringResource(R.string.app_name),
        onOpenSettings = { backStack.push(SettingsKey) },
        onOpenAbout = { backStack.push(AboutKey) },
        onSignIn = onSignIn,
        onSignOut = onSignOut,
        signInNote = stringResource(R.string.account_sign_in_note),
        online = online,
        onOpenGallery = if (showGallery) ({ backStack.push(ComponentGalleryKey) }) else null
    )
}

/**
 * Ett tryck på notisen om väntande beslut (issue #311): fliken Beslut väljs och begäran kvitteras —
 * händelsen ligger som fält i tillståndet ([se.kodhast.fonder.ui.MainViewModel.openBeslutRequested]).
 */
@Composable
internal fun OpenBeslutEffect(openBeslut: Boolean, backStack: AppBackStack, onHandle: () -> Unit) {
    val currentOnHandle by rememberUpdatedState(onHandle)
    LaunchedEffect(openBeslut, backStack) {
        if (openBeslut) {
            backStack.select(BeslutKey)
            currentOnHandle()
        }
    }
}

/** Kontot som avatarmenyn visar: namn, e-post och profilbilden (NAV-7). */
internal fun AuthUser.toAccountInfo() = AccountInfo(displayName, email, photoUrl)

/**
 * Navigationsramen med Fonders flikrad (NAV-1, NAV-7): fyra flikar, kopparmärket med antalet beslut på
 * Beslut ([beslutBadgeCount], 0 ritar inget, NAV-9) och plusknappens FAB-meny (NAV-8). [isWorkerRunning]
 * får sidhuvudets prickar att hoppa (NAV-6). [account] står längst till höger i flikarnas sidhuvud (avatarmenyn,
 * NAV-7); [brakeTripped] ger spärrens banderoll ovanför flikraden med "Försök igen" ([onResetBrake]); [accountError] visas en gång som snackbar och [signedOut] (kvitteras med [onSignedOutShow]) ger snackbaren "Du är utloggad.". [entryProvider] ger skärmarna – i appen [fonderEntries], i
 * testerna enkla ersättare. Varje skärm står på en av android-ui:s ramar och ritar sin egen topprad (#266 F6).
 */
@Composable
fun FonderNavHost(
    backStack: AppBackStack,
    entryProvider: (AppKey) -> NavEntry<AppKey>,
    modifier: Modifier = Modifier,
    isWorkerRunning: Boolean = false,
    beslutBadgeCount: Int = 0,
    accountError: UiError? = null,
    onAccountErrorShow: () -> Unit = {},
    signedOut: Boolean = false,
    onSignedOutShow: () -> Unit = {},
    brakeTripped: Boolean = false,
    onResetBrake: () -> Unit = {},
    account: @Composable () -> Unit = {}
) {
    val tabs = Screen.entries.map { tab ->
        ToolbarItem(
            label = stringResource(tab.labelRes),
            icon = tab.icon,
            badgeCount = beslutBadgeCount.takeIf { tab == Screen.Beslut }
        )
    }
    // Ett inloggningsfel från avatarmenyn visas en gång som snackbar över flikraden (TP-6). Inte ramens sync.writeError:
    // den skriver "En ändring kunde inte sparas och har ångrats" före orsaken.
    val messages = remember { SnackbarHostState() }
    ErrorSnackbar(accountError, messages, onShown = onAccountErrorShow)
    // Efter en lyckad utloggning blir man kvar i appen; snackbaren bekräftar det (samma text som Husjakt).
    val signedOutText = stringResource(R.string.signed_out)
    val currentOnSignedOutShow by rememberUpdatedState(onSignedOutShow)
    LaunchedEffect(signedOut) {
        if (signedOut) {
            currentOnSignedOutShow()
            messages.showSnackbar(signedOutText)
        }
    }
    Box(modifier.fillMaxSize()) {
        // Ny version (NAV-10): releasebygget frågar GitHub; pricken i sidhuvudet och Om-raden öppnar Om, där Hämta finns.
        val checker = remember { if (BuildConfig.DEBUG) null else UpdateChecker("Kodhast", "fonder", BuildConfig.VERSION_NAME) }
        val update by rememberAppUpdate(checker)
        val notice = remember(update, backStack) { update?.let { AppUpdateNotice(it) { backStack.push(AboutKey) } } }
        CompositionLocalProvider(LocalAppUpdate provides notice) {
            AppNavHost(
                backStack = backStack,
                tabs = tabs,
                // Samma innehållsnyckel som skärmens egen post, så att ramens sparade flikläge (rullning) gäller.
                entryProvider = { key ->
                    val entry = entryProvider(key)
                    NavEntry(key, contentKey = entry.contentKey, metadata = entry.metadata) { entry.Content() }
                },
                modifier = Modifier.fillMaxSize(),
                sync = SyncUiState(pending = isWorkerRunning),
                action = ToolbarAction(stringResource(R.string.fab_menu_open), UiR.drawable.ic_add, addMenu(backStack)),
                account = account
            )
        }
        val aboveToolbar = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = FloatingToolbarClearance)
        // Spärren mot för många anrop (#341 punkt 9a): står kvar ovanför flikraden tills den öppnats igen. Det som redan
        // visas står kvar på skärmarna; lyssnarna prövas igen inom en minut efter "Försök igen".
        if (brakeTripped) {
            NoticeBanner(
                text = stringResource(R.string.brake_banner_text),
                icon = UiR.drawable.ic_warning,
                onClick = onResetBrake,
                modifier = aboveToolbar.padding(horizontal = Spacing.l),
                tone = Tone.Copper,
                onClickLabel = stringResource(R.string.brake_banner_action),
                detail = stringResource(R.string.brake_banner_detail),
                action = stringResource(R.string.brake_banner_action)
            )
        }
        AppSnackbarHost(messages, aboveToolbar)
    }
}

/** Plusknappens val (NAV-8) i samma ordning som förut, med ikoner som i FAB-menyn, och sist Nya pengar (ANA-16). */
@Composable
private fun addMenu(backStack: AppBackStack): List<AppMenuItem> = listOf(
    AppMenuItem(stringResource(R.string.transaktioner_add), { backStack.push(TransactionFormKey()) }, icon = UiR.drawable.ic_receipt),
    AppMenuItem(stringResource(R.string.fab_import_orders), { backStack.push(ImportOrdersKey) }, icon = UiR.drawable.ic_upload),
    AppMenuItem(stringResource(R.string.fab_import_holdings), { backStack.push(ImportHoldingsKey) }, icon = UiR.drawable.ic_holdings),
    AppMenuItem(stringResource(R.string.fab_watch_fund), { backStack.push(FundSearchKey) }, icon = UiR.drawable.ic_search),
    AppMenuItem(stringResource(R.string.nya_pengar_title), { backStack.push(NewMoneyKey) }, icon = UiR.drawable.ic_trend)
)

/**
 * Fonders skärmar: de fyra flikarna och alla skärmar djupare i stacken, en per nyckel – varje nyckel har en
 * (AppKey är förseglad; en saknad är ett programfel). En skärm som stänger sig själv gör det med `popIfTop(key)`, så att ett
 * andra anrop inte stänger skärmen under. Flikarnas ViewModels hämtas från [tabOwner] (aktiviteten), så att
 * en flik behåller sitt innehåll när man byter flik; undersidornas hör till sin post. [scrollSettingsToBackup]
 * läses när Inställningar ritas, inte när posten skapas, så kvitteringen slår igenom direkt. [fundPick] bär
 * Fondsöks val i valläget till skärmen under, som sparar det med sin egen ViewModel ([FundPick]).
 */
fun fonderEntries(
    backStack: AppBackStack,
    scrollSettingsToBackup: MutableState<Boolean>,
    fundPick: MutableState<FundPick?>,
    tabOwner: ViewModelStoreOwner
): (AppKey) -> NavEntry<AppKey> = entryProvider(fallback = { key -> error("Ingen skärm för $key") }) {
    // Det tomma lägets "Återställ från säkerhetskopia" (HEM-15) går den här vägen.
    val openBackup = {
        scrollSettingsToBackup.value = true
        backStack.push(SettingsKey)
    }
    entry<OversiktKey> {
        HemScreen(
            onFundClick = { fundId -> backStack.push(FondDetaljKey(fundId)) },
            onOpenBeslut = { backStack.select(BeslutKey) },
            onOpenBackup = openBackup,
            onWatchFund = { backStack.push(FundSearchKey) },
            onImportHoldings = { backStack.push(ImportHoldingsKey) },
            onOpenSwitchWatch = { watchId -> backStack.push(SwitchWatchKey(watchId)) },
            onSetTargetPortfolio = { backStack.push(EditTargetPortfolioKey) },
            onOpenJamforelse = { backStack.push(JamforelseKey) },
            viewModel = hiltViewModel(tabOwner)
        )
    }
    entry<InnehavKey> {
        PortfoljScreen(
            onFundClick = { fundId -> backStack.push(FondDetaljKey(fundId)) },
            onNewTransaction = { backStack.push(TransactionFormKey()) },
            onImportOrders = { backStack.push(ImportOrdersKey) },
            viewModel = hiltViewModel(tabOwner)
        )
    }
    entry<BeslutKey> {
        BeslutScreen(
            onOpenSwitchWatch = { watchId -> backStack.push(SwitchWatchKey(watchId)) },
            onOpenRiskProfile = { backStack.push(RiskProfileKey) },
            onOpenFacit = { backStack.push(FacitKey) },
            onFollow = { suggestion -> backStack.push(TransactionFormKey.follow(suggestion)) },
            onOpenTargetPortfolio = { backStack.push(TargetPortfolioKey) },
            onEditTargetPortfolio = { backStack.push(EditTargetPortfolioKey) },
            onOpenNewMoney = { backStack.push(NewMoneyKey) },
            viewModel = hiltViewModel(tabOwner)
        )
    }
    // Facit (SET-5) — en skärm i stacken med bakåtpil, från Jämförelse och från Beslut vid ett kvitterat byte (NAV-9).
    entry<FacitKey> { key ->
        FacitScreen(onBack = { backStack.popIfTop(key) })
    }
    // Jämförelse (issue #359) — från Översikt och Inställningar. Det egna valet väljs i Fondsöks valläge och kommer
    // tillbaka hit ([FundPick.Benchmark]).
    entry<JamforelseKey> { key ->
        JamforelseScreen(
            onBack = { backStack.popIfTop(key) },
            onOpenFacit = { backStack.push(FacitKey) },
            onPickCustom = { backStack.push(BenchmarkPickerKey) },
            onAddTransaction = { backStack.push(TransactionFormKey()) },
            pickedCustom = (fundPick.value as? FundPick.Benchmark)?.fund,
            onPickedCustomAcknowledge = { fundPick.value = null }
        )
    }
    entry<HandelserKey> {
        TransaktionerScreen(
            onOpenSwitchWatch = { watchId -> backStack.push(SwitchWatchKey(watchId)) },
            onEditTransaction = { id -> backStack.push(TransactionFormKey.edit(id)) },
            onNewTransaction = { backStack.push(TransactionFormKey()) },
            onImportOrders = { backStack.push(ImportOrdersKey) },
            viewModel = hiltViewModel(tabOwner)
        )
    }
    entry<SettingsKey> { key ->
        SettingsScreen(
            onBack = { backStack.popIfTop(key) },
            onImportHoldings = { backStack.push(ImportHoldingsKey) },
            onImportOrders = { backStack.push(ImportOrdersKey) },
            onOpenRiskProfile = { backStack.push(RiskProfileKey) },
            onOpenTargetPortfolio = { backStack.push(TargetPortfolioKey) },
            onOpenJamforelse = { backStack.push(JamforelseKey) },
            scrollToBackup = scrollSettingsToBackup.value,
            onScrolledToBackup = { scrollSettingsToBackup.value = false }
        )
    }
    entry<AboutKey> { key ->
        AboutScreen(onBack = { backStack.popIfTop(key) })
    }
    // Komponentgalleriet – bara nåbart i debug-bygget (avatarmenyn visar raden bara då).
    entry<ComponentGalleryKey> { key ->
        ComponentGallery(onBack = { backStack.popIfTop(key) })
    }
    entry<FondDetaljKey> { key ->
        FondDetaljScreen(
            fundId = key.fundId,
            onBack = { backStack.popIfTop(key) },
            onOpenSwitchWatch = { watchId -> backStack.push(SwitchWatchKey(watchId)) },
            onOpenTransactionForm = { formKey -> backStack.push(formKey) }
        )
    }
    entry<FundSearchKey> { key ->
        FundSearchScreen(title = stringResource(R.string.fondsok_title), onBack = { backStack.popIfTop(key) })
    }
    entry<TransactionFormKey> { key ->
        TransactionFormScreen(formKey = key, onClose = { backStack.popIfTop(key) }, onWatchFund = { backStack.push(FundSearchKey) })
    }
    entry<ImportHoldingsKey> { key ->
        ImportHoldingsScreen(onBack = { backStack.popIfTop(key) })
    }
    entry<ImportOrdersKey> { key ->
        ImportOrdersScreen(onBack = { backStack.popIfTop(key) })
    }
    entry<RiskProfileKey> { key ->
        RiskProfilScreen(onClose = { backStack.popIfTop(key) })
    }
    // Målportfölj (SET-12, HEM-18) och kalkylatorn för nya pengar (ANA-16).
    entry<TargetPortfolioKey> { key ->
        MalportfoljScreen(
            onBack = { backStack.popIfTop(key) },
            onEdit = { backStack.push(EditTargetPortfolioKey) },
            onNewMoney = { backStack.push(NewMoneyKey) },
            onOpenRiskProfile = { backStack.push(RiskProfileKey) }
        )
    }
    entry<EditTargetPortfolioKey> { key ->
        AndraMalportfoljScreen(onClose = { backStack.popIfTop(key) })
    }
    entry<NewMoneyKey> { key ->
        NyaPengarScreen(
            onBack = { backStack.popIfTop(key) },
            onOpenTarget = { backStack.push(TargetPortfolioKey) },
            onEditTarget = { backStack.push(EditTargetPortfolioKey) }
        )
    }
    // Fondsök i valläge (issue #102, #359): samma skärm, men träffraden pekar ut Jämförelsens egna
    // val i stället för att lägga till fonden i bevakningen. Valet går tillbaka till Jämförelse
    // ([FundPick]), vars ViewModel sparar det — fondsök förblir en sökskärm.
    entry<BenchmarkPickerKey> { key ->
        FundSearchScreen(
            title = stringResource(R.string.jamforelse_custom_picker_title),
            onBack = { backStack.popIfTop(key) },
            onPickFund = { fund ->
                fundPick.value = FundPick.Benchmark(fund)
                backStack.popIfTop(key)
            }
        )
    }
    entry<SwitchWatchKey> { key ->
        SwitchWatchScreen(
            watchId = key.watchId,
            onAddCandidate = { backStack.push(SwitchWatchPickerKey(key.watchId)) },
            onBuy = { isin -> backStack.push(TransactionFormKey.bought(key.watchId, isin)) },
            onClose = { backStack.popIfTop(key) },
            pickedCandidate = (fundPick.value as? FundPick.Candidate)?.takeIf { it.watchId == key.watchId }?.fund,
            onPickedCandidateAcknowledge = { fundPick.value = null }
        )
    }
    // Fondsök i valläge (ANA-13): samma skärm som HEM-10:s referensval, men träffen
    // läggs till som bevakat alternativ i stället för att bli ny bevakad fond. Valet går
    // tillbaka till Pågående byte för bevakningen i nyckeln ([FundPick]).
    entry<SwitchWatchPickerKey> { key ->
        FundSearchScreen(
            title = stringResource(R.string.switch_watch_add_candidate),
            onBack = { backStack.popIfTop(key) },
            onPickFund = { fund ->
                fundPick.value = FundPick.Candidate(key.watchId, fund)
                backStack.popIfTop(key)
            }
        )
    }
}
