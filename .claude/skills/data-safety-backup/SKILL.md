---
name: data-safety-backup
description: "Regel 1 i Fonder — backup och restore får aldrig tappa användardata. Ladda alltid när persisterad data planeras, läggs till, ändras eller tas bort: nytt fält på en fond, transaktion eller inställning, Room-entitet eller -kolumn, DataStore-värde, backup/restore/import. Trigger-ord: nytt fält, spara, transaktion, fond, innehav, inställning, backup, restore, säkerhetskopia, BackupPayload, BackupRoundTripTest, fältvakt, formatVersion, DataStore, Drive, BackupFingerprint, molnbackup, dataförlust."
---

# Datasäkerhet: backup & restore

**Invariant:** All persisterad användardata måste överleva en **backup → restore-rundtur**
med identiskt innehåll. Ett fält som läggs till utan att komma med i backup-kedjan är en
regression även om appen kompilerar och alla gamla tester är gröna — datan faller tyst ur
varje framtida säkerhetskopia och märks först när någon behöver den.

Relaterade krav: **NFR-1**, **NFR-3**, **TP-7**, **SET-6**, **SET-7**, **HEM-12**.

## Kedjan (var datan passerar)

```
Firestore (ADR-002)  →  BackupPayload  →  BackupSerializer.encode  →  JSON-sträng  ─┬→  SAF-fil (SET-6)
       ▲                                                                            └→  Drive appDataFolder (SET-7)
       └────  FirestoreBackupRepository.restore  ←  BackupSerializer.decode  ←  samma sträng
```

Filer under `data/repository/`:

- **`BackupPayload.kt`** — *kontraktet*. Byggt på domänmodellerna, inte på egna DTO:er.
  Det här är listan över vad som räknas som användardata.
- **`BackupSerializer.kt`** — *formatet*. Äger `formatVersion` och kastar
  `BackupFormatException` med `Reason.UNSUPPORTED_VERSION` / `Reason.UNREADABLE`.
