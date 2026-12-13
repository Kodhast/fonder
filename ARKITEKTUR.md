# Arkitektur – Fonder

> Beslut och struktur för appen. Regler för hur koden skrivs finns i [CLAUDE.md](CLAUDE.md)
> och skills i [`.claude/skills/`](.claude/skills/). Krav finns i [KRAVLISTA.md](KRAVLISTA.md).
> Den här filen är enda källan för paketträd, dataflöde och datamodell; andra filer länkar hit.

Innehåll:
1. [ADR-001: Room och Drive-backup](#adr-001-room-och-drive-backup)
2. [ADR-002: Användardatan i Firestore](#adr-002-användardatan-i-firestore)
3. [Moduler och paket](#moduler-och-paket)
4. [Dataflöde](#dataflöde)
5. [Datamodell](#datamodell)
6. [Verifierade API:er](#verifierade-apier)
7. [Byggkonfiguration](#byggkonfiguration)

---

## ADR-001: Room och Drive-backup

**Status:** ersätts av [ADR-002](#adr-002-användardatan-i-firestore). Gäller i appen tills steg C och D i #341
släpps tillsammans. Nedskriven i efterhand 2026-10-20 (#170); beslutet är äldre än filen.

### Kontext

Fonder håller koll på en persons fondinnehav: kurser, transaktioner, värde och utveckling. Den
används av en person på en Android-enhet. Innehav, belopp och transaktioner är ekonomisk
persondata (skill `data-privacy-security`). Systerapparna ReseApoteket och Dagboken bygger på samma
stack; ReseApoteket valde Cloud Firestore (dess `ARKITEKTUR.md`, ADR-001) eftersom ett hushåll
delar data och databasen ska nås från en Claude-session.

### Beslut

- **Room** är den lokala databasen och **DataStore** håller inställningarna. Appen fungerar helt
  offline; nätverket behövs bara för kurser, växelkurser, fondmetadata och backupen.
- **Backup** är en JSON-fil (`BackupPayload`, `formatVersion`) till en lokal fil (SET-6) eller till
  Google Drive `appDataFolder` (SET-7). Rundturen backup → restore täcks av tester (regel 1, skill
  `data-safety-backup`).
- **Schemaändringar** görs med Room-migreringar och `MigrationXYTest`, aldrig destruktivt (skill
  `room-migrations`).
- **Inloggning** (Firebase Auth + Credential Manager) behövs bara för Drive-backupen.

### Konsekvenser

- Fonder behöver inget som motsvarar ReseApotekets Firestore, säkerhetsregler eller `tools/db`;
  databasen nås inte från en session, och testdata är alltid påhittad.
- Varje persisterat fält måste in i backup-kedjan och i en migrering i samma ändring.
- Byter Fonder någon gång till en delad molndatabas skrivs det som en ny ADR här (ADR-002).

---

## ADR-002: Användardatan i Firestore

**Status:** beslutad 2026-12-07 (Mats, #341). Genomförs i steg A–F, en PR per steg; appen läser Room tills C och D
släpps i samma release. Steg A (den här texten, `firestore.rules`, `tools/db`, `rules.yml`, `backup.yml`) ändrar inget
i appen. Steg C byter repositoryernas källa till Firestore (se Repositories mot Firestore) – utan inloggningen och
flytten (steg D) ser appen en tom databas, så C släpps inte utan D.

### Kontext

Användardatan i Room går inte att nå från en Claude-session, så en felaktig post (senast en dubblettfond efter
importen) kan bara rättas i appen eller med en återställd fil. ReseApoteket och Dagboken lagrar i Cloud Firestore
offline-först och når databasen med `tools/db`; Dagboken gjorde samma flytt från Room + Drive i 4.0 och tog sedan bort
sin stora migreringsskärm igen. Mats Google-konto har nått gränsen för antal projekt, och fler appar väntas behöva en
databas. Kodhäst har ett gemensamt databasbibliotek, [Kodhast/db](https://github.com/Kodhast/db) (steg 0).

### Beslut

1. **Firestore offline-först är primär lagring för användardatan.** En egen namngiven databas `fonder`
   (`europe-west1`) i det delade projektet `dagboken-711d2` (visningsnamn Kodhäst); en databas per app, och varje
   app deployar rules bara till sin egen (`firebase deploy --only firestore:fonder`). Allt ligger under
   `users/{uid}`. Datalagret kommer ur db-biblioteket (`se.kodhast.db`, `FirestoreCollection`, `DocCodec`,
   `CallBrake`); codecs i `:core`.
2. **Gränsen går där `BackupPayload` drar den.** Det som är med i backupen flyttar, cachen stannar i Room:

   | Firestore (`users/{uid}/…`) | Dokument-id | Room/DataStore, enhetslokalt |
   |---|---|---|
   | `funds` | `Fund.fundId` | `fund_prices`, `fx_rates`, `fund_metadata`, `fund_exposures`, `fund_exposure_fetches` |
   | `transactions` | `Transaction.id` | DataStore: senaste kurssynk, `decisionNoticeLog`, ordförrådet, benchmark-cachen |
   | `switchWatches` (kandidaterna inbäddade) | `SwitchWatch.id` | |
   | `suggestionRecords` (kandidaterna inbäddade) | `SuggestionRecord.id` | |
   | `suggestionDismissals` | sort och fondpar (steg B) | |
   | `settings/app` (riskprofil, kontotyp, tema, referensfond, bevakningstid, målportfölj, notiser, Sök hos, Handlar hos) | `app` | |

   Användardokumentet `users/{uid}` bär `schemaVersion` (db-bibliotekets `SchemaPolicy`, version 1) och efter
   flytten markören `roomMigration` `{completedAt, counts, appVersion}`.
3. **Fälten** heter som i domänmodellerna och `BackupPayload`. Heltal (`epochDay`, id-referenser, `planIndex`) lagras
   som `int`, belopp och kurser som tal, enumvärden som sina namn, `targetAllocation` med risknivån som text
   (`"1"`–`"7"`). `firestore.rules` är facit för typer och gränser; steg B:s codecs och `DocumentRules`-tabell följer
   den, och ett test håller dem lika.
4. **Id:n bevaras.** Room-id:n blir dokument-id som text, så att `sellTransactionId`, `buyTransactionId`,
   `sourceRecordId` och målportföljens `fundId` pekar rätt. Nya id:n skapas i appen med `SafeIds.newLongId` (slumpat,
   under 2^53 så att JavaScript läser dem exakt); rules godtar bara `1..2^53-1` i de numeriska samlingarna.
5. **Skrivningar utan nät.** Firestores transaktioner kräver nät och används inte. Det som i dag är `@Transaction`
   eller en villkorad uppdatering (bytets stängning) blir en `WriteBatch` plus en `Mutex` i appen. Antagande: en enhet
   skriver åt gången; två telefoner samtidigt ger sista-skrivningen-vinner.
6. **Inloggning krävs.** Utloggad visas inloggningen före flikarna; workers hoppar över när ingen är inloggad.
7. **Flytten är engångs och enkel:** obligatorisk export till fil, samma `BackupPayload` till Firestore i batchar,
   läsning tillbaka och antal per samling, markören sist. Room-tabellerna lämnas orörda och tas bort i en senare
   release (steg F). Importen från fil går samma väg.
8. **Drive-backupen pensioneras** (steg E, gjort: Drive-klienten och scopet `drive.appdata` är borta; `play-services-auth` står kvar för inloggningen). Kvar: export och import till fil i appen och den krypterade veckobackupen
   i Actions (`backup.yml`: `kodhast-db export` + `gpg --symmetric`, sparad som artifact i 90 dagar).
9. **Skydd mot en app som buggar ur:** db-bibliotekets `CallBrake` (2 000 anrop per minut eller 50 000 per dygn,
   egen högre gräns för flytt och import); rules kräver en gräns på listfrågor (högst 10 000); Cloud Monitoring-larm
   och budgetstopp i konsolen (Mats del, [docs/FIRESTORE-SETUP.md](docs/FIRESTORE-SETUP.md)).

### Säkerhetsreglerna

`firestore.rules` i repots rot, deployad till databasen `fonder` med `rules.yml` (på begäran). Bara ägaren läser och
skriver under `users/{uid}`, utloggade och andra användare når ingenting, och samlingar som inte står i reglerna är
stängda. Varje samling har sina fält med typ och gräns; saknat fält, `null` och okända fält godtas (äldre och nyare
appar), högst 40 fält. Rules kan inte gå igenom listor, så listor av objekt kontrolleras på typ och längd. Testerna i
`tools/db/test/emulator/` kör mot Firebase-emulatorn med samma `firebase.json` som deployen.

### Codecs och samlingstabellen (steg B)

Enda källan för wire-formatet i Kotlin är `:core` `data/firestore` (ren Kotlin, `se.kodhast.db:db-core`):

- **`FonderDb`** – `SchemaPolicy` (version 1), `DbPaths` och samlingstabellen (namn och codec per samling, samma namn som
  `tools/db/db.config.json`). **`UserCollections`** öppnar samlingarna ur en `CollectionSource` och skriver/läser
  `UserData` (samlingarna och `settings/app`), som `:app` mappar mot `BackupPayload` (`BackupDocuments.kt`).
- **Codecs** (`FundCodec`, `TransactionCodec`, `SwitchWatchCodec`, `SuggestionRecordCodec`, `SuggestionDismissalCodec`,
  `AppSettingsCodec`) kodar domänmodellerna i ett `Keyed<T>` (dokument-id som text, modellen oförändrad) med bibliotekets
  fälthjälpare. Domänens lagrade enum är `StoredByName` (värdet = namnet). Kandidaternas Room-radid lagras inte.
  `suggestionDismissals` har id `<sort>_<sälj>_<köp>`. `settings/app` är `AppSettings`; `ThemeMode` ligger i `:core`, och
  okända `accountType`/`themeMode` från en nyare app skrivs tillbaka oförändrade.
- **`FonderRules`** – `firestore.rules` som `DocumentRules`-tabell plus id-reglerna och talintervallen. `FonderRulesParityTest`
  läser rules och håller dem lika; fixturen `tools/db/test/fixtures/` (`documents.json`, `violations.json`) delas av rules-
  och verktygstesterna i `tools/db` och codec-testerna i `:core`.

### Repositories mot Firestore (steg C)

Gränssnitten är desamma; implementationerna i `data/repository` heter `Firestore…Repository` och läser och skriver
användardatan genom **`FonderStore`** (`data/firestore`):

- **En delad lyssnare per samling** (`SharedCollection`), startad när någon läser och kvar en minut efter sista läsaren.
  Urvalen och sorteringen som Room gjorde i SQL görs på listan i minnet. Spärren (`CallBrake`) räknar hela samlingen
  när lyssnaren startar mot servern; gränserna är därför 10 000 per minut och 100 000 per dygn (`FirestoreModule`).
  Bibliotekets `cached()` används inte: varje anrop startar en egen lyssnare, och spärren räknar då samlingen igen.
- **Läs–ändra–skriv** (bytets stängning, transaktionsändringen som synkar likviden, nya id:n) görs under
  `FonderStore.locked` (en `Mutex` för alla samlingar) på lyssnarens senaste lista, och skrivningen väntar tills
  lyssnaren visar den. Det som var en Room-transaktion är en `WriteBatch`.
- **Inloggningen** kommer ur `UserSession` (`UserScope`): användaren ur Firebase-inloggningen, versionen ur
  `users/{uid}` (skapas med `createIfMissing` när servern bekräftar att det saknas). Utloggad visas inga listor,
  valen i `settings/app` är förvalen, ett val som görs utloggad loggas och sparas inte, andra skrivningar nekas
  (`NotSignedIn`) och `FundPriceUpdateWorker` hoppar över. Varje lista är märkt med sin användare, så att en ny
  användare aldrig ser eller skriver på den förras. Nekar rules läsningen av `users/{uid}` prövas den igen efter en minut.
- **Fel:** stängs en lyssnare (spärren, rules) står senast visade lista kvar på skärmarna – inget flöde kastar – och en
  läsning inför en skrivning får felet. Har lyssnaren inte visat något gäller förvalet för temat (`observeOr`), så att starten
  inte väntar; övriga val (riskprofil, målportfölj) får då inget värde, så att inget formulär visas tomt och sparas över. Lyssnaren prövas igen efter en minut. Orsaken visas på ett ställe (spärrens
  banderoll, steg D); läsningar inför ett formulär (riskprofilen) kastar i stället, så att läsfelet syns där.
- **`settings/app`** skrivs fält för fält med merge, så att fält från en nyare app står kvar. Riskprofilen och
  återställningen ersätter sina fält i sin helhet (`update`), eftersom Firestore slår ihop nästlade maps och en risknivå
  som tagits bort ur målfördelningen annars stod kvar.
- **Återställningen** (SET-6) prövar hela filen före första skrivningen (unika id:n, `FonderRules`) och ersätter sedan
  samling för samling med `replaceAll` (behållna id:n skrivs, resten tas bort). Avbryts den halvvägs ger samma fil
  igen rätt resultat.
- **Kandidaterna** i ett byte har inget eget id i Firestore och pekas ut med ISIN (`removeCandidate`, `setNavAtStart`).
- **Kvar i Room:** kurser, växelkurser, metadata och innehavsdata (`DeviceStorage` töms med användardatan, SET-1, och
  tömmer då även de gamla användartabellerna i Room). De gamla användartabellerna och DataStore-valen läses bara av flytten (steg D, `RoomUserData`, `LegacyUserSettings`).

Testerna kör repositoryerna mot db-bibliotekets `FakeCollections` på JVM (`TestFonderData`); backup-rundturen
(`BackupRoundTripTest`) kör med Robolectric mot fejken, Rooms cache och riktig DataStore. Instrumenttesterna får fejken
genom `FakeFirestoreModule`.

### Inloggningen och flytten från Room (steg D)

- **Grinden** (`ui/start`): `MainActivity` → `StartGate` = android-ui:s `AuthGateHost`. Utloggad visas `SignInScreen`,
  en känd `schemaVersion` nyare än appen ger `UpdateRequiredScreen`, och annars visas flytten (`MigrationContent`)
  tills `RoomMigration.state` är `NotNeeded` – först då ritas `AppNavigation`. `StartViewModel` räknar grinden ur
  `UserScope` utan att vänta in versionen (offline först); den som är inloggad vid start ser aldrig inloggningen.
- **Flytten** (`data/migration`, `DefaultRoomMigration`, @Singleton i appens scope så att en rotation inte avbryter den)
  följer inloggningen. Kontrollen: lokal markör (`room_migration_uid` i DataStore, enhetens status, inte i
  säkerhetskopian) → `NotNeeded`; tom Room (`LegacyUserData` = `RoomUserData` + `LegacyUserSettings`) → `NotNeeded` direkt,
  och i bakgrunden får kontot `roomMigration` med antalen 0 om det saknas (en senare gammal telefon blandar då inte in
  sin data), sedan den lokala markören – offline görs det om vid nästa kontroll; annars läses `users/{uid}` från servern – har det redan `roomMigration` (flyttat från en annan
  telefon eller märkt av en tom installation) sparas en kopia, kontot skrivs aldrig över och
  `Failed(ACCOUNT_HAS_DATA)` visas tills användaren öppnar appen utan flytt (först då lokal markör), annars `Needed`. Offline: `Failed(OFFLINE)`.
- **Körningen:** (a) kopian i Hämtade filer (`CopyFileStore`, MediaStore), läst tillbaka byte för byte – ingen kopia,
  ingen skrivning; (b) dokumenten (`UserData.documents()`) prövas mot `FonderRules` innan något skrivs; markören läses
  igen, och sökvägarna som ska skrivas läses från servern – ett befintligt dokument som skiljer sig från telefonens ger
  `Failed(ACCOUNT_HAS_DATA)` utan skrivning (samma dokument, från en avbruten körning, går bra); allt skrivs med
  `FirestoreRawWriter` (merge, serverns kvitto) i batchar om 500; (c) läses tillbaka med `FirestoreRawDocuments.documents` och jämförs
  avkodat till modellen, per samling; (d) `users/{uid}` säkerställs och markören `roomMigration` {completedAt, counts,
  appVersion} skrivs sist; (e) lokal markör. Dokument-id = Room-id, så en avbruten flytt görs om utan dubbletter.
- **Servern för flytten** (`MigrationServer` i `MigrationServerModule`) har en egen spärr med `CallBrake.Limits.BULK`;
  "Försök igen" öppnar den. Instrumenttesterna byter modulen (`FakeMigrationServerModule`).
- **Workers** (`FundPriceUpdateWorker`) kör först när flytten är `NotNeeded` och alla samlingar laddats
  (`FonderStore.awaitLoaded`, 30 s, annars `retry`); `RecordTransaction` läser med `suspend`-läsningar som kastar i
  stället för `.first()` på flöden som kan stå still.
- **Spärrens banderoll:** utlöst `CallBrake` visar `FonderNavHost` en `NoticeBanner` ovanför flikraden; "Försök igen"
  öppnar spärren och lyssnarna prövas igen inom en minut.

### Konsekvenser

- Innehav och transaktioner blir molndata i EU; ett tjänstekonto ger `tools/db` och veckobackupen åtkomst (skill
  `data-privacy-security`, [docs/FIRESTORE-SETUP.md](docs/FIRESTORE-SETUP.md)).
- Varje persisterat användarfält får en codec, en rad i rules med test och en plats i rundturen
  `BackupPayload` ↔ Firestore (regel 1). `db.config.json` och rules har samma samlingar (testet `config.test.mjs`).
- Sessionen når datan med `npm run db -- <kommando>` i `tools/db` (läser bara utom `import`).
- Listfrågorna har db-bibliotekets gräns (0.2.0, `ListLimit`, 10 000), som rules kräver.

---

## Moduler och paket

Två moduler, som i ReseApoteket (#171):

- **`:core`** (`core/src/`) – ren Kotlin/JVM utan Android-, Room- eller Hilt-beroenden:
  `domain/model` och de rena use casen i `domain/usecase`, med sina tester (`./gradlew :core:test`), och sedan #341
  steg B Firestore-codecs och samlingstabellen i `data/firestore` (ADR-002, `se.kodhast.db:db-core` som `api`).
- **`:app`** (`app/src/`) – Android-appen, med `implementation(project(":core"))`.

Paketnamnen är oförändrade (`se.kodhast.fonder.domain.…`). De use case som läser repositories,
DataStore eller schemaläggaren ligger kvar i `:app` i samma paket `domain/usecase`, eftersom
repository-gränssnitten finns i `data/`: `RecordTransaction`, `SwitchPlanInputs`,
`TargetLevelPreselection`, `PortfolioRiskSource`, `CachedRiskBaseSource`, `DismissedPlanSource`, `InProgressSwitches`, `SwitchTransitions` +
`SwitchChoicesSource`, `SwitchQuestions` + `FollowedSuggestionLookup`, `TargetPortfolioSource`, `PendingProceedsSource`, `PendingDecisionsSource`
(med `PendingDecisions`/`OpenSwitchWatch` i samma fil), `SwitchRows` (bygger på `PendingDecisions`)
och `FacitSummary`. Inget i `:core` beror på Room – Room-entiteterna står i `data/room` och mappas
till domänmodellerna i repository-lagret. Nedan visas `domain/` samlat; vilken modul en fil ligger i
står ovan.

Paket under `se/kodhast/fonder/` (`app/src/main/kotlin/…`, `domain/` delvis i `core/src/main/kotlin/…`):

```
data/
├── auth/         AuthRepository + FirebaseAuthRepository (Google-inloggning via Credential Manager, TP-6/#106)
├── common/       DataError + DataError.of (Room/SQLite, källorna, importerna, inloggningen, backupen) ·
│                 AppErrors (android-ui:s ErrorMapper, den enda felmappningen, NFR-6/#173) · suspendRunCatching
├── datastore/    PreferencesRepository (enhetens status; användarens val i Firestore `settings/app`) ·
│                 LegacyUserSettings (valen som de låg i DataStore, läses av flytten i steg D)
├── firestore/    FonderStore + SharedCollection (en delad lyssnare per samling, låset för läs–ändra–skriv) ·
│                 UserSession (UserScope ur inloggningen, `users/{uid}`) – ADR-002, #341 steg C
├── migration/    RoomMigration + DefaultRoomMigration (engångsflytten från Room, kopian, MigrationServer,
│                 CopyFileStore) – ADR-002 beslut 7, #341 steg D
├── network/      HandelsbankenFondlistaClient + HandelsbankenHtmlParser (kurskälla, #2/#3) ·
│                 AvanzaClient + AvanzaJsonParser + AvanzaPriceSource (ISIN-baserad historik, #7-uppföljning) ·
│                 AvanzaSearchParser (fonder och ETF:er ur Avanzas allmänna sök, TP-22/#327) ·
│                 AvanzaEtfParser (börshandlade fonder: noteringen i kronor, detaljvy och fondfakta, TP-22/#304) ·
│                 AvanzaFundListParser + AvanzaFundListRequestBuilder (sökbar fondmetadata, #57) ·
│                 AvanzaExposureParser (fondernas största innehav, länder och branscher ur fondens guide och ETF:ens detaljvy, vikt som andel, #307) ·
│                 RiksbankFxClient + RiksbankJsonParser (dagsnoterade växelkurser, #43)
├── imports/      XlsxSheetReader (delad kalkylbladsläsare: zip, delade strängar, serienummerdatum) ·
│                 HoldingsImportParser (Excel-innehav, #8) · AvrakningsnotaPdfParser + PdfTextExtractor
│                 (PDF-avräkningsnotor, flera filer samtidigt, #8-uppföljning) · AvanzaTransactionsParser
│                 (Avanzas transaktionsexport, xlsx eller CSV, #305)
├── repository/   TransactionRepository (Firestore) · DeviceStorage (kurs- och innehavscachen i Room, töms med SET-1) · FundPriceRepository (Handelsbanken + ISIN-källkedja) ·
│                 FundMetadataRepository (fondmetadata + köpbarhet hos vald bank, SET-13 + persisterad
│                 billigare-alternativ-jämförelse + kända risknivåer, #57/#61/#68) ·
│                 TradingPlatformSwitch (bankbytet och sparade jämförelser under ett lås, SET-13) ·
│                 BackupRepository/FirestoreBackupRepository (fil, SET-6) ·
│                 SwitchWatchRepository (pågående byte mellan sälj och köp, ANA-12/#114) ·
│                 SuggestionDismissalRepository (avstådda bytesförslag per fondpar, HEM-14) ·
│                 SuggestionRecordRepository (inspelade bytesförslag, Facit) · BackupStatusRepository (senaste säkerhetskopia) ·
│                 InstrumentSearchRepository (Fondsöks fonder och ETF:er hos Avanza med ISIN och risknivå, NAV-3/POR-11/#304/#327) ·
│                 FundExposureRepository (fondernas innehav, länder och branscher – cache med TTL, hämtas av workern, #307)
└── room/         AppDatabase (v24) · entities (inkl. FxRateEntity, FundMetadataEntity, SwitchWatchEntity,
                  SuggestionDismissalEntity, FundExposureEntity) · daos (inkl. FxRateDao, FundMetadataDao, SwitchWatchDao,
                  SuggestionDismissalDao, FundExposureDao)
di/               Hilt-moduler (AppModule, StorageModule – Room-filen och DataStore, FirestoreModule – databasen `fonder`,
                  spärren och samlingarna, NetworkModule, RepositoryModule)
domain/
├── model/        ThemeMode (temavalet) · StoredByName (enum lagrade med namnet, ADR-002) · Fund (fundId, valfritt isin/fondlistaFundId, instrumentType FUND/ETF, manualFeePercent, #304) · FundCompany · FundCatalog · Transaction (inkl. fee, dateEstimated) · FundPrice ·
│                 FundExposure + ExposureKind (en fonds bolag, land eller bransch med vikten som andel, #307) ·
│                 AvanzaSearchHit (Fondsöks fond- eller ETF-träff hos Avanza, NAV-3/POR-11) · FundSearchChoice (valet "Sök hos", NAV-3) · TradingPlatform (valet "Handlar hos", SET-13) · IsinPricePoint · ImportedHoldingRow · ImportedOrderTransaction (inkl. fee) · ImportSkippedRows · Holding · RiskProfile/RiskProfileAnswers (#68)
└── usecase/      PortfolioCalc · PortfolioPerformanceCalc (dag/vecka/månad, #14) · ResultHeadline (Översiktens resultatrad, HEM-1) ·
                  FundAnalysisCalc (nyckeltal + säljsignaler per innehav, #16) ·
                  RealizedGainCalculator (delad anskaffningsmotor, genomsnittsmetoden, realiserat + kvarvarande resultat, #10, #192) ·
                  MoneyFormat · SwedishNumberFormat · FundCompanyMatcher (kärnnamn för bolagsledtråd) · FundNameMatcher ·
                  PurchaseDateEstimator · ImportFundMatcher (delad matchningsordning, regel 4) · ImportDuplicates (importrader som redan finns, IMP-11) ·
                  CurrencyConverter (fondlistas kurser → kronor, #43) · TransactionFormValidator ·
                  ChartPeriodFilter (kursdiagrammets periodväljare, #51) ·
                  PurchaseMarkerFilter (köpmarkörer i diagrammet, #55) ·
                  MovingAverageCalc (200-dagarssnittet för S2 och diagrammets snittlinje, ANA-14) ·
                  TaxCalc (ungefärlig skatt: ISK-schablonskatt, depåns realiserade skatt, schablonintäkt och byte, HEM-16/TRX-8/ANA-15, #199) ·
                  FundScreenFilter + FundMetadataFreshness (fondmetadata-frågor, #57; innehavsdatans TTL, #307) ·
                  FeeComparisonCalc (billigare alternativ, ANA-9, #59) ·
                  PortfolioFeeCalc (portföljens totala fondavgift + samlade besparingspotential, HEM-5/HEM-6, #60/#61) ·
                  ManualFee (avgiften användaren anger: tolkning, källans först, årskostnad, POR-11) ·
                  AvanzaSearchRule (när Fondsök frågar Avanza: valet Avanza eller ingen katalogträff, minst 3 tecken, fördröjning, NAV-3/POR-11) ·
                  PortfolioExposureCalc (exponeringskarta: fondtyp/region/index-aktivt, POR-9, #66) ·
                  PortfolioLookThroughCalc (genomlysning: bolag/länder/branscher genom fonderna, överlapp som undre gräns,
                  innehavsdatan mot innehaven och kortets läge, POR-13/POR-14, #307) ·
                  RiskProfileCalc (målrisknivå ur enkätsvar, SET-3, #68) ·
                  PortfolioRiskCalc (innehavens värdeviktade risknivå, HEM-7, #68) ·
                  SwitchEffectCalc (riskkortets läge, andel per nivå mot målet och bytesplanens effekt per
                  nivå, kumulativt, HEM-7/HEM-17, #238) ·
                  TargetRiskCalc (målportföljen summerad per risknivå mot riskprofilen, HEM-20, #352 C) ·
                  PortfolioRiskSource (riskkortets underlag: profilen, likviden på väg och planen lagd på —
                  en källa för Hem och Beslut, HEM-7/HEM-17, #238) ·
                  TargetRiskSource (riskprofilen och fondernas cachade risknivå för granskningen, HEM-20) ·
                  CachedRiskBaseSource (riskkortets portföljdel för Beslut ur kurscachen och den cachade
                  metadatan, aldrig nätet — NAV-9, #240) ·
                  NewMoneyCalc + NewMoneyAmount (målportföljen: mål mot nuläge och hur nya pengar fördelas utan
                  att sälja, ETF i hela andelar; beloppets tolkning – ren `:core`, HEM-18/ANA-16, #306) ·
                  TargetPortfolioSource (målportföljen mot innehaven ur cachen: positionerna byggs på ett ställe
                  för Målportfölj, Nya pengar och Besluts kort `TargetAdvice`, SET-12/HEM-18/ANA-16, #306) ·
                  MoveProgressCalc (flytten: flyttat, kvar att sälja och på väg ur målet, innehaven och
                  likviden per bevakning – ren `:core`, HEM-19, #309) ·
                  PendingProceedsSource (likviden på väg per bevakning ur cachen och samma läsning av transaktionerna,
                  planens regel där också ett köp i målet förbrukar likviden – Målportföljens kort Flytten, HEM-19, #309) ·
                  SwitchWatchCalc (utveckling sedan säljdagen för bevakade alternativ, ANA-12, #114) ·
                  SwitchPlanInputs (portföljläget bytesplanen och målnivåns förval räknas på: innehav med
                  värde, metadata, likvid på väg — en läsväg för bakgrundskörningen och förvalet, BYT-3) ·
                  TargetLevelPreselection (förvald målnivå för en fristående bevakning ur riskprofilen,
                  `SwitchPlanCalc.preselectTargetLevel`, SLD-5/BYT-2/ANA-13, #150) ·
                  RecordTransaction (den enda skrivvägen för transaktioner, och bytets livscykel: `Entry` med
                  `SwitchDecision`, bevakning ur sälj/planrad, avslut med köptransaktionen, koppling från
                  annan dag efter fråga, och en begärd omräkning av planen per skrivning, BYT-2/BYT-3, #143/#144) ·
                  SwitchTransitions + SwitchChoicesSource (bytesväljarens alternativ och förval, `SwitchDecision`,
                  och vilken okopplad bevakning från en annan dag ett sälj kan kopplas till, BYT-2, #144) ·
                  SwitchQuestions (väljarens frågor i formuläret och PDF-importen: Följ, "Köpte den här",
                  fråga om annan dag, köp som avslutar en säljrads bevakning i samma import, BYT-2, #144) ·
                  PendingDecisionsSource (bytesplan + billigare alternativ + pågående byten och deras antal,
                  en källa för Beslut, Översikten och flikmärket, NAV-9/HEM-13; med målportfölj bara
                  pågående byten och `targetAdvice`, #306) ·
                  CheaperAlternatives (inspelade avgiftsbyten som förslag på Beslut, ANA-9) ·
                  SuggestionDismissals (vilka förslag ett avstående döljer och hur länge, HEM-14) ·
                  FacitSummary (facit ur cachen, en källa för Facit och Jämförelses Facit-kort, SET-5/HEM-21) ·
                  ReferenceComparisonCalc (portföljen mot en referens per period: skuggportfölj från periodens
                  början, kronor och procentenheter, HEM-21)
ui/
├── hem/          HemScreen + ViewModel (Översikt: resultatet, ett råd HEM-13, avkastningskurva med länk till Jämförelse,
│                 dag/vecka/månadsresultat, analys-summeringskort #16, fondavgiftskort HEM-5/HEM-6,
│                 riskkort mot riskprofilens målfördelning HEM-7)
├── beslut/       BeslutScreen + ViewModel (fliken Beslut: pågående byten, bytesplanen och billigare alternativ med Följ/Avstå, Visa facit på kvitterade förslag, NAV-9/HEM-14) ·
│                 TargetAdviceCard ("Mot målportföljen" i stället för riskkortet när ett mål finns, #306)
├── jamforelse/   JamforelseScreen + ViewModel (dina fonder mot ränta, Stockholmsbörsen, världsindex och eget val,
│                 diagram mot en referens i taget, Facit-kortet; skärm i stacken under Översikt, HEM-21)
├── facit/        FacitScreen + ViewModel (utfallet av inspelade förslag, skärm i stacken under Jämförelse och Beslut, SET-5)
├── portfolj/     PortfoljScreen + ViewModel (exponeringskarta: fondtyp/region/index-aktivt, POR-9, #66) · LookThroughCard ("Vad fonderna äger", POR-13/POR-14, #307)
├── transaktioner/TransaktionerScreen + ViewModel (fliken Händelser: filter Alla/Köp/Sälj, årets realiserade
│                 resultat, sälj med realiserat resultat per rad, #10) · TransactionFormScreen (EntityEditScreen) + ViewModel (registrera köp/sälj, avgift, sälj alla, UI-15)
├── fond/         FondDetaljScreen (EntityDetailScreen) + ViewModel (bytesbeslut överst: bytesplan + billigare alternativ med
│                 jämförelsediagram, ANA-10/ANA-11/#85 · kurshistorik i diagram sedan första köpet, #7, med 200-dagarssnitt, ANA-14 ·
│                 hopfälld Analys-sektion med nyckeltal/säljsignaler, #16 · billigare alternativ, ANA-9/#59)
├── fondsok/      FundSearchScreen + ViewModel (sök hela plattformens katalog, filtrera per fondbolag via källan, lägg till fond)
├── imports/      ImportHoldingsScreen + ViewModel (Excel-innehav, #8) · ImportOrdersScreen + ViewModel
│                 (PDF-avräkningsnotor och Avanzas export, dubbletter förvalda som bortvalda, #8-uppföljning/#305)
├── settings/     SettingsScreen + ViewModel (tema, kursuppdatering, riskprofil-ingång SET-3/#68 …)
├── start/        StartGate + StartViewModel (inloggningen, "Uppdatera appen", flytten från Room före flikarna) ·
│                 MigrationContent – TP-6, NFR-9, #341 steg D
├── riskprofil/   RiskProfilScreen (EntityEditScreen) + ViewModel (enkät + målfördelning, SET-3, UI-15)
├── malportfolj/  MalportfoljScreen (EntityDetailScreen, mål mot nuläge, HEM-18, och Flytten, HEM-19) · AndraMalportfoljScreen
│                 (EntityEditScreen, vikter per fond, SET-12) · NyaPengarScreen (EntityDetailScreen, kalkylatorn,
│                 ANA-16) + en ViewModel var, alla på TargetPortfolioSource (#306)
├── bytesfonster/ SwitchWatchScreen + ViewModel (pågående byte: jämförelse av bevakade alternativ mellan
│                 sälj och köp, ANA-12/ANA-13, #114)
├── common/       DataErrorMessage (DataError.toMessage(), felens svenska texter). Tillståndshjälparna (itemsOrEmpty,
│                 valueOrNull, errorOrNull, catchAsListError/catchAsDetailError(AppErrors), RetrySignal + restartOn,
│                 NFR-6/#173/#174) är android-ui:s ui-common (3.1.0, Fonder 1.8.0)
├── navigation/   AppNavigation (android-ui:s AppNavHost med AppTransitions, flikraden och plusmenyn; varje
│                 skärm ritar sin topprad i sin ram) · AppBackStack (android-ui:s TabBackStack, stack per flik,
│                 sparas över rotation och processdöd) · AppKeys (@Serializable NavKey per skärm) · Screen ·
│                 DecisionBadgeViewModel (Beslut-flikens märke, NAV-9)
├── components/   Delade komponenter (PeriodRow, AnalysisStatusBanner/StatusDot,
│                 copyableFundName — Fonders texter på android-ui:s copyOnLongPress ·
│                 ExpandableInfoRow — förklaringsrad på android-ui:s Foldout, #22/#85 ·
│                 TargetShareBar — andel nu mot mål på android-ui:s ShareBar, RiskCard och Målportfölj, #306 · RiskBadge/ProfitTakeBadge — på android-ui:s InfoPill, UI-10/#85 …;
│                 knappar, kort, listrader, märken, avsnittsrubriker och avdelare är android-ui:s sedan 0.77.0;
│                 topprad, flikrad med plusknapp, kryssrad, tomt läge och dra ned sedan 1.2.0)
├── diagram/      Delade diagram (FundLineChart — en eller flera indexerade serier, ANA-11/#85)
└── theme/        Fonders värden till android-ui:s AppTheme: palett, former, Space Grotesk-typskala, ReturnColors/StatusColors (#16, #172)
worker/           FundPriceUpdateWorker (daglig kursuppdatering + inkrementell jämförelseifyllnad, HEM-6/#61 ·
                  kandidatkurser för pågående byten, HEM-11/#114 · efter en lyckad planskanning notisen om väntande
                  beslut, #311 · allra sist och isolerad fondernas innehavsdata för genomlysningen, högst fyra fonder
                  per backstop-körning, #307) · DecisionNotifier (kanalen "Beslut", notisen utan namn och belopp, tryck → fliken Beslut;
                  vilken notis avgör DecisionNoticePlanner i :core)
```

**Domän → worker, ett medvetet undantag:** `RecordTransaction` (domän) beror på
`FundPriceRefreshScheduler` (worker) för att begära en omräkning av bytesplanen efter varje
transaktion (BYT-3, #144). Omräkningen är en del av vad en transaktion *betyder* — hade varje
ViewModel själv behövt minnas den hade en glömd begäran lämnat planen föreslående ett sälj för ett
gap som redan är fyllt. Beroendet går mot gränssnittet, aldrig mot WorkManager, och testerna
använder `FakeFundPriceRefreshScheduler`.

---

## Dataflöde

```
Compose → ViewModel (StateFlow<UiState>) → Repository → Room / DataStore
                ↑ ListUiState, DetailUiState, EditorState, UiError (android-ui:s ui-common) ← AppErrors ← DataError (data/common)
```

**Tillstånd och fel (NFR-6, #173):** listskärmarnas tillstånd (Händelser, Beslut, Facit, Fondsök,
Portfölj) har listan som ett `ListUiState<T>`-fält från android-ui:s `ui-common` – laddning, tomt, fel
eller innehåll – bredvid skärmens övriga fält (filter, summeringar, körstatus). Ett fel i källan
fångas med `catchAsListError(AppErrors)` och blir `ListUiState.Error` i stället för en krasch. Felmappningen
finns på ett ställe: `DataError.of` översätter Room/SQLite till `Database`, ett I/O-fel från en källa
till `Network` och resten till `Unknown`; importerna sätter sina egna (`ImportUnreadable`,
`ImportEmpty`, `ImportNoTransactions`) och sökningen hos Avanza `SourceUnreadable` när svaret kom men inte gick att
tolka. `AppErrors` gör ett `UiError` av det med texten ur
`DataError.toMessage()`, och skärmen visar det med android-ui:s `LoadErrorState` ("Försök igen" läser om källan:
ViewModelns `RetrySignal` och `restartOn` efter felfångsten, #174) – Händelser och Fondsök via listramen
`EntityListScreen` (Händelser i flikläget med Kodhäst-sidhuvudet). Fondsök sätter
`DataError.Network` när katalogen inte kom (källan svarar `null`) med sin egen text.

Detaljskärmarna (Översikt, Fonddetalj, Pågående byte) har det lästa som ett `DetailUiState<T>`-fält
(`HemPortfolio`, `FundDetail`, `SwitchWatchDetail`) bredvid körstatus, förslag och engångshändelser;
`catchAsDetailError(AppErrors)` sist i flödet gör ett fel i källan till `DetailUiState.Error`, och skärmen visar
felet (`LoadErrorState` med Försök igen på Översikt) före allt annat. Fonddetalj står på android-ui:s detaljram
`EntityDetailScreen`: fältet `fund` är ramens tillstånd – laddning, läsfel med
Försök igen och en fond som inte finns längre (`DataError.NotFound`, utan knapp) – och fondnamnet står i ramens
lilla topprad. Getters (`content`, `loading`, `error`) håller skärmkoden enkel;
`content` är ett standardvärde bara för de grenar som aldrig nås vid fel. En bevakning som inte finns
blir `DataError.NotFound` med Pågående bytes egen text. Riskprofilen och transaktionsformuläret går via `EditorState` +
`EditorLoader` och visas i android-ui:s `EntityEditScreen` (läsfel med Försök igen, sparfel som snackbar, "Släng ändringar?", UI-15). Inloggningens och backupens fel (`SignInException.Reason`,
`BackupFormatException.Reason`) översätts med `DataError.of` till egna `DataError` med
oförändrade texter, och Inställningar visar `UiError.message`. `suspendRunCatching` gör ett `Result`
av en suspend-åtgärd utan att svälja avbrott. Transaktionsformuläret läser fonderna (och för en
förifylld nyckel fond, kurs och andelar) med `EditorLoader`, sparas oförändrat förifyllt
(`saveUnchanged`), och det tredje utfallet – sparat men kopplingen misslyckades – är ett valideringsfel
som släcker Spara och visas som ramens `formError`. Inställningar använder inte `EditorState`: de sparar
varje reglage direkt utan utkast eller Spara. `shownAfter`
används inte – den skulle fördröja dagens laddningsindikatorer.

Repository är single source of truth. `FundPriceRepository` hämtar och cachar riktiga
kurser från `handelsbanken.fondlista.se` (se issue #2/#3 för källbeslut och risknotis —
odokumenterad, inofficiell HTML-källa). Källan har **inget datumtak**: hela analyshistoriken
(sedan första köpet eller tre år bakåt, det som ligger tidigast – `FundAnalysisCalc.analysisHistoryStart`,
issue #214) kommer i ett anrop, men eftersom svaret kan bli flera megabyte hämtas
det bara som backfill — när cachen inte redan når tillbaka så långt räcker ett kort färskt
fönster (KRAVLISTA TP-18, issue #37). Räcker inte fondlista provas en prioritetsordnad
lista av `IsinPriceHistorySource` som reserv — i dag bara Avanzas odokumenterade fond-API
(`AvanzaPriceSource`, samma riskprofil, se KRAVLISTA TP-14); den täcker fonder som saknas i
katalogen och därför identifieras med sitt ISIN. `BackupRepository` (`FirestoreBackupRepository`) och `AuthRepository` (`FirebaseAuthRepository`) har riktiga implementationer; bindningarna står i `di/RepositoryModule`.

**Fondbolagsfilter:** källans `company`-parameter filtrerar fondlistan exakt — utan den
levereras hela plattformens katalog (~1500 fonder), med den bara det valda bolagets.
Fondsök använder därför källans eget filter (`fetchFundsForCompany`) i stället för den
tidigare gissningen i appen. `FundCompanyMatcher.matches` är borttagen; `coreBrandName`
finns kvar som ledtråd åt `FundNameMatcher` vid importmatchning.

**ISIN från källan:** fondens egen sida (`/shb/sv/funds/<fundid>`) bär ISIN i
faktabladslänken, så `lookupIsin` kan koppla `FundId` ↔ ISIN maskinellt — används både när
en fond läggs till via fondsök och för att verifiera importens namnmatchning.

**Valuta:** all cachad NAV är i kronor (`FundPrice.VALUE_CURRENCY`). Fondlista noterar fonder i
fondens egen valuta — sådana kurser räknas om till kronor med en dagsnoterad växelkurs från
Riksbankens öppna API (`RiksbankFxClient`, `CurrencyConverter`, KRAVLISTA TP-19/TP-20) i stället
för att kastas. Saknas växelkursen för en dag utelämnas dagen, aldrig ett gissat värde; går
hämtningen inte alls faller fonden tillbaka på Avanza, som redan ger kronor direkt.

**Fondernas innehav, länder och branscher (genomlysningen, #307):** Avanzas öppna fondsida
(`fund-guide/guide/{id}`: `holdingChartData`, `countryChartData`, `sectorChartData`, `portfolioDate`) och
ETF:ens detaljvy (`market-etf/{id}/details`: `fundExposures`, `countryExposures`, `sectorExposures`) ger de 25
största innehaven och hela land- och branschfördelningen. Flödet är bara bakgrund → cache → skärm:

```
FundPriceRefreshScheduler.scheduleBackstop (var 12:e timme, KEY_SCAN_EXPOSURES)
  → FundPriceUpdateWorker.scanExposures (ägda fonder, störst värde först, högst 4 per körning)
  → FundExposureRepository.refreshIfStale (TTL 7 dygn; orderbookId ur fund_metadata, annars sök på ISIN)
  → AvanzaSource.fetchGuide / fetchEtfDetails → AvanzaExposureParser (allt som andel 0–1)
  → FundExposureDao.replaceForFund (poster + hämtdag i en transaktion)
skärmen ← FundExposureRepository.observeExposures (bara cachen, aldrig nätet)
```

Enheterna skiljer sig i källan – fondens vikter och ETF:ens länder och branscher är procent, ETF:ens bolag
andel – och normaliseras i parsern; en sort som efter det summerar över 1,5 stryks som enhetsbyte. Bolag
kopplas ihop mellan fonder på det **normaliserade bolagsnamnet** (`AvanzaExposureParser.companyKey`: gemener,
utan accenter, skiljetecken och bolagsformer som Inc/Corp/AB/SA/Holding, aktieslaget kvar – `alphabet a`),
inte på `orderbookId`: id:t pekar på en notering, och samma bolag har olika noteringar i fondens och ETF:ens
svar (Walmart `4008` mot `1706902`), och ETF-svaret saknar ISIN. Länder kopplas på landskoden och branscher
på ETF-svarets kod (fondens svenska namn översätts). Ett fel från källan (nätet, ett oläsbart svar –
söket tredelat med `AvanzaJsonParser.lookupByIsin`) behåller cachade poster och räknar upp fondens misslyckade
försök i `fund_exposure_fetches`; fonden provas inte igen samma dag, och efter tre i rad först när TTL:en gått
räknat från senaste försöket. `refreshIfStale` tar aldrig provade fonder först, sedan förfallna efter äldsta
hämtning, misslyckade sist, så en fond som felar inte äter budgeten. En lyckad hämtning nollställer. En fond
utan uppgift sparas som hämtad men tom; en fond som aldrig hämtats men felat tre gånger ges också en tom lista
(uppgift saknas) i stället för att vänta för alltid. Till källan går bara fondens id. Töm databasen (SET-1) tömmer båda
tabellerna – ISIN:en i dem är innehavet.

**Fonder som bara är kända via ISIN:** importmatchade fonder (`findFundByIsin`) har ISIN:et
som `fundId` och saknar plattformskod. De får ett uppslaget `fondlistaFundId` (namnkandidat
i katalogen verifierad mot ISIN) så även de når fondlistas färskare kurser — identiteten och
transaktionernas koppling följer fortfarande `fundId`. Avanzas svar filtreras dessutom på
handelsdag: källan levererar ibland helgdaterade kurser, som både är påhittade och gör
staleness-gaten (`isPriceStale`) falskt negativ.

**Riskprofilens roll (#352).** Målportföljen (SET-12) är appens mål: Beslut och Översikten ger råd mot den, och
utan den är rådet att sätta en. Riskprofilen (SET-3) **granskar** målet (HEM-20, `TargetRiskCalc` med samma
jämförelse och 5 pp-gräns som riskkortet) och visar innehavens risk (HEM-7), men föreslår inga byten. Bytesplanen
mot riskprofilen (HEM-8) finns kvar bakom valet SET-14, av som förval.

---

## Datamodell

**Room** (`data/room/AppDatabase`, version **24**, `exportSchema = true`). Schemafilerna ligger i
`app/schemas/` och används av migreringstesterna. Migreringarna 1→2 … 23→24 står i
`AppDatabase` och har var sitt `MigrationXYTest` (skill `room-migrations`).

Sedan #341 steg C läser appen användardatan ur Firestore; användartabellerna nedan (`funds` … `suggestion_dismissals`)
läses bara av flytten i steg D och tas bort i steg F. Cachetabellerna används som förut.

| Entitet | Tabell | Nyckel | I backupen |
|---|---|---|---|
| `FundEntity` | `funds` | `fundId`; fälten `name`, `currency`, `isin`, `fondlistaFundId`, `instrumentType` (`FUND`/`ETF`, `NOT NULL DEFAULT 'FUND'`) och `manualFeePercent` (avgiften angiven av användaren i procent, 0,20 % = 0.2, nullbar), de två sista sedan 22→23 (#304) | ja |
| `TransactionEntity` | `transactions` | `id` (autoincrement); fälten `fundId`, `type`, `epochDay`, `shares`, `pricePerShare`, `fee`, `dateEstimated` (importens uppskattade köpdatum, IMP-2, sedan 20→21) | ja |
| `SuggestionRecordEntity` | `suggestion_records` | `id` (autoincrement) | ja |
| `SuggestionCandidateEntity` | `suggestion_candidates` | främmande nyckel till `suggestion_records` (kaskad), sedan 21→22 | ja, med sitt förslag |
| `SwitchWatchEntity` | `switch_watches` | `id` (autoincrement) | ja |
| `SwitchWatchCandidateEntity` | `switch_watch_candidates` | främmande nyckel till `switch_watches` | ja, med sitt byte |
| `SuggestionDismissalEntity` | `suggestion_dismissals` | `sellIsin`, `buyIsin`, `kind` | ja |
| `FundPriceEntity` | `fund_prices` | `fundId`, `epochDay` | nej, cache från källorna |
| `FxRateEntity` | `fx_rates` | `currency`, `epochDay` | nej, cache från Riksbanken |
| `FundMetadataEntity` | `fund_metadata` | `isin` | nej, cache från Avanza/Handelsbanken |
| `FundExposureEntity` | `fund_exposures` | `fundIsin`, `kind` (`HOLDING`/`COUNTRY`/`SECTOR`), `key` (normaliserat bolagsnamn, landskod eller branschkod); fälten `name`, `weight` (andel 0–1), `portfolioDateEpochDay`, sedan 23→24 (#307) | nej, cache från Avanza; töms av SET-1 |
| `FundExposureFetchEntity` | `fund_exposure_fetches` | `fundIsin`; `fetchedAtEpochDay` – senaste lyckade hämtning, även när källan inte gav några poster (TTL 7 dygn), nullbar = aldrig lyckats; `failedAttempts` (`NOT NULL DEFAULT 0`, misslyckade försök i rad) och `lastAttemptEpochDay` (senaste försöket), sedan 23→24 (#307) | nej, cache |

**DataStore** (`data/datastore/PreferencesRepository`): cache och driftstatus på enheten (senaste kurssynk,
senaste säkerhetskopia till fil m.fl.), utanför backupen. Användarens val (tema, riskprofil, kontotyp, egenvald
referensfond, bevakningstid, målportfölj per fond, notisvalet, Fondsöks "Sök hos", banken under "Handlar hos") ligger
sedan steg C i Firestore `settings/app` och ingår i backupen; `PreferencesRepository` läser och skriver dem där. Deras
gamla DataStore-nycklar läses bara av flytten (`LegacyUserSettings`, steg D).

**Backup** (`data/repository/BackupPayload`, `formatVersion = 1`): vad som ingår och vad som
medvetet inte gör det, med skäl, står i skill `data-safety-backup` (enda källan för fältlistan).

**Firestore** (ADR-002, appens källa för användardatan från steg C): samma gräns som backupen, en samling per lista och dokumentet `settings/app`;
fälten och id:n står i ADR-002 → Codecs och samlingstabellen.

---

## Verifierade API:er

Material 3 Expressive kräver `material3` 1.5.0 (första stabila med Expressive; i äldre stabila 1.4.x är
API:erna `internal`). Därför pinnas `material3` till `1.5.0` i `libs.versions.toml` (övriga Compose-artefakter följer
BOM:en 2026.11.01). Opt-in för experimentella Expressive-API:er står bara i `ui/theme` och
`ui/components`. Tabellen listar API:er som appen använder och som har ändrats nyligen eller lätt
förväxlas med äldre varianter. "Kompilerad" betyder att `:app:compileDebugKotlin` gick igenom med
versionen i tabellen.

| Behov | API | Artefakt:version | Används i | Verifierad |
|---|---|---|---|---|
| Expressive-tema | `se.kodhast.ui.theme.AppTheme` (android-ui, `MaterialExpressiveTheme` + `MotionScheme.expressive()`) (inga egna former sedan android-ui 3.0.0) | `material3:1.5.0`, `ui-theme:5.7.0` | `ui/theme/Theme.kt` | 2026-10-20 (kompilerad, skärmdumparna oförändrade utom ljust temas vinst- och förlustfärg) |
| Flytande verktygsrad | android-ui:s `AppFloatingToolbar(items, selectedIndex, onSelect, action)` | `ui-components:5.7.0` | `ui/navigation/AppNavigation.kt` | 2026-11-16 (kompilerad med 1.2.0; ej omkompilerad med 5.7.0) |
| Plusknapp med meny | android-ui:s `ToolbarAction(label, icon, menu: List<AppMenuItem>)` | `ui-components:5.7.0` | `ui/navigation/AppNavigation.kt` | 2026-11-16 (kompilerad med 1.2.0; ej omkompilerad med 5.7.0) |
| Växlingsknapp | `ToggleButton` | `material3:1.5.0` | `ui/components` | 2026-10-20 (kompilerad) |
| Dra för att uppdatera | android-ui:s `AppPullToRefresh(refreshing, onRefresh, modifier, content)` | `ui-components:5.7.0` | Hem, Innehav, Beslut, Facit, Pågående byte | 2026-11-16 (kompilerad med 1.2.0; ej omkompilerad med 5.7.0) |
| Navigering | `NavDisplay`, `rememberSaveableStateHolderNavEntryDecorator()` | `navigation3-ui`/`-runtime:1.2.2` | `ui/navigation/AppNavigation.kt` | 2026-10-20 (kompilerad med 1.2.0; ej omkompilerad med 1.2.2) |
| ViewModel per nav-post | `rememberViewModelStoreNavEntryDecorator()` | `lifecycle-viewmodel-navigation3:2.11.1` | `ui/navigation/AppNavigation.kt` | 2026-10-20 (kompilerad med 2.11.0; ej omkompilerad med 2.11.1) |
| Diagram | `CartesianChartHost` | `vico:3.3.1` | `ui/diagram` (skill `diagram`) | 2026-10-20 (kompilerad) |
| Google-inloggning | `CredentialManager` + `GetSignInWithGoogleOption` | `credentials:1.6.0`, `googleid:1.2.1` | `data/auth` | 2026-10-20 (kompilerad) |

---

## Byggkonfiguration

| Vad | Värde | Kommentar |
|---|---|---|
| Version | `version.properties` | `versionCode`, `versionName`; `-PversionNameOverride` från `release.yml`/`release-debug.yml` går före. Höjs i funktions-PR:en (CLAUDE.md → PR-flöde). Filen ligger utanför CI-filtren i `android.yml` |
| minSdk / targetSdk / compileSdk | 30 / 36 / 37 (minor API 1) | `app/build.gradle.kts`, KRAVLISTA TP-1 |
| Gradle | 9.9.2 | wrapper |
| AGP | 9.5.2 | inbyggt Kotlin-stöd – `org.jetbrains.kotlin.android` används inte |
| Kotlin | 2.4.21 | `libs.versions.toml` |
| KSP / Hilt | 2.3.14 / 2.60.1 | KAPT används inte |
| Java | källa och mål 17 för alla moduler (rotens `build.gradle.kts`, `subprojects {}`), JDK 21 kör bygget | Robolectric kräver 21 för SDK 36 (`.github/actions/setup-android`) |
| Compose | BOM 2026.11.01, `material3` 1.5.0 | se Verifierade API:er |
| Kontroller | Konsist (`UiConsistencyTest`), PMD CPD (`cpdCheck`), Spotless/ktlint lokalt | skill `shared-ui-components`, `ci-budget` |
| Moduler | `:core` (Kotlin/JVM, plugins `kotlin.jvm` + `kotlin.serialization`), `:app` | `settings.gradle.kts`: `include(":core", ":app")`; #171 |
| android-ui | `se.kodhast.ui` 5.7.0 (`ui-components`, `ui-theme`, `ui-common`, `ui-navigation`; i test `ui-testing`; alla under versionsvariabeln `androidUi`) | Mats komponentbibliotek ([Kodhast/android-ui](https://github.com/Kodhast/android-ui)), delat med ReseApoteket och Dagboken. GitHub Packages kräver inloggning även för läsning: `GPR_USER`/`GPR_TOKEN` (classic token, `read:packages`) i sessionen; i CI sätter `setup-android` dem från `secrets.GPR_TOKEN`, annars `github.token` med `packages: read`. Temat (`AppTheme`, `Spacing`) sedan #172, listtillstånd och fel (`ListUiState`, `UiError`, `ErrorMapper`) sedan #173 |
| db-biblioteket | `se.kodhast.db` 0.2.0 (`db-core` som `api` i `:core`; i test `db-testing`; versionsvariabeln `kodhastDb`) | Kodhästs databasbibliotek ([Kodhast/db](https://github.com/Kodhast/db), ADR-002). Samma GitHub Packages-inloggning och `exclusiveContent` som android-ui. `db-firestore` (med Firestore-SDK:t `firebase-firestore` ur Firebase-BOM:en) i `:app` sedan steg C; i `androidTest` `db-testing` (`FakeFirestoreModule`) |

Övrig Gradle-uppsättning (plugins, KSP-inställningar, cache) står i skill `android-projekt` → Gradle.
