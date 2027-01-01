---
name: testing-strategy
description: "Fonders testregel (regel 2, NFR-2): ingen beteendeändring utan tester på rätt nivå, och flaky tester är buggar. Ladda alltid när funktionalitet läggs till, ändras eller rättas – ViewModel, use case, repository, DAO, migrering, parser, worker, composable eller bugg. Trigger-ord: test, JUnit, MockK, Turbine, androidTest, MigrationXYTest, BackupRoundTripTest, fältvakt, Robolectric, Roborazzi, skärmdump, fake, kontraktstest, Konsist, emulator, regression, flaky, TDD."
---

# Teststrategi i Fonder

**Det generella står i skill `android:testing-strategy`** (pluginen): tester på varje berörd
nivå, befintliga tester uppdateras och tas aldrig bort, flaky är en bugg, mönstren,
skärmdumpsreglerna, fallgroparna och anti-mönstren. Här står det som är Fonders: nivåerna och
var de körs, hjälparna, kommandona och den flakiness som redan bitit här.

Krav: NFR-2 (tester), NFR-1 (rundtur), NFR-3 (migrering) i KRAVLISTA.md.

## Nivåer (enda källan för denna tabell)

| Nivå | Var | Verktyg | Körs i CI |
|---|---|---|---|
| Domän: modeller och rena use cases, formatering | `core/src/test` (`:core:test`, ren JVM) | JUnit4, kotlinx-coroutines-test | `android.yml` (`build-and-test`) |
| Use cases som läser repositories, parsers | `app/src/test` | JUnit4, kotlin.test, fakes | `android.yml` (push + PR) |
| ViewModel, repository, worker-logik | `app/src/test` | JUnit4, MockK, Turbine, kotlinx-coroutines-test, fakes | `android.yml` |
| Backupformatet + fältvakten | `app/src/test/…/data/repository/BackupSerializerTest.kt` | JUnit4 | `android.yml` |
| Firestore-codecs, `FonderRules` mot `firestore.rules`, samlingstabellen | `core/src/test/…/data/firestore/` | JUnit4, db-testings `FakeCollections`, fixturen i `tools/db/test/fixtures/` | `android.yml` |
| Rundtur `BackupPayload` ↔ Firestore + fältvakten | `app/src/test/…/data/repository/BackupDocumentsTest.kt` | JUnit4, `FakeCollections` | `android.yml` |
| Rules mot emulatorn, `tools/db` | `tools/db/test/` (`npm test`; `npm run test:emulator` kräver Java och laddar ner emulatorn) | node:test, Firebase-emulatorn | `rules.yml` (på begäran och vid release) |
| Room-DAO | `app/src/androidTest/…/data/room/*DaoTest.kt` | AndroidX Test, in-memory Room | `instrumented-tests` (bara PR) |
| Migrering | `app/src/androidTest/…/data/room/MigrationXYTest.kt` | rå `SQLiteDatabase` (skill `room-migrations`) | `instrumented-tests` |
| Backup-rundtur | `app/src/test/…/data/repository/BackupRoundTripTest.kt` | Robolectric: användardatan i `FakeCollections` (`TestFonderData`), Rooms cache, riktig DataStore | `android.yml` |
| Repositories mot Firestore | `app/src/test/…/data/repository/Firestore*RepositoryTest.kt`, `data/firestore/FonderStoreTest.kt` | JUnit4, `TestFonderData` (db-testings `FakeCollections`); felvägar med `SilentAndroidLog` | `android.yml` |
| Compose-UI (skärmar och komponenter) | `app/src/androidTest/…/ui/**` | `createComposeRule` mot `*Content` | `instrumented-tests` |
| WorkManager-schemaläggning | `app/src/androidTest/…/worker/` | `work-testing` | `instrumented-tests` |
| Compose-UI i JVM | `app/src/test/…/ui/**` (först: `ui/components/EmptyStateTest.kt`) | Robolectric (`@RunWith(RobolectricTestRunner::class)`) + `createComposeRule`; SDK, mått och `Application` i `app/src/test/resources/robolectric.properties` | `android.yml` (`build-and-test`) |
| Skärmdump | `app/src/test` + referensbilder i `app/src/test/screenshots/` | Roborazzi via `composeRule.captureLightAndDark(name) { … }`, ljust + mörkt – en per komponent i `ComponentScreenshotTest` och `FundLineChartScreenshotTest` | `android.yml` (`build-and-test`): `verifyRoborazziDebug` – samma körning som enhetstesterna, jämför mot referenserna med 0,1 % pixeltolerans och fäller vid skillnad; diffbilderna som artifact `screenshot-diffs`. Se "Skärmdumpsreferenser" nedan |
| Konsistens (regel 4) | `app/src/test/…/consistency/UiConsistencyTest.kt` mot hela `app/src/main` (`:core` skannas inte: utan Compose-, Vico- och coroutines-beroenden kan inget av mönstren förekomma där) | Konsist + `ui-forbidden.txt`/`ui-allowlist.txt` | `android.yml` (`build-and-test`) |
| Dubbelkod (regel 4) | hela `core/src` och `app/src` (`main`, `test`, `androidTest`), utan baslinje | `./gradlew cpdCheck` (PMD CPD) | `android.yml` (`build-and-test`) |
| Regel 4: konfigurationen, de delade exemplen och baslinjen | `.claude/regel4.json` + mönsterfilerna (motorn och dess test i claude-android) | pluginens `regel4-check.mjs --verify` | `android.yml` (`changes`, varje PR) |

