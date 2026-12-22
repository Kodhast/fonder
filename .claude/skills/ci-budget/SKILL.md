---
name: ci-budget
description: "Fonders CI-regel (regel 5): en PR kostar ca 8 Actions-minuter, plus instrumenttesterna bara när PR:en rör koden de testar; release-bygge (R8) och lint körs veckovis, på begäran och vid release. Enda källan för tabellen över vad som körs när. Ladda alltid vid .github/workflows, Gradle-inställningar, nya beroenden eller plugins, testnivåer, eller när CI är långsam. Trigger-ord: CI, Actions, android.yml, quality.yml, byggtid, cache, paths-filter, emulator, lint, R8."
---

# CI-budget i Fonder

**Det generella står i skill `android:ci-budget`** (pluginen): formen på `android.yml`
(`changes`, `ci-ok`), teknikerna som håller tiden nere och anti-mönstren. Här står Fonders
tabell, mätta siffror, kända problem och felklasser.

**Regel:** en PR ska kosta ca **8 Actions-minuter** på varm cache, plus instrumenttesterna på
emulator **bara** när PR:en rör koden de testar. Release-bygge (R8) och lint hör inte till
PR-flödet; de körs på begäran, veckovis och vid release. Nya beroenden eller plugins får inte
fördubbla byggtiden – ange uppmätt effekt i PR:en. Att slippa köra ett test är aldrig ett skäl
att inte skriva det (regel 2).

**Läget i dag** (uppskattat, varm cache, varje jobb debiteras uppåt till hel minut):

| Händelse | Jobb som körs | Actions-minuter |
|---|---|---|
| PR som bara rör dokument, `.claude/` eller andra workflows | `changes` (med regel 4-kontrollen) + `ci-ok` | ~2 |
| PR som rör `tools/fondmatte/**` eller skill `fondmatematik` (testindata till `TaxCalcTest`) | som en kod-PR, utan emulatorn | ~6–7 |
| PR som rör kod eller byggfiler | `changes` + `build-and-test` + `ci-ok` | ~6–7 |
| PR som rör `firestore.rules`, `firebase.json` eller `tools/db/**` | dessutom `rules-test` (`rules.yml`) | +~1–2 |
| … och `core/src/main/**`, `app/src/main/**`, `app/src/androidTest/**` eller byggfiler | dessutom `instrumented-tests` | +~10–15 |
| Push till `master` | `changes` + `build-and-test` + `ci-ok` | ~6–7 |
| Veckovis `quality.yml` (bara om `master` ändrats) | `quality` | ~8–12 |
| Veckovis `backup.yml` (krypterad export av Firestore) | `backup` | ~1 |
| Release (`release.yml`) | `gate` + `release` (signerat R8-bygge och `lintDebug`) | ~9–12 (före grindarna ~6–8) |
| … och instrumenttesternas kod inte grön i en PR med samma innehåll | dessutom `instrumented` (`instrumented.yml`) | +~10–15 |

Före CI-etappen kostade varje PR-push ~17–20 minuter (`build-and-test` + `release-build` +
emulatorn i `instrumented.yml`, oavsett vad PR:en ändrade). Siffrorna ovan är uppskattningar –
ersätt dem med uppmätta värden när de finns.

**Skärmdumpsjämförelsen** (`verifyRoborazziDebug` i stället för `testDebugUnitTest`) lade
inget jobb till och uppskattas till **+0–10 s** per kod-PR (se "När du lägger till något").

