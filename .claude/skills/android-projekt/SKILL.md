---
name: android-projekt
description: "Fonders anpassningar av pluginens android:-skills. Ladda alltid när kod, en skärm, en flik eller en komponent i Fonder planeras eller ändras, tillsammans med andra skills – den går före pluginens råd. Täcker klasser och mönster (Room, DataStore, WorkManager, nätverkskällor), Gradle, inloggningsgrinden, a11y för belopp och diagram, mockupen, issue till PR (byggare/arkitekt, APK-länken) och releasens repodelar. Trigger-ord: Översikt, Innehav, Beslut, Händelser, flik, knapp, ny skärm, navigering, Compose, ViewModel, Room, kursuppdatering, mockup, issue, genomför, förfina, kör #N, PR, release."
---

# Android i Fonder

De generella skillsen kommer från pluginen `android@claude-android` och heter `android:<namn>`.
Pluginen är generell; det som bara gäller Fonder står här, en sektion per pluginskill.
**CLAUDE.md:s fem regler och repots egna skills går före båda.** Arkitekturen, paketträdet och
datamodellen står i [ARKITEKTUR.md](../../../ARKITEKTUR.md), versionstabellen i [README.md](../../../README.md); tekniska krav i
[KRAVLISTA.md](../../../KRAVLISTA.md) (TP-serien). Användardatan ligger i Firestore (ADR-002, #341); cachen i Room. Säkerhetsreglerna står i
`firestore.rules` och granskas med `android:firebase-security-rules-auditor` när de ändras (testerna i `tools/db/test`).

## Baslinje (android:android-dev)

- Två moduler: `:core` (ren Kotlin/JVM: `domain/model` och de rena use casen i `domain/usecase`,
  #171) och `:app`. Paket under `se/kodhast/fonder/`: `data/` (auth, datastore, imports, network,
  repository, room) · `di/` · `domain/` (model, usecase – ren Kotlin utan Android-importer; use
  case som läser repositories ligger kvar i `:app` i samma paket) · `ui/<feature>/` +
  `ui/components/` + `ui/diagram/` + `ui/theme/` · `worker/`.
- MVVM med `StateFlow<UiState>` (TP-3) – byt inte till MVI. `@HiltViewModel` på alla
  ViewModels; state som `MutableStateFlow` + `asStateFlow()`/`stateIn`, ändrat med `update {}`.
- Lagring: användardatan i **Firestore** (ADR-002, sedan #341 steg C: `Firestore…Repository` genom `FonderStore`
  i `data/firestore`, bundna i `di/RepositoryModule`, Firestore i `di/FirestoreModule`); cachen i **Room**
  (`fonder.db`, `exportSchema = true`, schemat i `app/schemas/`, TP-4, skill `room-migrations`) och enhetens status i
  **DataStore Preferences** (`PreferencesRepository`, som också läser och skriver valen i `settings/app`).
- Nätverk: OkHttp + Jsoup (ingen Retrofit) i `data/network/` – Avanza, Handelsbankens
  fondlista, Riksbankens SWEA (TP-20, TP-21). Vad som får skickas: skill `data-privacy-security`.
- Fel mappas en gång i datalagret: `DataError` (Room, källorna, importerna) med `DataError.of` och
  `AppErrors` (android-ui:s `ErrorMapper`) i `data/common/`, texten i `ui/common/DataErrorMessage.kt`
  (NFR-6, skill `shared-ui-components`). Inloggningen och backupen behåller sina `Result<T>` med
  `SignInException.Reason` och `BackupFormatException.Reason`, men `DataError.of` översätter dem
  och Inställningar visar `UiError.message`.
- Backup: kopian till fil är manuell (SET-6) – `BackupRepository` (fil via SAF, `BackupPayload`
  + `BackupSerializer`); `BackupStatusRepository` antecknar senaste kopians datum. Ingen påminnelse
  (HEM-12 struken) och ingen backup-worker;
  Drive-backupen är borttagen sedan #341 steg E (TP-7, SET-6, skill `data-safety-backup`).
- Bakgrund: WorkManager bara för kursuppdateringen (TP-5) – `FundPriceUpdateWorker`
  (`@HiltWorker`) och `FundPriceRefreshScheduler` (unik periodisk backstop); manifestet stänger av
  standardinitieraren. Inga larm. En notis om väntande beslut (#311): `DecisionNotifier` (kanalen "Beslut"),
  postad sist i workerns planskanning när Inställningars reglage och `POST_NOTIFICATIONS` båda tillåter.
- Bilder: Coil 3 är deklarerad i katalogen men oanvänd i koden.
- Nav-argument tas redan med assisted injection (`@HiltViewModel(assistedFactory = …)`), som
  pluginen säger – `FondDetaljViewModel`, `TransactionFormViewModel`, `SwitchWatchViewModel`.
- Tester: JUnit, MockK, Turbine, Robolectric + Roborazzi i JVM, Konsist (`UiConsistencyTest`);
  Room- och Compose-tester även i `androidTest/` (skill `testing-strategy`).
- Användarens handlingar går som pluginen säger: en `sealed interface XxxEvent` per skärm bredvid
  ViewModeln och en enda publik `fun onEvent(event: XxxEvent)`; åtgärdsfunktionerna är privata.
  Skärmen (`XScreen`) översätter `XContent`s callbacks till händelser
  (`onRetry = { viewModel.onEvent(HemEvent.Retry) }`), så att `XContent` och dess tester inte känner
  till ViewModeln. Enda undantagen är filimporternas interna testsömmar (`onFileRead`,
  `onFilesRead`), som tar filens innehåll i stället för en `Uri`. Alla compose-rules-regler är
  påslagna i ktlint; ViewModels till `AppNavigation` är parametrar med `hiltViewModel()` som förval.
- **Nuvarande läge, avviker från pluginen:** ingen Renovate eller Dependabot;
  ingen Baseline Profile. `material3` står på `1.5.0` utanför Compose BOM, vilket följer
  pluginen; skälet står i katalogen och i ARKITEKTUR.md → Verifierade API:er. Tas i egna PR:er senare; ny kod
  följer pluginen där det går utan att bryta mot grannkodens mönster.

## Coroutines (android:kotlin-coroutines)

- Room:s suspend-DAO:er och DataStore är main-safe – ingen `withContext` runt dem.
- OkHttp-anropen i `data/network/` blockerar och måste köras utanför huvudtråden; Jsoup-
  tolkningen i `FundPriceRepository` är CPU-arbete.
- Dispatchers: `di/DispatchersModule` ger `@IoDispatcher`, `@DefaultDispatcher` och
  `@MainDispatcher` (WebView i `FondlistaWafToken`); bara `di/` nämner `Dispatchers.`, vilket
  scopet `[dispatchers]` i `ui-forbidden.txt` kontrollerar i `UiConsistencyTest` och hooken.
  Filläsningen i importen går via `data/imports/ImportFileReader`, inte i composablen.
  Enhetstester ger `UnconfinedTestDispatcher()` eller `StandardTestDispatcher(testScheduler)`.

## Flöden (android:kotlin-flows)

- `AuthRepository.currentUser: Flow<AuthUser?>` – `callbackFlow` på
  `FirebaseAuth.AuthStateListener` i `FirebaseAuthRepository`, seedad med `trySend` innan
  lyssnaren registreras (annars fryser `SettingsViewModel`s `combine` på sitt startvärde).
- `PreferencesRepository`: DataStore-flöden (`themeMode`, `lastBackup`,
  `riskProfile`, `benchmark` …) ur ett gemensamt `dataStore.data.catch { … }`.
- Room-DAO:ernas `observe…(): Flow<List<…>>` är dataflödena; repositories exponerar dem.
- ViewModels: `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), …)`.
- Händelser från en ViewModel är fält i tillståndet som skärmen kvitterar (pluginen, Googles råd):
  meddelanden (`SwitchWatchEvent.MessageShown`, `backupProgress.message = null` i
  `SettingsViewModel`), navigering efter sparat (`saved` + `onSavedHandled()` i `RiskProfilViewModel`
  och `TransactionFormViewModel`) och en nystartad bevakning (`startedSwitchWatchId` +
  `XxxEvent.SwitchWatchOpened` på Beslut, Händelser och Fonddetalj). Skärmen agerar i en `LaunchedEffect`
  nyckelad på värdet och kvitterar efteråt, så att inget upprepas vid rotation eller tappas när
  skärmen inte visas. Ingen `Channel` eller `receiveAsFlow` i `ui/` – scopet `[events]` i
  `ui-forbidden.txt` kontrollerar det; inget `SharedFlow` heller. Formulärmönstret
  (`EditorState`, `EditorLoader` i android-ui:s `ui-common`) används inte än. `SwitchWatchUiState.closed` är ett bestående tillstånd, ingen
  händelse: skärmen lämnas med `popIfTop`, som inte gör något om skärmen redan lämnats.

## Compose (android:compose-expert)

- Ordning: skill `shared-ui-components` (regel 4, katalogen i `ui/components/` och `ui/diagram/`)
  går före allt, sedan `ui-style` (nordisk blå, koppar, Space Grotesk, tabulära siffror), skill
  `diagram` för `FundLineChart` (Vico). Skärmdumpar och tester: `testing-strategy`.
- Tema: `FonderTheme` = android-ui:s `AppTheme` (M3 Expressive, `MotionScheme.expressive()`) med Fonders
  värden ur `ui/theme/`: fast palett (`FonderLightColorScheme`/`FonderDarkColorScheme` och
  `FonderLight/DarkExtendedColors`, ingen dynamisk färg), `FonderTypography`, djupet
  `FonderLight/DarkDepth`, `MonoAmountStyle` (tnum) och de semantiska `ReturnColors`, `StatusColors`,
  `ChartSeriesColors`. Avstånd i skärmkod med `Spacing` (skill `ui-style`).
- Alla skärmar står på android-ui:s ramar (`EntityListScreen`, `EntityDetailScreen`, `EntityEditScreen`, `SettingsPage`;
  sedan 1.9.0, #266) och listornas tillstånd är `ListUiState` från `ui-common` (NFR-6); skärmen är `XScreen(viewModel = hiltViewModel())`
  som samlar state med `collectAsStateWithLifecycle()` och lämnar typat state och callbacks till
  en tillståndslös `XContent` (t.ex. `SettingsScreen` → `SettingsContent`).
- Inga Material 3-komponenter, färger, former eller textstilar direkt i `ui/<feature>/` –
  `ui-forbidden.txt`, pluginens hook `regel4-check` och `UiConsistencyTest` fäller.

## Navigation 3 (android:navigation-3)

Googles referens är generell. Här gäller `ui/navigation/`: `@Serializable sealed interface AppKey : NavKey`
i `AppKeys.kt` (flikarna `OversiktKey`, `InnehavKey`, `BeslutKey`, `HandelserKey`; argument i
nyckeln, t.ex. `FondDetaljKey(fundId)`), `AppBackStack` = android-ui:s `TabBackStack` med en stack per
flik (`rememberAppBackStack`), skärmarna kopplade i `fonderEntries` (`AppNavigation.kt`) med `push`,
`select` och `popIfTop(key)` – aldrig från ViewModeln – och flikarnas ViewModels från aktiviteten
(`hiltViewModel(tabOwner)`), så att en flik behåller sitt innehåll vid flikbyte. Ramen är android-ui:s
`AppNavHost` (flikraden, plusmenyn, `AppTransitions`, sidhuvudets prickar via `sync`); flikarna ritar
`AppHeader` i ramarnas flikläge, och underskärmarna står på list- eller detaljramen med liten `AppTopBar` (#266 F6). Inställningar och
Facit är skärmar i stacken, inte flikar (NAV-7).

## Tillgänglighet (android:accessibility-compose)

Krav: UI-3 (vinst/förlust aldrig färg ensam), UI-5 (skrollbart), UI-6 (värdet kapas aldrig),
UI-10 (risknivå i text). Semantiken ligger i komponenten, aldrig hos anroparen.

- Belopp och procent via `MoneyFormat` (`kr`, `percentSigned`, `percent`); etikett + värde i
  `PeriodRow` och `ValueAsOfRow` är merge:ade till en nod.
- `ReturnColors.forAmount(...)` färgar, tecknet (+/−) bär informationen; `StatusColors` har
  rubrik och triggertexter (ANA-3); `RiskBadge` skriver "Risk 5/7" och läses "Risknivå 5 av 7".
  Kontrollera i båda temana – vinst/förlust har egna ljusa och mörka toner.
- `FundLineChart` sätter en `contentDescription` med period, antal punkter, lägsta och högsta
  värde och i procentläge kurvornas namn (`format_fond_chart_description*` i `strings.xml`).
- Sidhuvudets prickar säger "Uppdaterar kurser i bakgrunden" (`sync_pending`, NAV-6); ett värde på väg säger "Hämtar …" i text, ingen snurra i korten (UI-19).
- Periodvalet, köpnivån i Pågående byte och övriga val (`ChoiceChips`, `AppSegmentedChoice` från android-ui) läses som radioval.
- `Foldout` (android-ui), `ExpandableInfoRow` och `FollowedToggleRow` kommunicerar läget.
- Belopp i `MonoAmountStyle` behåller kolumnerna vid stor text; etiketten kapas, värdet aldrig.
- Tester: Robolectric i `app/src/test` (`EmptyStateTest`, `ChoiceControlsTest`) och instrument i
  `app/src/androidTest` (`RiskBadgeTest`). Det finns
  inget galleri med `fontScale = 1.3` än; komponenternas skärmdumpar ligger i
  `ComponentScreenshotTest` och galleriets (bibliotekets plus Fonders `appSections`) i `ComponentGalleryTest`.

## Gradle (android:android-gradle-logic)

Versioner och SDK-nivåer: KRAVLISTA TP-1 (minSdk 30, targetSdk 36, compileSdk 37) och
`gradle/libs.versions.toml` (AGP 9.4.1, Kotlin 2.4.21, Gradle 9.8.1). En höjning som ändrar
SDK-nivåer uppdaterar TP-1 i samma PR.

- **android-ui** (`se.kodhast.ui` 0.5.0) från GitHub Packages: `implementation` av `ui-components`
  (drar in `ui-theme` och `ui-common`) och `testImplementation` av `ui-testing`. Repot står i
  `settings.gradle.kts` med `includeGroup("se.kodhast.ui")`; inloggningen kommer från
  `GPR_USER`/`GPR_TOKEN` (pluginens hook `android-start` säger om token saknas). I CI sätter
  `.github/actions/setup-android` dem från `secrets.GPR_TOKEN || github.token` och stoppar direkt om
  token inte når paketen. Detaljer i ARKITEKTUR.md → Byggkonfiguration och pluginens skill.
- Två moduler (`:core`, `:app`), ingen `build-logic` och inga convention plugins – rotens
  `build.gradle.kts` har `apply false`-deklarationerna, det gemensamma Java-målet (`subprojects {}`
  med `plugins.withId {}`, som ReseApoteket), Spotless och `cpdCheck`.
- Plugins i `:core`: `kotlin.jvm` och `kotlin.serialization` – inga Android-, Room- eller
  Hilt-beroenden; `:app` har `implementation(project(":core"))`.
- Plugins i `:app`: `android.application` (AGP 9, inbyggd Kotlin), `kotlin.compose`, `ksp`,
  `hilt`, `kotlin.serialization`, `google-services`, `roborazzi`.
- Java 17 utan toolchain: `sourceCompatibility`/`targetCompatibility` 17 och `jvmTarget` 17 för
  alla moduler i rotens `build.gradle.kts`. JDK 21 kör bygget lokalt och i alla CI-jobb (`.github/actions/setup-android`),
  eftersom Robolectric kräver 21 för SDK 36.
- KSP för Room (`room.schemaLocation` = `app/schemas`, även som `androidTest`-assets för
  migreringstesterna) och Hilt.
- `cpdCheck` (PMD CPD via CLI som `JavaExec`, 80 tokens, ingen baslinje)
  över `core/src`, `app/src/main`, `app/src/test`, `app/src/androidTest`, kopplad till `check`.
- Kodstil: ktlint 1.8 (stil `android_studio`) med compose-rules via Spotless, bara lokalt och inte i CI (regel 5). Kör `./gradlew spotlessApply` före push; `spotlessCheck` kontrollerar. Reglerna står i `ktlintRules` i rotens `build.gradle.kts`; nya CompositionLocals läggs i `compose_allowed_composition_locals`.
- `gradle.properties`: `org.gradle.caching` och `org.gradle.parallel` påslagna;
  configuration cache är inte påslagen (skill `ci-budget`).
- `app/google-services.json` är **incheckad** och `google-services` appliceras alltid; utan filen
  fäller pluginet bygget (ingen `authStub`). Uppsättningen: [docs/GOOGLE-SETUP.md](../../../docs/GOOGLE-SETUP.md).
- Release minifieras med keep-regler i `app/proguard-rules.pro` (skill `data-privacy-security`).
- Nytt beroende: byggtidseffekten anges i PR:en (skill `ci-budget`).

## Inloggning (android:firebase-auth)

Inloggningen **krävs** sedan #341 steg D (TP-6, ADR-002 beslut 6): användardatan ligger under `users/{uid}` i
Firestore, och utloggad visas inloggningen före flikarna.

- Kontraktet i `data/auth/`: `AuthUser(id, displayName, email, photoUrl)`, `SignInException.Reason`
  (`CANCELLED`, `NO_CREDENTIAL`, `FAILED`) och `AuthRepository` med `currentUser`, `currentUserId` (känd direkt vid
  start), `signInWithGoogle(activityContext)` och `signOut()`; `FirebaseAuthRepository` bunden i `di/RepositoryModule`.
  `UserSession` (`data/firestore`) gör det till db-bibliotekets `UserScope` (uid och `schemaVersion`).
- **Grinden:** `MainActivity` → `StartGate` (`ui/start`) = android-ui:s `AuthGateHost` med `SignInScreen` (utloggad),
  `UpdateRequiredScreen` (kontots `schemaVersion` nyare än appen) och sedan flytten från Room (`MigrationContent`,
  NFR-9) tills `RoomMigration.state` är `NotNeeded`; först då ritas `AppNavigation`. `StartViewModel` räknar grinden ur
  `UserScope` utan att vänta in versionen (offline först). Inloggningen går via `AccountViewModel.signIn(activityContext)`
  (dubbeltrycksspärr, `signingIn` för "Loggar in …"); `CANCELLED` blir inget felmeddelande. Utloggning i avatarmenyn
  (`AccountViewModel.signOut()`) leder tillbaka till inloggningen.
- **Flytten** (`data/migration`, `RoomMigration`): kopian i Hämtade filer, råa dokument med `FirestoreRawWriter` och
  BULK-spärren, läsning tillbaka från servern, markören `users/{uid}.roomMigration` och en lokal markör i DataStore.
  Workers väntar tills den är klar. Room-tabellerna står kvar till steg F.
- **Spärren** (`CallBrake`, `FirestoreModule`): utlöst visar `FonderNavHost` en `NoticeBanner` ovanför flikraden
  med "Försök igen" (`StartEvent.ResetBrake`).
- Inga Google-scope utöver inloggningen: Drive-backupen och `drive.appdata` togs bort i steg E.
- Sessionen ingår inte i backup-kontraktet (NFR-1), och Auto Backup-reglerna (`backup_rules.xml`,
  `data_extraction_rules.xml`) är include-listor med bara `fonder.db` och `datastore` – lägg aldrig till hela
  filkatalogen.
- `google-services.json`: två `client_type: 1` (debug + release SHA-1) och en `client_type: 3`. Fonder delar
  Firebase-projektet `dagboken-711d2` (Kodhäst) men har en egen namngiven databas `fonder`.
- **Nuvarande läge, avviker från pluginen:** `currentUser` heter inte `authState`, `signOut()` returnerar `Unit`, och
  utloggningen går direkt från avatarmenyn utan `ConfirmDialog` (datan ligger kvar i kontot).

## Databasen (android:firestore-data-layer, android:db-access)

Pluginens skills är det generella (Kodhast/db, `kodhast-db`); här står bara Fonders delar.

- **Databasen** `fonder` (`europe-west1`) i det delade projektet `dagboken-711d2`, rot `users/{uid}`, `schemaVersion` 1
  (`FonderDb` i `:core`). Samlingarna `funds`, `transactions`, `switchWatches`, `suggestionRecords`,
  `suggestionDismissals` och dokumentet `settings/app`; listan står i `FonderDb.COLLECTIONS` och `tools/db/db.config.json`
  (`FonderRulesTest` håller dem lika, `config.test.mjs` dessutom med rules). Cachen (kurser, valuta, metadata, exponeringar) ligger kvar i
  Room och är aldrig Firestore-data; de gamla användartabellerna i Room läses bara av flytten (NFR-9) och tas bort i steg F.
- **Id:n:** `transactions`, `switchWatches` och `suggestionRecords` har numeriska id:n som text
  (`FonderDb.LONG_ID_COLLECTIONS`, `SafeIds.newLongId`), eftersom de pekar på varandra och på målportföljen.
- **`FonderStore`** (`data/firestore`) håller en delad lyssnare per samling (`SharedCollection`) och ett `Mutex` runt
  läs–ändra–skriv; `RecordTransaction` är enda skrivvägen för transaktioner och byten, utom återläsningen av en fil (`BackupRepository`). Spärren har högre gränser än
  bibliotekets förval (10 000/min, 100 000/dygn, motiveringen i `di/FirestoreModule`).
- **Verktygen** i `tools/db` (`fonder-db`, `@kodhast/db` från taggen i `package.json`). Kör i katalogen:
  `npm run db -- stats` (eller `npx kodhast-db stats`). Låsfilen hämtar Kodhast/db via ssh, så installera med
  `GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=url.https://github.com/.insteadOf GIT_CONFIG_VALUE_0=ssh://git@github.com/ npm ci`.
  Nycklarna och återläsningen av veckobackupen: [docs/FIRESTORE-SETUP.md](../../../docs/FIRESTORE-SETUP.md).
- **Nuvarande läge, avviker från pluginen:** db 0.2.0 sätter gränsen på listfrågorna, men `FirestoreModule` ger ingen
  egen `ListLimit`, så `reached` visas ingenstans än (ingen varning i appen).
- **Känsligt:** allt i databasen är ekonomisk persondata (skill `data-privacy-security`). Belopp, andelar, kurser vid köp
  och innehavens namn visas bara när frågan gäller dem; svara hellre med antal per samling.

## Intent-säkerhet (android:android-intent-security)

Bara `MainActivity` (launcher) är exporterad; `InitializationProvider` är `exported="false"`.
Filer väljs och skrivs via SAF (`OpenDocument`, `CreateDocument`) i Inställningar och
importskärmarna. Notisen om väntande beslut (#311, `DecisionNotifier`) öppnar
`MainActivity` med en explicit `FLAG_IMMUTABLE`-`PendingIntent`; aktiviteten läser bara den egna
booleska extran (`DecisionNotifier.opensBeslut`) i `onCreate` och `onNewIntent`, och notisen bär inga
fondnamn eller belopp. Appen har ingen `FileProvider` och tar inte emot delningar; tillkommer något
sådant granskas det med pluginskillen och skill `data-privacy-security`.

## Mockup (android:mockup)

Processen (när, hur, visa och vänta) står i pluginen; det här är Fonders delar.

- **Mallen:** det finns **ingen gemensam canvas än**. Den första mockupen blir mallen: ett
  komponentark med katalogen i `ui/components/` och `ui/diagram/` (skill `shared-ui-components`)
  i ljust och mörkt. Länken skrivs då in här och i CLAUDE.md:s processregel. Beteendearket visar ramarnas
  tillstånd: laddar (ramens laddning och sidhuvudets prickar, NAV-6, UI-19), tomt (`EmptyState`), fel, okänd data ("Risk okänd", ANA-4)
  och lång text som kapas (UI-6).
- **Facit är det byggda:** `ui/theme` och skärmdumparna i `app/src/test/screenshots/`.
- **Byggs av** befintliga komponenter (`SectionCard`, `PeriodRow`, `RiskBadge`, `EmptyState`,
  `FundLineChart` …) i designspråket i skill `ui-style`: nordisk blå, sparsam koppar, M3
  Expressive, Space Grotesk, belopp med tabulära siffror, vinst/förlust med tecken och färg.
  Mörkt tema när det spelar roll: vinst/förlust, diagramkurvor och koppar byter ton.
- **Data:** riktiga svenska texter och påhittad men realistisk portföljdata – fem–sju fonder med
  trovärdiga namn och fondbolag, risknivå 1–7, innehav på några tusen till några hundra tusen
  kronor, avkastning med både plus och minus, en kurshistorik med köpmarkörer, ett bytesförslag.
  Belopp som "12 345,67 kr", "+4,2 %", "−1,8 %". **Aldrig användarens riktiga innehav, belopp
  eller transaktioner** – inte heller avrundade eller "lite ändrade".
- **Tumregel:** padding, ordval, ikonbyte eller färgjustering inom temat → ingen mockup;
  skärmdumpsdiffen i PR:en räcker.
- **Länken** läggs i issuet under rubriken **Design** (skill `android:refine-issue`); koden skrivs
  först efter användarens ok (skill `android:implement-issue`).
- **I PR:en:** Roborazzi-skärmdumpar (ljust + mörkt, `captureLightAndDark`) av det byggda bredvid
  mockup-länken; referenserna spelas in lokalt med `./gradlew :app:recordRoborazziDebug` vid
  avsiktlig designändring och checkas in. Länka dessutom debug-snapshoten (*APK-länken* nedan).

## Arbetsflöde (android:implement-issue)

Stegen står i pluginen; det här är Fonders delar.

- **Repo:** owner `Kodhast`, repo `fonder`, basbranch `master`. Issues och PR:er läses och
  skrivs med GitHub MCP.
- **Lokalt och i CI:** testerna körs lokalt före push när Android SDK finns i `/opt/android-sdk`
  (pluginens hook `android-start` säger om den gör det; annars claude-android `scripts/android-sdk.sh`).
  Går det inte får CI testa – säg det i PR:en. `android.yml` kör `build-and-test` på push och i
  PR som rör koden, och emulatorjobbet `instrumented-tests` **bara i PR** som rör koden det
  testar (skill `ci-budget`).
- **Syskonklasser att följa:** `PortfoljViewModel`, `TransaktionerViewModel`,
  `FundSearchViewModel`; skärmen är `XScreen(viewModel = hiltViewModel())` → tillståndslös
  `XContent` (avsnittet Compose ovan).
- **Kända dubbletter** (skill `shared-ui-components`): rör du `TotalCard`,
  importens laddningsdialoger eller en egen listrad – slå ihop den först, som egen commit.
- **Domänskills:** data → skills `data-safety-backup`, `android:firestore-data-layer` (användardatan),
  `room-migrations` och `android-data-layer` (cachen i Room); frågor om faktisk data → agenten `android:db-inspektor`; diagram → skill `diagram`; loggning, nätverk och Firestore → skill
  `data-privacy-security`.
- **Nätverkskällor:** `data/network/` (Avanza, Handelsbankens fondlista, Riksbanken) är
  odokumenterade källor (TP-10, TP-14); håll parsningen isolerad där och läck den inte in i
  repositories eller ViewModels.
- **Beräkningar** ligger i `domain/usecase/`, aldrig i ViewModel eller composable.
- **Lagerkedjan:** `Compose → ViewModel(StateFlow<UiState>) → Repository → Room/DataStore`, Hilt,
  fel mappas i repository-lagret. Skärmarna skickar händelser till ViewModelns `onEvent()` – sealed
  `XxxEvent` per skärm (Baslinje ovan), inga publika åtgärdsfunktioner.
- **Datakedjan** för ett persisterat fält eller en entitet, i samma ändring: `@Entity`, höjd
  `version`, `MIGRATION_N_N+1` i `MIGRATIONS` och `MigrationXYTest` (skill `room-migrations`);
  fältet i `BackupPayload` med default, i `export()`/`restore()`, fältvakten i
  `BackupSerializerTest` och en assertion i `BackupRoundTripTest` (skill `data-safety-backup`).
- **Loggning:** aldrig hela HTTP-svar, innehav, belopp, transaktioner eller tokens;
  `contentDescription` och 48 dp tryckyta för nya interaktiva element.
- **Testnivåer:** enhet i `app/src/test` (JUnit, MockK, Turbine, Robolectric, Roborazzi,
  `UiConsistencyTest`); Room, migrering, rundtur och Compose i `app/src/androidTest`.
- **Agenter:** huvudsessionen orkestrerar och granskar; agenten `fonder-byggare` tar skärmar,
  komponenter, use cases, nätverkskällor, workers och CI-filer, agenten `fonder-arkitekt` Room-schema,
  migreringar, backup-kedjan, DataStore och arkitekturval, pluginens `android:testskrivare` tester på
  tre eller fler nivåer, `android:granskare` diffen (Granska i rundor) och `android:ci-doktor` rött CI. Går ett steg fel två gånger i
  rad flyttas det upp en nivå (`fonder-byggare` → `fonder-arkitekt`, Sonnet → Opus). Saknar issuet
  **Agent · modell · effort** kompletteras det (avsnittet Issues nedan).
- **`/code-review` krävs** (efter `android:granskare`) när ändringen rör `domain/usecase/`, datalagret,
  Room-schemat, backup-kedjan, en nätverkskälla eller en delad komponent (`ui/components`,
  `ui/diagram`), eller när diffen är större än ett par filer.
- **Commit-områden** efter flik, funktion eller lager, t.ex. `hem`, `portfolj`, `fond`,
  `fondsok`, `beslut`, `transaktioner`, `imports`, `facit`, `bytesfonster`, `riskprofil`,
  `settings`, `room`, `backup`, `network`, `ci`, `claude` – `feat(transaktioner): …`,
  `fix(portfolj): …`.
- **Kommandon:** CLAUDE.md → "Bygg & test" och skill `testing-strategy` → "Innan du anser dig
  klar". Manifest, resurser, proguard eller byggfiler ändrade → release-bygget och lint lokalt
  före push, i två Gradle-anrop (`./gradlew :app:assembleRelease` och sedan
  `./gradlew :app:lintDebug`); de körs inte i PR-flödet (skill `ci-budget`).
- **I PR:en:** krav-ID:n, testplanen (och vad som inte kunde köras lokalt), versionen
  (`versionName`/`versionCode` ur `version.properties`, eller "ingen höjning"), byggtidseffekten
  vid nya beroenden, och för GUI mockup-länken med Roborazzi-skärmdumpar ljust + mörkt
  (`captureLightAndDark`).
- **Emulatortesterna:** jobbet `instrumented-tests` körs i PR:er som rör filtret `instrumented`,
  och `ci-ok` fäller PR:en om det blir rött eller avbryts; ett överhoppat jobb fäller inte (skill
  `ci-budget`).
- **APK-länken:** har en körning gett en installerbar APK – debug-snapshoten
  (`release-debug.yml`, https://github.com/Kodhast/fonder/releases/tag/debug-snapshot), en
  signerad release eller en artifact – avslutas svaret med länken, commit och `versionName`
  (skill `android:release`, steg 4). "Bygget är grönt" utan länk när en APK byggts är ett anti-mönster.

## Granskning (agenten android:granskare)

Pluginens granskare har de generella kontrollpunkterna; de här gäller Fonder i tillägg.

**Läs efter diffen:** persisterad data och backup → `data-safety-backup`; Room-schema →
`room-migrations`; tester → `testing-strategy`; UI, komponenter, diagram → `shared-ui-components`
och `diagram`; CI, beroenden → `ci-budget`; version och PR-innehåll → avsnitten Arbetsflöde och
Release här; GUI → avsnittet Mockup här och `ui-style`.

- **Regel 1:** ändrad `@Entity` eller kolumn utan höjd databasversion, `Migration(X, Y)` och
  `MigrationXYTest`? Ändrad gammal migrering eller `fallbackToDestructiveMigration`? Nytt
  persisterat fält eller DataStore-nyckel som saknas i `BackupPayload`/`BackupSerializer` eller i
  `BackupRoundTripTest`? Serializer som inte tål äldre payload eller okända fält?
- **Regel 2:** nivåerna är JUnit/MockK/Turbine i `test/`, Room och Compose-UI i `androidTest/`
  och migreringstest.
- **Version:** beteende är `app/src/main/**`, `app/build.gradle.kts`,
  `gradle/libs.versions.toml` och andra byggfiler. Versionen står i `version.properties`
  (`versionCode` och `versionName`, aldrig override-logiken i `app/build.gradle.kts`), plus versionsraden överst
  i README och raden i "Versionshistorik".
- **Regel 4:** avvikelse från nordisk blå/koppar, Space Grotesk eller tabulära siffror för
  belopp; en egen listrad i stället för `ItemRow`; en tredje kopia av en känd dubblett
  (`TotalCard`, importens laddningsdialoger) i stället för att slå ihop den;
  baslinjen (`ui-allowlist.txt` ur pluginens `regel4-check.mjs --baseline`) får bara krympa, och `cpdCheck`
  har ingen.
- **Regel 5:** emulatorn i fler jobb än `instrumented-tests`.
- **Integritet:** innehav, belopp, transaktioner eller tokens i loggar. Ändrad `firestore.rules` → en rad i
  `tools/db/test/emulator/rules.test.mjs` för varje nytt fält eller ny samling, samma samlingar i
  `tools/db/db.config.json`, och `android:firebase-security-rules-auditor` på reglerna.

## Issues (android:refine-issue)

- **Repo:** owner `Kodhast`, repo `fonder`; dubblettsökning med `mcp__github__search_issues`
  (`repo:Kodhast/fonder <ord>`).
- **Extra undersökningspunkter:**
  - **Skärmar:** `ui/hem`, `ui/portfolj`, `ui/fond`, `ui/fondsok`, `ui/beslut`,
    `ui/transaktioner`, `ui/imports`, `ui/facit`, `ui/bytesfonster`, `ui/riskprofil`,
    `ui/settings` – och vilka ViewModels, repositories, use cases (`domain/usecase/`) och workers.
  - **Kända dubbletter:** `TotalCard`, importens laddningsdialoger, egna
    listrader – berörs en, slås den ihop först (skill `shared-ui-components`).
  - **Externa källor:** `data/network/` (Avanza, Handelsbanken, Riksbanken) är odokumenterade
    (TP-10, TP-14) – flagga skörheten.
  - **Import:** `data/imports/` (`HoldingsImportParser`, `AvrakningsnotaPdfParser`) och
    matchningen (`FundCompanyMatcher`, `FundNameMatcher`, `ImportFundMatcher`).
  - **Inloggning och backup:** `AuthRepository` (TP-6) och `BackupStatusRepository` (senaste kopian, SET-6).
- **Datakedjan i DoD:** entitet, `version`, migrering + `MigrationXYTest`; fältet i
  `BackupPayload` med default, i `export()`/`restore()`, fältvakten i `BackupSerializerTest`
  uppdaterad och `BackupRoundTripTest` asserterar på det – eller "ingen persisterad ändring", eller
  motivet till att det är cache.
- **Integritet och tillgänglighet i DoD:** logga aldrig innehav, belopp, tokens eller hela
  HTTP-svar; `contentDescription` och 48 dp där det är relevant.
- **Berörda filer** under `app/src/main/kotlin/se/kodhast/fonder/…`.
- **Testplanens nivåer:** enhet i `app/src/test` (ViewModel med MockK/Turbine, Robolectric,
  Roborazzi-skärmdumpar, `UiConsistencyTest`); instrument i `app/src/androidTest` (Compose, DAO,
  migrering, rundtur; i Actions bara i PR som rör koden).
- **Verifiering**, exempel: `./gradlew :app:testDebugUnitTest --tests "*TransactionViewModel*"`,
  eller vilka Roborazzi-bilder som ändras.
- **Acceptanskriterier**, utöver pluginens: `- [ ] Migrering + MigrationXYTest` (om schemat
  ändras), `- [ ] Backup-kedjan + rundturstest` (om användardata), och alltid
  `- [ ] UiConsistencyTest och cpdCheck gröna`. Exempel på ett beteende:
  `- [ ] Sparar en transaktion och den finns kvar efter omstart`.
- **Titel**, exempel: `Transaktioner: bekräftelsedialog vid borttagning av rad`.
- **Etiketter:** repot har ingen fast lista här – fråga, och hämta repots verkliga etiketter om du
  är osäker.
- **Agent · modell · effort** (obligatoriskt). Modellval i [`.claude/README.md`](../../README.md);
  standarden är agentens frontmatter:

  | Agent | Tar | Standard |
  |---|---|---|
  | `fonder-byggare` | skärmar, komponenter, use cases, nätverkskällor, workers, CI-filer | Opus · medium |
  | `fonder-arkitekt` | Room-schema, migreringar, backup-kedjan, DataStore, arkitekturval | Opus · high (Fable vid väldigt komplexa issues) |
  | `android:testskrivare` | tester när tre eller fler nivåer berörs | Sonnet · medium |
  | `android:granskare` | granskningsrundorna, alltid med | sessionens modell · medium |
  | `android:ci-doktor` | rött CI – startas vid behov, anges inte i förväg | Sonnet · medium |

  Room-schema, migreringar och backup-kedjan minst `fonder-arkitekt` · Opus · high. Exempel: `fonder-arkitekt` ·
  Opus · high – migrering och backup-kedjan; `fonder-byggare` · Opus · medium – skärmen.

## Release (android:release)

- **Versionsfilen** är `version.properties`: `versionCode=<n>` och `versionName=<version>`, som
  `app/build.gradle.kts` läser. `versionNameOverride` sätts enbart av workflowernas
  `-PversionNameOverride` och går före `versionName`. README har två ställen: versionsraden
  överst (`> Version: <version> …`) och raden under "Versionshistorik". Alla höjs och skrivs i
  funktions-PR:en.
- **Workflow:** `release.yml` (owner `Kodhast`, repo `fonder`), tre jobb (detaljer och kostnad i
  skill `ci-budget`):
  - `gate` (sekunder, plus väntan på CI) stannar om commiten inte ligger på `master` eller om `ci-ok` i `android.yml`
    inte är grönt på exakt den commiten – enhetstester, skärmdumpar och `cpdCheck` körs alltså inte
    om. Löser taggen (push av tagg `v*`, eller `workflow_dispatch` med `publish_release` – då skapas
    taggen på den dispatchade commiten, och workflowen vägrar om den redan finns).
  - `instrumented` kör emulatortesterna (`instrumented.yml`) om de inte redan var gröna i en PR
    vars kod i filtret `instrumented` är densamma.
  - `release` avkodar keystoren `fonder.jks` ur `SIGNING_KEYSTORE_BASE64` (konverterad till legacy
    PKCS12), kör `:app:assembleRelease` (med `-PversionNameOverride` när `version_name` anges) och
    sedan `:app:lintDebug`, laddar upp artifacten `fonder-release`, publicerar GitHub Release
    `Fonder v<version>` med automatisk changelog och raderar keystoren.
- **Pågår `android.yml` på `master`-HEAD väntar `gate`**, högst 15 minuter; blir den röd stannar
  releasen. Ett testbygge går bara från `master`.
- **Secrets:** `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`,
  `SIGNING_KEY_PASSWORD`. `app/google-services.json` är incheckad och behöver ingen secret.
- **Har `BackupPayload.FORMAT_VERSION` höjts sedan förra releasen:** nämn det tydligt – en äldre
  app avvisar då nya säkerhetskopior (skill `data-safety-backup`), och höjningen är major om
  äldre appar inte kan läsa formatet.
- **Kravlistan:** TP-kraven matchar SDK-nivåerna i `app/build.gradle.kts` (`compileSdk`,
  `minSdk`, `targetSdk`).
- **Dispatch:** `workflow_id: release.yml`, `ref: master`,
  `inputs: { version_name: "<version>", publish_release: "true" }` – `version_name` utan `v`,
  `publish_release` som sträng (standard `false`, valfri). Med bara `version_name` blir det ett
  testbygge: den signerade APK:n som artifacten `fonder-release`, ingen tagg och ingen Release –
  länka artifacten.
- **Debug-snapshot:** `release-debug.yml` (bara `workflow_dispatch`, valfri `version_name` →
  `-PversionNameOverride`) bygger en debug-APK, signerad med den incheckade `app/debug.keystore`,
  och publicerar den som rullande pre-release under taggen `debug-snapshot`, som skrivs över vid
  varje körning (artifact `fonder-debug`). Ingen versionshöjning, ingen tagg `v*`. Länka
  https://github.com/Kodhast/fonder/releases/tag/debug-snapshot med commit och `versionName`.
- **APK:n** heter `fonder-<versionName>-<tidsstämpel>.apk`; sammanfattningen börjar
  `Släppt: Fonder v<version>`.
- **Lokal reserv:** `./gradlew :app:assembleRelease` kräver `fonder.jks` i `app/` och
  signeringslösenord via `local.properties` (`signing.storePassword`, `signing.keyAlias`,
  `signing.keyPassword`) eller `SIGNING_*`-miljövariabler – saknas de byggs `release` osignerat.
  APK:n hamnar i `app/build/outputs/apk/release/`. Checka aldrig in keystoren (skill
  `data-privacy-security`).