Vad som körs när i CI står i skill `ci-budget` (enda källan). **Selektiv körning ändrar inte
kravet på att skriva tester.**

Testernas paketstruktur **speglar** `main`: en ViewModel i `ui/settings/` testas i
`test/…/ui/settings/`.

## Vad ska testas när du ändrar X

| Ändring | Lägg till / uppdatera |
|---|---|
| Use case i `domain/usecase/` | Enhetstest med kantfallen – `PortfolioCalc`, `RealizedGainCalculator`, `SwitchPlanCalc`, `NavCalendar` m.fl. Logiken bor här just för att den ska gå att testa så. |
| ViewModel / UiState | Initialt state, varje händelse → nytt state, felväg; Turbine; `StandardTestDispatcher` + `Dispatchers.setMain`/`resetMain()` |
| Repository | Mot en **fake** DAO/källa, inte mockad Room; verifiera `Flow`-emission och att fel mappas i repository-lagret |
| DAO / `@Query` | Instrumenttest mot in-memory Room (`FundDaoTest`, `SuggestionRecordDaoTest`) |
| Room-schema | `MigrationXYTest` – skill `room-migrations` |
| Persisterad data | Fältvakten i `BackupSerializerTest` + `BackupRoundTripTest` – skill `data-safety-backup` |
| Firestore-fält eller -samling | Codec och `FonderRules` med fixturen (`documents.json`, `violations.json`) – samma filer som rules-testet läser, så att Kotlin och rules prövas mot samma fall; kontrakt mot fake med db-testings `FakeCollections`, aldrig mockad Firestore – skill `data-safety-backup` → Firestore |
| Extern källa (Avanza, Handelsbanken, Riksbanken) | Parsertest mot **sparad** HTML/JSON. Aldrig ett test mot nätet. |
| Skärm | Compose-test mot den tillståndsdrivna `*Content`-funktionen med handskrivet `UiState`: rendering, aktiverad/inaktiverad, klick → callback |
| Delad komponent | Compose-test – nya i `app/src/test/…/ui/components/` med Robolectric (billigare än emulatorn), befintliga ligger i `androidTest/…/ui/components/`; skärmdump ljust + mörkt med `captureLightAndDark` |
| Bugfix | **Först** ett test som reproducerar buggen och faller, sedan fixen |