**`:core`-modulen (#171)** lade inget jobb till: `:core:test` körs i samma Gradle-anrop i
`build-and-test`, och domänens tester flyttade dit från `testDebugUnitTest` – samma antal tester.
Uppskattat **±0–15 s** per kod-PR (en modul till att konfigurera och kompilera, i gengäld rena
JVM-tester utan Android-klassväg och build cache som hoppar över `:core` när bara `:app` ändrats).
Ersätt med uppmätt värde efter första körningen.

**Verkstads-PR:en** lade till regel 4-kontrollerna och JVM-UI-testerna i de befintliga jobben –
inga nya jobb. Uppskattat tillägg (varm cache): hooktestet ~2 s i `changes`; i `build-and-test`
`cpdCheck` ~7 s (PMD CPD över ~270 filer, uppmätt lokalt), `UiConsistencyTest` (Konsist tolkar
`app/src/main`) ~5–10 s, Robolectric-uppstart ~10–20 s för den första testklassen plus
SDK-jaren (~100 MB) en gång per cachenyckel, och något längre testkompilering – sammanlagt
**~+0,5–1 minut** per kod-PR. Ersätt med uppmätt värde efter första körningen.

## Vad som körs när (enda källan för denna tabell)

Tabellen beskriver workflowfilerna **som de är** och ska kontrolleras mot dem vid varje ändring i
`.github/workflows/` – ändra båda i samma PR. Det som pluginens kontroll fäller bygget för
är filtertabellen nedan; jobbtabellen därunder kontrolleras inte automatiskt.

**Filtren** i `changes` (`dorny/paths-filter`) står här, och pluginens dokumentkontroll
(`doc-checks.mjs .`, claude-android) fäller `changes` när tabellen och `android.yml` skiljer sig:

<!-- ci-table:start -->
| Filter | Sökvägar | Körs |
|---|---|---|
| `app` | `core/src/**`, `core/build.gradle.kts`, `tools/fondmatte/**`, `.claude/skills/fondmatematik/**`, `app/src/**`, `app/build.gradle.kts`, `config/**`, `build.gradle.kts`, `settings.gradle.kts`, `gradle/**`, `gradle.properties`, `.github/workflows/android.yml`, `.github/actions/setup-android/**` | `build-and-test` (`TaxCalcTest` jämför ISK-parametrarna i `tools/fondmatte` och skill `fondmatematik`, issue #199) |
| `instrumented` | `core/src/main/**`, `core/build.gradle.kts`, `app/src/main/**`, `app/src/androidTest/**`, `app/build.gradle.kts`, `build.gradle.kts`, `settings.gradle.kts`, `gradle/**`, `gradle.properties` | `instrumented-tests` (emulatorn), bara i PR; `release.yml` läser samma filter |
| `rules` | `firestore.rules`, `firebase.json`, `tools/db/**`, `.github/workflows/rules.yml`, `.github/actions/setup-db-tools/**` | `rules-test` (Firestore-reglerna och `tools/db` mot Firebase-emulatorn, ADR-002), bara i PR |
| – | allt annat (`*.md`, `.claude/**`, andra workflows) | bara `changes` med nyckelgrinden och dokumentkontrollerna |
<!-- ci-table:end -->

Jobben:

<!-- workflow-table:start -->
| Workflow · jobb | Trigger | Villkor | Steg |
|---|---|---|---|
| `android.yml` · `changes` (timeout 5) | `pull_request` och `push` mot `master`, `workflow_dispatch` (input `instrumented`) | alltid | nyckelgrind (`git ls-files '*.jks' '*.keystore' '*.p12' '*.pem'` utom `app/debug.keystore`); dokumentkontrollerna (claude-android utcheckat till `.claude-android`, sparse `plugins/android`: `doc-checks.mjs .` – länkar, skill- och agentnamn och filtertabellen ovan mot `android.yml` – och regel 4-kontrollen `regel4-check.mjs --verify .`: konfigurationen, de delade exemplen, baslinjen i `ui-allowlist.txt`); i PR `dorny/paths-filter@v3` med filtren i tabellen ovan; sammanfattning "Vad körs" |
| `android.yml` · `build-and-test` (timeout 8) | som ovan | PR: filtret `app`; `push`/`workflow_dispatch`: alltid | `setup-android` (provar att token når android-ui och sätter `GPR_USER`/`GPR_TOKEN`, JDK 21 och `setup-gradle`, cache skrivs från `master`, läses i PR), `actions/cache@v4` för Robolectrics SDK-jar (`~/.m2/repository/org/robolectric`), **ett** Gradle-anrop `--continue :core:test :app:compileDebugKotlin :app:verifyRoborazziDebug :app:compileDebugAndroidTestKotlin :cpdCheck` med build cache (`org.gradle.caching=true`) – `:core:test` kör domänens rena JVM-tester; `verifyRoborazziDebug` kör `testDebugUnitTest` (alla enhetstester, Robolectric-testerna och `UiConsistencyTest`) **en gång** med skärmdumpsjämförelsen mot `app/src/test/screenshots/` påslagen (tolerans 0,1 % pixlar i `captureLightAndDark`); testrapporterna (`core` och `app`) och CPD-rapporten som artifact (`test-results`, `if: always()`), vid fel även diffbilderna (`screenshot-diffs`: `app/build/outputs/roborazzi/`, `app/build/test-results/roborazzi/`, `app/build/reports/roborazzi/`; `if: failure()`, 7 dagar) |
| `android.yml` · `instrumented-tests` | som ovan | PR: filtret `instrumented`; `workflow_dispatch`: input `instrumented`; aldrig på `master`-push. `needs: build-and-test` – startar inte om bygget är rött | anropar `instrumented.yml` (check-run `instrumented-tests / instrumented`) |
| `instrumented.yml` · `instrumented` (timeout 18) | bara `workflow_call` (från `android.yml` och `release.yml`) | – | `setup-android`, KVM, `reactivecircus/android-emulator-runner@v2` (API 36, `google_apis`, x86_64, `pixel_6`) med `:app:connectedDebugAndroidTest`; fel-stackar och rapport som artifact. Ingen AVD-cache |
| `android.yml` · `rules-test` | som ovan | PR: filtret `rules`; aldrig på `master`-push | anropar `rules.yml` (check-run `rules-test / rules`) |
| `rules.yml` · `rules` (timeout 10) | `workflow_call` (från `android.yml`), `workflow_dispatch` (input `deploy`) | – | `setup-db-tools` (Node 22, `npm ci --ignore-scripts` i `tools/db`, Java 21 och emulatorcachen), `npm test` (samlingarna i rules, `db.config.json` och `firebase.json`) och `npm run test:emulator` (rules och `kodhast-db` mot emulatorn, projekt `demo-fonder`, databas `fonder`) |
| `rules.yml` · `deploy` (timeout 10) | `workflow_dispatch` | input `deploy` och `master`; `needs: rules` | `firebase deploy --only firestore:fonder --project dagboken-711d2` med nyckeln i `FIREBASE_RULES_SERVICE_ACCOUNT`, skriven till fil av `kodhast-db write-credentials` (docs/FIRESTORE-SETUP.md) |
| `backup.yml` · `backup` (timeout 10) | `schedule` söndagar 03:37 UTC, `workflow_dispatch` | schemalagd körning hoppar över när hemligheterna saknas | `setup-db-tools`, `kodhast-db export` med `FIREBASE_SERVICE_ACCOUNT` (utskriften till `/dev/null`: loggen är publik), `gpg --symmetric` med `BACKUP_PASSPHRASE`, artifact `firestore-backup` (90 dagar); klartexten raderas |
| `android.yml` · `ci-ok` (timeout 2) | som ovan | alltid (`if: always()`) | grönt när alla jobb ovan blivit `success` eller `skipped` – **enda obligatoriska statuskravet** |
| `quality.yml` · `quality` (timeout 20) | `schedule` måndagar 04:23 UTC, `workflow_dispatch` | schemalagd körning hoppas över om senaste gröna `quality.yml` gällde samma commit | `setup-android` (cachen bara läsning), `:app:assembleRelease` osignerat och sedan `:app:lintDebug` (separata anrop – i samma anrop krockade debug- och release-KSP om Room-schemat) (R8 + resursskrympning); lintrapport som artifact vid fel |
| `release-debug.yml` · `release-debug` | bara `workflow_dispatch` | – | `:app:assembleDebug` (valfritt `-PversionNameOverride`), ersätter den rullande releasen `debug-snapshot` |
| `release.yml` · `gate` (timeout 20) | tagg `v*` eller `workflow_dispatch` (`version_name`, `publish_release`) | alltid | stannar om commiten inte ligger på `master` eller om check-run `ci-ok` på exakt commiten inte är `completed success` (väntar högst 15 min på att den blir klar); löser taggen (vägrar om den finns); `run_instrumented=false` bara om en grön PR-körning av `android.yml` har ett grönt instrumenttestjobb på en commit vars sökvägar i filtret `instrumented` (läst ur `android.yml` med `yq`) är oförändrade |
| `release.yml` · `instrumented` | som ovan | `gate`: `run_instrumented` | anropar `instrumented.yml` |
| `release.yml` · `release` (timeout 30) | som ovan | `gate` grön och `instrumented` `success` eller `skipped` | avkodar keystore ur secrets, `:app:assembleRelease` signerat, sedan `:app:lintDebug` i eget anrop (KSP-krocken om Room-schemat), lintrapport vid fel, artifact, GitHub Release, raderar keystore. Enhetstester och skärmdumpar körs inte om – `ci-ok` på commiten är beviset |
<!-- workflow-table:end -->

`concurrency: ci-${{ github.workflow }}-${{ github.ref }}` med `cancel-in-progress` bara för
`pull_request` – en ny push till PR:en avbryter den förra körningen; `master` avbryts aldrig.

**Körs emulatortesterna måste de vara gröna för merge.** `ci-ok` har `instrumented-tests` i
`needs` och fäller på allt utom `success` och `skipped`: ett rött eller avbrutet
`instrumented-tests` gör `ci-ok` rött och blockerar PR:en, ett överhoppat (filtret
`instrumented` orört) gör det inte.

## Kända problem

1. ~~Release-bygget (R8) körs i varje PR~~ *(löst i CI-etappen: `quality.yml` veckovis och `release.yml`, NFR-2)*.
2. ~~`instrumented.yml` saknar paths-filter~~ *(löst: jobbet `instrumented-tests` i `android.yml` bakom filtret `instrumented`)*.
3. ~~Ingen `concurrency`/`cancel-in-progress`~~ *(löst i `android.yml`)*.
4. ~~`cancel-instrumented-on-failure` fungerar inte i PR~~ *(löst: borttaget, ersatt av `needs` + `concurrency`)*.
5. ~~Fyra separata Gradle-anrop~~ *(löst: ett anrop)*.
6. ~~Ingen `setup-gradle` och ingen build cache~~ *(löst; configuration cache är fortfarande av – prövas separat)*.
7. ~~Setup-stegen är kopierade mellan workflows~~ *(löst: JDK 21 och `setup-gradle` i composite action `.github/actions/setup-android`, som de fem Android-arbetsflödena använder; `rules.yml` och `backup.yml` har `.github/actions/setup-db-tools`; JDK 21 eftersom Robolectric kräver det för SDK 36, koden byggs för Java 17)*.
8. ~~`release.yml` kör varken lint eller instrumenttester~~ *(löst: grinden `gate`, `instrumented.yml` och `lintDebug` i `release`, Mats beslut 2026-10-18)*.
9. Inget kontrollskript håller tabellen ovan i synk med workflowfilerna.

## När du lägger till något

- **Nytt beroende eller plugin:** ange uppmätt byggtidseffekt i PR-beskrivningen. Ny R8-känslig
  dependency får keep-regler i `app/proguard-rules.pro` (skill `data-privacy-security`), och
  `quality.yml` körs på PR-grenen för hand (`workflow_dispatch`) så att R8 prövas före merge.
- **Ny testnivå eller nytt verktyg** (som Robolectric, Konsist och `cpdCheck` i verkstads-PR:en):
  lägg det i JVM-jobbet, aldrig i emulatorjobbet om det inte kräver enhet. Snabba kontroller utan
  JDK (som regel 4-kontrollen) läggs som steg i `changes`, inte som eget jobb.
- **Skärmdumpar (Roborazzi):** `verifyRoborazziDebug` ersätter `testDebugUnitTest` i
  `build-and-test` – samma testtask, så testerna körs en gång och kostnaden är i stort sett
  oförändrad (lokalt, 2 kärnor: `testDebugUnitTest` ~61 s mot `verifyRoborazziDebug` ~55–68 s
  för 1 090 tester och 74 bilder; uppskattat **+0–10 s** per kod-PR, plus uppladdningen av
  diffbilderna bara vid fel). `testDebugUnitTest` behöver inte stå med i anropet – det är redan
  med; ett separat anrop utan verifiering skulle däremot köra testerna en gång till. Referenserna spelas in lokalt (skill `testing-strategy`) och
  checkas in; en inspelningsworkflow behövs inte så länge sessionen har Android SDK.

## Felklasser (agenten android:ci-doktor)

Workflowen: `android.yml` (`changes`, `build-and-test`, `instrumented-tests` → `instrumented.yml`,
`ci-ok`), `quality.yml` (`quality`: lint och R8), `release.yml` (`gate`: master och `ci-ok` på
commiten; `instrumented`; `release`: R8 och lint) och `release-debug.yml`. Ett rött `gate` är
oftast att CI på master är rött, eller inte klart efter 15 minuter. Utöver pluginens generella felsorter:

| Fel | Vad du tar reda på |
|---|---|
| Roborazzi | referensbilderna i `app/src/test/screenshots/`, diffarna i artifacten `screenshot-diffs` |
| `cpdCheck` | CPD-rapporten i `test-results`; ingen kopia alls (ingen baslinje) |
| Migreringstest | vilken `MigrationXYTest`, vilken kolumn eller vilket värde som inte överlevde; schemat i `AppDatabase` mot migreringen |
| Rundtur (`BackupRoundTripTest`) | vilket fält som tappas i `BackupPayload`/`BackupSerializer` |
| Signeringsgrind | vilken nyckelfil som hamnat i repot |
| Release/snapshot | `versionName`, tagg, signering eller publiceringssteget |