- **`BackupRepository.kt`** — interfacet (`export(): Result<String>`,
  `restore(json): Result<RestoreSummary>`, `snapshot(): BackupPayload`, `observeChanges()`) och
  `FirestoreBackupRepository` (sedan #341 steg C: användardatan ur `FonderStore`, mappad med `BackupDocuments`).
  `snapshot` är samma läsning som `export` gör, oserialiserad; `observeChanges` signalerar (grovt, via samlingarnas
  delade lyssnare och, via `contractSettingChanges`, de val som räknas i fingeravtrycket – bara vid verklig ändring)
  att något kan ha ändrats. Ny samling i kontraktet → lägg den i `FonderStore.userLists` också, annars missar Hems
  påminnelse (HEM-12) ändringar i den.

**Kontraktet är en `String`, inte en `Uri` eller en fil.** Transporten hör inte hemma i
repositoryt: SAF skriver strängen (SET-6) och Drive `appDataFolder` skriver samma sträng
(TP-7 steg 2, SET-7) – formatet är detsamma. Bygg aldrig in en `Uri`, en `ContentResolver`,
ett `File` eller ett Drive-anrop i `BackupRepository` — den I/O:n ligger i skärmen respektive i
`DriveBackupRepository`.

## Vad som ingår — och vad som medvetet inte gör det

**Ingår** (fälten i `BackupPayload`, `formatVersion = 1`): fonder (inkl. `instrumentType` och den av
användaren angivna avgiften `manualFeePercent`, #304), transaktioner, samtliga
inspelade förslag (`SuggestionRecord`, inkl. `followed`, `switchValueKr`, `batchEpochMillis`,
`kind`, `navEpochDay` och de inbäddade köpkandidaterna `candidates`, #239), pågående och avslutade byten (`switchWatches`, ANA-12, #114), avstådda bytesförslag
(`suggestionDismissals`, HEM-14), riskprofil (SET-3, inkl.
legacy-fältet `targetRiskLevel`), kontotyp (SET-4), temaval, den egenvalda referensfonden
(`chosenBenchmarkIsin`, HEM-10), bevakningstiden (`switchWatchTtlDays`, SET-8), notisvalet
(`notificationsEnabled`, issue #311 – default falskt, alltid skrivet vid återställning) och målportföljen per
fond (`targetPortfolio`, #306: vikter per `fundId`, null = inget mål; en ogiltig eller saknad i filen
tar bort ett befintligt mål vid återställning) samt valet Sök hos i Fondsök (`fundSearchChoice`, #327: strängformen
av `FundSearchChoice`, null = inget val → Avanza; saknad i filen ger förvalet, okänd form likaså) och valet Handlar hos
(`tradingPlatform`, #308: `TradingPlatform.name`, null = inget val → Handelsbanken; saknad i filen ger förvalet, okänt
värde likaså; byter en återställning bank töms cachens sparade jämförelser via `TradingPlatformSwitch.switchTo`, där
ett fel i den härledda cachen loggas och inte fäller återställningen).

**Ingår inte, med avsikt:** `fund_prices`, `fx_rates`, `fund_metadata` och fondernas innehavsdata
`fund_exposures`/`fund_exposure_fetches` (bolag, länder och branscher ur Avanza, #307). Härledd cache som
hämtas om från källan och som skulle mångdubbla filen utan att skydda något oåterskapbart.
De **töms heller inte** av en återställning, så lokal kurshistorik behålls och genomlysningen har sin
uppgift kvar (`BackupRoundTripTest.innehavsdatan_ingar_inte_i_filen_och_rors_inte_av_en_aterstallning`;
motivet står också vid fältvakten i `BackupSerializerTest`). Töm databasen (SET-1, `clearAll`) tömmer
`fund_prices` och innehavsdatan – den senare hämtas bara för ägda fonder, så dess ISIN är innehavet –
men inte `fund_metadata` och `fx_rates`.

Samma gräns gäller cache och driftstatus i DataStore: `lastPriceSyncEpochMillis`,
`fundFilterVocabulary`, `switchPlanEmptiedAtEpochMillis` (körnings-id för senaste tomma
bytesplansskanning – skanningen räknar fram den igen), loggen över visade beslutsnotiser
(`decisionNoticeLog`, nycklarna `decision_notice_*`, issue #311 – rensas av SET-1 men inte av en
återställning), den automatiskt valda jämförelseblandningen (`benchmark`), Drive-flaggan
"behöver auktorisering" och **senaste säkerhetskopia** (`lastBackup`: datum, mål, fingeravtryck,
antal transaktioner – nycklarna `last_backup_*`, med reserven `last_drive_backup_epoch_millis`
från före HEM-12) är **enhetsmetadata**, inte användardata, och ska aldrig in i `BackupPayload`:
en återställd kopia från en annan telefon får inte ta med sig den telefonens "senast
säkerhetskopierad".
Riskprofilen, kontotypen och den egenvalda referensfonden **är** det.

`formatVersion` höjs **bara** när ett fält tas bort eller byter betydelse – ett tillagt fält med
default läses av äldre appar (okända nycklar ignoreras).

Frågan att ställa om ett nytt fält: *går det att återskapa från en källa, eller är det något
användaren själv matat in eller som appen räknat fram och aldrig kan räkna fram igen?* Det
senare ska in i kontraktet.

## Firestore (ADR-002, #341) – samma kontrakt, en andra form

Från steg C ligger användardatan i Firestore; gränsen är `BackupPayload`s. Kedjan finns redan (steg B), appen läser
fortfarande Room:

```
BackupPayload ⇄ UserData (BackupDocuments.kt, :app) ⇄ UserCollections + codecs (:core data/firestore) ⇄ users/{uid}/…
```

- Varje lista är en samling, resten av payloaden dokumentet `settings/app` (`AppSettings`). Dokument-id = Room-id:t som
  text (`Keyed`, `LongIds`), `fundId` för fonder, `<sort>_<sälj>_<köp>` för avstådda förslag.
- **Två medvetna skillnader** i rundturen, båda som vid en återställning från fil: listorna i dokument-id-ordning, och
  kandidaternas Room-radid lagras inte.
- **Fältparitet:** `CodecFieldParityTest` (`:core`, domänmodellernas fält mot codecen) och fältvakten i
  `BackupDocumentsTest` (`:app`, `BackupPayload` mot samlingarna och `settings/app`) fäller ett fält utan plats.
- **Facit** är `firestore.rules` och fixturen `tools/db/test/fixtures/documents.json` (varje fält satt, som codecs skriver
  det); `FonderRulesParityTest` håller `FonderRules` lika med rules.

## Checklista: nytt fält på en befintlig kontraktsbärande modell

1. Lägg fältet på domänmodellen och i dess codec i `:core` `data/firestore` (och i `firestore.rules` med test, ADR-002).
   Room-entiteterna för användardatan ändras inte längre (de läses bara av flytten, steg D).
2. Fältet följer med i Firestore genom codecen.
3. Lägg fältet i `BackupPayload` — **med default-värde**, annars går äldre
   säkerhetskopior sönder vid inläsning.
4. Fyll fältet i mappningen `BackupDocuments` (`BackupPayload` ↔ dokument) åt båda hållen.
5. **Fältvakten i `BackupSerializerTest` kommer att falla.** Det är meningen: den låser
   formatets nyckelmängd per modell, så ett nytt fält kräver ett medvetet beslut i stället
   för att tyst falla ur formatet. Uppdatera vakten *efter* att fältet faktiskt är med.
6. Utöka `BackupRoundTripTest` så rundturen asserterar på fältet.
7. Uppdatera KRAVLISTA (SET-6 listar innehållet, NFR-1 är regeln) — skill
   `requirements-kravlista`.
8. **Firestore:** fältet i codecen (och i `AppSettings`/`BackupDocuments.kt` om det är en inställning), i
   `firestore.rules`, i `FonderRules` och i fixturen `documents.json` (plus ett fall i `violations.json` om det har en
   gräns). `CodecFieldParityTest`, `BackupDocumentsTest` och `FonderRulesParityTest` faller tills alla fyra är med; ett
   nytt enumvärde höjer `FonderDb.SCHEMA` (ADR-002).

## Checklista: helt ny datatyp som ska backas upp

1. Ny lista på `BackupPayload` med `= emptyList()` som default.
2. Fyll den i `export()`, skriv tillbaka den i `restore()` — **inuti samma
   `withTransaction`** som övriga Room-skrivningar.
3. `RestoreSummary` utökas om antalet ska redovisas för användaren.
4. Fältvakt + rundturstest enligt ovan.
5. SET-6:s uppräkning i KRAVLISTA uppdateras.

## Tester som alltid krävs

| Test | Plats | Vad det skyddar |
|---|---|---|
| Fältvakt + serialisering | `test/.../data/repository/BackupSerializerTest.kt` | Formatets nyckelmängd per modell; versionsavvisning; att en trasig fil ger `UNREADABLE` och inte en halv inläsning. |
| Rundtur | `test/.../data/repository/BackupRoundTripTest.kt` (Robolectric) | backup → SET-1-tömning → restore mot användardatan i db-bibliotekets fejk (appens codecs), Rooms cache och **riktig** DataStore. |
| Migrering | `androidTest/.../data/room/MigrationXYTest.kt` | Att schemaändringen inte tappar data (skill `room-migrations`). |
| Firestore-rundtur + fältvakt | `test/.../data/repository/BackupDocumentsTest.kt` | `BackupPayload` → dokument (db-testings `FakeCollections`) → `BackupPayload`, med `fullBackupPayload()` (`BackupFixtures.kt`, delad med `BackupSerializerTest`). |
| Codecs, rules-paritet | `core/src/test/.../data/firestore/` | Fixturen, tolerans för saknat/okänt, `FonderRules` mot `firestore.rules` och `violations.json`. |

Regel: varje persisterat fält ska gå att spåra till minst ett test som **asserterar på just
det fältet**. Ett fält som bara finns i `BackupPayload` men aldrig assertas är inte skyddat.

## Principer som redan kostat på sig

- **Återställning ersätter, den slår inte ihop.** Det är en återställning, inte en import —
  merge dubblerar transaktioner utan väg tillbaka. Importflödena (IMP-1/IMP-6) täcker det
  fallet. Därför ligger den bakom en bekräftelsedialog.
- **Room-halvan körs i en enda transaktion**, så en avbruten återställning inte kan lämna
  transaktioner utan sina fonder. DataStore är ett eget lager och skrivs **efter**
  databasen: misslyckas den har användaren kvar sin data och behöver sätta om ett par
  inställningar. Omvänd ordning hade gett återställda inställningar till en portfölj som
  aldrig kom fram.
- **Id:n bevaras vid insättning.** Facit refererar fonder via ISIN, men ett id som ändras
  vid varje återställning gör en öppen skärms "ta bort rad" tvetydig.
- **En fil från en nyare app avvisas** med eget felmeddelande i stället för att läsas in med
  bara de fält den här versionen känner igen. En delvis inläst säkerhetskopia är värre än
  ingen.
- **Filen är oskyddad klartext** med innehav och belopp. Kortets text säger det rakt ut;
  ändra inte det utan att ändra verkligheten först.
- **En migrering som gallrar data** (t.ex. retention på inspelade förslag) tar bort något som
  ingår i kontraktet. Det kräver ett uttryckligt krav i KRAVLISTA, inte bara en kodrad.

## Manuell kopia och påminnelsen (SET-7, HEM-12)

Ingen säkerhetskopia tas automatiskt. Den dygnsvisa `DriveBackupWorker` är borttagen; dess unika
arbetsnamn `fonder_drive_backup` och `fonder_drive_backup_now` avregistreras vid varje appstart
(`FundPriceRefreshScheduler.cancelRetiredWork`) och får aldrig återanvändas.

| Del | Var | Vad |
|---|---|---|
| `BackupFingerprint` | `data/repository/BackupFingerprint.kt` | SHA-256 över `BackupSerializer.encode` av en normaliserad payload: `exportedAtEpochMillis = 0`, `Fund.fondlistaFundId` bortplockad, bara kvitterade förslag (`followed != null`) och utan sina köpkandidater, av bevakningarnas kandidater bara de användaren lagt till (`MANUELL`, utan id/position/nollpunkt), utgångna bevakningar (`UTGANGEN`) räknade som öppna, valet Sök hos (`fundSearchChoice`) bortplockat, listor sorterade. Det som bakgrunden själv skriver ska inte ge en påminnelse. **Undantag för ett användarval:** `fundSearchChoice` (#327) ingår i kopian så att det följer med en återställning, men är ett sökläge och inget innehav – ett byte av sökkälla ska inte ge påminnelsen (HEM-12); det står därför inte heller i `contractSettingChanges`. Valet Handlar hos (`tradingPlatform`, #308) **räknas** däremot – det styr vilka råd appen ger – och står i `contractSettingChanges` (rått värde). Nytt fält i kontraktet följer med automatiskt – är det något bakgrunden skriver, eller ett sådant sökläge, normalisera bort det här, i `contractSettingChanges` och i `BackupFingerprintTest`. |
| `BackupStatusRepository` | `data/repository/BackupStatusRepository.kt` | `recordBackup(json, target)` efter varje lyckad kopia **och** återställning – fingeravtryck och antal ur **exakt** den sträng som skrevs eller lästes, aldrig ur en ny läsning; `reminder` = `observeChanges` → debounce → `snapshot` → `BackupReminderCalc`. Ingen skrivväg behöver flagga ändringar. |
| `BackupReminderCalc` | `domain/usecase/BackupReminderCalc.kt` | Ren regel: ingen data → ingen påminnelse; ingen kopia → påminnelse; annat fingeravtryck → påminnelse med antal nya transaktioner. |

## Drive-backupen (TP-7 steg 2, SET-7) — byggd

En ren **transport** bakom samma sträng, inte en andra `BackupRepository`. Anroparen komponerar:
`backupRepository.export()` → `driveBackup.upload(json)` och `driveBackup.downloadLatest()` →
`backupRepository.restore(json)`. Ett nytt fält i kontraktet kräver därför **ingen** ändring här.

| Del | Var | Vad |
|---|---|---|
| `DriveBackupRepository` / `GoogleDriveBackupRepository` | `data/repository/DriveBackupRepository.kt` | `upload`, `downloadLatest`, `list` mot `appDataFolder`; utfallet som `DriveResult` (`Success`, `Error`, `NoAccount`, `NoBackupFound`, `NeedsAuthorization`). Scopet `drive.appdata` begärs separat från inloggningen (TP-6), först när backupen används. |
| `DriveBackupFiles` | `domain/usecase/DriveBackupFiles.kt` | Ren Kotlin: prefixet `fonder-backup-`, filnamn `fonder-backup-ÅÅÅÅMMDD-HHMM.json`, frågan `name contains 'fonder-backup-' and trashed = false`, och gallringen `staleFileIds` som behåller de **5** senaste (`KEEP_COUNT`). |

Regler som inte får brytas:

- `appDataFolder` är per Google Cloud-**projekt** och **delas med Dagboken**. Varje listning
  använder `DriveBackupFiles.QUERY`, och gallringen filtrerar om på `isOurs` – en ofiltrerad
  gallring skulle radera Dagbokens säkerhetskopior. Ändras prefix, fråga eller `KEEP_COUNT`:
  uppdatera `DriveBackupFilesTest` och SET-7 i samma PR.
- Inloggningen (TP-6) bär ingen användardata och ingår inte i kontraktet.
- Drive-anropen testas aldrig mot riktig Drive: logiken ligger i `DriveBackupFiles`
  (`DriveBackupFilesTest`), och Inställningars utfall testas mot en fake i `SettingsViewModelTest`.
- Konsolstegen (OAuth-klient, Drive API, SHA-1) står i [docs/GOOGLE-SETUP.md](../../../docs/GOOGLE-SETUP.md).