**Ändras en text, en etikett eller ett flöde på en skärm:** sök efter den i `app/src/androidTest` och
uppdatera provet före push. Emulatortesterna körs i PR:en, så ett missat prov syns annars först där
(#316, #322).

## DRY i tester (regel 4 gäller även här)

| Hjälpare | Var | Ersätter |
|---|---|---|
| `FakeFundMetadataRepository`, `FakeSwitchWatchRepository`, `FakeSuggestionRecordRepository`, `FakeSuggestionDismissalRepository`, `FakeCachedPriceRepository` | `app/src/test/…/data/repository/` | egna fakes per test |
| `fullBackupPayload()` (varje fält satt) | `app/src/test/…/data/repository/BackupFixtures.kt` | egen payload i backup- och Firestore-testerna |
| `FirestoreFixture`, `repoFile`/`repoJson` | `core/src/test/…/data/firestore/`, `core/src/test/…/testing/RepoFiles.kt` | egen läsning av fixturen, rules eller `db.config.json` |
| `testPreferencesRepository` | `app/src/test/…/testing/TestPreferences.kt` | egen DataStore-uppställning per test (på testets dispatcher) |
| `FakeFundPriceRefreshScheduler` | `app/src/test/…/worker/` | egen schemaläggare i ViewModel-tester |
| `captureLightAndDark` (extension på compose-regeln; `animated` för oändliga animationer, `screen` för dialoger, `ready = { isDrawn() }` för diagram) | `app/src/test/…/testing/Screenshots.kt` | egna Roborazzi-anrop och egen temaväxling. Anropa aldrig `captureRoboImage(path) { … }` bredvid en `createComposeRule` – det startar ett andra fönster och bilden blir tom |
| `contracts` (`ContractEnvironment(AppErrors, DataError.Network) { FonderTheme(content = it) }`) för android-ui `ui-testing`:s `runListScreenContract`/`runEditScreenContract`/`runDetailScreenContract` | `app/src/test/…/testing/Contracts.kt` | eget tema, egen felöversättning eller eget "försök igen"-fel per skärmtest; varje skärm på en ram kör kontraktet med `contracts` |
| `MainDispatcherRule` *(planerad)* | `app/src/test/…/testing/` | `Dispatchers.setMain` i varje test |

Behövs samma uppställning på två ställen → gör en hjälpare innan det tredje. Lägger du en
metod på ett interface måste **alla** fakes uppdateras, annars bryts testbygget.

## Projektmönster

Fake framför mock: `object : Interface { … }` i testfilen eller en delad `Fake*`.

- **Separera skärm från tillstånd.** Varje skärm har en `*Content`-funktion utan
  ViewModel/Hilt (`SettingsContent`, #27); testerna renderar den.
- **Händelser är fält i tillståndet** (`saved`, `startedSwitchWatchId`): ViewModel-testet väntar i
  `uiState.test { … }` tills fältet är satt, kvitterar (`onSavedHandled()`) och visar att det är
  borta och inte kommer tillbaka (`expectNoEvents()`). Skärmens kvittering testas med Robolectric mot
  den ViewModel-kopplade skärmen: exakt en navigering, ingen ny efter
  `StateRestorationTester.emulateSavedInstanceStateRestore()` (rotation), och en händelse som kom
  medan skärmen inte visades utförs när den visas (`RiskProfilScreenSavedTest`).
- **Testnamn:** svenska meningar i backticks i `app/src/test`; i `androidTest` vanliga
  identifierare (`snake_case`) utan kommatecken – D8 dexar inte sådana metodnamn.

## Flakiness som redan bitit

Verkliga fall – de kostade tid att hitta:

1. **DataStore på sin egen dispatcher.** `PreferenceDataStoreFactory.create` utan `scope`
   skriver på en `Dispatchers.IO`-scope frikopplad från testets `StandardTestDispatcher`;
   `awaitItem()` väntade på riktig klocktid och överskred ibland Turbines timeout i CI. Ge
   alltid DataStore testets dispatcher:
   `PreferenceDataStoreFactory.create(scope = CoroutineScope(dispatcher + SupervisorJob()), …)`.
2. **`performScrollTo` före varje knappklick i Inställningar.** En knapp under skärmkanten är
   komponerad – `assertExists` passerar, `performClick` kastar inget, men klicket landar
   utanför noden och callbacken uteblir. Har bitit två gånger (#78, #80). I en lat lista:
   `performScrollToIndex` på listans testtagg (UI-5).
3. **Inga kommatecken i instrumenterade testnamn.** D8 vägrar representera `,` i ett
   metodnamn – `dexBuilderDebugAndroidTest` föll innan emulatorn startade.

Ser du ett test falla ibland: leta efter en tidsberoende väntan, ett klick som inte landar
eller delat tillstånd mellan tester. Kör inte om.

## Assertera på beteende, inte på att vi inte vet

Saknad data ska ge "kunde inte beräknas", aldrig 0 eller ett tomt värde som ser ut som ett
svar (ANA-4). Testa **den** skillnaden – att ett saknat NAV ger "ej utvärderat" och inte noll
är precis den bugg som annars slinker igenom.

## Skärmdumpsreferenser

Referensbilderna i `app/src/test/screenshots/` är facit för `verifyRoborazziDebug`, som CI kör i
stället för `testDebugUnitTest` (skill `ci-budget`). En vanlig `testDebugUnitTest` skriver och
jämför inga bilder.

- **Avsiktlig visuell ändring eller ny skärmdump:** `./gradlew :app:recordRoborazziDebug` lokalt
  (Android SDK i sessionen), granska de ändrade bilderna i `git diff --stat
  app/src/test/screenshots/` och checka in dem **i samma PR** som ändringen. Spela aldrig in för
  att få en oavsiktlig diff grön – rätta koden.
- **Rött i CI:** hämta artifacten `screenshot-diffs`; `<namn>_compare.png` visar referens, ny bild
  och diff sida vid sida. Lokalt: `./gradlew :app:verifyRoborazziDebug`, bilderna hamnar i
  `app/build/outputs/roborazzi/`.
- **Tolerans:** 0,1 % av pixlarna (`CHANGE_THRESHOLD` i `testing/Screenshots.kt`, enda stället) –
  för enstaka kantutjämnade pixlar mellan maskiner. Färg, form och avstånd fäller; ett enstaka
  ändrat tecken i en helskärmsbild (~250 av 4,9 miljoner pixlar) gör det inte, så texter
  kontrolleras i Compose-testerna. Höj inte toleransen för att få grönt – en bild som skiljer
  mellan körningar är flaky (se nedan) och ska göras deterministisk (`animated`, `ready`).

## Innan du anser dig klar

```bash
./gradlew :app:verifyRoborazziDebug            # som CI: enhetstester, Robolectric, UiConsistencyTest och skärmdumpsjämförelsen
./gradlew :app:recordRoborazziDebug            # bara vid avsiktlig visuell ändring – checka in bilderna
./gradlew cpdCheck                             # copy-paste-detektor (regel 4)
./gradlew spotlessApply                        # kodstil (ktlint + compose-rules), före push – inte i CI
./gradlew :app:compileDebugAndroidTestKotlin   # instrumenttester ska minst kompilera
./gradlew :app:connectedDebugAndroidTest       # kräver emulator/enhet
node <claude-android>/plugins/android/hooks/regel4-check.mjs --verify .  # regel 4 och baslinjen (ingen SDK behövs)
```

**Manifest, resurser, `proguard-rules.pro` eller byggfiler ändrade** (`app/build.gradle.kts`,
`build.gradle.kts`, `settings.gradle.kts`, `gradle/**`, `gradle.properties`) → kör dessutom
release-bygget och lint lokalt före push:

```bash
./gradlew :app:assembleRelease                 # R8 + resursskrympning; osignerat utan SIGNING_*
./gradlew :app:lintDebug                       # i ett eget anrop
```

Två anrop, inte `./gradlew :app:lintDebug :app:assembleRelease`: i samma anrop kör
`kspDebugKotlin` och `kspReleaseKotlin` parallellt och krockar om Room-schemat i `app/schemas/`
("Empty schema file", se `quality.yml`). De körs inte i PR-flödet (skill `ci-budget`).

**Kör det du ändrat lokalt innan varje push** när Android SDK finns (pluginens hook
`android-start` säger om den gör det) – en röd CI-runda är det dyraste som finns. Kör en Gradle-körning i
taget. `LC_ALL=C.UTF-8` (testnamn med å/ä/ö) sätts av `.claude/settings.json`. Saknas SDK:
installera den – det är alltid ok att installera Android SDK och liknande verktyg i sessionen
(`bash /home/user/claude-android/scripts/android-sdk.sh` (eller `/opt/claude-android/...` i appprojekten); `android-start` skriver
`sdk.dir` i `local.properties` vid nästa sessionsstart, eller lägg raden själv). Går det inte får CI bekräfta – säg det i PR:en. `android.yml` kör kompilering och enhetstester på push och i PR som rör koden, och
emulatortesterna (`instrumented-tests`) **bara i PR** som rör `app/src/main`,
`app/src/androidTest` eller byggfilerna – en ren push ger ingen instrumenttäckning (skill
`ci-budget`). Vid rött CI – låt
agenten `android:ci-doktor` diagnostisera.

## För testskrivaren

Agenten `android:testskrivare` (pluginen) läser det här utöver tabellerna ovan:

- **Läs också** `data-safety-backup` och `room-migrations` vid data, `diagram` vid diagrammatematik.
- **Nivåer:** ren logik (`domain/usecase`, parsers i `data/network` och `data/imports`,
  ViewModels, workers) → JUnit/MockK/Turbine i `app/src/test/`; Room-DAO:er, Compose-UI och
  WorkManager-schemaläggning → `app/src/androidTest/`; schemaändring → `MigrationXYTest` som
  bygger det gamla schemat för hand; persisterat fält → `BackupRoundTripTest` och
  `BackupSerializerTest`.
- **Parsers** testas mot sparade svar från Avanza, Handelsbanken och Riksbanken – aldrig mot nätet.
- **Testdata** är syntetisk – aldrig utdrag ur en riktig backup eller avräkningsnota.
- **Kör** `:app:testDebugUnitTest` och `:app:compileDebugAndroidTestKotlin`; instrumenttester
  bekräftas i CI.
