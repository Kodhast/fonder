# Kravlista – Fonder (Android)

> App för att hålla koll på fonder: ladda kurser, registrera transaktioner, räkna ut
> värde och visa utveckling i tabell och diagram, med molnbackup och Google-inloggning.
>
> Version: 0.37.0 · Paket: `se.kodhast.fonder` · Språk: Svenska

---

## 1. Översikt och syfte

| ID | Krav |
|----|------|
| ÖV-1 | Appen ska låta användaren **bevaka fonder** och se innehav samlat i en portfölj. |
| ÖV-2 | Appen ska hämta **fondkurser (NAV) från Handelsbanken utan inloggning**, från `handelsbanken.fondlista.se` (beslutad i spike #2, implementerad i #3), cachat lokalt och uppdaterat dagligen. |
| ÖV-2b | Användaren ska kunna **söka bland fonder på namn och lägga till dem** i sin bevakning, filtrerat på valt **fondbolag** (dropdown, förvalt Handelsbanken). |
| ÖV-3 | Appen ska låta användaren **registrera fondtransaktioner** (köp/sälj) mot en redan bevakad fond, med förifylld kurs från senast kända NAV, valfri **avgift** (kr, default 0), samt ta bort en felregistrerad transaktion (bekräftelsedialog). |
| ÖV-4 | Appen ska räkna ut **nuvarande värde** utifrån transaktioner och senast kända kurs (issue #6). Historisk värdeutveckling i diagram är fortfarande *(planerad)*. |
| ÖV-5 | Appen ska visa fonders **utveckling i tabell och diagram** — kurshistorik sedan det första köpet i Fonddetalj, inte bara senaste året (issue #7, utökat i #7-uppföljning via ISIN-baserad historik, TP-14). |
| ÖV-6 | Appen ska fungera **offline-först**; data lagras lokalt och backas upp till molnet. |
| ÖV-7 | Hela gränssnittet ska vara på **svenska**. |
| ÖV-8 | Användaren ska kunna **importera befintliga fondinnehav** från Handelsbankens Excel-export ("Innehav Fonder") — automatisk fondmatchning och uppskattat inköpsdatum, med manuell bekräftelse/korrigering innan import (issue #8). |
| ÖV-9 | Appen ska räkna ut **realiserat resultat per säljtransaktion** (manuell eller importerad), med anskaffningskostnad enligt **genomsnittsmetoden** (TP-15; ~~matchad enligt **FIFO** (äldsta köpet säljs först, en delförsäljning kan konsumera flera köp-lotter)~~ *(ändrat i 0.79.1, issue #192)*) och en eventuell **avgift** på säljtransaktionen avdragen, och visa det ~~i en egen vy för sålda fonder~~ *(ändrat i 0.62.0)* på säljraderna i Händelser (SLD-1) (issue #10). |
| ÖV-10 | Användaren ska kunna **importera exakta fondtransaktioner** från Handelsbankens PDF-avräkningsnotor (orderbekräftelser) — en eller flera samtidigt. Till skillnad från ÖV-8 (aggregerad innehavssnapshot, uppskattat datum) är datum/kurs/antal här redan exakta; bara fondmatchningen kan behöva bekräftas (issue #8-uppföljning). |

---

## 2. Teknisk plattform (förutsättningar)

| ID | Krav |
|----|------|
| TP-1 | Android, **minSdk 30**, targetSdk 36, **compileSdk 37** (höjt för Vico-beroendet, issue #7, och för biblioteken i den tekniska uppgraderingen: Kotlin 2.4, AGP 9, Compose BOM 2026.09, material3 1.5), byggs för Java 17 med JDK 21. Paket `se.kodhast.fonder`. |
| TP-2 | UI byggt med **Jetpack Compose** + Material 3; navigeringen med **Jetpack Navigation 3** – en bakåtstack per flik (NAV-7) som överlever rotation och processdöd. |
| TP-3 | Arkitektur: **MVVM** med Hilt (DI), Repository-mönster, ViewModels med `StateFlow`. |
| TP-4 | Lokal lagring i **Room** (`exportSchema = true`); inställningar i **DataStore (Preferences)**. |
| TP-5 | Bakgrundsjobb via **WorkManager** (Hilt-integrerad worker): handelsdagsmedveten kursuppdatering för bevakade fonder — en billig launch-gate vid appstart plus en gles periodisk backstop (12h), båda gated av staleness (se TP-17, issue #27; ersätter den tidigare fasta 24h-periodiken). |
| TP-6 | Inloggning via **Firebase Auth + Google Credential Manager** (issue #106). ~~Inställningar har ett **Google-konto**-kort: utloggad visas "Inte inloggad" och en inloggningsknapp, inloggad visas mejladressen och "Logga ut".~~ Inloggning och utloggning sker i avatarmenyn (NAV-7) *(ändrat i 1.10.0, #280 C)*: utloggad "Logga in med Google" med undertexten "För säkerhetskopia på Drive", inloggad kontoraden överst och "Logga ut" sist; ett inloggningsfel visas en gång som snackbar. Kontoväljaren är `GetSignInWithGoogleOption` (helsida), **inte** `GetGoogleIdOption` (bottenark) — den senare faller med "Failed to retrieve an ID token" när ingen inloggning redan är cachad, alltså just vid första inloggningen. Googles ID-token växlas mot en Firebase-session, som Firebase persisterar själv; appen sparar ingenting eget. `AuthRepository` lämnar ut en egen `AuthUser`, aldrig Firebases `FirebaseUser` — annars går varken ViewModel eller UI att testa utan Firebase på klassvägen. Inloggat läge läses alltid ur `currentUser` (en `AuthStateListener` bakom `callbackFlow`), aldrig ur en lokal spegling av vad appen själv nyss gjorde: sessionen kan upphöra utan att appen bett om det (utgången token, kontot borttaget på enheten), och en spegling hade fortsatt visa en användare som inte finns. Fel returneras som `SignInException` med uppräknad orsak (`CANCELLED`/`NO_CREDENTIAL`/`FAILED`), samma form som `BackupFormatException.Reason` — och ett **avbrutet kontoval visas aldrig som ett fel**, det var ett val användaren gjorde med flit. Felet är en engångshändelse som kvitteras bort, inte ett bestående tillstånd (samma lärdom som issue #78). Utloggningen rensar Credential Managers cachade val **före** Firebase-utloggningen; utan det kommer nästa inloggning tillbaka med samma konto utan att fråga, vilket ser ut som att utloggningen inte tog. Inloggningen bär **ingen** användardata i sig — den är förutsättningen för molnbackupen (TP-7 steg 2), vilket ~~kortets text~~ menyradens undertext säger *(1.10.0)* så att "inloggad" inte förväxlas med "säkerhetskopierad". Ingår därför inte i backup-kontraktet (NFR-1): en session hör till enheten, inte till portföljen. Kräver `app/google-services.json` (incheckad) — uppsättningen i Firebase/Google Cloud är dokumenterad i [docs/GOOGLE-SETUP.md](docs/GOOGLE-SETUP.md). |
| TP-7 | Backup av all användardata, i två steg. **Steg 1 (byggt, SET-6):** export/återställning mot en användarvald **lokal fil** via SAF (Storage Access Framework) — versionerat JSON-format (`BackupPayload`/`BackupSerializer`), ingen inloggning, inget nätverk, och därmed en rundtur som går att köra i CI. **Steg 2 (byggt, SET-7, issue #110):** samma sträng skriven till **Google Drive (`appDataFolder`)** på begäran ~~— automatiskt en gång per dygn~~ *(borttaget – manuell med påminnelse på Hem, HEM-12)* — ett rent transportbyte bakom `BackupRepository`, formatet oförändrat. `DriveBackupRepository` är medvetet **inte** en andra `BackupRepository`: Drive behöver lista, hämta senaste och en auktoriseringsväg som kräver UI, och det hör inte hemma i formatets kontrakt. Anroparen komponerar de två (`export()` → `upload()`, `downloadLatest()` → `restore()`), vilket är hela skälet att kontraktet är en **sträng**. Kräver en OAuth-klient med Drive API och scope `drive.appdata`; scopet begärs vid körning via `Identity.getAuthorizationClient` **skilt från inloggningen** och först när backupen används — inloggad (TP-6) räcker alltså inte, och en användare som bara loggat in blir aldrig tillfrågad om Drive-åtkomst. |
| TP-8 | Krävda behörigheter: `INTERNET` och `ACCESS_NETWORK_STATE` (om nätet når internet – pluppen på avataren, NAV-7; *1.12.2*). |
| TP-9 | Fondidentitet: **`FundId`** (Handelsbankens fondlista-plattforms egen kod, t.ex. `SHB0000442`). Fonder matchade enbart via ISIN (TP-13/TP-14) saknar en sådan kod och får ISIN:et som `FundId` — de bär i stället ett uppslaget **`fondlistaFundId`** (Room-migrering 4→5, issue #39) som *bara* används som nyckel vid kurshämtning; identitet och transaktionernas främmande nyckel följer alltid `FundId`. ~~Källan exponerar inget ISIN.~~ *(borttaget — fondens egen sida `/shb/sv/funds/<fundid>` bär ISIN i faktabladslänkens `Identifier`-parameter, se TP-18; `FundPriceRepository.lookupIsin` läser det.)* |
| TP-10 | Fondkurs-HTML parsas med **Jsoup**; HTTP via **OkHttp**. Parsern är isolerad (`HandelsbankenHtmlParser`) — se risknotis i #2/#3 (odokumenterad, inofficiell källa). |
| TP-11 | Fondbolag ↔ fond hämtas från **källans egen `company`-parameter** (`FundPriceRepository.fetchFundsForCompany`, se TP-18) — exakt, inte approximerat. ~~Kopplingen saknas i källan och approximeras av appens `FundCompanyMatcher.matches` (Handelsbanken via `FundId`-prefix `SHB`, övriga bolag via namnprefix).~~ *(borttaget, issue #37 — antagandet att sidans filter inte filtrerade fondlistan var fel.)* `FundCompanyMatcher.coreBrandName` finns kvar, men bara som ledtråd åt `FundNameMatcher` vid importmatchning (TP-13). |
| TP-12 | Diagram med **Vico** (`com.patrykandpatrick.vico:compose-m3`), wrappat i delad `FundLineChart` (`ui/diagram/`) — resten av appen rör aldrig Vico-API:t direkt (regel 4). En periodväljare (1 mån/3 mån/1 år/3 år/5 år/Allt, `ChartPeriodFilter`, issue #51) styr vilken del av historiken som skickas till diagrammet — treårs- och femårsfönstren tillkom med HEM-9, eftersom steget från 1 år till Allt hoppade över det spann där en jämförelse mot index börjar betyda något, och Allt är förankrad i första köpet och därför olika lång för olika portföljer. Raden skrollar (`LazyRow`, `CHART_PERIOD_ROW_TEST_TAG`) — sex chippar får inte plats på en telefon, och en fast rad hade klippt bort den sista i stället för att göra den nåbar (UI-5) — förvalt 1 månad, hela den valda periodens punkter synliga direkt (`Zoom.Content`, issue #53 — Vicos standardzoom tillät annars aldrig mer utzoomat än "naturligt" punktavstånd, så perioder med fler punkter än vad som fick plats visade bara svansen), skrollat till slutet så senaste kursen syns direkt (`Scroll.Absolute.End`). ~~Zoomar som standard in till den senaste månaden och skrollar till slutet (`Zoom.max(Zoom.Content, Zoom.x(30.0))`)~~ *(borttaget, issue #51 — ersatt av periodväljaren: filtrerar den faktiska datan i stället för att bara zooma vyn, så att även y-axeln följer den valda perioden, se nedan)*. Y-axeln pads runt kursens eget min/max inom den valda perioden (`PriceRangeProvider`, issue #49) i stället för Vicos standard som alltid tvingar in noll — annars klämdes en fonds faktiska rörelse ihop mot en avlägsen nollinje. ~~Baseras på hela historiken, inte bara den synliga zoomade delen~~ *(borttaget, issue #51 — periodväljaren filtrerar datan innan den når Vico, så både x- och y-axeln nu räknas ut från exakt den period som visas)*. Fondens köpdagar som ingår i den visade perioden markeras med en linje och ett datum (`PurchaseMarkerFilter`, issue #55) — kan vara flera; en köpdag som inte råkar sammanfalla med en cachad kursdag snappas till närmaste kurspunkt, annars visar Vicos persistenta markörer (kräver exakt matchande x-värde) ingen markör alls. Sedan 0.63.0 ritas jämförelsekurvan (referensen i HEM-10, kandidaten i ANA-11/ANA-12) **streckad i koppar** mot innehavets heldragna blå — två heldragna kurvor i närliggande toner var svåra att skilja åt. |
| TP-13 | Innehavsimport (`HoldingsImportParser`, `data/imports/`) parsar Handelsbankens "Innehav Fonder"-export utan extra bibliotek (ren DOM-parsning). Exporten visade sig i praktiken vara kalkylbladets råa XML direkt, inte en riktig zip-baserad `.xlsx` — parsern hanterar båda formaten (zip-magibyte avgör). Identifierar fonder med **ISIN**, till skillnad från appens `FundId` (TP-9). Fondmatchning sker i prioritetsordning (#8-uppföljning, utökad i #37 och #45): (1) redan bevakad fond med samma ISIN, (2) namnträff i fondlista-katalogen **verifierad mot ISIN** via `FundPriceRepository.lookupIsin` (TP-18 — ger ett riktigt `FundId` och rätt andelsklass; flera rankade kandidater prövas i turordning, `FundNameMatcher.rankedMatches`, upp till fem per importrad — en andelsklassfamilj kan göra att fel syskonfond rankas högst, se #45), (3) exakt ISIN-träff via `FundPriceRepository.findFundByIsin` (TP-14 — täcker fondbolag som saknas i katalogen), (4) `FundNameMatcher` på fondnamn som sista utväg (overifierad, högst rankade kandidaten), med fondbolagets **kärnnamn** (`FundCompanyMatcher.coreBrandName`) som ledtråd. Inköpsdatum uppskattas mot kurshistorik (`refresh()`/`refreshSince()`) med **ett** sökfönster på 30 år för alla rader — ~~fem år för fonder utan ISIN (Handelsbankens fasta fönster)~~ *(borttaget, issue #37: fondlista har inget femårstak, se TP-18)*. Saknas en tillförlitlig träff antas datumet vara sökfönstrets början i stället för dagens datum. Isolerad, odokumenterat exportformat — se risknotis i #8. |
| TP-14 | Fonder har ett valfritt **`isin`**-fält (Room-migrering 2→3, nullable) utöver `FundId` (TP-9), för att hämta kurshistorik **sedan första köpet** ~~— inte begränsat av Handelsbankens fasta 5-årsfönster~~ *(borttaget, issue #37: något sådant fönster har källan aldrig haft, se TP-18)*. Sedan #37 är den här kedjan **reserv**: `refreshSince` provar fondlista först och går hit bara när den inte kan leverera — sedan #39 även för fonder vars `fundId` är ett ISIN, via ett uppslaget `fondlistaFundId` (TP-9/TP-18). Chart-anropet ger **alltid värdet i kronor**, oavsett fondens egen valuta (verifierat 2026-07-28: CPR Invest hade NAV 193,48 USD hos fondlista samma dag som Avanza gav 1878,75) — punkterna märks därför `SEK`, inte valutan ur `guide`, som är fondens egen. **Känd defekt i källan:** den levererar ibland kurser daterade på lördag/söndag (verifierat 2026-07-27; en fonds serie hoppade över fredagen och gav en söndag i stället). Sådana punkter förkastas i `AvanzaJsonParser` — en helgdaterad kurs finns inte, och eftersom datumet är *nyare* än senaste handelsdag gjorde den `isPriceStale` (TP-17) falskt negativ, så fonden ansågs färsk och slutade uppdateras. Migrering 4→5 rensar även redan cachade helgrader. Källa: **Avanzas odokumenterade fond-API** (`_api/fund-guide/search` för ISIN/namn → `orderbookId`, `_api/fund-guide/guide` för valuta, `_api/fund-guide/chart/{orderbookId}/{from}/{to}?raw=true&resolution=DAY` för daglig NAV, godtyckligt datumintervall — **`resolution=DAY` krävs**, annars nedsamplar Avanza långa spann till veckopunkter, se uppföljning nedan) — ingen inloggning krävs, verifierat live 2026-07-05 (chart-anropet omverifierat 2026-07-20). Isolerad i `data/network` (`AvanzaSource`/`AvanzaClient`/`AvanzaJsonParser`/`AvanzaPriceSource`), samma riskprofil som TP-10 (odokumenterad källa, kan sluta fungera utan förvarning). `FundPriceRepository.refreshSince`/`suggestIsin`/`findFundByIsin` provar en **prioritetsordnad lista** av `IsinPriceHistorySource` (i dag bara Avanza) — Nordnet och Morningstar undersöktes men saknade en bekräftat inloggningsfri sökväg från ISIN till en identifierare, och är därför inte implementerade. Fonder tillagda via import får ISIN direkt från exportfilen (TP-13); fonder tillagda via fondsök saknar ISIN tills ett föreslås (namnsökning mot samma källa) och bekräftas av användaren i Fonddetalj. `findFundByIsin` slår upp en fond exakt via ISIN och ger den `Fund.fundId == isin` (inget Handelsbanken-FundId finns) — används av importflödet (TP-13) för fonder som saknas i Handelsbankens katalog. Fondsöket ger inga börshandlade fonder; för dem faller `fetchHistory`/`findFund` tillbaka på ETF-sökningen i TP-22 (noteringen i kronor), och en fond hittad så sparas som ETF (POR-11). |
| TP-15 | Realiserat resultat vid försäljning beräknas av **`RealizedGainCalculator`** (`domain/usecase/`, `:core`), en ren/testbar anskaffningsmotor enligt **genomsnittsmetoden** (Skatteverket, K4; skill `fondmatematik`) som delas mellan Händelsers säljrader (`compute`, en post per säljtransaktion; `total`/`totalForYear` för summorna, SLD-3/TRX-4; ~~"Sålda fonder"-vyn~~ *(ändrat i 0.62.0)*) och portföljens kvarvarande anskaffningsvärde (`remainingPositions`, POR-1) — samma sanning på båda ställena. Per fond: genomsnittligt anskaffningsvärde per andel = (summa köpbelopp + köpavgifter) / andelar, omräknat vid varje köp; ett sälj konsumerar sålda andelar × snittet och ändrar inte snittet; när innehavet går till noll börjar nästa köp en ny position. ~~FIFO-motor (äldsta köp-lott konsumeras först)~~ ~~avgift på köp räknas **inte** in i anskaffningsvärdet (medvetet avgränsat till sälj-sidan)~~ *(ändrat i 0.79.1, issue #192 — FIFO och köpavgift utanför anskaffningsvärdet gav ett annat realiserat resultat än det K4 ska visa: 23 kr respektive 438 kr på fixturen `tools/fondmatte/exempel.json`. Golden `realized_average_cost`.)* `Transaction` har ett fält **`fee`** (avgift i kr, default 0.0, Room-migrering 3→4): på ett köp ingår den i anskaffningsvärdet, på ett sälj dras den från försäljningsbeloppet i säljets eget resultat. Säljs fler andelar än innehavet flaggas den delen som `uncoveredShares` — resultatet visas ändå, men markerat som osäkert (SLD-2), i stället för att tystas ner eller gissas. |
| TP-16 | PDF-textextraktion via **PdfBox-Android** (`com.tom-roush:pdfbox-android`, Apache 2.0-licens) — kräver `PDFBoxResourceLoader.init(context)`, ~~som körs i `FonderApp.onCreate`~~ *(ändrat, issue #314)* som `PdfBoxTextExtractor` kör en gång första gången en avräkningsnota läses, så att appstarten inte laddar biblioteket. Läsningen sker på beräkningsdispatchern, aldrig på huvudtråden. Abstraherat bakom `PdfTextExtractor` (`data/imports/`) så `AvrakningsnotaPdfParser` (ren textparsning, samma isoleringsprincip som TP-10/TP-13) kan enhetstestas med fixturer utan PDF-biblioteket. Layouten är odokumenterad och kan ändras — parsern matchar rader som börjar med **"In" (köp) eller "Ut"/"Avslut" (sälj)** följt av datum och fyra tal (belopp, kurs, andelar, saldo), verifierat mot en riktig köp- **och** en riktig sälj-avräkningsnota (se changelog). En sälj-rad har negativa belopp/andelar (minskar saldot) — parsern sparar magnituden, `type` bär riktningen. PdfBox-Androids egen radbrytning i praktiken kan ändå avvika något. Fondmatchning återanvänder samma prioritetsordning som TP-13 via den delade `ImportFundMatcher` (regel 4). |
| TP-17 | **`NavCalendar.expectedLatestNavDay`** (`domain/usecase/`, ren/testbar) avgör vilket datums NAV som borde vara känt — helg → senaste vardagen, vardag före kl. 18 → föregående vardag, annars dagens datum. ~~Bara helger räknades bort.~~ *(ändrat, issue #314)* Även svenska röda vardagar är stängda (`NavCalendar.isTradingDay`): nyårsdagen, trettondedag jul, långfredagen, annandag påsk, första maj, Kristi himmelfärd, nationaldagen, midsommarafton, julafton, juldagen, annandag jul och nyårsafton, med påsken uträknad per år — så att appen inte försöker hämta en kurs som aldrig sätts. Röda dagar räknas som stängda även för utländska fonder, som kan ha NAV då; en sådan kurs hämtas i stället nästa handelsdag. Enda staleness-sanning (`FundPriceRepository.isPriceStale`, regel 4), ersätter den tidigare "senaste kurs < idag"-jämförelsen som gav falska hämtningar på helger och falskt "färskt" på kvällar. Gaten förutsätter att cachen bara innehåller handelsdagar: en helgdaterad kurs är nyare än senaste handelsdag och gjorde gaten falskt negativ, så fonden aldrig uppdaterades (issue #39, se TP-14). `FundPriceRefreshScheduler` (`worker/`) koalescerar tre triggers till samma `FundPriceUpdateWorker` via WorkManagers unika arbetsnamn: en launch-gate vid appstart (`KEEP`), en gles periodisk backstop (`UPDATE`, 12h, TP-5), och en manuell forcerad körning (`REPLACE`) från **dra ned** på Hem eller Portfölj (UI-11, tidigare Inställningars "Uppdatera nu", SET-2). `FundPriceUpdateWorker.refreshAll` hoppar över redan aktuella fonder om inte forcerad — gör backstopen och launch-gaten billiga (inget nätverksanrop när kursen redan är färsk). Senaste lyckade körning sparas som tidsstämpel i `PreferencesRepository` — ren cache-metadata, ingen persisterad användardata (NFR-1) och ingår därför medvetet inte i backup-kontraktet. |
| TP-19 | **All cachad NAV är i kronor** (`FundPrice.VALUE_CURRENCY`). Värdekedjan — portföljvärde, vinst/förlust, dag/vecka/månad, analys — räknar i kronor, så en kurs i annan valuta får aldrig cachas rakt av: den skulle tyst tolkas som kronor och ge ett värde fel med hela växelkursen (issue #41). Källor som levererar fondens egen valuta (fondlista, TP-18) räknas i stället om till kronor med en riktig växelkurs (`CurrencyConverter`, TP-20, issue #43) — ~~filtreras bort och lämnar fonden till en källa som ger kronor~~ *(borttaget, #43: förkastning gjorde USD-fonder och andelsklasser utanför fondlista-katalogen permanent beroende av Avanza)*. Saknas en växelkurs för en dag (och ingen inom en kort marginal bakåt) utelämnas den dagen — hellre en lucka än ett gissat värde (POR-3); går växelkurshämtningen inte alls faller fonden tillbaka på en källa som redan ger kronor (Avanza, TP-14). |
| TP-20 | Historiska växelkurser mot kronor hämtas från **Riksbankens SWEA-API** (`api.riksbank.se/swea/v1/Observations/SEK<VALUTA>PMI/<from>/<to>`, se KRAVLISTA-changelog och issue #43) — öppet, ingen inloggning, och till skillnad från appens övriga källor (TP-10/TP-14) ett **dokumenterat API från en myndighet**, lägre risk att det ändras utan förvarning. Serierna är noterade per 1 enhet av valutan, historik finns från 1995; en valuta utan serie ger `204 No Content`, tolkat som "inga kurser" snarare än fel. `FxRateEntity`/`FxRateDao` cachar kurserna — historiskt oföränderliga, så bara den saknade delen av ett intervall hämtas, aldrig om. `CurrencyConverter` (`domain/usecase/`, ren/testbar) gör själva omräkningen. |
| TP-21 | **Fondmetadata** (avgift, kategori, fondtyp, risk, indexfondflagga) hämtas frågedrivet från Avanzas odokumenterade `fund-guide/list`-API (samma källa som TP-14, verifierat live 2026-07-30, issue #57) — grunden en framtida köpscreener/rebalanseringsmotor byggs på. Källan stödjer serverside-filtrering (`<type>Filter`: `fundTypeFilter`, `commonRegionFilter`, `otherRegionFilter` (snävare region, t.ex. enskilda länder utan en bred region), `industryFilter`, `alignmentFilter` (inriktning, t.ex. "Småbolag"/"Hög utdelning"), `interestTypeFilter` (räntefonders valuta/typ), `miscFilter`, `companyFilter`, `riskFilter` — nyckelnamnet är källans egen `type`-sträng ur `filterCounts`), avgiftstak (`maxTotalFee`, **inklusive** taket — en fond med exakt gränsvärdet returneras, verifierat, issue #59), fritextsök (`name`, accepterar även **ett ISIN** och ger då en enda exakt träff) och serverside-sortering (`sortField`/`sortDirection`); paginering (`startIndex`) är hårt låst till 20 träffar per sida (åtta andra parameternamn testade utan effekt). **Inget serverside-indexfilter finns** — både `indexFilter` och `indexFund` i payloaden ignoreras tyst (samma "fail open"-beteende som ett okänt filternamn, se nedan); indexstatus (`FundMetadata.indexFund`) måste därför alltid matchas klientsidan (issue #59). Filtersemantiken är verifierad: **OR** mellan flera värden inom samma dimension (`companyFilter` med två bolag gav facken summerade), **AND** mellan olika dimensioner (region + bransch gav snittet) — återskapad klientsidan av `FundScreenFilter` (`domain/usecase/`, ren/testbar), som används både för att besvara en fråga offline ur cachen (ÖV-6) och som fallback när källan tyst slutat respektera ett filter (samma `totalNoFunds` som en obefiltrerad baslinje — källan fail:ar *closed* på ett okänt filter**värde**, noll träffar, men fail:ar *open* och ignorerar tyst ett okänt filter**namn**). Filtervokabulären (giltiga titlar per dimension) tas alltid ur källans eget svar (`filterCounts`) och persisteras i `PreferencesRepository` — aldrig hårdkodad, eftersom en hårdkodad titel tyst slutar fungera den dag källan döper om en kategori. Resultat cachas i `fund_metadata` (`FundMetadataEntity`/`FundMetadataDao`, Room-migrering 7→8) inklusive fondens `tagList` (krävs för offline-filtrering) — härledd data precis som `fx_rates`, utanför backup-kontraktet (NFR-1). Källans egna avkastnings-/riskmått (`sharpeRatio`, `standardDeviation`, `developmentOneYear` m.fl.) lagras **inte** — `FundAnalysisCalc` (ANA-1/ANA-7) är appens enda sanning för sådana mått, härledd ur egen NAV-historik. Köpbarhet hos Handelsbanken (`availableAtHandelsbanken`) slås upp på begäran (aldrig i bulk — fondlista-katalogens HTML bär inget ISIN, TP-18d, så varje verifiering kostar upp till fem sidhämtningar) via samma ISIN-verifierade namnmatchning som `ImportFundMatcher` (TP-13, regel 4) — ren namnmatchning räcker inte (andelsklassfamiljer, issue #45). Både träff och miss cachas, men bara ett **verifierat** svar: en katalog som inte gick att hämta, en tom katalog (källans brandväggskontroll, ett tomt `202` med `x-amzn-waf-action`, räknas som fel) eller en fondsida vars ISIN inte gick att läsa ger "okänt" och cachas inte (issue #153; migrering 18→19 glömde de nej som cachats av det felet). Cachen har en egen 30-dagars TTL (`FundMetadataFreshness`) skild från metadatans egen färskhet, eftersom Handelsbankens utbud kan ändras utan att synas i Avanzas metadata. Samma riskprofil som TP-10/TP-14: odokumenterad källa, allt degraderar till cache vid fel. Rent datalager i det här skedet — ingen UI. **ETF:er** (issue #304) finns inte i `fund-guide/list`: för en bevakad fond med instrumenttypen ETF hämtas raden i stället ur ETF-sökningen (noteringen i kronor) och `market-etf/{id}/details` — risknivå ur `riskScore` (ONE–SEVEN → 1–7, `UNDEFINED`/okänt → okänd), utgivare, kategori och startdatum, men **ingen avgift, fondtyp eller taggar** (källan har dem inte). Indexflaggan sätts bara när kategorin säger "index". Raden har samma TTL som fondernas (två anrop per ETF och period); fondlistan frågas aldrig för en ETF, och köpbarhetskontroll och billigare-alternativ-jämförelse (ANA-9) görs inte för den. |
| TP-22 | **Börshandlade fonder (ETF:er)** slås upp i Avanzas odokumenterade allmänna sök (`_api/search/filtered-search`, verifierat live utan inloggning 2026-12-02), eftersom varken fondlista-katalogen (TP-18) eller fondsöket i TP-14 har dem. En ETF har en notering per marknadsplats; **bara noteringen i kronor** används – för kurserna (samma dagliga kursanrop som TP-14, noteringens slutkurs i kronor) och när ETF:en läggs till (ISIN ur noteringens detaljvy). En ETF som bara handlas i annan valuta kan inte följas. Risknivå, kategori och utgivare läses ur noteringens detaljvy (TP-21:s cache); avgift (TER) finns inte i källan. Samma riskprofil som TP-10/TP-14: odokumenterat, kan sluta fungera utan förvarning – ett fel i ETF-sökningen ger inga ETF-träffar, aldrig ett fel i katalogen. |
| TP-18 | **Fondlista-källans faktiska kapabiliteter** (`handelsbanken.fondlista.se`, verifierat live 2026-07-27, issue #37): (a) `company`-parametern **filtrerar** `select#FundId` — utan den levereras hela plattformens katalog (1523 fonder mot 469 med `company=1`), med den exakt det bolagets fonder; (b) kurserna noteras i **fondens egen valuta** — en USD-fond får NAV i dollar, till skillnad från Avanza som alltid ger värdet i kronor; appen räknar kronor utan konvertering, så kurser i annan valuta cachas inte alls utan lämnas till ISIN-kedjan (issue #41); (c) kurshistoriken har **inget datumtak** — ett anrop gav 8892 dagliga, luckfria rader sedan 1990-talet, utan den nedsampling Avanza-källan måste skyddas mot (TP-14), men också ~3,6 MB svar, så hela historiken hämtas bara som **backfill** när cachen inte redan når tillbaka till den efterfrågade horisonten — annars ett kort färskt fönster (`RECENT_WINDOW_DAYS`, 60 dagar). Horisonten är analysens (ANA-1): första transaktionen eller tre år bakåt, det som ligger tidigast, även för en bevakad fond utan köp, i Fonddetalj, Portfölj, importerna och bakgrundsjobbet, för både fondlista och ISIN-kedjan. Cachen räknas som framme om den börjar högst en vecka efter horisonten (helger, röda dagar), och en fond vars källhistorik börjar efter horisonten helhämtas högst en gång per appstart — därefter bara det korta fönstret. Fonddetalj backfillar även när kursen är färsk. ~~Horisonten var första köpet; utan köp bara det korta fönstret~~ *(ändrat i 0.80.0, issue #214)*; (d) fondens egen sida `/shb/sv/funds/<fundid>` bär fondens **ISIN** i faktabladslänkens `Identifier`-parameter, vilket ger den maskinella kopplingen `FundId` ↔ ISIN som TP-9 tidigare saknade — den används även omvänt (issue #39, utökad i #45) för att slå upp `fondlistaFundId` åt fonder som bara är kända via ISIN: flera rankade namnkandidater i katalogen (`FundNameMatcher.rankedMatches`) prövas i turordning, verifierade mot ISIN, upp till fem per fond — katalogen memoiserad kort i minnet och misslyckade uppslag ihågkomna så de inte görs om vid varje uppdatering. Kurstabellen för ett givet `fundid` är bolagsoberoende — `company` skickas därför aldrig vid kurshämtning. Samma riskprofil som TP-10: odokumenterad källa, allt degraderar till cache vid fel. **Brandväggskontroll (verifierat 2026-10-14, issue #153/#155):** källan svarar anrop som inte kommer från en webbläsare med en AWS WAF-kontroll (`202`, tom kropp, `x-amzn-waf-action`). Appen löser kontrollen en gång i en osynlig WebView (`WebViewFondlistaWafTokenSource`) och skickar nyckeln `aws-waf-token` (gäller ca 4 dygn, sparas i WebViews kakburk) med i sina vanliga anrop. Svarar källan med kontrollen trots nyckeln hämtas en ny och anropet görs om en gång; annars räknas kontrollen som ett fel, aldrig som ett tomt svar. |

---

## 3. Utseende och tema

| ID | Krav |
|----|------|
| UI-1 | Visuell identitet **Nordisk blå** (primär #1F4E79 ljust / #9CC4F0 mörkt) med **kopparaccent** (#B4552F ljust / #FFB59A mörkt), fast palett (ej dynamisk färg), ljust + mörkt tema. Vinst- och förlustfärgerna är egna och följer inte paletten, liksom säljsignalens gula (bärnsten #B07800 ljust / #F2C14E mörkt) *(1.9.3, förut kopparaccenten, som knappt gick att skilja från förlustens röda)*. |
| UI-2 | Rubriker/UI i **Space Grotesk**; belopp och sifferkolumner med **tabulära siffror**. |
| UI-20 | **Belopp utan ören från 1 000 kr** (Mats beslut 2026-12-02): ett kronbelopp under 1 000 kr visas med ören ("834,50 kr"), från 1 000 kr i hela kronor ("412 860 kr"), avrundat till närmaste krona (`MoneyFormat.kr`). Gränsen gäller beloppet avrundat till ören. Undantag med ören alltid (`MoneyFormat.krExact`): kurser per andel (NAV i kursdiagrammet, GAV, köpkursen på Händelsers rader och i importen). Formulärets fält visar det som skrivits; formulärets löptext följer regeln. Skatter i hela kronor (`krWhole`) är oförändrade. |
| UI-3 | Avkastning (vinst/förlust) visas med **semantisk färg + tecken/pil**, aldrig färg ensam. Vinst- och förlustfärgen klarar kontrasten 4,5:1 mot kort och bakgrund i båda temana (ljust tema mörkare sedan 0.72.2). |
| UI-4 | Tema kan väljas: **Ljust / Mörkt / Auto** (sparas i DataStore). |
| UI-6 | Ingen text får tränga undan ett värde: i en rad med etikett och värde är **etiketten** det som kapas (`weight` + ellips), aldrig beloppet. Långa fondnamn är normalfallet, inte ett kantfall (issue #78). |
| UI-7 | Tangentbordet får aldrig ligga över det fält som skrivs i eller knappen som sparar. Appen kör edge-to-edge, så IME-insetet konsumeras centralt i `AppNavigation` (`imePadding`) i stället för per skärm (issue #78). |
| UI-8 | Varje skärm som inte är en toppnivåflik har **rubrik och bakåtknapp** i toppraden (`AppTopBar`, UI-14) — systemets bakåtgest är aldrig den enda vägen tillbaka (issue #78). |
| UI-9 | Tillstånd som användaren skulle förlora vid en rotation — öppna bekräftelsedialoger, valda filter/perioder, egen inmatning — sparas med `rememberSaveable` (issue #75/#78). |
| UI-5 | Varje skärm vars innehåll kan överstiga skärmhöjden är **skrollbar** (`LazyColumn`, eller `verticalScroll` för korta fasta vyer) — innehåll får aldrig klippas bort utan att gå att nå. Gäller särskilt vyer med kort/sektioner som växer med antalet innehav eller flaggade fonder (t.ex. HEM-4, HEM-5). Ett tillstånd som får plats i en testviewport kan ändå klippas i den riktiga appen, där `Scaffold`s topp- och bottenfält tar bort utrymme — instrumenterade tester för sådana vyer ska därför verifiera skrollbarhet, inte bara att en nod finns i semantikträdet (`assertExists()`, som inte fångar avklippt men komponerat innehåll, issue #63). Metoden beror på om innehållet är genuint lazy-virtualiserat: `onNodeWithText(...).performScrollTo().assertIsDisplayed()` kräver att noden **redan är komponerad** (fungerar för rader samlade under en enda icke-lazy `Column` inuti ett `item {}`, t.ex. HEM-4:s flaggade fonder) — för en riktig lazy `items()`-lista (t.ex. Portföljs innehavsrader) är sista raden inte komponerad förrän listan skrollats dit, och testet måste i stället ~~tagga `LazyColumn`n (`Modifier.testTag`) och använda `onNodeWithTag(...).performScrollToIndex(n)`~~ rulla listan till raden med `onNode(hasScrollToNodeAction()).performScrollToNode(...)` (issue #66 — fångad i CI, inte antagen; sedan 1.6.0 ramarnas listor, som inte har någon egen tagg). Ett element som själv rullar i sidled (diagrammens periodrad) rullas fram med `performScrollTo` på raden, inte på ett chip i den. |
| UI-10 | En fonds **risknivå** (källans skala 1–7, TP-21) visas överallt en enskild fond visas: överst i Fonddetalj, varje bytesförslag (ANA-10), portföljens innehavsrader och fondsökens träffrader. Alltid via den delade `RiskBadge` (`ui/components/`, regel 4) med **siffran i text** ("Risk 5/7", "Risk 5 → 4" för ett byte) och en beskrivande `contentDescription` — aldrig som enbart en färg (jfr UI-3, och paletten har redan trafikljuset upptaget av ANA-3). Okänd risknivå skrivs ut som **"Risk okänd"** i stället för att märkningen uteblir (ANA-4-principen). Där en risknivå **väljs** (målnivån på Pågående byte, ANA-13) görs det ~~i den delade `RiskLevelPicker`: sju knappar 1–7, den valda fylld och säljfondens nivå med ram~~ med android-ui:s valchips (`ChoiceChips`, regel 4): sju chips 1–7 med siffran i text och bock på det valda; säljfondens egen nivå står i texten under, inte som en markering *(ändrat i 1.10.0, #280 C)* (issue #150). I fondsök saknar katalogens träffar ISIN, så nivån slås upp på **normaliserat fondnamn** (`FundNameKey`) mot den lokala metadatacachen — aldrig via nätverket, och aldrig via en ungefärlig namnmatchning som kunde måla en annan fonds risksiffra på raden (issue #85). |
| UI-11 | Varje skärm som visar **hämtad** data uppdateras med **dra ned** (android-ui:s `AppPullToRefresh` *(1.2.0, tidigare Fonders `PullToRefreshContainer`)*, eller skärmramens egen dragning på Fondsök och Fonddetalj, regel 4 — skärmarna rör aldrig Material3:s `PullToRefreshBox` direkt, samma gräns som TP-12 drar mot Vico): Hem och Portfölj forcerar en kursuppdatering (TP-17), Fonddetalj hämtar om fondens kurs och historik, Pågående byte kandidaternas kurvor (ANA-11/ANA-12), Facit och Beslut *(0.86.0, bara när en plan kan ges)* startar bytesplansskanningen (HEM-8) och Fondsök hämtar om katalogen. Varje skärm anropar **samma kodväg** som sin egen skärmöppning, aldrig en egen variant: en manuell uppdatering ska hämta exakt det öppningen hämtar. Indikatorn är prickar som hoppar (UI-19), drivs av skärmens körstatus (NAV-6, `BackgroundWork`) men syns bara medan man drar och under en uppdatering man själv startat *(1.9.5)*, och finns bara när skärmen visar innehåll – vid laddning och läsfel är vägen "Försök igen" (NFR-6) *(1.6.0)*, och aldrig av en lokal flagga — en lokal flagga slutar antingen snurra innan datan landat eller fortsätter efter att jobbet tagit slut. Upprepade dragningar ger aldrig parallella körningar: WorkManager koalescerar (`REPLACE` för kursuppdateringen, `KEEP` för skanningarna) och skärmarnas egna hämtningar återanvänder ett pågående jobb i stället för att avbryta det. Skärmar **utan** hämtad data (Transaktioner, Sålda fonder, Riskprofil, Inställningar, importflödena) har ingen dragning — en gest som inte gör något är värre än ingen gest — och inte heller tomt-tillstånden på Hem, Portfölj och Facit, där det per definition inte finns något att hämta. Fondsöks fel- och tomlägen är däremot svepbara (egen skrollbar yta), eftersom ett nätverksfel är just det läge man mest vill dra sig ur. **Gesten är enda vägen** till en forcerad uppdatering sedan SET-2:s knapp ströks; det är ett medvetet val och en känd avvikelse från UI-8:s princip att en gest aldrig får vara enda vägen — den som inte kan svepa är hänvisad till bakgrundsjobben. |
| UI-12 | Utseendet följer **Material 3 Expressive**: uttrycksfulla rörelser, kort med 22 dp hörn *(1.4.0, förut 18)* och bibliotekets former för fält, menyer, dialoger, ark och märken – samma som ReseApoteket och Dagboken. Ett val bland några *(ändrat i 1.8.0, förut en knappgrupp som skrollade i sidled)* är bibliotekets **segmentval** (`AppSegmentedChoice`: tema, kontotyp, bevakningstid, Händelsers filter, Köp/Sälj), och riskenkätens svar och diagrammets sex perioder är **chips som bryts på flera rader** (`ChoiceChips`; sex segment fick inte plats utan att det valda klipptes, UI-5); skärmläsaren läser varje alternativ som ett radioval. Ett val som är låst (typen i ett förifyllt formulär från Följ) visas som ett låst fält. Pågående arbete visas med ~~den **formskiftande laddningsindikatorn**~~ Kodhäst-prickarna, samma som ReseApoteket och Dagboken *(1.9.4)*; dra-för-att-uppdatera behåller bibliotekets indikator medan dragningen pågår. Exponeringsstaplarna är bibliotekets `ShareBar` *(ändrat i 1.11.5, förut "10 dp med runda ändar" från Fonders egen stapel)*. Kursdiagrammet tonar ytan under en ensam kurva; köpmarkörerna är i koppar. Ett tomt tillstånd kan ha en ikon i en rundad ruta ovanför rubriken; sedan 1.1.0 visar rutan Kodhästs häst (UI-17). |
| UI-13 | **Samma knappar, kort, fält och dialoger överallt** (M3 Expressive steg 2b, regel 4): skärmarna ritar inga egna Material 3-komponenter utan använder de delade – sedan 0.77.0 knappar, kort, listrader, märken, avsnittsrubriker och avdelare ur biblioteket android-ui, i Fonders stil från temat. **Knappar** (`AppButton`) finns i fem tyngder – fylld för skärmens eller kortets huvudåtgärd, tonad, konturerad, text för sekundära åtgärder som Stäng och Avbryt, och fylld i felfärgen för det som inte går att ångra – ~~och byter form när de trycks ned (helt rundade i vila, fyrkantigare nedtryckta)~~ och är sedan 1.2.0 bibliotekets standard, samma som ReseApoteket och Dagboken: 56 dp höga (kompakta 40 dp i rubrikraden), helt rundade utan formbyte, och den tonade knappen i Material 3:s tonade färger *(ändrat i 1.2.0)*; ikonknappar (`AppIconButton`, 48 dp) har alltid en beskrivning för skärmläsaren. **Kort** (`AppCard`) är ytan med ~~svag kontur (1 dp)~~ djupets hårfina kant och mjuka skugga (UI-18) *(1.3.0)*, bibliotekets standardluft *(1.4.0, förut 16 dp)* och 22 dp hörn *(1.4.0, förut 18)*; ~~kort inne i kort (Hems avgifts- och analysrader) är tonade utan kontur~~ Översiktens avgifts- och analysrader är listrader med avdelare *(1.6.0)*; och farozonen i Inställningar har felbehållarens färg. **Textfält** (`AppTextField`) har kortets yta, en ljus kontur och bibliotekets fälthörn (14 dp), alltid en etikett, och kan ha enhet efter värdet ("%") och hjälptext eller ett fel i felfärgen under fältet; fält för tal öppnar siffertangentbordet och ISIN-fältets tangentbord står på versaler. **Datumfält** (`DateField`) visar datumet på svenska ("tis 20 okt 2026") och öppnar Material 3-datumväljaren med OK och Avbryt; en öppen väljare står kvar efter en rotation (UI-9). **Strömbrytarrader** (`SwitchRow`) är klickbara på hela raden och läses som en strömbrytare (UI-3); ett låst reglage visar läget men går inte att slå om. **Dialoger** (`ConfirmDialog`) har kortets yta, bibliotekets hörn och brödtexten i dämpad 16 sp; bekräftelsen är en fylld knapp – i felfärgen när åtgärden raderar (Ta bort transaktionen, Töm databasen) – och Avbryt en textknapp; att återställa en säkerhetskopia bekräftas med en fylld knapp i primärfärgen. Ett meddelande som bara ska läsas (Import klar) har en enda knapp, Stäng; ett tryck utanför stänger också. Importens väntan är en delad väntedialog (`LoadingDialog`) med ~~den formskiftande laddningsindikatorn~~ prickarna *(1.9.4)*. **Kryssrader** (android-ui:s `CheckRow` *(1.2.0)*, även importens rader och "Genomförd" via `FollowedToggleRow`) är klickbara på hela raden och läses som en kryssruta (UI-3); krysset fjädrar i form när det slås på, och eftersom kryss här betyder "ta med" eller "gjort" stryks titeln inte över och raden tonas inte. Köp/Sälj i transaktionsformuläret och Excel-importen är ett segmentval (`AppSegmentedChoice`, *ändrat i 1.8.0*, UI-12). Fondsökens träffrader, Händelsers rader och Besluts rader (profilraden, bytesraderna, de avslutade och Facit-raden) är delade **listrader** (`ItemRow`) – minst 56 dp, rubriken i 16 sp halvfet, undertexten dämpad, en rad som leder vidare har en pil ~~– och katalogens laddning en vågig förloppsstapel (`ProgressBar`)~~ *(borttaget i 1.9.0 – ramens laddning, UI-19)*. **Tillståndsmärken** (`InfoPill`: Besluts chip, risknivån, vinstläget) är text på tonad behållare, ~~med 8 dp hörn~~ helt rundad som i ReseApoteket och Dagboken *(1.9.4)*. **Avsnittsrubriker** (`SectionHeader`) över en grupp kort – Besluts Byten, Avslutade och Hur gick det?, Inställningars Tema – är 20 sp, läses som rubrik och kan ha ett antal i en pill; ett korts egen rubrik står i kortet (~~`CardTitleRow`~~; sedan 1.6.0 på Översikt, Innehav och Beslut och sedan 1.9.0 överallt bibliotekets **sektionskort** `SectionCard` med prickarna före rubriken). Sedan 1.6.0 är även **banderoller** (`NoticeBanner`: Översiktens beslut och säkerhetskopia), **värderader** (`ValueRow`: totalkortets och utvecklingskortets rader) och **andelsstaplar** (`ShareBar`: riskkortets nivåer mot målet, exponeringskartan) bibliotekets, i stället för Fonders `ReminderRow`, `CountBadge` och `ExposureBar` (#266 F3). Delar av ett kort skiljs med en delad **avdelare** (`AppDivider`) *(ändrat i 0.77.0)*. Toppraden, plusknappen och navigeringsraden har sina delade komponenter sedan UI-14. |
| UI-14 | **Navigeringens delar är delade komponenter** (M3 Expressive steg 3a, regel 4): flikraden är android-ui:s flytande verktygsrad (`AppFloatingToolbar`, samma som ReseApoteket och Dagboken *(1.2.0)*) – ~~ytan med svag kontur, den valda fliken en pill i primärbehållaren~~ den valda fliken **fylld i primärfärgen** med ikon och namn, de ovalda bara ikonen, och ett valfritt kopparmärke med antal. Varje flik är minst 48 dp och läses av skärmläsaren som en flik med namn, valt-läge och märkets antal. ~~Plusknappen är en `AppFabMenu` (M3 Expressives FAB-meny): fylld i primärfärgen, fyrkantigt rundad med "+" stängd och rund med "×" öppen, med valen som pills i primärbehållaren; den läses "Lägg till"/"Stäng meny" med utfälld/ihopfälld som tillstånd.~~ **Plusknappen** sitter sist i flikraden, fylld i **kopparen**, och fäller ut en meny med valen (NAV-8); den läses "Lägg till" med "Hopfälld"/"Utfälld" som tillstånd *(ändrat i 1.2.0)*. Djupare skärmar har bibliotekets lilla `AppTopBar` med rubriken (läses som rubrik) på bakgrundens färg och bakåtpilen som en **tonad rund platta** ~~(genomskinlig pil)~~ *(ändrat i 1.2.0)*; flikarna har ~~`AppTabHeading` (stor rubrik i Space Grotesk, läses som rubrik)~~ Kodhäst-sidhuvudet `AppHeader` (NAV-7) *(ändrat i 1.5.0)*. **Kodhäst-standard sedan 1.5.0:** flikraden har primärbehållarens ljusa ton (`ToolbarStyle.Tonal`), och plusknappen fäller ut valen som en FAB-meny med en ikon per val (`ActionMenuStyle.Fab`), som i ReseApoteket och Dagboken; navigationsramen är android-ui:s `AppNavHost` med bibliotekets skärmbyten (`AppTransitions`: den nya skärmen glider in en fjärdedel och tonas fram, tillbaka baklänges) ~~(Fonders egen toning, 700 ms)~~. Feature-kod får inte använda Material 3:s `NavigationBar`, flytande verktygsrad, `FloatingActionButton` eller `TopAppBar` direkt. |
| UI-15 | **Formulär som redigerar något sparat beter sig likadant** – i dag Riskprofilen (SET-3) och transaktionsformuläret (NAV-4): en liten topprad med bakåtpil, skärmens rubrik och en kompakt **Spara** till höger, som är aktiv först när något **ändrats** och formuläret är giltigt; rubriken står bara i toppraden och formuläret har ingen egen Spara längst ned. **Bakåt** (pilen eller systemets bakåt) med osparade ändringar frågar **"Släng ändringar?"** ("Det du ändrat sparas inte.", med *Fortsätt redigera* och *Släng*); *Släng* stänger utan att spara, *Fortsätt redigera* stannar kvar. Bakåt utan ändringar stänger direkt. Ett **sparfel** visas som en snackbar och formuläret står kvar med det inmatade; lyckad sparning går tillbaka. Går det sparade inte att läsa visas "Kunde inte hämta uppgifterna" med felets text och **Försök igen**, som läser om, i stället för formuläret (NFR-6). Knapparna följer UI-13 ~~(40 dp, formmorf)~~ *(ändrat i 1.2.0)*. |
| UI-16 | **Fondnamn går att kopiera** (#245): ett **långtryck** på ett fondnamn lägger bara namnet i urklipp, med haptisk återkoppling, och TalkBack har åtgärden **Kopiera fondnamn** på samma ställen. Android visar själv bekräftelsen från Android 13; appen förutsätter Android 15+ (beslut i #245) och har ingen egen, så på Android 11–12 (minSdk 30) kopieras namnet med bara haptik. Gäller infokortets faktakort och alternativ (BYT-5), alternativen i bevakningen (ANA-12), fondnamnet i Fonddetaljs topprad (#248, inte "Fond" medan fonden laddas), bytesplanens rader och billigare alternativ i Fonddetalj (namnet ur raden, inte hela rubriken), innehaven i Portföljen, avgiftsraderna och de flaggade fonderna på Översikten och träffarna i Fondsök. Ett långtryck öppnar eller fäller aldrig ut raden. ~~**Undantag:** Transaktioner, där långtryck tar bort raden.~~ *(borttaget i 1.11.0 – långtryck raderar inte längre, TRX-2; Händelsers rader har ingen kopiering)* En delad modifier (`copyableFundName` i `ui/components/`) är enda stället som rör urklipp (regel 4). |
| UI-17 | **Kodhäst-igenkänningen** *(1.1.0, issue #252)*: Fonder ser ut som sig själv men visar avsändaren Kodhäst på fyra ställen, alltid i Fonders egna färger – ingen Kodhäst-färg eller -typsnitt tas in. **Startskärmen** har Kodhästs ordmärke längst ner, ljust med kopparprickar på den blå bottnen (Android 12 och senare; äldre visar bara logotypen). **Tomma tillstånd** med ikonruta (UI-12) visar hästen i rutan i stället för ikonen ~~, både bibliotekets och Fonders egna~~ *(sedan 1.2.0 finns bara bibliotekets)*; felvyer och tomma lägen utan ruta är oförändrade. **Avsnittsrubriker** (`SectionHeader`) utan ikonruta – Inställningars Tema, Fonddetaljs Byten och Besluts rubriker – har två prickar i primärfärgen före titeln. **Appikonen** har två kopparprickar uppe till vänster om kurvan, inom den adaptiva ikonens säkra zon. ~~Laddningen är oförändrad (formskiftande indikator, UI-12): bibliotekets prickladdning står av.~~ Sedan 1.9.4 är laddningen prickarna, som i ReseApoteket och Dagboken (UI-12). Stilen slås på på ett ställe, i temat (`AppBrandStyle`). |
| UI-18 | **Djup och tryckkänsla** *(1.3.0)* (android-ui `AppDepth`, satt en gång i temat): det man kan trycka på och det som är valt – knappar, ikonknappar, valda chips, segment och flikar, kryss, stegare och växlar – har en ljuskant upptill, ett svagt skimmer och en mjuk skugga tonad i nordisk blå, och knappar sjunker in när de trycks (inte med systemets animeringar avstängda); inaktivt är platt. Kort har en hårfin blå kant och mjuk skugga i stället för den grå konturen, fältet i fokus en fokusring, och meddelanden, menyer och dialoger en hårfin kant. I mörkt bär den ljusa kanten djupet. Färgerna är desamma; kontrasten räknas mot grundfärgen och påverkas inte. |
| UI-19 | **En laddningsindikator** *(1.7.0, issue #266)*: bakgrundshämtning visas som Kodhäst-prickarna i sidhuvudet och i underskärmarnas topprad, aldrig som en snurra i ett kort eller en rubrik. Ett värde som är på väg säger "Hämtar …". Också dra-ned-indikatorn (bibliotekets `AppPullToRefresh` med `dotLoading`, sedan 1.9.5) är Kodhäst-prickarna som hoppar i en rund behållare – den syns bara medan man drar och under en uppdatering man själv startat, aldrig för en körning appen startat själv (den visas av sidhuvudets prickar) – liksom sparaknappen i Riskprofil och transaktionsformuläret (`AppButton(loading)`). Inställningar följer det sedan 1.7.0; sedan 1.8.0 är väntedialogen bibliotekets `LoadingDialog` (med Kodhäst-prickarna först sedan 1.9.4, `dotLoading`), och sedan 1.9.0 (#266 F6) har inte heller Facit, Pågående byte, Fonddetalj eller diagrammen någon snurra – jämförelsediagrammet och en kandidat vars kurva hämtas säger "Hämtar …" i text. |

---

## 4. Navigation och skärmar (grund)

| ID | Krav |
|----|------|
| NAV-1 | Toppnivå med fyra flikar i den flytande flikraden (NAV-7): **Översikt** (tidigare Hem), **Innehav** (tidigare Portfölj), **Beslut** (NAV-9; ~~tills vidare Facit, SET-5~~ *(borttaget i 0.61.0)*) och **Händelser** (tidigare Transaktioner). Översikt är startskärmen (issue #14). ~~Navigeringsrad med Hem, Portfölj, Transaktioner, Sålda och Inställningar~~ *(borttaget i 0.60.0 – Sålda nås från Händelser, NAV-5, och Inställningar från Översikt, NAV-7)* |
| NAV-2 | Från Portfölj kan man öppna **Fonddetalj** — kurshistorik sedan första köpet i diagram (`FundLineChart`, `ui/diagram/`), ~~och tabell (datum + kurs)~~ *(tabellen borttagen, issue #85 — diagrammet visar samma sak, och en backfillad fond gav flera tusen rader)*, med tomt-tillstånd ("Ingen kurshistorik än") om ingen historik finns än. Saknar fonden ISIN visas ett fält för att ange/bekräfta det (förifyllt med ett namnbaserat förslag om ett hittades), se TP-14. Fonddetalj har en liten topprad med bakåtpil och **fondens namn** ("Fond" tills namnet lästs); ~~namnet står överst i innehållet under en topprad med rubriken "Fond"~~ *(ändrat i 0.78.0)*. Medan fonden läses visas en laddningsindikator mitt på ytan i stället för innehållet; läsfel och en fond som inte finns längre följer NFR-6, och dra ned hämtar om kursen (UI-11). Innehållets delar står 12 dp isär. |
| NAV-3 | Från plusmenyn (NAV-8, "Bevaka ny fond") ~~Från Portfölj via en flytande knapp~~ *(borttaget i 0.60.0)* kan man öppna **fondsök** och lägga till en fond i bevakningen, med **fondbolags-filter** (dropdown, förvalt Handelsbanken, "Alla fondbolag" som alternativ). Listan täcker **hela plattformens katalog** (~1500 fonder, inte bara Handelsbankens ~470) och bolagsfiltret hämtas från källan (TP-11/TP-18) — ett bolagsbyte kostar ett nätverksanrop, och en misslyckad hämtning behåller föregående lista i stället för att tömma vyn. En tillagd fond får sitt **ISIN** direkt från källan (TP-18), utan att först behöva bekräfta ett namnbaserat förslag i Fonddetalj (jfr NAV-2/TP-14). Fondsöken står på listramen (NFR-6) med liten topprad och bakåtpil, fondbolag och sökfält fasta under toppraden i alla lägen och träffarna som rader i ett kort med risknivån under namnet (UI-10); samma skärm är jämförelsefondens väljare (HEM-10) och Pågående bytes eget alternativ (ANA-13), med sin egen rubrik (0.75.0). Laddning, inga träffar och en fondlista som inte kom följer NFR-6. |
| NAV-4 | Från plusmenyn (NAV-8, "Ny transaktion") ~~Från Transaktioner via en flytande knapp~~ *(borttaget i 0.60.0)* kan man öppna **transaktionsformuläret** (fond, köp/sälj, datum, antal andelar, kurs/andel) — endast bland redan bevakade fonder. Formuläret beter sig som UI-15: rubriken ("Ny transaktion", "Säljet", "Köpet" *(ändrat: ~~"Registrera säljet"/"Registrera köpet"~~ klipptes av Spara-knappen)*) och Spara står i toppraden, Spara är aktiv först när något ändrats och formuläret är giltigt, och ett fält som ändrats till något ogiltigt säger vad som är fel under fältet. Utan bevakade fonder visas ett tomt läge (TRX-6). Formuläret har **bytesväljaren** (BYT-2, issue #144): "Byte" vid sälj och "Hör till byte" vid köp (delade `SelectField`, med förklaringen som stödtext under fältet; skärmläsaren läser fältets namn och valet men inte stödtexten – `SelectField` läser inte upp `supportingText`, en brist i biblioteket som Fonder inte kringgår), dold när det bara finns "Inget byte"; utan förval står "Välj ett svar" och Spara är släckt med texten "Svara på frågan om bytet innan du sparar." Antal andelar och kurs står bredvid varandra. Från **Följ** (HEM-14, ANA-10) öppnas formuläret "Säljet": förslaget överst, fond och typ låsta, dagens datum, senaste kursen och andelar = förslagets belopp ÷ kurs (fyra decimaler, redigerbart) med en anteckning om förifyllningen, förslaget förvalt i väljaren och knappen "Spara säljet", som är aktiv utan att något ändrats; bakåt utan egna ändringar stänger direkt. Från **"Köpte den här"** (ANA-12) öppnas "Registrera köpet" för kandidaten med bevakningen förvald; en kandidat appen inte bevakar slås upp på ISIN och läggs till när köpet sparas, och går den inte att slå upp sägs det och fondväljaren är reserven. |
| NAV-5 | ~~En egen flik **Sålda** i toppnavigeringen~~ *(borttaget i 0.60.0)* ~~Länken **Sålda fonder** i Händelsers rubrikrad öppnar vyn över sålda fonder (se avsnitt 6, SLD-1) som en skärm med bakåtpil; bakåt leder till Händelser. Sålda och transaktionerna slås ihop till en lista i ett senare steg.~~ *(borttaget i 0.62.0)* Sålda fonder har ingen egen skärm eller länk: säljen och deras realiserade resultat står i Händelsers lista, med filtret **Sälj** för bara säljen (TRX-3, SLD-1). |
| NAV-6 | ~~Navigeringschromet – flikens rubrikrad och djupare skärmars topprad (UI-14) – visar en liten **bakgrundsindikator** (`WorkerStatusIcon`, `ui/components/`, regel 4)~~ *(ändrat i 1.5.0)* Kodhäst-prickarna före flikens rubrik i sidhuvudet (NAV-7) **hoppar** när en kursuppdatering pågår i bakgrunden (TP-5/TP-17, issue #27), och TalkBack säger "Uppdaterar kurser i bakgrunden" — aldrig blockerande, stilla i vila (och när systemets animeringar är avstängda). Djupare skärmars topprad har prickarna före rubriken på samma sätt *(1.6.0, android-ui 3.1.0)*. ~~Sedan #118 svarar varje kort och varje diagram också på *är min data på väg?* med en egen liten väntesnurra på rubrikraden (`CardTitleRow`/`WorkingIndicator`), per kort och bundet till exakt de jobb som skriver kortets data.~~ *(ändrat i 1.6.0, #266 F3)* På **Översikt, Innehav och Beslut** finns **en** laddningsindikator: sidhuvudets prickar, och, medan man själv drar ned, dra-ned-indikatorn (prickar som hoppar, UI-19) för skärmens egen hämtning (kurserna på Översikt och Innehav, bytesplanen på Beslut, UI-11) – inga snurror i korten, raderna eller avsnittsrubrikerna. Ett kort vars värde är på väg visar sitt senaste värde, eller säger **"Hämtar …"** där värdet ska stå: avkastningsdiagrammet "Hämtar jämförelseindex …" medan referensfonden väljs, avgiftskortet "Hämtar avgifterna …" och exponeringskartan "Hämtar fondfakta …" medan metadatan slås upp, och en innehavsrad utan kurs "Hämtar …" medan just den fondens kurs hämtas (annars "Kurs saknas ännu"). ~~Övriga skärmar (Fonddetalj, Pågående byte, Facit, Inställningar) har kvar kortens snurra på rubrikraden tills de flyttas till ramarna (#266).~~ *(ändrat i 1.9.0, #266 F6)* Detsamma gäller sedan 1.9.0 alla skärmar: Fonddetalj, Pågående byte och Facit har ingen snurra i kort eller diagram; Pågående byte säger "Hämtar kurshistorik …" under jämförelsekurvan och "Hämtar …" på en kandidat vars kurva är på väg. Skillnaden mot ANA-4 är hela poängen: "vet inte än" och "vet inte" ser annars likadana ut. |
| NAV-7 | Navigeringen sker med en **flytande flikrad** längs nederkanten (UI-14) i stället för en navigeringsrad. Flikarna har ingen topprad utan ~~en **stor rubrik** överst~~ **Kodhäst-sidhuvudet** (android-ui:s `AppHeader`, som i ReseApoteket och Dagboken; sedan 1.6.0 ritat av bibliotekets detalj- och listram i flikläge, #266 F3): Fonders ikon och namn överst, under dem flikens rubrik stort med två prickar före (NAV-6); när innehållet rullas krymper sidhuvudet till en smal rad med rubriken bredvid ikonen *(ändrat i 1.5.0)*. Versionen (`BuildConfig.VERSION_NAME`) står litet och dämpat efter appnamnet i vila, tonar bort med namnet och utelämnas om den inte ryms; den står också ~~i Inställningar *(1.9.6)*~~ på Om Fonder (SET-9) *(ändrat i 1.10.0)*. ~~På **Översikt** sitter en ikonknapp **Inställningar** längst till höger i sidhuvudet~~ Längst till höger i sidhuvudet på Översikt, Innehav och Beslut står **avataren** *(ändrat i 1.10.0, #280 C)*: ett tryck fäller ut android-ui:s **avatarmeny** (`AccountMenu`, samma som i ReseApoteket och Dagboken) med, i den ordningen, kontot (inloggad: namn och e-post), **Inställningar**, i debug-bygget **Komponentgalleri**, **Om Fonder** och sist **Logga ut** (frågar "Logga ut?") eller, utloggad, **Logga in med Google** med undertexten "För säkerhetskopia på Drive" (TP-6). Efter en lyckad utloggning blir man kvar i appen och en snackbar säger **"Du är utloggad."** (samma text som i Husjakt) *(1.13.1, android-ui #142)*; den visas aldrig vid start när man redan är utloggad. Inloggad visar avataren Google-kontots **profilbild**, och initialerna bara när kontot saknar bild *(1.12.3; tidigare alltid initialerna)*. Inloggad har avataren en grön plupp – samma gröna i alla Kodhäst-appar – när appen har fungerande internet, och en grå ihålig ring utan nät; utloggad ingen plupp *(1.12.2)*. Inställningar är en skärm i stacken med bakåtpil, inte en flik (Översiktens påminnelse om säkerhetskopia, HEM-12, leder dit på samma sätt); Om Fonder likaså (SET-9). Flikraden och plusmenyn (NAV-8) visas bara på flikarna, aldrig på skärmar djupare i stacken. **Bakåt** från en annan flik än Översikt går till Översikt, och varje fliks läge sparas när man byter flik och återställs när man kommer tillbaka. Ett sparat läge från en äldre version ger startläget. **Facit** (SET-5) är en skärm i stacken med bakåtpil och rubrik – inte en flik – och öppnas från Beslut (NAV-9) eller Inställningar; bakåt leder dit man kom ifrån. |
| NAV-8 | En **plusknapp** ~~bredvid flikraden~~ **sist i flikraden** *(ändrat i 1.2.0, UI-14)* (på alla fyra flikar, aldrig på Facit eller andra skärmar djupare i stacken, NAV-7) fäller ut en meny med **Ny transaktion**, **Importera avräkningsnota**, **Importera innehav** och **Bevaka ny fond**, i den ordningen, med var sin ikon (kvitto, uppladdning, innehav, sök) *(ikonerna 1.5.0)* – samma skärmar som transaktionsformuläret (NAV-4), PDF-importen (IMP-6), Excel-importen (IMP-1) och fondsök (NAV-3). Ett val stänger menyn och öppnar skärmen; bakåt eller ett tryck utanför menyn ~~eller ett nytt tryck på knappen (nu ×)~~ stänger den. En öppen meny stängs vid en rotation *(1.2.0; tidigare stod den kvar)*. Ersätter de tidigare flytande knapparna på Portfölj och Transaktioner. |
| NAV-9 | Fliken **Beslut** samlar det som väntar på användaren. ~~Överst en rad **"Mot riskprofil N"** med "mål · kontotyp" under *(två rader sedan 0.77.0)* (målfördelningens värdeviktade nivå, enkätens mål och kontotypen – det som saknas utelämnas, "Ingen riskprofil satt" utan profil) med åtgärden **Ändra**, som öppnar Riskprofil (SET-3).~~ *(ändrat i 0.86.0, #240)* Överst **riskkortet** – samma delade `RiskCard` som Översiktens (HEM-7), utan snittraderna, med "Ditt mål är <mål>." före skalförklaringen och länken **Ändra mål** (öppnar Riskprofil, SET-3) sist i kortet. Kortets portföljdel räknas ur innehaven, kurscachen och den **cachade** metadatan (`CachedRiskBaseSource`) — samma underlag som Översikten, utan nätverk. Utan profil visas i stället kortet **"Sätt ett mål"** med samma länk. Finns en profil men inget kortunderlag (det läses ännu, eller målet saknar fördelning) visas en rad med målet och **Ändra mål**; ett läsfel i kortets underlag ger bara inget kort, aldrig ett läsfel för listan. När en plan inte kan ges (ingen profil eller kontotypen inte ISK/KF) står under kortet "Byten föreslås när du satt ett mål och kontotypen ISK/KF." Därunder listan **Byten** (BYT-4) med avsnittsrubriken ~~"Byten"~~ **"Så kommer du närmare målet"** *(0.86.0)* ~~och antalet "N väntar på dig" i en pill (UI-13)~~ – antalet "N väntar på dig" står sedan 1.6.0 under flikens rubrik i sidhuvudet (#266 F3): ett kort per byte med ett tillståndschip, ~~ursprunget ("Bytesplan · byte N", "Billigare alternativ" eller "Eget sälj"),~~ *(borttaget i 0.86.0 – chipet säger steget eller sorten)* rubrik, underlag och radens beslut – sålda byten först, sedan bytesplanens förslag (HEM-8) i planens ordning, sedan de billigare alternativen (ANA-9). ~~Avsnitten Pågående byte, Förslag och Billigare alternativ med var sitt kort per byte~~ *(ändrat i 0.69.0 – ett byte visas på en rad, BYT-4)*. Under listan, när planen har ett förslag på listan, planens förbehåll (HEM-8) och ~~"Appen genomför aldrig ett byte åt dig.", sedan knappen **Räkna om bytesplanen** när en plan kan ges~~ "Appen byter aldrig åt dig – du gör bytet hos din bank."; omräkningen görs med **dra ned** (UI-11) när en plan kan ges (satt profil + ISK/KF), annars finns ingen dragning *(ändrat i 0.86.0)*. Därefter, bara när något finns, den hopfällda sektionen ~~"Avslutade och avstådda (N)"~~ **"Avslutade och överhoppade (N)"** *(0.86.0)* (BYT-4, HEM-14). Sist ~~**Hur gick det?**~~ **Så har råden gått** *(0.86.0)*: en rad "Facit · N följda förslag" som öppnar Facit (SET-5, NAV-7) – antalet genomförda förslag i hela historiken – med de genomförda förslagens **meravkastning i kronor** till höger ("+4 210,00 kr"), med tecken och tabulära siffror, färgad som vinst eller förlust (UI-1). Beloppet är det totala resultatet av följda råd mot att ha behållit innehavet, inte skillnaden mot de oföljda: summan av Facits två kronbelopp för "Genomförda" (bytesplanen och avgiftsbytena, SET-5). Kronorna går att lägga ihop eftersom de redan är vägda med beloppet och mäts mot samma nollpunkt; procentsnitten slås aldrig ihop. Kronorna mäts som i Facit, med båda fonderna på samma dag *(0.81.0)*. Saknas ett mätbart utfall – inget följt förslag, ingen kurs samma dag för båda fonderna eller inget känt belopp – visas bara "Facit · N följda förslag", aldrig "0 kr" (ANA-4-principen). Är listan Byten tom visas ett tomt tillstånd ("Inga byten att besluta om"), och riskkortet, dragningen, den hopfällda sektionen och Facit-raden finns kvar. Fliken bär ett **kopparmärke** (UI-14) med antalet som väntar – Föreslaget + Avgift + Sålt enligt BYT-4, ett byte räknas en gång – samma antal som Översiktens banderoll "N beslut väntar" (HEM-13); 0 ger inget märke. Fliken läser bara cachen och gör inga nätverksanrop när den öppnas. Fliken står på bibliotekets detaljram i flikläge *(1.6.0)*; dra ned och laddningen följer NAV-6, laddning och läsfel NFR-6. |
| NAV-10 | **Ny version:** releasebygget frågar GitHub efter senaste release när appen startar och när den kommer tillbaka i förgrunden (högst en gång i timmen; debug-bygget frågar aldrig). Finns en nyare står en liten prick i accentfärgen efter versionen i sidhuvudet, och ett tryck på appnamnet öppnar Om; kontomenyns Om-rad får undertexten "Ny version X finns" och Om raden med **Hämta**, som öppnar APK:n i webbläsaren. Dessutom visar navigationsramen en snackbar "Ny version X finns" med åtgärden **Hämta** (öppnar nedladdningen), en gång per version. Utan nät eller vid fel syns ingenting. *(1.12.0, android-ui #125; snackbaren 1.13.0, android-ui #142)* |
| POR-1 | Portföljen visar innehav per fond och **totalt nettoinvesterat belopp** — nettoinvesterat är det kvarvarande (ej sålda) anskaffningsvärdet enligt genomsnittsmetoden (TP-15; ~~FIFO~~ *(ändrat i 0.79.1, issue #192)*), inte kassaflödet. En fond vars nettoandelar är noll (**helt avsåld**) är inte längre ett innehav och visas inte — dess realiserade resultat finns i stället på säljraderna i Händelser (SLD-1; ~~"Sålda fonder"~~ *(ändrat i 0.62.0)*). |
| POR-2 | Tom portfölj visar ett tomt-tillstånd som uppmanar att lägga till en transaktion, med knappar (POR-10). Laddning och läsfel följer NFR-6. |
| POR-3 | Har en fond känd kurs visas **nuvarande värde och vinst/förlust** (kr + %, semantisk färg) per innehav och totalt, i stället för nettoinvesterat. Saknas kurs visas nettoinvesterat + texten "Kurs saknas ännu" — aldrig ett felaktigt eller krashande värde (issue #6). Totalkortet är detsamma som Hems (HEM-1, delad `TotalCard`): huvudtalet är **totalresultatet** över alla transaktioner, orealiserat på kvarvarande andelar står som underordnad rad *(ändrat i 0.79.0, issue #191)*. |
| POR-4 | Läggs en fond utan cachad kurs till bevakningen hämtas dess kurs automatiskt en gång (utöver den dagliga bakgrundsuppdateringen, TP-5). |
| POR-5 | Portföljens innehavsrader visar även **dag-, vecka- och månadsförändring** per fond (kr + %), utöver nuvarande värde/vinst (POR-3) – sedan 1.6.0 på en rad under värdet, "Dag +0,4 % 137,00 kr · Vecka … · Månad …", varje tal i sin vinst- eller förlustfärg; saknas en period står den som "–", saknas alla tre "Otillräcklig data" (#266 F3). Procenten är fondens kursutveckling (NAV mot NAV); kronorna är **värdeförändringen på de andelar som faktiskt ägts under perioden, dag för dag** (`PositionValueChangeCalc`, `:core`; skill `fondmatematik`, golden `periods`) — andelar köpta under perioden räknas från köpdagen och sålda till säljdagen, så kr och % kan ha olika tecken ~~kronorna var kursrörelsen × dagens antal andelar~~ *(ändrat i 0.79.3, issue #193 — andelar köpta mitt i perioden fick "avkastning" från dagar innan de köptes)*. Måttet är förankrat i fondens **senaste kända NAV-dag** (referensdagen), inte väggklockans "idag": "En dag" är referensdagens NAV mot dagen före, "senaste veckan/månaden" mot 7/30 dagar före referensdagen. Det gör raderna beräkningsbara även innan dagens NAV publicerats eller för fonder vars NAV släpar (utländska fonder rapporterar med fördröjning) — då visas den senaste faktiska rörelsen, och hur färsk referensdagen är framgår av "Värde per \<datum\>" (POR-7). Räcker inte kurshistoriken [Period.days] dagar bak från referensdagen (t.ex. nytillagd fond, eller bara en enda känd kurs) markeras just den perioden som otillräcklig data i stället för ett gissat `0` (issue #14/#18). ~~Är fondens senast kända kurs äldre än periodens start visas i stället "Kurs ej uppdaterad".~~ *(borttaget — periodmåttet ankras nu i senaste NAV, inte "idag", så en eftersläpande kurs ger den senaste faktiska rörelsen i stället för en tom rad; färskheten visas via POR-7)* |
| POR-6 | Varje innehavsrad visar **datum för första köp** och det kvarvarande anskaffningsvärdet ("Inköpsvärde", TP-15) för fonden, utöver nuvarande värde/vinst (issue #18). Datumet avser **positionens första köp** — det första köpet efter att innehavet senast var noll — samma position som anskaffningsvärdet beskriver: en fond som sålts av helt och köpts igen räknas från det nya köpet, och ett delsälj flyttar inte datumet ~~den **äldsta kvarvarande** köp-lotten~~ *(ändrat i 0.79.1, issue #192 — genomsnittsmetoden har inga lotter)*. Samma information visas överst i Fonddetalj för fonder som är kvarvarande innehav. |
| POR-7 | Totalkortet och varje innehavsrad i Portfölj och Hem visar **"Värde per \<datum\>"** — NAV-datumet värdet är räknat på (`ValueAsOfRow`, `ui/components/`, regel 4), diskret under värdet. Totalens datum är det **äldsta** bland de ingående innehavens NAV (samma "svagaste länk"-princip som "delvis osäker", HEM-2) — gör en normal endagsförskjutning mot en extern källa (t.ex. banken) begriplig i stället för att se ut som ett fel (issue #27). Visas inget om värdet är okänt. |
| POR-8 | Varje innehavsrad i Portfölj – sedan 1.6.0 en rad i bibliotekets listgrupp **Fonder** (`ItemRow`) med fondnamnet, risknivån (UI-10) och en pil till Fonddetalj, och flikens sidhuvud säger "N fonder" (#266 F3) – visar den befintliga säljsignal-statusen (`StatusDot`, ANA-3) och en ev. triggad vinstsignal (ANA-8) direkt på kortet, utan att behöva öppna Fonddetalj (issue #26). Visas inget om analysen saknar tillräcklig data (ANA-4). |
| POR-9 | Portfölj visar en **exponeringskarta**: andel av portföljens värde per **fondtyp**, **region**, **risknivå** och **index vs. aktivt förvaltat**, viktat på innehavens aktuella värde. Fondtypen läses ur källans `TYPE`-tagg (exakt en per fond, verifierat 999/999) — **inte** ur `FundMetadata.fundType`, som är en engelsk kod vars gruppering dessutom skiljer sig från taggens. Region slår ihop `COMMON_REGION` och `OTHER_REGION` (verifierat aldrig samtidiga, och aldrig fler än en per fond); index/aktiv läses ur `FundMetadata.indexFund` (alltid satt). Risknivå läses ur `FundMetadata.risk` (TP-21) och är, till skillnad från övriga dimensioner, sorterad **stigande på nivå** i stället för fallande på värde — en ordnad skala ska visas i sin egen ordning (issue #71). Etiketterna är källans egna svenska titlar, oöversatta, så en ny kategori källan inför inte tappas bort. Procenten räknas på hela det medräknade värdet inklusive okänt, så varje dimension summerar till 100 %. Innehav utan ISIN, metadataträff eller känd kurs exkluderas helt och räknas separat (samma princip som HEM-5); ett känt innehav utan regiontagg eller känd risknivå (vanligt för ränte-, bland- och alternativa fonder) hamnar i en egen "okänd"-hink, aldrig gissad eller dold. `MISC`/`INTEREST` ingår inte — flera fonder bär mer än en tagg där, vilket skulle dubbelräkna värde; `INDUSTRY`/`ALIGNMENT` ingår inte heller på grund av låg täckning. Att öppna Portfölj utlöser aldrig en köpbarhets- eller alternativskanning (samma avgränsning som HEM-5) — bara cache-först-uppslag via `metadataFor`. Ingen köp- eller rebalanseringsrekommendation — ren inventering (issue #66, risknivådimensionen issue #71). Varje andel är en rad med etikett, procent och stapel (android-ui:s `ShareBar`, läses som "Aktiefond, 80,0 %"); okänt har en dämpad stapel *(1.6.0, förut Fonders `ExposureBar`)*. |
| POR-10 | Innehav utan innehav visar i det tomma läget knapparna **Ny transaktion** (transaktionsformuläret, NAV-4) och **Importera avräkningsnota** (importen av avräkningsnotor, IMP-1) – samma knappar som Händelsers tomma läge (TRX-7) (0.75.0). |
| POR-11 | En **börshandlad fond (ETF)** kan läggas till och följas som en fond. Fondsök frågar Avanza (TP-22) när hela katalogen saknar träff – bedömt över alla fondbolag, inte bara det valda – och sökordet är minst tre tecken – ett ISIN, en kortkod eller en del av ett namn – en halv sekund efter sista tangenttrycket. Träffarna står i ett eget kort "Börshandlade fonder hos Avanza" under katalogens (som då säger "Inga träffar på ”…”"): namn, risknivå (UI-10), märkningen ETF och "kortkod · marknadsplats · handlas i kronor", med samma Lägg till/bock som katalogens rader; en ETF som bara handlas i annan valuta visas dämpad utan knapp och med varför ("Handlas bara i euro på Xetra …"). Utan ETF-träffar, och i väljarlägena (HEM-10, ANA-13, som inte söker hos Avanza alls), ser Fondsök ut som förut. Träffar för ett sökord som hunnit ändras visas aldrig, och en träff vars uppslag felar hoppas över utan att fälla de andra. Fonddetalj märker fonden ETF, säger "Kurs" i stället för "NAV", visar inte billigare alternativ (ANA-9) och säger att kursen är dagens slutkurs på börsen. **En ETF:s avgift anges för hand** när källan saknar den: Fonddetalj visar för en ETF "Avgift okänd" med Ange avgift, eller "Avgift 0,20 %" med "Angiven av dig · ca 39 kr per år" (avgift × aktuellt värde; utan värde inga kronor) och Ändra. Dialogen tar ett tal 0–100 med komma eller punkt; tomt fält rensar avgiften och ett orimligt värde ger fälttexten utan att sparas. Källans avgift går alltid före – för en fond med känd avgift visas ingen avgiftsrad, och en fond som inte är en ETF får aldrig raden, inte heller när avgiften saknas. Den angivna avgiften räknas in i HEM-5 och ingår i säkerhetskopian (NFR-1). |
| TRX-1 | Händelser (tidigare Transaktioner) visar alla transaktioner i **en lista i ett kort**, senaste först: ~~per rad datum, fondnamn, köp/sälj och beloppet med tecken~~ *(ändrat i 1.12.4)* med en dämpad **etikett per månad** ("November 2026") före månadens rader; per rad fondnamnet med hela radens bredd (högst två rader, sedan kapat), under det dag och kort månad, köp/sälj ("28 nov · Sälj · vinst +1 905,30 kr"), och till höger beloppet med tecken (sälj in "+", grönt; köp ut "−") — ett sälj med sitt realiserade resultat i undertexten (SLD-1). Ingen datumkolumn: den klämde fondnamnet till några tecken. Sista raden går fri från flikraden när listan rullats till slutet (listramens luft i botten). Tryck på en rad fäller ut antal andelar och kurs/andel (och avgift för ett köp med avgift; säljens detaljer i SLD-4). ~~Transaktionslistan visar fondnamn, köp/sälj, datum, antal andelar och kurs/andel per rad.~~ *(ändrat i 0.62.0 – andelar och kurs i den utfällda delen)* ~~Ingen transaktion i alls → tomt tillstånd utan filter.~~ *(ändrat i 0.75.0)* Händelser står på listramen (NFR-6) med en **stor rubrik som fälls ihop** när listan rullas, filterraden (TRX-3) fast under rubriken i alla lägen och resultatkortet (TRX-4) överst i listan; flikraden och plusmenyn (NAV-8) står kvar. Ingen transaktion alls → tomt tillstånd med knappar (TRX-7). Laddning och läsfel följer NFR-6. |
| TRX-2 | ~~Långtryck på en transaktionsrad visar en bekräftelsedialog innan den tas bort permanent.~~ *(ändrat i 1.11.0, #280 D)* En transaktion raderas med **Radera** sist i radens utfällda del (efter "Bevaka alternativ", SLD-5) eller med **svep åt vänster** på raden; båda frågar i samma dialog, "Radera transaktion?", innan den raderas permanent, och svepet fjädrar tillbaka (android-ui:s `Foldout(delete)`, samma sätt i alla appar, android-ui #118). Långtryck raderar aldrig. Hör transaktionen till ett pågående byte (ANA-12) nollas bytets koppling till den (BYT-1); bevakningen ligger kvar, som en bevakning utan känd transaktion. Bytesplanen (HEM-8) räknas om efter borttagningen (BYT-3). |
| TRX-3 | Överst i Händelser en filterrad **Alla · Köp · Sälj** (android-ui:s `AppSegmentedChoice`, läses som radioval, UI-12); Alla är förvalt. Ett filter utan rader visar ett tomt tillstånd för just det filtret ("Inga sälj ännu" respektive "Inga köp") med filterraden kvar (0.62.0). |
| TRX-4 | Under filterraden ett kort **"Realiserat resultat i år"** (kr + %, semantisk färg) – summan av realiserat resultat för sälj gjorda under innevarande kalenderår, ur `RealizedGainCalculator.totalForYear` (TP-15). I filtret **Sälj** visar kortet också totalen sedan start (SLD-3). Kortet visas när något sälj finns och filtret inte är Köp — i depå/AF även utan sälj när årets schablonintäkt är känd (TRX-8, 0.82.0). Ingår ett osäkert sälj (SLD-2) sägs det i text i kortet (0.62.0). I depå/AF visar kortet också den ungefärliga skatten (TRX-8). |
| TRX-5 | Vid **sälj** i transaktionsformuläret (NAV-4) med en fond vald står innehavet under antalet – "Du äger 37,5214 andelar" med tabulära siffror, alla decimaler – och knappen **Sälj alla andelar**, som fyller i hela innehavet i antalsfältet. Innehavet räknas som i portföljen (kvarvarande andelar enligt TP-15, POR). Utan andelar i fonden står "Du äger 0 andelar" utan knapp. Fler andelar än innehavet ger felet "Du kan inte sälja fler andelar än du äger." under fältet och Spara är släckt; en avvikelse under halva fjärde decimalen (avrundningen i ett förifyllt sälj) räknas som hela innehavet. Vid köp visas varken innehav eller knapp. |
| TRX-6 | Utan bevakade fonder visar transaktionsformuläret i stället för fälten ett tomt läge med rubriken "Inga bevakade fonder", texten "Bevaka en fond först, så kan du registrera köp och sälj i den." och knappen **Bevaka en fond**, som öppnar fondsök (NAV-3); toppraden har bakåt men ingen Spara. Bevakas en fond där visas formuläret när man går tillbaka. En fond från "Köpte den här" som inte gick att slå upp ger samma tomma läge med en text om det. |
| TRX-7 | Utan någon transaktion alls visar Händelser ett tomt tillstånd med knapparna **Ny transaktion** (öppnar transaktionsformuläret, NAV-4) och **Importera avräkningsnota** (öppnar importen av avräkningsnotor, IMP-1); ett filter utan träffar (TRX-3) har inga knappar (0.75.0). |
| TRX-8 | I **depå/AF** (SET-4) visar årskortet (TRX-4) den **ungefärliga skatten** (issue #199): under "Realiserat resultat i år" årets vinster och förluster var för sig ("vinster X kr · förluster −Y kr"); raden **"Varav skatt"** med "ca −Z kr" och undertexten "30 % på vinst efter kvittning" — vinster och förluster under året kvittas, 30 % på nettovinsten, ingen skatt vid nettoförlust (visas när något sälj gjorts i år); raden **"Schablonintäkt fonder"** med "ca −Z kr" och undertexten "0,4 % av V kr den 1 januari, skatt 30 %", där V är innehavet före årsskiftet värderat som bankernas kontrolluppgift till varje fonds senaste kurs på eller före 31 december (föregående bankdag, högst 5 dagar gammal) — saknas den kursen eller fanns inget innehav vid årets början visas raden inte; och en förklaring att skatten är ungefärlig och att deklarationen avgör. Kortet visas i depå/AF även utan sälj när schablonintäkten är känd (då utan resultatraden). Beloppen är dämpade, i hela kronor och med "ca" — aldrig vinst-/förlustfärg. Beräkningen i `TaxCalc` (`:core`), golden ur `tools/fondmatte/fondmatte.py depa` (skill `fondmatematik`). I ISK/KF ser kortet ut som förut. |
| TRX-9 | Ett köp med **uppskattat datum** (IMP-2, `Transaction.dateEstimated`, issue #222) märks i Händelsers hopfällda rad med tillägget "· uppskattat datum" i undertexten (efter ev. "· osäkert", SLD-2) — i text, inte bara färg. Den utfällda raden (SLD-4) förklarar att importen uppskattade datumet ur fondens kurshistorik och att det styr avkastningen, köpmarkörerna, "sedan köp" och facit, och har fältet **Rätta datum** (android-ui:s `DateField`, samma datumväljare som transaktionsformuläret) med transaktionens datum. Ett valt datum sparas direkt via `TransactionRepository.correctDate`, markeringen försvinner och listan uppdateras; ett datum framåt i tiden tillåts, som i formuläret (NAV-4). Transaktioner med känt datum har varken tillägg, förklaring eller fält. |
| IMP-1 | Från Inställningar eller plusmenyn (NAV-8) kan man öppna **Importera innehav**: väljer en `.xlsx`-fil (Handelsbankens "Innehav Fonder"-export), granskar/korrigerar föreslagen fondmatchning och uppskattat inköpsdatum per rad, väljer bort enskilda rader, och importerar de bekräftade raderna som transaktioner (ÖV-8). |
| IMP-2 | Uppskattat inköpsdatum: bland dagar inom 7 % från snittkursen väljs den senaste, och datumet är säkert bara när alla sådana dagar ligger inom 30 dagar (annars markeras det osäkert, ~~säkert vid ≤ 7 % avvikelse från närmaste kurs~~). Rader med osäker fondmatchning eller osäkert uppskattat inköpsdatum markeras tydligt (text, inte enbart färg) — användaren väljer fond/datum manuellt (samma delade komponenter som transaktionsformuläret, regel 4). Ett köp vars datum **inte valts av användaren** — uppskattat ur kurshistoriken (säkert eller osäkert), importens reservdatum (sökfönstrets början) eller dagens datum för ett tillagt inköpstillfälle — sparas med markeringen *uppskattat datum* (`Transaction.dateEstimated`, issue #222); ett datum användaren väljer i importen sparas utan. Markeringen visas och rättas på Händelser (TRX-9) och rensas när användaren rättar datumet (`TransactionRepository.correctDate`, som sätter dagen och tar bort markeringen i en och samma uppdatering). Avräkningsnotor (IMP-6) har riktiga datum och markeras aldrig. Befintliga transaktioner från före markeringen (Room-migrering 20→21) räknas som kända datum — de går inte att skilja från riktiga i efterhand. |
| IMP-3 | En importrad kan delas upp i **flera inköpstillfällen** (eget datum + antal andelar per tillfälle) eftersom en exportrad ofta är ett aggregerat innehav byggt av flera köp — varje tillfälle blir en egen transaktion vid import. Summan av tillfällenas andelar måste matcha radens totala antal (tydlig felmarkering annars) innan raden går att importera. |
| IMP-4 | Under fondmatchning och kursuppdatering (kan ta en stund) visas en overlay-modal ("Importerar…") som inte kan avfärdas förrän steget är klart — ingen tom eller ointeraktiv vy under tiden. Kursuppdatering hämtas bara för en fond vars cachade kurs faktiskt är inaktuell (samma princip som POR-4/POR-5, issue #19) — en redan bevakad fond med färsk kurs gör importet snabbare i stället för att hämta om hela historiken i onödan. |
| IMP-5 | Varje inköpstillfälle i en importrad kan sättas till **Köp** eller **Sälj** (samma val som transaktionsformuläret) i stället för att alltid antas vara ett köp. |
| IMP-6 | Från Inställningar eller plusmenyn (NAV-8) kan man öppna **Importera avräkningsnotor**: väljer en eller flera PDF-filer samtidigt (SAF-filväljare med flerval), varje fil tolkas till en eller flera exakta transaktioner (datum, kurs, antal andelar — inget uppskattat), granskar/korrigerar föreslagen fondmatchning per transaktion, och importerar de bekräftade transaktionerna (ÖV-10). Raderna visas och skrivs **sälj före köp**, och varje rad har bytesväljaren (BYT-2, samma fält och texter som formuläret, NAV-4); ett köp kan avsluta den bevakning en säljrad ovan i samma import startar ("Bytet från X (startas av säljraden ovan)"), förvalt när köpet är förslagets köpfond. Importknappen är släckt så länge en rad som importeras har en obesvarad bytesfråga; en bortvald säljrad tar med sig köpets koppling till den, och pekar ett köp på en säljrad som inte går att importera (fält som inte kan tolkas) är importen släckt och raden säger det, så köpet aldrig tyst sparas som "Inget byte". |
| IMP-7 | Filer som inte kan tolkas alls (t.ex. inte en avräkningsnota) räknas upp tydligt i stället för att tystas ner eller krascha importet — övriga filers transaktioner importeras ändå. |
| IMP-8 | Osäker fondmatchning markeras tydligt (samma princip som IMP-2) — användaren väljer fond manuellt bland Handelsbankens katalog. Datum/kurs/antal andelar är redan exakta från notan, men kan ändå korrigeras manuellt om tolkningen skulle träffa fel. Matchade transaktioner triggar nu även en kursuppdatering för fonden (samma "bara om inaktuell"-princip som IMP-4) — misslyckas den markeras raden ("Kurs kunde inte hämtas") i stället för att tystas ner (issue #19). |
| IMP-9 | När import är klar visas en stängbar modal (titel + antal importerade poster + en tydlig **Stäng**-knapp) i stället för en fullskärms tom-tillståndsvy — stängning återgår till Inställningar. Gäller båda importflödena (issue #19). |
| SET-1 | Från Inställningar kan man **tömma hela databasen** (alla fonder, transaktioner, inspelade bytesförslag och cachade kurser) i en tydligt markerad "farozon", bakom en bekräftelsedialog. Själva tömningen är irreversibel, men sedan SET-6 finns en väg tillbaka: farozonens text uppmanar uttryckligen att **exportera en säkerhetskopia först**, och en sådan fil återställer allt utom cachen. |
| SET-2 | Inställningar visar ett **kursuppdateringskort** med "Senast uppdaterad: \<tidsstämpel\>" (eller "Aldrig uppdaterad"). ~~och en **"Uppdatera nu"-knapp** som forcerar en kursuppdatering oavsett staleness-gate (TP-17, issue #27) — bypassar launch-gate/backstopens "bara om inaktuellt"-princip, för den som inte vill vänta.~~ *(knappen borttagen, issue #119 — den forcerade uppdateringen finns kvar men startas med **dra ned** på Hem och Portfölj, UI-11: uppdatering hör hemma där datan visas, inte tre skärmar bort under en inställningsrubrik)*. Kortet svarar alltså numera bara på "hur färsk är datan", vilket är en annan fråga än "uppdatera den". |
| SET-3 | Inställningar har en **Riskprofil** (egen undersida) — tre frågor (tidshorisont, reaktion vid en 30 %-nedgång, primärt mål) som **föreslår** en **målfördelning** över risknivåer på källans egen riskskala (`FundMetadata.risk`, TP-21), t.ex. 25 % nivå 3, 50 % nivå 4, 25 % nivå 5 — en enda nivå är specialfallet `{N: 100 %}` (issue #71, uppgraderat från #68:s enda skalära målnivå, som inte kunde skilja en 25/50/25-blandning från en enda fond på nivå 4). Enkäten mappar svaren till en av fem namngivna fördelningar (Bevarande / Försiktig / Balanserad / Tillväxt / Offensiv), grundade i uppmätt volatilitet, värsta nedgång, återhämtningstid och sammansättning per risknivå (6 års NAV-historik). **Tidshorisonten är en hård spärr**, inte en av flera poäng, som ingen risktolerans kan häva: under 3 år ger alltid Bevarande, motiverat av att uppmätt återhämtningstid efter värsta nedgången var 2,0–2,6 år på samtliga nivåer. Profilerna ökar risk genom **bredare aktieexponering (nivå 4), inte genom mer tematisk koncentration (nivå 5)** — nivå 5 domineras av enskilda teman och länder (ny teknik, Kina, fastigheter: 71 av 216 undersökta fonder branschtaggade mot 15 av 220 på nivå 4), och koncentrationsrisk är enligt teorin inte kompenserad på samma sätt som marknadsrisk. Skalans giltiga nivåer är unionen av senast kända filtervokabulär (`FundFilterVocabulary["risk"]`, som bara fylls av Fondsök/ANA-9:s frågeflöden) och redan cachade fonders egen `risk` (fylld av HEM-5/POR-9:s `metadataFor`-anrop, mer pålitligt populerad för en användare med innehav) — aldrig hårdkodad, samma princip som TP-21:s övriga filtervärden. Förslaget är just ett förslag: **användaren äger målfördelningen** och kan justera enskilda nivåers andelar direkt utan att svara på enkäten — det egna valet vinner alltid över förslaget. **Summan måste bli exakt 100 % för att kunna sparas** — går den inte ihop sparas ingenting, ingen tyst normalisering. Skärmen är ett formulär enligt UI-15: Spara i toppraden, aktiv först när svaren eller fördelningen ändrats och summan är 100 %; "Släng ändringar?" vid bakåt med osparade ändringar. Fördelningarna är **utgångspunkter, inte optima**, vilket UI-texten säger — ett verkligt optimum kräver ålder, övriga tillgångar och inkomststabilitet, uppgifter appen varken har eller frågar om. Både fördelningen och de underliggande svaren persisteras i `PreferencesRepository` (DataStore), separat från varandra, så en framtida ändring av poängsättningen (`RiskProfileCalc`) inte tyst skriver om en gammal slutsats. En profil sparad i #68:s tidigare skalära format (`targetRiskLevel`) migreras till `{N: 100 %}` vid inläsning och går aldrig förlorad — verifierat med ett explicit regressionstest, eftersom `PreferencesRepository.riskProfile` annars tyst skulle svälja en föråldrad JSON-form och profilen försvinna spårlöst. Detta är **genuin användardata** och ska ingå i backup-kontraktet (NFR-1), till skillnad från `lastPriceSyncEpochMillis`/`fundFilterVocabulary` som är ren cache-metadata; Drive-backup (TP-7) är fortfarande en stub, så fältet är täckt av rundturstest på DataStore-nivå i väntan på den. Poängsättningen är ett kodifierat omdöme, inte ett verifierbart faktum som ANA-9:s avgiftsjämförelse — den ligger därför samlad på ett ställe (`RiskProfileCalc`), i klartext och enhetstestad. Ingen köp- eller rebalanseringsrekommendation här — den ligger i SET-4/HEM-8 (issue #70). Att spara en **ändrad** målfördelning startar en omräkning av bytesplanen (HEM-8, issue #88) — en oförändrad fördelning gör det inte, eftersom skanningen kostar en källfråga plus budgeterad köpbarhetsverifiering per underviktad nivå. |
| SET-4 | Inställningar har ett val av **kontotyp** — ISK/KF eller depå/AF. Valet styr om bytesförslag (HEM-8) ges alls: i ISK/KF finns ingen realisationsskatt och ett fondbyte kostar i praktiken ingenting, medan ett byte i depå/AF utlöser 30 % skatt på vinsten — en position som gått upp 50 % kräver då ~19 procentenheters meravkastning första året bara för att gå jämnt ut, långt över vad någon signal appen har kan leverera. Utan gjort val ges **inga** förslag; appen gissar aldrig kontotyp. Genuin användarinput, ingår i backup-kontraktet (NFR-1) — samma kategori som SET-3 (issue #70). Byte **till** ISK/KF startar en omräkning av bytesplanen (HEM-8, issue #88) — först då kan en plan alls finnas. Byte till depå/AF startar ingen: där ges ingen plan att räkna om. Kontotypen styr också vilken skatt appen visar (issue #199): i ISK/KF årets schablonskatt på Hem (HEM-16), i depå/AF den ungefärliga skatten på årets realiserade resultat och schablonintäkten i Händelser (TRX-8) och skatten på ett byte i Fonddetalj (ANA-15). |
| SET-5 | Inställningar har ett **Facit** (egen undersida, samma mönster som SET-3; ~~sedan 0.60.0 är Facit tills vidare fliken **Beslut**, NAV-1, och länken i Inställningar öppnar den fliken~~ *(borttaget i 0.61.0)* – Facit är en skärm i stacken som öppnas från Inställningar och från Beslut, NAV-7/NAV-9) som redovisar utfallet av bytesplanens inspelade förslag (HEM-8, `suggestion_records`) mot att ha behållit innehavet. Per förslag visas sälj- och köpfond, förslagsdatum, plats i planen, belopp och **meravkastningen** ~~sedan förslagsdagen~~ *(ändrat i 0.81.0)* — köpfondens NAV-utveckling minus säljfondens, i procent med kronbeloppet (`switchValueKr` × skillnaden) under, semantiskt färgat efter procenten (`SwitchOutcomeCalc`, `domain/usecase/`). **Båda fonderna mäts alltid på samma dag** *(0.81.0, issue #197)*: utgångsläget är båda fondernas kurs från samma dag (`SuggestionRecord.navEpochDay`, den senaste dag båda hade en kurs när förslaget spelades in; ett förslag utan gemensam dag bland de 30 dagarna före förslagsdagen – aldrig efter den – spelas inte in; saknas den för ett senare steg i bytesplanen hoppas bara det steget över och de följande spelas in med sin plats i planen), och mätdagen är den senaste dag båda har en kurs i cachen, tidigast förslagsdagen och senare än utgångsdagen. Under "Meravkastning" står "mätt till ÅÅÅÅ-MM-DD · N dagar"; finns ingen sådan dag visas "Ej utvärderad ännu" med "väntar på kurs samma dag för båda fonderna". Saknar förslaget en kurs över noll vid förslaget går det aldrig att utvärdera; då visas "Otillräcklig data" och, utfällt, "Kan inte utvärderas — kursen vid förslaget saknas …" i stället för att vänta. Rader inspelade före 0.81.0 saknar utgångsdag och mäts från förslagsdagen. Överst summeras **två skilda mått som aldrig slås ihop**: alla inspelade förslag (hur bra rådet var) och enbart de **genomförda** — ett förslag är genomfört när det byte som startades ur det (ANA-12) stängts med "Köpte den här" på den föreslagna fonden (eller med köptransaktionen som avslutar bevakningen i formuläret eller importen, BYT-2), eller när användaren själv markerat det (Följ på Beslut/Fonddetalj, kryssrutan i Facit som manuell rättning); markeringar gjorda med Följ före 0.67.0 betyder "kvitterat", inte "köpt", och läses oförändrat. Ett oföljt förslag är ett hypotetiskt utfall, ett följt ett verkligt, och en gemensam siffra mäter ingetdera. Ett förslag användaren avstått från (HEM-14) ingår bland alla inspelade förslag men inte bland de genomförda, och märks inte särskilt. ~~Procenten är ett enkelt snitt över utvärderade förslag (varje råd väger lika) medan kronorna är en summa över dem som dessutom har ett känt belopp~~ *(ändrat i 0.81.0 – ett snitt blandade förslag med olika ålder)* Varje summeringsrad visar **träffandelen** "x av n bättre" (meravkastning över noll), färgad som vinst när majoriteten var bättre och annars som förlust, med **kronsumman** under (över dem som har ett känt belopp) och "N utvärderade av M" ("1 utvärderad av M") under etiketten — inget procentsnitt. **Per horisont · alla förslag** (bara bytesplanen) jämför procent bara mellan förslag med ungefär samma ålder, räknat från utgångsdagen till mätdagen: "Under 1 månad" (< 30 dagar) och "1–6 månader" (30–182 dagar) med medianen i procent, "Över 6 månader" (> 182 dagar) med medianen av den **relativa utvecklingen i årstakt** – r = (1 + köpfondens utveckling) / (1 + säljfondens) − 1, årstakt (1 + r)^(365,2425 / dagar) − 1 ("+8,4 % per år"); bara en avkastning går att kompoundera, inte en skillnad mellan två *(ändrat i 0.81.0)* – varje band med "x av n bättre"; band utan utvärderade förslag visas inte. En median på exakt noll färgas neutralt i alla band, aldrig som vinst eller förlust. Utfallet visas dessutom **per plats i planen** (träffandel med "median ±x,x %" under), eftersom `planIndex` sparades just för att göra mätbart om lägre rankade byten presterar sämre innan `SwitchPlanCalc.MAX_SWITCHES_PER_PLAN` höjs. Sedan issue #91 redovisas de **två sorterna av råd var för sig** — bytesplanens byten (HEM-8) och avgiftsbytena (ANA-9, `SuggestionRecord.kind`) — och slås aldrig ihop till ett snitt: ett avgiftsbyte görs för en **känd** besparing, ett riskplansbyte för ett förväntat utfall, och ett gemensamt tal hade dolt att den ena sortens råd är säkrare än den andra. Varje sektion visas bara när dess sort har inspelade rader; snittet **per plats i planen** räknar bara bytesplanens rader, eftersom ett avgiftsbyte inte ingår i någon rangordning (dess `planIndex` är alltid 0) och just det talet avgör om `MAX_SWITCHES_PER_PLAN` kan höjas. Rader inspelade före issue #75 saknar belopp och visas då med procent men utan kronor, aldrig med ett påhittat belopp; saknas NAV för endera sidan markeras raden som ej utvärderad, aldrig som noll (ANA-4-principen). **Skärmen läser bara cachen** — NAV ur den lokala kurscachen och fondnamn ur `FundMetadataRepository.cachedMetadataFor` (som till skillnad från `metadataFor` aldrig går till nätet). Köpsidans kurser, som per definition tillhör fonder appen aldrig ägt, fylls i budgeterat av den befintliga worker-backstopen (`FundPriceUpdateWorker.scanOutcomeNavs`, högst fyra ISIN per körning, nyast förslag först) — samma princip som HEM-6/HEM-8, aldrig en hämtning när skärmen öppnas. Raderna och summeringarna räknas på ett ställe, `FacitSummary` (`domain/usecase/`), som också ger Beslut-flikens rad "Hur gick det?" summan av de två "Genomförda"-kronbeloppen (NAV-9, 0.65.0). Fottexten börjar med "Båda fonderna mäts alltid på samma dag — den senaste dag båda har en kurs." och anger uttryckligen vad måttet inte omfattar: skatt, courtage, att bytet i verkligheten kan ha skett en annan dag än förslagsdagen, och att bara faktiskt givna förslag mäts (perioder utan plan syns inte). Issue #80. Laddning och läsfel följer NFR-6. |
| SET-6 | Inställningar har ett kort för **säkerhetskopiering** — *Exportera till fil* och *Återställ från fil* — som skriver och läser hela backup-kontraktet (NFR-1) via systemets filväljare (SAF), utan inloggning eller nätverk (issue #82, TP-7 steg 1). Filen är **versionerad JSON** (`formatVersion`): en fil från en *nyare* app avvisas med ett eget felmeddelande i stället för att läsas in med bara de fält den här versionen känner igen — en delvis inläst säkerhetskopia är värre än ingen. Trasig eller otolkbar fil ger fel och lämnar databasen orörd; ingen halv återställning kan uppstå, eftersom Room-halvan körs i en enda transaktion. Innehållet är **bara genuin användardata**: fonder, transaktioner (inklusive markeringen *uppskattat datum*, IMP-2), riskprofil (SET-3, inklusive legacy-fältet `targetRiskLevel`), kontotyp (SET-4), samtliga inspelade förslag (HEM-8/ANA-9/SET-5, inklusive `followed`, `switchValueKr`, `batchEpochMillis`, `kind` och `navEpochDay`), avstådda förslag (HEM-14), pågående och avslutade byten med sina alternativ (ANA-12/ANA-13, inklusive vald målnivå och filtret *Bara indexfonder*) samt temavalet, det egna valet av jämförelsefond (HEM-10, `chosenBenchmarkIsin`) och valet Notiser (SET-11, `notificationsEnabled`; en äldre fil utan fältet ger av, issue #311). Vad notiserna redan sagt (`decisionNoticeLog`) är driftstatus och ingår inte. `fund_prices`, `fx_rates` och `fund_metadata` ingår **inte** — härledd cache som hämtas om från källan, och som skulle mångdubbla filen utan att skydda något oåterskapbart; de töms heller inte av en återställning, så lokal kurshistorik behålls. Återställning **ersätter**, den slår inte ihop: det är en återställning, inte en import (merge dubblerar transaktioner utan väg tillbaka — importflödena IMP-1/IMP-6 täcker det fallet). Den ligger därför bakom en bekräftelsedialog och redovisar efteråt vad som faktiskt skrevs, så "klart" inte kan förväxlas med "tomt". Filen är **oskyddad klartext** med innehav och belopp, vilket kortets text säger rakt ut — användaren väljer själv var den hamnar. |
| SET-7 | Säkerhetskopieringskortet (SET-6) har även **säkerhetskopiering till Google Drive** (TP-7 steg 2, issue #110): ~~en dygnsvis bakgrundskörning skriver hela backup-kontraktet till Drives dolda `appDataFolder`, plus~~ *(borttaget – säkerhetskopieringen är manuell, se HEM-12)* knappar för att säkerhetskopiera till och återställa från Drives dolda `appDataFolder` på begäran. **Inget sparas automatiskt** — kortets text säger det, och att Hem påminner när något ändrats sedan senaste kopian (HEM-12). Kortet visar **senaste säkerhetskopia** med datum och mål ("Google Drive" eller "fil") — en lyckad export till fil, kopia till Drive eller återställning från någon av dem räknas, ett misslyckande lämnar raden orörd — och en rad när Drive-scopet saknas. **Inloggning är inte säkerhetskopiering** — kontokortets text (TP-6) säger det rakt ut, och `drive.appdata` begärs separat, först när backupen faktiskt används. ~~Körningen ligger under ett **eget unikt arbetsnamn** (`fonder_drive_backup`) med en egen worker, inte påhängd kursuppdateringen: den manuella "Uppdatera nu" (SET-2) ersätter (`REPLACE`) allt som väntar under sitt namn och skulle annars kunna avbryta en säkerhetskopiering mitt i. Utloggad hoppas körningen över **tyst** (`Result.success`) — inte inloggad är ett läge appen ska tåla, inte ett fel; saknad auktorisering flaggas i stället för att köas om, eftersom bara användaren kan lösa den.~~ *(borttaget – ingen bakgrundskörning)* Ett periodiskt jobb som en tidigare version schemalagt under `fonder_drive_backup` (eller `fonder_drive_backup_now`) avregistreras vid varje appstart. Utloggad ger ett eget meddelande; saknad auktorisering öppnar Googles egen ruta i stället för ett felmeddelande. `appDataFolder` är per Google Cloud-**projekt**, inte per app, och Fonder delar projektet med Dagboken — filnamnen prefixas därför `fonder-backup-` och **varje** listning filtrerar på prefixet. Gallringen behåller de fem senaste kopiorna och filtrerar om på prefixet, så den andra appens säkerhetskopior aldrig raderas; papperskorgade filer räknas inte som den senaste kopian. Återställning från Drive **ersätter**, precis som från fil, och ligger bakom samma bekräftelsedialog. Senaste säkerhetskopia (datum, mål, fingeravtryck, antal transaktioner) och auktoriseringsflaggan är enhetsmetadata och ingår medvetet **inte** i backup-kontraktet (NFR-1), samma kategori som `lastPriceSyncEpochMillis`. |
| SET-8 | Inställningar har ett kort **Bevakning av byten** *(1.0.0, issue #244)* efter Kontotyp: hur länge ett pågående byte (ANA-12) bevakas efter säljdagen, valt bland **14, 30, 60 och 90 dagar** (knapparna visar bara talen; brödtexten säger dagar) (segmentknappar, `AppSegmentedChoice`, som Kontotyp, regel 4; knapparna säger "N dagar"), standard **30**. Tiden ersätter den fasta gränsen `WATCH_TTL_DAYS` (14) överallt och styr fyra saker med samma tal: när ett öppet byte stängs som utgånget (ANA-12, BYT-1), hur länge likviden räknas som pengar på väg i bytesplanen (BYT-3), "dag N av X" på Pågående byte och Beslut, och hur länge avslutade byten syns under "Avslutade och överhoppade" (BYT-4). Den avgör också vilka sälj som kan starta en bevakning (SLD-5, BYT-2). Ett byte av tid begär en omräkning (HEM-8): sänks tiden räknas öppna byten som är äldre än så genast som utgångna på Beslut och i planen, och bakgrundskörningen stänger dem (i den begärda körningen när kurshämtningen lyckas, annars i nästa), och kortet säger att ett stängt byte inte öppnas igen om tiden höjs. Ett okänt sparat värde läses som standardtiden. Valet ingår i säkerhetskopian (NFR-1). |
| SET-9 | ~~Sist i Inställningar, under farozonen,~~ På skärmen **Om Fonder**, som avatarmenyn öppnar (NAV-7) *(ändrat i 1.10.0, #280 C)*, står Kodhästs **signatur** *(1.1.0, issue #252)*: hästen och texten "En kodhäst-app" under appens namn och version; komponenten är android-ui:s `AboutCard` med `MakerMark` (regel 4). |
| SET-10 | Inställningar står på android-ui:s ram `SettingsPage` *(1.7.0, issue #266)*: topprad med bakåtpil och, under den, grupper med en grupprubrik (`GroupLabel`) över varje kort (`SettingsCard`): ~~**Google-konto**,~~ **Utseende** (tema), **Portfölj** (Riskprofil, Kontotyp, Bevakning av byten, Notiser (SET-11), Jämförelsefond, Facit), **Data** (kursuppdatering, importerna), **Säkerhetskopiering**, ~~i debug-bygget **Utveckling**,~~ **Farozon** ~~och **Om appen**~~. Kontot, Om appen och komponentgalleriet ligger i avatarmenyn (NAV-7) *(ändrat i 1.10.0, #280 C)*. Val av få alternativ (tema, kontotyp, bevakningstid) är `AppSegmentedChoice`; Riskprofil, Facit och importerna är rader med pil. Inga väntesnurror i korten (UI-19): bakgrundshämtning syns som prickarna i toppraden, och knapparna för säkerhetskopiering släcks medan en körning pågår. |
| SET-11 | **Notiser** (issue #311): Inställningar har raden "Notiser" med texten "Få en notis när något ska göras. Högst en per dag." och ett reglage, **av som förval**. Systemets fråga om behörighet (`POST_NOTIFICATIONS`) visas bara när reglaget slås på, aldrig vid appstart; nekas den slås reglaget av igen och raden säger hur man tillåter notiser i telefonens inställningar. Saknas behörigheten (indragen i systemet, eller en återställd säkerhetskopia på en ny telefon) visas reglaget som av utan att valet skrivs om. Valet ingår i säkerhetskopian (SET-6). Vad som utlöser en notis: BYT-6. |

---

## 5. Datasäkerhet och tester (icke förhandlingsbart)

| ID | Krav |
|----|------|
| NFR-1 | All persisterad användardata ska överleva en **backup → restore-rundtur** utan förlust. Sedan 0.85.0 (issue #239) omfattar kontraktet även bytesplansförslagens sparade köpkandidater (`suggestion_candidates`, inbäddade i förslaget i filen); en äldre fil utan dem läses som förslag utan alternativ, och `formatVersion` är oförändrad eftersom fältet har default. Sedan issue #114 omfattar kontraktet även pågående och avslutade byten (`switch_watches`/`switch_watch_candidates`, ANA-12): säljdagen, beloppet, uppsättningen bevakade alternativ, deras ankrade nollpunkt (`navAtStart`) och vad som faktiskt köptes går inte att räkna fram ur NAV-historiken i efterhand — kandidaterna ligger per definition inte i kurscachen (ANA-11). Sedan 0.63.0 omfattar det även de bytesförslag användaren avstått från (`suggestion_dismissals`, HEM-14: fondpar, sort och dag), ett val som inte går att återskapa; en säkerhetskopia utan dem läses som "inga avståenden". Sedan 0.67.0 omfattar det även bytets koppling till sälj- och köptransaktionen (`switch_watches.sellTransactionId`/`buyTransactionId`, BYT-1); en säkerhetskopia utan dem läses som okopplade bevakningar, och transaktions-id:n bevaras vid återställning så länkarna pekar rätt efteråt. Sedan 1.0.0 (issue #244) omfattar det även den valda bevakningstiden för pågående byten (`switchWatchTtlDays`, SET-8); en säkerhetskopia utan den läses som "inget val" och ger standardtiden. Sedan issue #222 omfattar det även markeringen att ett importerat köps datum är uppskattat (`transactions.dateEstimated`, IMP-2) — efter en återställning går det inte längre att avgöra vilka datum importen gissade; en säkerhetskopia utan fältet läses som kända datum. Rundturen är sedan SET-6 **app-styrd och testad**: `BackupPayload` definierar kontraktet, och `BackupRoundTripTest` kör backup → SET-1-tömning → restore mot riktig Room och riktig DataStore. Ett fält som läggs till i en kontraktsbärande modell utan att komma med i formatet fäller `BackupSerializerTest`s fältvakt, i stället för att tyst falla ur varje framtida säkerhetskopia. Androids **Auto Backup** (`allowBackup="true"`) ligger kvar som komplement — den täcker en förlorad enhet utan att användaren gjort något, men är inte en rundtur appen kan verifiera. Sedan TP-6 pekar manifestet ut sina regelfiler (`fullBackupContent` för API 30, `dataExtractionRules` för 31+); `backup_rules.xml` fanns men refererades aldrig, så Auto Backup tog dessförinnan med appens **hela** datakatalog. Det var ofarligt med en inloggningsstub men inte med en persisterad Firebase-session, som varken ska till molnet eller till en ny enhet. Listorna är **include**-listor (`fonder.db` + `datastore`), så skyddet är att sessionen inte står med — inte att den exkluderas. Sedan SET-7 finns rundturen även mot molnet, och den är då **automatisk** — vilket Auto Backup aldrig kunde ersätta, eftersom appen varken kan utlösa eller verifiera den. |
| NFR-2 | Ingen beteendeändring utan **tester** på berörd nivå (enhet/instrument/migrering); i PR körs de enligt CI-budgeten (NFR-4, skill `ci-budget`) — enhetstester när koden ändrats, instrumenttester när `app/src/main`, `app/src/androidTest` eller byggfilerna ändrats. Enhetstesterna körs i PR och på `master` med **skärmdumpsjämförelse** (`verifyRoborazziDebug`): en Roborazzi-skärmdump som skiljer från referensen i `app/src/test/screenshots/` med mer än 0,1 % av pixlarna fäller bygget, och diffbilderna laddas upp som artifact. Referenserna spelas in lokalt med `recordRoborazziDebug` och checkas in i samma PR som den avsiktliga ändringen *(skärmdumpsjämförelse i CI)*. **Release** (`assembleRelease`, R8 + resursskrympning) byggs veckovis när `master` ändrats och på begäran (`quality.yml`) samt vid varje släpp (`release.yml`), inte längre i varje PR *(ändrat i CI-etappen; issue #112 lade det i varje PR)*: debugbygget kör inte R8, så minifiering, resursskrympning och proguard-reglerna prövades tidigare först vid ett faktiskt släpp — och brast då två gånger (#108, #111). Ett nytt R8-känsligt beroende körs därför genom `quality.yml` på PR-grenen före merge. Lint (`lintDebug`) körs i samma veckoflöde. **Releasen** (`release.yml`) görs bara från `master` och först när `ci-ok` är grönt på exakt den commiten; den kör `lintDebug` och instrumenttesterna, utom när instrumenttesternas kod redan testats grönt i en PR *(releasens grindar, Mats beslut 2026-10-18)*. |
| NFR-3 | Room-schemaändring kräver **migrering** utan dataförlust. |
| NFR-4 | **CI-budget:** en PR kostar ca 8 Actions-minuter på varm cache, plus instrumenttesterna på emulator bara när PR:en rör koden de testar. Ett `changes`-jobb väljer jobb utifrån ändrade sökvägar, en ny push till samma PR avbryter den förra körningen, och `ci-ok` är den enda samlade statusen. Release-bygge och lint hör inte till PR-flödet (NFR-2). Vad som körs när står i skill `ci-budget`. *(CI-etappen)* |
| NFR-5 | **Enhetlighetskontroll (regel 4):** samma typ av element ska se likadant ut och finnas på ett ställe, och det kontrolleras automatiskt. Förbjudna mönster i `app/src/main` – råa Material 3-komponenter med en delad motsvarighet och hårdkodat utseende i feature-kod, Material3:s `PullToRefreshBox`/`ExposedDropdownMenuBox` utanför `ui/components`, Vico utanför `ui/diagram` – står i **en** fil (`ui-forbidden.txt`) och fäller bygget via `UiConsistencyTest` (Konsist); hooken `regel4-check` säger samma sak direkt efter en filändring i Claude-sessionen. Kopierad Kotlin (PMD CPD, 80 tokens) i `app/src` fäller `cpdCheck`. Undantag bara i `ui-allowlist.txt` med motivering och användarens ok. Brotten som fanns när kontrollen infördes ligger i en baslinje (`ui-allowlist.txt`) som bara får krympa; kopiorna är sammanslagna och `cpdCheck` har ingen baslinje (0.78.3). Kontrollerna körs inom CI-budgeten (NFR-4). Detaljer i skill `shared-ui-components`. *(verkstads-PR:en)* |
| NFR-6 | **Laddning, tomt och fel beter sig likadant på alla list- och detaljskärmar** – listskärmarna Händelser (TRX-1), Beslut (NAV-9), Facit (SET-5), fondsöken (NAV-3) och Portfölj (POR-2), detaljskärmarna Hem (HEM-1), Fonddetalj (ANA-10) och Pågående byte (ANA-12) samt formulären Riskprofilen (SET-3) och transaktionsformuläret (NAV-4). Medan listan läses visas skärmens laddningsläge (~~fondsökens förloppsstapel~~ *(ändrat i 0.75.0 – listramens laddning)*, ~~kortens väntesnurra enligt NAV-6~~ ramens laddning *(1.9.0)*); en lista utan rader visar skärmens tomma tillstånd; går listan inte att läsa visas ett **fel** i stället för listan – rubriken "Kunde inte visa innehållet" (på ramarnas skärmar bibliotekets "Kunde inte hämta listan" respektive "Kunde inte hämta uppgifterna" *(1.6.0)*) och en text om vad som gick fel – aldrig en krasch och aldrig ett tomt tillstånd som ser ut som "inga data". Felet har knappen **Försök igen** som läser om skärmen när felet går att försöka om (0.75.0) – på listskärmarna, Hem, Fonddetalj och Facit. Varje sorts fel har **en** svensk text i hela appen: appens data gick inte att läsa, en källa gick inte att nå, importens tre fel (filen gick inte att läsa, filen hade inga rader, ingen transaktion i de valda notorna – samma texter som IMP-1 och IMP-6 visar), något som inte finns längre och ett okänt fel. Fondsöken behåller sin rubrik och text för en fondlista som inte kom, med Försök igen och dra ned som väg ur felet (UI-11). Går en detaljskärm inte att läsa visas felet på samma sätt i stället för innehållet – aldrig nollor, tomma kurvor eller en tom enkät som ser ut som data; en pågående bytesbevakning som inte finns längre visas under ~~detaljramens rubrik "Kunde inte hämta uppgifterna"~~ sin egen rubrik "Bevakningen finns inte" *(1.9.7)* med sin egen text (att bytet tagits bort och var en ny bevakning startas) och utan Försök igen, och ett läsfel i den har Försök igen *(1.2.0)*. Importernas fel (filen gick inte att läsa, inga rader, ingen transaktion) visas på samma sätt under importens rubrik, med Försök igen som öppnar filväljaren igen *(1.2.0)*. Fonddetalj (NAV-2) visar laddningen mitt på ytan, läsfelet under rubriken "Kunde inte hämta uppgifterna" med Försök igen, och en fond som inte finns längre med texten "Det finns inte längre." utan knapp. Riskprofilen visar ett läsfel med Försök igen i stället för enkäten och ett sparfel som snackbar, med formuläret kvar, och Spara är släckt medan profilen läses eller sparas (UI-15). Transaktionsformuläret beter sig likadant (UI-15): fonderna – och för ett förifyllt formulär fond, kurs och andelar – läses innan formuläret visas, ett läsfel visas med Försök igen, ett sparfel som snackbar med formuläret och inmatningen kvar, och Spara är släckt medan transaktionen sparas – aldrig en krasch. Felets tekniska meddelande visas aldrig. Inloggningens och säkerhetskopians fel (TP-6, SET-6, SET-7) tas ur samma felmappning, med oförändrade texter. |
| NFR-7 | **Huvudtråden räknar inte.** Översikt, Innehav och Fonddetalj räknar portföljen, analysen och glidande medel på beräkningsdispatchern (`@DefaultDispatcher`), och importen läser PDF:er där; huvudtråden gör bara sidoeffekter som ViewModel:ens egna fält kräver. Mätt i issue #314: på en JVM 11–25 ms per uppdatering av Översikten, flera gånger mer på en telefon. ViewModel-testerna kontrollerar att beräkningen går via den injicerade dispatchern. |

---

## 6. Sålda fonder (säljen i Händelser)

| ID | Krav |
|----|------|
| SLD-1 | ~~Vyn **Sålda fonder** (NAV-5)~~ *(ändrat i 0.62.0)* Händelsers lista (TRX-1, filtret Sälj i TRX-3) visar **en rad per säljtransaktion** (manuell eller importerad, IMP-5) — oavsett om fonden fortfarande delvis innehas eller är helt avyttrad — med datum, sålt antal andelar, belopp, avgift, anskaffningsvärde och **realiserat resultat** (i undertexten "Sälj · vinst +2 140,00 kr"/"Sälj · förlust −520,00 kr", i den utfällda delen kr + % med semantisk färg) beräknat med genomsnittsmetoden (TP-15; ~~FIFO: äldsta köpet matchas mot sälj i tidsordning~~ *(ändrat i 0.79.1, issue #192)*). |
| SLD-2 | Räcker inte känd köphistorik för att fullt ut matcha en sälj visas resultatet ändå, men **tydligt markerat som osäkert** (text, inte enbart färg: "· osäkert" i radens undertext, varningen i den utfällda delen och en rad i årskortet, TRX-4) i stället för att tystas ner eller krascha — samma princip som IMP-2/POR-3. |
| SLD-3 | ~~Sålda-skärmen visar en summeringsrad överst~~ *(ändrat i 0.62.0)* Kortet överst i Händelser (TRX-4) visar i filtret Sälj en rad med **totalt realiserat resultat** (kr + %, semantisk färg) summerat över alla säljtransaktioner (issue #21). |
| SLD-4 | Varje säljrad (~~sälj-kort~~ *(ändrat i 0.62.0)*) är **hopfällbar** med ett tryck — stängt som standard visas fondnamn, datum, belopp och realiserat resultat; expanderat visas övriga detaljer (andelar, datum, belopp, avgift, anskaffningsvärde och en ev. osäkerhetsvarning, SLD-2), issue #21. |
| SLD-5 | En säljrad i Händelser (~~ett sälj-kort~~ *(ändrat i 0.62.0)*) med **känt ISIN** erbjuder, i sitt utfällda läge (SLD-4), att starta en bevakning av ett **pågående byte** (ANA-12) — den fristående vägen in, för ett byte gjort på eget initiativ utanför bytesplanen (HEM-8). Säljdatum och likvid (belopp − avgift) tas ur säljtransaktionen, inte ur dagens datum: utvecklingen ska mätas från den dag pengarna faktiskt frigjordes. Målnivån för de automatiska alternativen (ANA-13) **förväljs**: med riskprofil (SET-3) den nivå som ligger mest under målfördelningen (minst `MIN_GAP_PP`, som bytesplanen, HEM-8), räknat på innehaven efter säljet med säljets likvid i portföljens total men på **ingen** nivå och andra pågående bytens likvid på sina målnivåer (BYT-3); utan riskprofil, eller utan någon sådan nivå, säljfondens **egen** risknivå ur metadatacachen. Ger inget av det en nivå startas bevakningen ändå, utan målnivå och utan förslag; en gissad nivå hade gett alternativ på fel risk (ANA-4-principen), och **själva starten** gör inget nätverksanrop för att fylla luckan — innehavens och säljfondens nivå läses bara ur cachen, och en saknad nivå slås upp först när bevakningen öppnas (ANA-13). Användaren kan byta nivå på skärmen (ANA-13). Bevakningen bär säljtransaktionen (BYT-1), och ett sälj som redan har en öppen bevakning kopplad till transaktionen erbjuder ingen ny; finns en öppen, inte utgången bevakning **utan** känd transaktion för samma fond och **samma säljdag** (startad ur ett förslag innan säljet registrerades, eller från före 0.67.0) kopplas den till säljet med säljets likvid i stället för att en andra startas — säljdagen och kandidaternas nollpunkt rörs inte, och en bevakning från en annan dag kopplas aldrig härifrån — bara i formuläret efter att användaren tillfrågats (BYT-2); utan ISIN erbjuds ingenting alls, eftersom kandidaternas kurser hämtas på ISIN. Ett sälj **äldre än bevakningstiden** (SET-8) erbjuder inte heller något *(1.0.0, issue #244)*: bevakningen vore utgången redan när den startades, och bakgrundskörningen stängde den inom en sekund — Pågående byte öppnades och hoppade tillbaka till Händelser. Knappen ligger i den utfällda delen — hopfällt läge är enligt SLD-4 avsiktligt bara fondnamn och resultat (issue #114). |

---

## 7. Hem (dashboard)

| ID | Krav |
|----|------|
| HEM-1 | Hem (ny startskärm, NAV-1) visar portföljens totala värde, ~~vinst/förlust (kr + %)~~ *(ändrat i 0.79.0, issue #191)* **totalresultat** (kr + %, semantisk färg), **årsavkastning (pengaviktad)** och **varav orealiserat**, samt förändring för perioderna **en dag, senaste veckan och senaste månaden** för hela portföljen (dagsperioden etiketteras "En dag", tidigare "Idag") (issue #14, #31) — kronorna är summan av innehavens värdeförändring på ägda andelar och procenten fondernas kursutveckling vägd med värdet vid periodens start (POR-5) *(ändrat i 0.79.3, issue #193)*. **Totalresultat** = dagens värde + alla uttag − alla insättningar, avgifter inräknade (köpavgiften är en insättning, säljavgiften minskar uttaget) — realiserat, orealiserat och avgifter i ett tal, över alla transaktioner, även fonder som sålts av helt; procenten är mot insatt netto, och saknas positivt netto (allt uttaget och mer därtill) visas bara kronor (`PortfolioTotalCalc`, `:core`; skill `fondmatematik`, golden `total_gain`). Tidigare visades orealiserat resultat på kvarvarande andelar som huvudtal, vilket dolde realiserade förluster och avgifter. **Årsavkastning (pengaviktad)** = XIRR, räntan som nollställer kassaflödena (köp negativa, sälj positiva, dagens värde som sista positiva flöde), dagräkning ACT/365F som Excel; löses med inringning och bisektion, aldrig Newton. Den visas **först när portföljen är minst ett år gammal** (GIPS) — dessförinnan texten "Visas efter ett år", aldrig en årstakt extrapolerad ur några månader; saknar ekvationen lösning visas "Otillräcklig data". **Varav orealiserat** är det gamla måttet (kvarvarande andelar, TP-15), dämpat som underordnad rad. Saknar ett innehav känd kurs visas nettoinvesterat och "Kurs saknas ännu" (POR-3) i stället för tal räknade på en del av portföljen. Under kortet en utfällbar förklaring "Vad räknas in?" (delad `ExpandableInfoRow`). Mockup i issue #191. |
| HEM-2 | Räcker inte kurshistoriken för en period (t.ex. nyligen tillagd fond) markeras den perioden tydligt som osäker/saknas i stället för att tystas ner eller visa fel värde. Har *något* innehav historik men inte alla, markeras totalen som **delvis osäker** i stället för att exkludera hela totalen eller låtsas att alla fonder är med. Perioderna är förankrade i senaste kända NAV-dag (se POR-5), så en eftersläpande kurs ger den senaste faktiska rörelsen i stället för en tom rad. ~~Beror det på att inget innehav har en tillräckligt färsk kurs för perioden visas i stället "Kurs ej uppdaterad".~~ *(borttaget, se POR-5)* |
| HEM-3 | Tom portfölj visar samma tomt-tillstånds-princip som Portfölj (POR-2), med uppmaning att lägga till en transaktion och tre val (HEM-15). |
| HEM-4 | Hem visar ett **analys-summeringskort**: antal fonder per säljsignal-status (avsnitt 8) och en lista över gul-/rödflaggade fonder (namn + kort triggertext), där varje rad öppnar fondens Fonddetalj. Inga flaggade fonder visar ett lugnt tomt-tillstånd ("Inga fonder flaggade") i stället för att dölja kortet (issue #16). |
| HEM-5 | Hem visar portföljens **totala fondavgift i kronor per år** — summan av varje innehavs `totalFee` × nuvarande värde (TP-21, där `totalFee` är allt-inkluderat: förvaltning + handelskostnader, verifierat live 2026-07-31). Texten klargör att avgiften redan är avdragen ur fondens NAV och inte är en separat debitering. Under totalen visas **en rad per innehav med känd avgift, störst avgift först**, som öppnar fonden i Fonddetalj vid klick (issue #63) — annars var totalen inte handlingsbar: att veta vad avgifterna kostar totalt hjälper inte utan att veta vilken fond som gör det. Innehav utan ISIN, metadataträff eller känd avgift räknas aldrig som noll — de exkluderas ur totalen och redovisas med antal (samma princip som ANA-4/POR-3); ett innehav som helt saknar känd kurs hoppas tyst över (dess "kurs saknas"-läge äger redan POR-3, blandas inte ihop med okänd avgift). Avgiftsmetadata som är äldre än `FundMetadataFreshness.FEE_TTL_DAYS` (30 dygn) hämtas om i bakgrunden via `FundMetadataRepository.metadataFor`, som svarar ur cachen utan nätanrop för färska rader. Ingen köpbarhets- eller alternativskanning sker vid Hem-öppning — den kostnaden hör till ANA-9/`suggestCheaperAlternatives`, budgeterad och engångskörd i Fonddetalj, inte startskärmen (issue #60). Saknar källan avgift används avgiften användaren angett för fonden (`Fund.manualFeePercent`, issue #304); källans går alltid före. Ett sådant innehav räknas in i totalen och bär märkningen `HoldingFee.feeIsManual` (raden i nedbrytningen säger "Avgift angiven av dig", POR-11), räknas inte som okänd avgift och inte som jämförbart i HEM-6. |
| HEM-6 | Hem visar portföljens **samlade besparingspotential per år** — summan av (innehavets avgift − billigaste verifierat köpbara alternativets avgift) × innehavets aktuella värde, för innehav med ett **färskt** jämförelseresultat — samt "N av M genomsökta" (antal innehav med ett färskt resultat, av totalt jämförbara). Kronbeloppet räknas alltid ur innehavets aktuella värde, aldrig ur ett sparat kronbelopp — den sparade `cheapestAlternativeFee` (ANA-9) är värdeoberoende, kronorna är det inte. "Aldrig genomsökt" (`comparisonResolvedAtEpochDay` null) och "genomsökt utan träff" (satt datum, `cheapestAlternativeIsin` null) är skilda tillstånd i både data och UI — en avgiftsrad utan besparing visar antingen ingen text (aldrig sökt) eller "Redan bland de billigaste i sin kategori" (samma text som ANA-9:s eget kort, regel 4), aldrig samma text för båda. Ett resultat äldre än `FundMetadataFreshness.COMPARISON_TTL_DAYS` (30 dygn) räknas som osökt, aldrig som en aktuell rekommendation — ett gammalt råd (fonden kan ha höjt avgiften eller slutat säljas hos Handelsbanken sedan dess) är fel på ett sätt gammal avgiftsdata inte är. Ifyllnaden sker **inkrementellt** (högst två innehav per körning, störst värde först, `FundPriceUpdateWorker.scanComparisons`) via den befintliga periodiska bakgrundskörningen (`FundPriceRefreshScheduler.scheduleBackstop`, var 12:e timme) — aldrig vid appstart eller den manuella kursuppdateringen, eftersom en fullständig skanning kan kosta hundratals hämtningar mot Handelsbankens fondlista (issue #61). Ingen egen worker eller schemaläggare — rider med på den som redan itererar alla bevakade fonder (regel 4). |
| HEM-7 | Hem visar riskprofilens (SET-3) **målfördelning mot innehavens faktiska fördelning, per risknivå** — bara om en profil är satt, annars uteblir kortet helt (issue #71, uppgraderat från #68:s enda skalära jämförelse, som inte kunde skilja en 25/50/25-blandning från en enda fond på nivå 4). ~~Två staplar per nivå (mål och faktisk)~~ *(ändrat i 0.84.0)* Sedan 0.84.0 (issue #238, mockup C2) har kortet **en stapel per nivå med ett målstreck** (android-ui:s `ShareBar` med `target` *(1.6.0, förut `ExposureBar`)*, regel 4), bara för nivåer som finns i målet eller innehavet, lägst först; en nivå minst `MIN_GAP_PP` (5 procentenheter) över målet ritas i koppar med målstrecket i blått, de andra tvärtom. Överst står **läget i en mening** — "Du har mer risk än ditt mål", "Du har mindre risk än ditt mål", "Rätt risk i snitt, men på fel nivåer" eller "Du ligger i linje med ditt mål" (HEM-17) — och "Risknivå 1 är lägst och 7 högst"; finns en bytesplan (HEM-8) och läget inte är i linje står under staplarna "Flytta ca X kr så är du framme" (summan av planens belopp) — eller, när planen inte räcker hela vägen till målet (högst tre byten, ingen köpbar kandidat, en plan räknad mot en äldre portfölj), "Bytesplanen flyttar ca X kr. Det räcker inte hela vägen till målet." Har ett tidigare byte i planen avståtts (HEM-14) nämns ingen summa, eftersom resten av planen förutsatte det. Skärmläsaren läser varje rad som "Nivå 4: 52 %, mål 45 %". Fördelningen räknas på samma sätt som bytesplanen (`PortfolioRiskSource`, delad med Beslut): det klassificerade värdet **plus likviden som väntar på köp på sin målnivå** (BYT-3) — tidigare räknade Hem utan likviden och kunde visa ett gap som planen redan ansåg finansierat. Det värdeviktade snittet (`Σ(värde × risk) / Σ(värde)`, TP-21, innehaven utan likviden på väg) finns kvar under staplarna, med samma förbehåll som tidigare: det är uttryckligen ett värdeviktat medel av de enskilda fondernas risknivåer — **inte** portföljens risk, korrelation och diversifiering modelleras inte, och en 50/50-mix av nivå 1 och 6 räknas identiskt med en enda fond på nivå 3,5 (samma precisionsprincip som ANA-1 använder när den skiljer fondens kursutveckling från den egna avkastningen). Innehav utan ISIN, metadataträff eller känd risknivå exkluderas och räknas separat (samma princip som HEM-5/POR-9) — aldrig en gissad risksiffra. Ren läsvy: ingen åtgärdsknapp — bytena själva ligger på Beslut (HEM-8, NAV-9). |
| HEM-8 | ~~Riskkortet på Hem (HEM-7)~~ *(flyttat i 0.61.0)* Fliken **Beslut** (NAV-9) föreslår en **rangordnad bytesplan** mot riskprofilens målfördelning (SET-3/#71) — men **bara** när kontotypen är ISK/KF (SET-4), någon risknivå avviker minst `MIN_GAP_PP` (5 procentenheter) från målet, och den inspelade planen är högst `PLAN_TTL_DAYS` (7 dygn) gammal — ett äldre råd visas inte alls, det är prissatt mot en portfölj som sedan dess rört sig (samma princip som HEM-6:s jämförelse-TTL). Planen räknas fram girigt och sekventiellt (bästa bytet, simulera, räkna om gapet, nästa) så att två byten inte fyller samma hink och tillsammans skjuter över, och **varje byte storleksbestäms till gapet** — det minsta av positionens värde, underviktens underskott och överviktens överskott. Utan den begränsningen kunde ett enda byte skjuta rakt förbi målet (en 10 pp avvikelse med ett stort innehav på den överviktade nivån blev 50 pp åt andra hållet, varpå nästa byte sålde tillbaka — issue #75); den sekventiella omräkningen skyddade bara mot att *två* byten fyllde samma hink. En delvis såld position ligger kvar med sitt återstående värde och kan fylla en annan underviktad nivå. Eftersom bytet därmed sällan avser hela positionen **visas och sparas beloppet** (`SuggestionRecord.switchValueKr`) — "sälj fonden" utan belopp vore ett annat, sämre råd än det planen räknat fram. Planen begränsas till `MAX_SWITCHES_PER_PLAN` (3) byten — inte av matematiska skäl utan beteendemässiga: byten är gratis i ISK skattemässigt men inte beteendemässigt (Barber & Odean 2000: mest aktiva femtedelen småsparare underpresterade ~6,5 pp/år). Listan är rangordnad så att man kan följa bara det första bytet. Ett **kvitterat** byte (SET-5) kan följas av "Bevaka alternativ", som startar ett pågående byte (ANA-12) förifyllt med säljfond, belopp och planens målnivå — men bara när säljfonden inte redan har en öppen bevakning (issue #114). Säljkandidaten tas ur den mest **överviktade** nivån (högst avgift bland flera innehav på samma nivå), köpkandidaten ur den mest **underviktade**: bland ISIN-verifierat köpbara fonder hos Handelsbanken (samma mekanik som ANA-9) väljs **översta kvartilen på 12-månadersavkastning, därefter lägst avgift**. Kandidaterna hämtas från källan **sorterade på högst 12-månadersavkastning** och rangordnas om lokalt: källans sida rymmer bara 20 träffar (TP-21), så sorteringen avgör vilken ände av risknivån som ens blir synlig — hämtades den billigaste änden (som före issue #75) kunde kvartilregeln bara särskilja de billigaste fonderna inbördes och den uppmätta avkastningskanten uteblev helt — grundat i ett flerperiodstest på 97 fonder över sex års NAV-historik (topp-kvartilen gav +1,7–2,6 procentenheter mot medianfonden, bättre i ~75 % av perioderna), medan kortare/längre lookback-fönster och riskjustering testades och förkastades (issue #72). Är fördelningen i linje ges ingen plan. Likvid som väntar på köp räknas som värde på sin målnivå (BYT-3). **Avstådda byten** (HEM-14) tas ur kandidatmängden innan planen räknas, så ett avstått par ersätts av nästa kandidat och listan alltid är numrerad 1..n utan lucka. Texten anger uttryckligen osäkerheten: rätt ~3 gånger av 4, uppmätt spann −10 till +13 procentenheter, en risknivå och ett marknadsklimat, samt överlevnadsbias som blåser upp resultatet. *(Ändrat i 0.86.0, Mats val: på Beslut står bara "Råden stämmer ungefär 3 gånger av 4." efter "Appen byter aldrig åt dig – du gör bytet hos din bank."; Fonddetalj behåller den fulla texten.)* Varje förslag sparas med datum, plats i planen, belopp och NAV-utgångsläge (`SuggestionRecord`) så utfallet kan mätas mot att ha behållit innehavet — genuin användardata, ingår i backup-kontraktet (NFR-1). Sedan 0.85.0 (issue #239) sparas varje planförslag också med **upp till tre andra köpkandidater** på samma risknivå (`SuggestionRecord.candidates`, tabellen `suggestion_candidates`) — de som kommer närmast efter köpfonden i samma rangordning (`SwitchPlanCalc.rankBuyCandidates`: översta kvartilen i avgiftsordning, sedan resten i avkastningsordning; avstådda par för säljfonden räknas inte), med namn, avgift, risknivå, kategori, fondtyp, fondbolag och källans 12-månadersavkastning från körningen. De är underlaget för infokortets alternativ på Beslut och ingår i backup-kontraktet; en rad som flyttas till en ny körning får den körningens kandidater. Förslag inspelade före 0.85.0 har inga kandidater — vilka alternativ körningen valde bland går inte att återskapa. Bakgrundsifyllningen (kandidatsökning, köpbarhetsverifiering och facit-inspelningen) rider på den befintliga periodiska worker-backstopen (samma princip som HEM-6) — aldrig vid appstart eller manuell uppdatering; Beslut läser bara den senast inspelade planen, räknar aldrig om den live (issue #70); sedan issue #91 läses uttryckligen bara rader med `kind = RISK_PLAN`, så ett avgiftsbyte (ANA-9) som spelats in samma dygn aldrig kan presenteras som ett steg i en plan det inte ingick i. Varje förslag kan **markeras som genomfört** (`SuggestionRecord.followed`) direkt på Beslut med **Följ**, varpå kortet visar "Genomförd" (som kan bockas ur), eller **avstås** med **Avstå** (HEM-14) — markeringen utför inget byte, den registrerar att användaren gjorde det, och är det som låter facit (SET-5) mäta följda råd separat från alla givna råd. Samma markering finns även på facit-sidan, eftersom planen på Beslut försvinner efter `PLAN_TTL_DAYS` och ett äldre förslag annars aldrig gick att markera i efterhand (issue #80). Planen räknas om av bakgrundsjobbets backstop (var 12:e timme) **och på begäran** (issue #88): Beslut har ~~en knapp **"Räkna om bytesplanen"**~~ **dra ned** (UI-11) *(ändrat i 0.86.0)* — bara när en plan alls kan ges (satt profil + ISK/KF), med bakgrundsindikatorn (NAV-6) som kvitto — och en omräkning startas automatiskt när målfördelningen (SET-3) eller kontotypen (SET-4) ändras och efter Avstå/Ångra på ett planbyte (HEM-14) — dessa omräkningar hämtar bara inaktuella kurser (samma princip som importen), bara Besluts och Facits dra-ned hämtar alla. Planen räknas också om efter varje registrerad, importerad (en gång per import) eller borttagen transaktion och efter att en bevakning startats ur ett sälj, kopplats till ett eller avslutats (BYT-2) — utan forcerad kursuppdatering; likviden på väg (BYT-3) gör att omräkningen inte föreslår nästa sälj för ett gap säljet redan finansierat. Skanningen körs alltid via `WorkManager` under ett **eget** unikt arbetsnamn, så den manuella "Uppdatera nu" (SET-2, `REPLACE`) inte kan avbryta den, och koalesceras (`KEEP`) så upprepade tryck aldrig ger två parallella skanningar; en begäran som kommer **medan** körningen pågår (från det att den börjat hämta kurser) gör att planen räknas om en gång till i slutet av samma körning — med alla kurser hämtade om någon begäran under tiden var en dragning — och en begäran efter den omräkningen köar en enda uppföljande skanning, aldrig en kedja; en begäran i de sista millisekunderna innan körningen avslutas fångas först av nästa begäran eller backstopen. Avviker ingen nivå tillräckligt skrivs inget nytt förslag — kortet ser då likadant ut efteråt, och appen påstår aldrig motsatsen. Inspelningen är per plan: ett byte som redan spelats in i dag **flyttas** till den nya körningen (samma rad, samma kvittering, beloppet följer den nya planen) i stället för att spelas in igen, så facit räknar varje råd en gång per dag och den senaste körningen ändå är komplett från steg 1; bara nya byten spelas in. Ger omräkningen en **tom** plan (bytet är gjort, behovet borta) visas ingen plan — den senast inspelade körningen blir inaktuell direkt, inte först efter `PLAN_TTL_DAYS`; de inspelade raderna ligger kvar i Facit. Det gäller bara när tomheten är ett svar ur känd data (ingen nivå avviker, eller alla par är avstådda) — saknas risknivå eller kurs för ett innehav eller kandidater för en underviktad nivå (källan svarade inte) lämnas den inspelade planen orörd; en saknad avgift räknas inte som saknad data — innehavet väger ändå på sin nivå, det kan bara inte säljas. Inspelningen skrivs som ett helt prefix från steg 1: kan steg 1 inte spelas in (kandidatens kurs gick inte att hämta) rörs den tidigare körningen inte alls. En återställning (SET-6) nollställer "tom plan"-läget, så en återställd plan visas tills nästa omräkning. Ett avstått par vars dyraste säljfond saknar annan kandidat gör inte planen tom: nästa position på nivån prövas. Översikten visar inte planen, bara antalet öppna förslag (HEM-13). |
| HEM-9 | Hem visar ~~som **tredje kort**~~ *(ändrat i 0.61.0)* under totalkortet (HEM-13 står sedan 1.6.0 före det) ett diagram över portföljens **tidsviktade avkastning i procent över tid** — hur de fonder man ägt har utvecklats, oberoende av när pengarna sattes in (`PortfolioReturnSeriesCalc`, `domain/usecase/`). Måttet är en **kedja av dagsavkastningar**: varje dag värderas *gårdagens* andelar till både gårdagens och dagens NAV, värdeviktat mellan innehaven, och faktorerna multipliceras ihop till ett index (kurvan ritar `index − 1`). Kassaflödena faller därmed ur formeln av sig själva — andelar som köps i dag räknas först i morgon, en fond som säljs i dag får ändå med sin rörelse i dag, och ett byte (sälj + köp samma dag) ger ingen hack i kurvan. ~~samma mått som totalkortets procentsiffra ((värde − nettoinvesterat) / nettoinvesterat med FIFO-anskaffningsvärde, TP-15), räknat om för varje känd NAV-dag sedan första köpet~~ *(borttaget, issue #116 — det måttet var kassaflödesberoende: en insättning spädde ut den upparbetade procenten och ett sälj/byte strök den realiserade vinsten ur serien när positionen stängdes. Nollställd mot fönstrets första dag blev periodsiffran därför en funktion av **när** pengarna kom in — ett femårsfönster vars basdag låg strax före en stor påfyllning kunde visa någon enstaka procent samtidigt som 1 år, 3 år och Allt alla såg utmärkta ut.)* ~~Kurvan och totalkortet svarar per definition identiskt på samma fråga; ett regressionstest jämför sista punkten mot `PortfolioCalc.totalGainLossFraction`, eftersom två siffror på samma skärm som glider isär är värre än en.~~ *(borttaget, issue #116 — de svarar medvetet på olika frågor: totalkortet på "hur mycket har jag tjänat på insatt kapital" (sedan 0.79.0 som totalresultat över alla transaktioner, issue #191), kurvan på "hur gick fonderna". Skillnaden sägs ut i texten under diagrammet i stället för att döljas, och ett test vaktar att kopplingen är medvetet bruten och inte tyst tappad.)* Tidslinjen är **kända NAV-dagar plus transaktionsdagar**, inte kalenderdagar — en helg är inte en dag portföljen rörde sig, men en dag man handlat är en dag portföljen ändrades, och utan den hade rörelsen mellan ett köp gjort på en helg och nästa kursdag fallit bort ur kedjan (en extra dag utan ny kurs ger faktor 1,0 och kan aldrig förvanska kedjan). Samma periodväljare som fondens diagram (1 mån / 3 mån / 1 år / 3 år / 5 år / Allt, issue #51) via den delade `FundLineChart` (regel 4), utökad med ett **procentläge**, där y-axeln pads runt kurvans egna min/max precis som kursdiagrammet (issue #49) — tecknet syns på axeletiketterna (`+12,3 %` / `−5,0 %`), så nollinjen behöver inte tvingas in i bilden och gör det inte heller. Kurvan **nollställs mot den visade periodens första dag** (`ChartSeriesNormalizer.rebaseReturns`), så diagrammet svarar på "hur gick det under den här perioden?" — ur ett kedjat index är ett fönster exakt produkten av periodens egna dagsfaktorer, vilket är det som gör perioderna jämförbara med varandra och med ett fondfaktablad. Med **Allt** vald är basdagen kedjans start, där avkastningen per definition är 0 %, och kurvan är då oförändrad. Köpdagarna markeras fortfarande i diagrammet — de flyttar inte längre kurvan, men de förklarar varför kurvan och totalkortet visar olika tal. Saknar ett innehav NAV en viss dag utesluts det ur dagens faktor och kurvan markeras **delvis osäker** (HEM-2), aldrig som ett 0; saknas kursen bara en enstaka dag framåtfylls den i stället och dagen ger faktor 1,0. En fond som sedan sålts av helt räknas med för de dagar den faktiskt ägdes, och under dagar då inget ägs alls (mellan sälj och köp i ett pågående byte, ANA-12) står kedjan still i stället för att brytas. Räcker historiken inte till en enda punkt visas en förklarande text i stället för ett tomt diagram. **Kedjan minns fel:** ett felaktigt NAV i källan (en spik, en ojusterad andelssplit) blir en permanent nivåförskjutning för allt efter den dagen, medan det gamla kvotmåttet självläkte nästa dag — en medveten avvägning, eftersom en kedja är det enda sättet att göra perioderna jämförbara, och källorna är oofficiella (TP-9/TP-14). Issue #96, #116. |
| HEM-10 | HEM-9:s diagram innehåller en **indexjämförelse som skuggportfölj** — samma insättningar och uttag, samma dagar och samma kronbelopp, lagda i referensfonden i stället, mätt med **samma** formel som portföljkurvan. Det är en verklig jämförelse, inte två kurvor bredvid varandra: skillnaden mellan dem är alternativkostnaden för de egna fondvalen. ~~kurvorna delar kassaflöden, så skillnaden … inte en artefakt av när pengarna sattes in~~ *(omformulerat, issue #116 — båda kurvorna är sedan dess tidsviktade och flyttas alltså inte av kassaflöden över huvud taget; skuggportföljen behövs ändå, för det är den som håller referensens vikter i takt med de egna köpen och som spärrar en jämförelse vars historik inte räcker)*. Appen har ingen indexdata, bara fond-NAV (TP-9/TP-14) — referensen är därför **indexfonder som proxy**, valda av `IndexBenchmarkSelector` (`domain/usecase/`) ur källans katalog: indexfond, rätt fondtyp enligt källans egna taggar (TP-21, omfiltrerat lokalt eftersom källan ignorerar okända filter tyst), lägst `totalFee`, med deterministiska tie-breaks (längst historik, därefter ISIN). Sedan issue #101 är referensen en **viktad blandning som speglar portföljens egen aktieandel**, härledd ur `PortfolioExposureCalc.byType` (POR-9): en 100 %-ig aktiereferens mot en portfölj med räntefonder svarar inte på "valde jag bra fonder?" utan på "hade jag mer aktier än referensen?", och det svaret ges av marknadens riktning snarare än av användarens beslut. **Blandfonder och okänd fondtyp klassificeras inte** — de räknas varken som aktier eller räntor, andelen beräknas över klassificerat värde, och överstiger den oklassificerade delen 10 % säger kortet det rakt ut; att gissa 50/50 på en blandfond vore samma sorts tysta antagande som HEM-5 vägrar göra för okänd avgift. Vikterna är **dagens**, inte historiska (fondmetadata finns bara i nuform), vilket kortet säger. En vikt under 5 % tas bort och resten normaliseras om — en referensdel på någon procent flyttar inte kurvan mätbart men kostar ett fondval och en full historikbackfill vid varje skanning. Saknas en räntekandidat i katalogen läggs vikten på aktiedelen, markerat. **Användaren kan välja referens själv** (issue #102): Inställningar har en *Jämförelsefond*-rad som öppnar fondsök i valläge (samma skärm, `onPickFund`, regel 4) och ett eget val vinner alltid över appens — det ersätter hela blandningen, för väljer man en fond är det den man vill mätas mot, inte den plus appens gissning om resten. Valet lagras i ett **eget fält** (`chosenBenchmarkIsin`), skilt från den härledda blandningen: annars gick det inte att skilja "användaren valde X" från "appen råkade välja X", och nästa skanning hade kunnat skriva över ett medvetet val — samma distinktion som SET-3 gör mellan enkätens förslag och den sparade fördelningen. Det är **genuin användardata** och ingår därför i backup-kontraktet (NFR-1/SET-6), till skillnad från appens egen blandning. Katalogens träffar saknar ISIN, så det slås upp vid valet; går det inte sparas ingenting och raden säger varför, eftersom ett fond-id inget annat lager kan använda hade gett ett val som såg gjort ut men aldrig gav en kurva. Ett sparat eller rensat val startar en skanning direkt (samma princip som issue #88), annars hade den valda fondens historik dröjt till nästa backstop. Appens eget val **sparas** (`PreferencesRepository.benchmark`) i stället för att härledas på nytt vid varje läsning — annars kunde en katalogändring byta referens och rita om historiken utan att något hänt i portföljen. En referens sparad i issue #96:s äldre skalära form läses som en enkomponentsblandning, aldrig kastad. Det är **härledd cache-metadata, inte ett användarval**, och ligger därför utanför backup-kontraktet (NFR-1), samma kategori som `lastPriceSyncEpochMillis`/`fundFilterVocabulary`. Referensen namnges alltid i teckenförklaringen och i texten under diagrammet (UI-3), en blandning med sina andelar ("70 % X / 30 % Y") — jämförelsen namnger sin egen referens, den påstår aldrig att den är "index" i abstrakt mening. Kan appen inte namnge varje del ges ingen jämförelse alls: ett ISIN i teckenförklaringen är obegripligt, och en onämnd referens går inte att bedöma. Val och hämtning görs av bakgrundsjobbet (`FundPriceUpdateWorker.scanBenchmark`), aldrig av en hämtning när Hem öppnas — men **på begäran första gången**: saknas referensfond ber Hem om en skanning direkt (`triggerBenchmarkScan`, eget arbetsnamn med `KEEP`, högst en begäran per skärmlivstid), i stället för att vänta på backstopen. Enbart backstopen hade betytt upp till ett halvt dygn utan indexkurva efter installation eller uppgradering, utan att något var fel. Därefter är valet sparat och backstopen håller bara kursen färsk, samma budgetprincip som HEM-6/HEM-8. Når historiken inte tillbaka till **varje** transaktionsdag ges ingen kurva alls: en skuggportfölj som saknar en insättning har inte samma kassaflöden, och portföljkurvan visas då ensam med en förklaring. Båda kurvorna **nollställs mot periodens första gemensamma dag** (HEM-9), så avståndet mellan dem är just den periodens skillnad och inte historiens. Utan det ritas två ackumulerade avkastningar sedan respektive start som parallella band på olika höjd — en portfölj på +45 % under en indexfond på +75 % — och den fråga en enmånadsvy ställer, vilken av dem växte mest den här månaden, går inte att läsa ur bilden. Nollställningen räknar **kvot**, inte skillnad i procentenheter: +100 % → +110 % är en uppgång på 5 % under perioden, inte 10 procentenheter. Serierna indexeras däremot inte till 100 som i ANA-11 — de är redan samma enhet, och skalan ska förbli läsbar som procent. Skatt, courtage och att bytet i verkligheten kostat något ingår inte, vilket texten säger rakt ut. Issue #96. |
| HEM-11 | ~~Har användaren en **öppen bevakning av ett pågående byte** (ANA-12) visar Hem ett kort för den: såld fond, dag N i väntan på likviden, antal bevakade alternativ och vilket alternativ som gått bäst sedan säljdagen — plus vägen tillbaka till bevakningen, som annars vore onåbar när man lämnat skärmen. Ledaren räknas ur **cachade** kurser, fyllda budgeterat av bakgrundskörningen (`FundPriceUpdateWorker.scanSwitchWatches`, samma mekanik och budget som facits köpsida): kortet ska rendera direkt, och den dyra hämtningen hör hemma på bevakningens egen skärm. Är ingen kandidat utvärderad än sägs det ut ("ingen utveckling uppmätt än") i stället för att en tom rad läses som att inget hänt (ANA-4-principen). En bevakning som passerat bevakningstiden (SET-8) visas inte — men den blockerar fortfarande en ny bevakning för samma sälj tills bakgrundskörningen stängt den, annars hade appen samtidigt dolt bevakningen och erbjudit en till för samma byte (issue #114).~~ *(borttaget i 0.61.0 – pågående byten visas på Beslut, NAV-9; Översikten visar antalet i Översiktens "N beslut väntar", HEM-13)* |
| HEM-12 | Har användarens data ändrats sedan senaste säkerhetskopian (SET-6/SET-7) — eller finns data (en fond eller transaktion) men ingen kopia alls — visar Hem ~~**överst**~~ *(ändrat i 0.61.0)* under avkastningsdiagrammet (HEM-9) – överst när portföljen saknar innehav – ~~en tonad påminnelserad (ytvariant, kortens rundning)~~ en kopparton **banderoll** (android-ui:s `NoticeBanner`) *(1.6.0)*: ikon, rubriken "Ändringar sedan senaste säkerhetskopian", en undertext "N nya transaktioner · senast <datum>" (bara "Senast <datum>" när antalet transaktioner inte ökat, "Ingen säkerhetskopia än" när ingen finns) och en pil; hela banderollen är knappen **Säkerhetskopiera** (namnet för skärmläsaren) *(1.6.0, förut en synlig etikett)* och öppnar Inställningar framskrollad till säkerhetskopieringen. Raden har ingen stängknapp; den försvinner när innehållet åter finns i en kopia (efter en lyckad kopia eller återställning) och visas inte alls utan data. "Ändrat" avgörs av innehållet, inte av att något skrivits: en ändring som tas tillbaka ger ingen påminnelse, och det som bakgrundskörningarna själva skriver (källnycklar, okvitterade bytesförslag) räknas inte. En kopia från före påminnelsen räknas som inaktuell. Raden läses som en sammanhållen knapp av skärmläsaren (UI-3). |
| HEM-13 | Väntar något på ett beslut visar Hem ~~direkt under totalkortet raden **"Att besluta"** i kopparens behållarton (kortens rundning): antalet i ett kopparmärke,~~ *(ändrat i 1.6.0, #266 F3)* överst, före totalkortet, en kopparton **banderoll** (android-ui:s `NoticeBanner`) **"N beslut väntar"** med beslutsikonen, undertexten "N föreslagna · M sålda, väntar på köp · K billigare alternativ" (bara de slag som finns, t.ex. "2 föreslagna · 1 sålt, väntar på köp · 1 billigare alternativ") och en pil. Hela raden är en knapp som öppnar fliken Beslut (NAV-9) och läses av skärmläsaren i ett svep (UI-3). Antalen kommer ur samma lista Byten (BYT-4) som Beslut och flikens märke: Föreslaget (planens förslag) + Sålt + Avgift (billigare alternativ), varken kvitterade i Facit eller överhoppade (HEM-14), och ett sålt byte räknas en gång. Väntar inget visas raden inte. |
| HEM-14 | Varje förslag på Beslut (NAV-9) – byten i bytesplanen (HEM-8) och billigare alternativ (ANA-9) – har två beslut: ~~**Följ**~~ ~~**Registrera säljet**~~ *(namnbyte i 0.69.0)* **Jag har sålt** (konturknapp, uppläses "Registrera sälj: X → Y") och ~~**Avstå**~~ **Hoppa över** (textknapp, uppläses "Hoppa över: X → Y") *(namnbyte i 0.86.0; "avstå" nedan betyder hoppa över)*. ~~**Följ** är samma kvittering som "Genomförd" (SET-5) och utför inget byte; kortet visar därefter "Genomförd", som kan bockas ur så att Följ och Avstå kommer tillbaka, och "Bevaka alternativ" enligt HEM-8.~~ *(ändrat i 0.68.0)* **Följ** utför inget byte: den öppnar säljformuläret förifyllt för förslaget (BYT-2, NAV-4) — även för ett billigare alternativ — och det sparade säljet startar bytet; ingen kvittering sker utan transaktion, och kortet har ingen "Genomförd"-kryssruta (den finns bara i Facit, SET-5). Ett förslag kvitterat i Facit visar varken Följ eller Avstå utan "Bevaka alternativ" enligt HEM-8, och en pågående planrad (BYT-1) erbjuds inte Följ igen. **Avstå** döljer förslaget på Beslut och tar det ur antalet på flikens märke och i Översiktens "N beslut väntar" (HEM-13). Avståendet gäller **fondparet och sorten** (sälj → köp i bytesplanen respektive som billigare alternativ), inte en enskild inspelning, så förslaget kommer inte tillbaka när det spelas in på nytt nästa dag; det omvända bytet är ett annat par och visas, och att avstå ett billigare alternativ döljer inte samma par i bytesplanen eller tvärtom. Ett avstående gäller i **30 dagar** från dagen det gjordes; därefter visas förslaget igen om planen fortfarande ger det, och att avstå igen börjar om de 30 dagarna. Ett genomfört förslag räknas aldrig som avstått. Att avstå från eller ångra ett **planbyte** räknar om planen (HEM-8), som då lämnar paret utanför respektive tar det tillbaka. Längst ned på Beslut visas, när något planbyte är avstått (hämtat ur den senaste inspelningen av paret — raden finns kvar även när planen sedan räknats om utan det; Fonddetaljens antal avstådda, ANA-10, läser samma källa) eller ett billigare alternativ som fortfarande ges är avstått, ~~en hopfälld rad **"Avstådda (N)"** med en förklaring och per förslag en rad med kortets text och **Ångra**~~ *(ändrat i 0.69.0)* en rad per avstått förslag med chipet ~~**Avstått**~~ **Överhoppat** *(0.86.0)*, "Sälj X → Köp Y" och **Ångra**, som visar förslaget igen, i den hopfällda sektionen ~~"Avslutade och avstådda (N)"~~ "Avslutade och överhoppade (N)" (BYT-4) – först planens byten, sedan de billigare alternativen. Att avstå ändrar inte det inspelade förslaget: i Facit (SET-5) räknas det som ett givet men inte följt råd. Ett avstått förslag visas inte heller i Fonddetaljens bytesavsnitt (ANA-10). Avståendena ingår i säkerhetskopian (NFR-1, SET-6) och töms med databasen (SET-1). |
| HEM-15 | Den tomma Översikten (HEM-3) erbjuder tre val: **Bevaka en fond** (fondsöken, NAV-3), **Importera innehav** (importen av innehav) och **Återställ från säkerhetskopia** (säkerhetskopieringen i Inställningar, SET-6). Påminnelsen om säkerhetskopia (HEM-12) står kvar ovanför (0.75.0). |
| HEM-16 | I **ISK/KF** (SET-4) visar totalkortet på Hem (HEM-1) längst ned raden **"Schablonskatt <år>"** med "ca −Z kr" och undertexten "snittunderlag U kr · F kr skattefritt", följd av formeln med årets parametrar ("Schablonskatt = (snittunderlag − F kr) × R × 30 %") och att det slutliga beloppet står i deklarationen (issue #199). Snittunderlaget är innehavets värde vid varje kvartals början plus årets insättningar (köp minus sälj under året, lägst 0), delat med fyra. Kvartalets värde är andelarna före kvartalet × varje fonds senaste kurs på eller före dagen före (föregående bankdag, högst 5 dagar gammal); en passerad kvartalsstart utan sådan kurs ger ingen rad, och ett kvartal som inte börjat än räknas med dagens värde. Schablonräntan R = max(1,25 %, statslåneräntan 30/11 året före + 1 pp); den skattefria nivån F gäller per person över alla ISK, KF och PEPP. Parametrarna per år står på **ett** ställe i koden (`TaxCalc.ISK_PARAMETERS`), i skill `fondmatematik` och i `tools/fondmatte` — ett test fäller bygget om de skiljer sig. För ett år utan parametrar, eller när ett innehavs värde inte går att avgöra, visas raden inte. Golden ur `fondmatte.py isk`. Portföljs totalkort (POR-3) är oförändrat. |
| HEM-17 | **Riskkortets läge och bytenas effekt** (issue #238, `SwitchEffectCalc` i `:core`, golden-värden ur `tools/fondmatte` `switch_effect`): andel per nivå = nivåns klassificerade värde plus likvid på väg (BYT-3) delat med summan av dem — samma nämnare som bytesplanen. Läget är **i linje** när ingen nivå avviker minst `MIN_GAP_PP` (5 procentenheter, samma gräns under vilken planen inte föreslår något); annars **för mycket risk** när det värdeviktade snittet ligger minst `DIRECTION_MIN_LEVELS` (0,25 nivå) över målets, **för lite risk** lika långt under, och däremellan **fel mix** (snittet stämmer men pengarna ligger på fel nivåer). Summan att flytta är planens belopp; sålda byten (likviden räknas redan på målnivån) och genomförda (syns redan i innehaven) räknas inte en gång till. Varje bytes effekt per nivå ("Nivå 5 14 % → 7 %, nivå 2 8 % → 15 %") räknas **kumulativt** — steg n från läget efter steg 0..n−1, eftersom planen är girig och sekventiell; saknar ett steg belopp går varken det eller senare steg att räkna, och ett inspelat belopp större än det som finns kvar på nivån flyttar bara det som finns (även i summan att flytta). Efter sista steget avgörs om planen **når målet** (ingen nivå `MIN_GAP_PP` eller mer från målet). Hem visar läget och summan (HEM-7); effekten per byte visas inte än – Beslut får den i issue #240. |

---

## 8. Analys — nyckeltal och säljsignaler

| ID | Krav |
|----|------|
| ANA-1 | Fonddetalj visar en **Analys**-sektion för fonder som är kvarvarande innehav, med nyckeltal: prisutveckling **i år, 3 månader, 1 år, 3 år och sedan första köp** (kr + %), **CAGR** (årlig snittavkastning sedan första köpet, bara om innehavet är minst ett år gammalt), **GAV** (genomsnittligt anskaffningsvärde per andel, köpavgifter inräknade, TP-15) jämfört med aktuell NAV (kr + %), samt **andel av portföljens totala värde** (%). Räcker inte kurshistoriken för ett nyckeltal markeras just det tydligt som otillräcklig data i stället för att gissas (samma princip som POR-3/POR-5/HEM-2). Periodradernas **procent** är fondens kursutveckling (NAV) under perioden, inte den egna avkastningen; startkursen är den senaste NAV på eller före periodens startdag och får ligga högst 5 dagar före den (`NavCalendar.MAX_NAV_GAP_DAYS`, samma gräns som POR-5) — annars är perioden otillräcklig data, i stället för att mäta från en månader gammal kurs ~~startkursen fick ligga hur långt före som helst~~ *(ändrat i 0.81.1, issue #198)*; slutkursen är senaste NAV på eller före idag, och är den äldre än 5 dagar visar raden "per ÅÅÅÅ-MM-DD" under etiketten ~~slutkursen angavs aldrig~~ *(ändrat i 0.81.1, issue #198)*; **CAGR** räknas mellan de två NAV-dagarna ~~mellan köpdagen och idag~~ *(ändrat i 0.81.1, issue #198)*; **kronorna** är värdeförändringen på de andelar som faktiskt ägts under perioden, dag för dag (POR-5, `PositionValueChangeCalc`), och för "sedan köp" positionens faktiska vinst mot anskaffningsvärdet — samma tal som GAV-raden, så skärmen visar inte två olika "vinster". En period som börjar före köpet (t.ex. "1 år" för en fond köpt för tre månader sedan) visar därför fondens kursutveckling under hela perioden men kronorna bara för tiden andelarna ägts, i stället för otillräcklig data *(ändrat i 0.80.0, issue #214)* ~~kronorna var kursrörelsen × dagens antal andelar, även för "sedan köp"~~ *(ändrat i 0.79.3, issue #193)*. "Sedan köp"-procenten mäter kursrörelsen sedan positionens första köpdag och kan därför skilja sig från vinsten om andelar köpts vid flera tillfällen till olika kurs; raden har en egen utfällbar förklaring som gör den skillnaden tydlig (ANA-5). **Samma nyckeltal och signaler överallt:** "sedan köp" och CAGR utgår från positionens startdatum (POR-6, `Holding.firstPurchaseEpochDay`) på ett ställe (`FundAnalysisCalc.analyzeAll`), och signalerna (S1/S2, S3 mot övriga innehav) räknas på fondens **analyshistorik** — från fondens första transaktion eller tre år (+ 45 dagar, ~~+ tio dagar~~ *(ändrat i 0.80.1)*) bakåt, det som ligger tidigast — med samma fönster på alla skärmar ~~på kurshistoriken sedan fondens första transaktion~~ *(ändrat i 0.80.0, issue #214)*; volatilitet och Sharpe räknas i sitt fasta fönster ur samma analyshistorik (ANA-7) ~~på hela analyshistoriken~~ *(ändrat i 0.80.1, issue #195)*, så Hem (HEM-4), Portfölj (POR-8) och Fonddetalj visar samma siffror och samma signalnivå för samma fond ~~Hem och Portfölj räknade från fondens första transaktion någonsin~~ *(ändrat i 0.79.2, issue #194 — en fond som sålts av helt och köpts igen fick annan "sedan köp", en CAGR över år positionen inte funnits och kunde få annan signalfärg på Hem än i Fonddetalj)*. |
| ANA-2 | Tre säljindikatorer beräknas per innehav, med fasta trösklar (dokumenterade i `FundAnalysisCalc`): **S1** avstånd från högsta NAV senaste 52 veckorna (−10 % gul, −20 % röd), **S2** NAV under 200-dagars glidande medelvärde (gul; fönstret är 200 handelsdagar = **290 kalenderdagar**, ~~200 kalenderdagar~~ *(ändrat i 0.79.4)* – historiken måste nå 290 dagar bakåt, annars otillräcklig data; samma snitt som diagrammets snittlinje, ANA-14), **S3** innehavets 3-månadersutveckling minst 5 procentenheter sämre än snittet för övriga innehav (gul). Indikatorerna räknas på fondens analyshistorik (ANA-1), som når tre år bakåt även för en nyss köpt fond: S1 och S2 beräknas så snart fondens kurs finns 52 veckor respektive 290 dagar bakåt, oavsett när fonden köptes ~~historiken räckte först när innehavet var 52 veckor respektive 290 dagar gammalt~~ *(ändrat i 0.80.0, issue #214)*. Räcker inte historiken för en enskild indikator markeras den som otillräcklig data och ingår inte i statussummeringen (ANA-4). |
| ANA-3 | Indikatorerna (ANA-2) summeras till en **status** — röd om någon indikator är röd eller minst två är gula, gul om minst en är gul, annars grön — visad som en statusbanner (färg + rubrik + triggertexter, aldrig färg ensam, jfr UI-3; sedan 1.9.4 ett vanligt kort med 22 dp hörn och nivåns färg i pricken, förut ett tonat kort med 12 dp) ovanför kurshistoriken i Fonddetalj. Där statusen bara är en prick (Innehavs rader, Översiktens analyskort, Fonddetaljs märken och signalrader) läser skärmläsaren nivåns namn, t.ex. "Säljsignal: Bör ses över" *(1.9.3)*. ~~Språket är alltid neutralt ("värt att se över"/"bör ses över") — appen ger aldrig finansiell rådgivning ("sälj").~~ *(borttaget, issue #59 — appen ger nu konkreta råd i ett separat kort, se ANA-9; statusbannerns egna etiketter är oförändrade)* |
| ANA-4 | En indikator (ANA-2) eller ett nyckeltal (ANA-1) utan tillräcklig kurshistorik markeras tydligt som otillräcklig data och exkluderas ur statussummeringen (ANA-3) i stället för att tystas ner eller gissas — samma princip som HEM-2/POR-5/IMP-2/SLD-2. Det gäller också en period vars startkurs ligger för långt före startdagen (lucka i kurscachen, ANA-1) *(0.81.1, issue #198)*. Saknar *alla* tre indikatorer data visas en neutral "otillräcklig kurshistorik"-text i stället för en färgad banner. |
| ANA-5 | Varje beräknad säljindikator (ANA-2) och varje nyckeltal (ANA-1) i Analys kan **fällas ut** med en klartextförklaring på svenska av vad måttet betyder och uttryckligen vad det *inte* betyder (t.ex. att ett fall från toppen inte i sig är ett skäl att sälja). Delas via den återanvändbara `ExpandableInfoRow` (`ui/components/`, regel 4). Bara indikatorer med tillräcklig data visas (ANA-4). ~~Språket är aldrig ett köp-/säljråd (jfr ANA-3).~~ *(borttaget, issue #59 — se ANA-9)* |
| ANA-6 | Fonddetalj visar en **neutral kontexttext** härledd ur analysen (`AnalysisGuidance`, ett rent domänlager som `FundAnalysisCalc`) som sätter signalerna i sammanhang för en nybörjare — t.ex. att kursen ligger under toppen men fortfarande över GAV, eller att en djup nedgång kan tala för att låta tiden verka snarare än att agera — samt en kort **ordlista** ("Så funkar analysen": NAV, GAV, CAGR, glidande medelvärde, avstånd från topp, tidshorisont, ränta-på-ränta, volatilitet, Sharpe-kvot). Saknar analysen beräknad status (otillräcklig data, ANA-4) visas ingen kontexttext. ~~Språket är alltid förklarande, aldrig rådgivande (ANA-3).~~ *(borttaget, issue #59 — se ANA-9)* |
| ANA-7 | Analys visar två **riskmått** per innehav, beräknade ur NAV-historiken med fasta konstanter (dokumenterade i `FundAnalysisCalc`): **volatilitet** (annualiserad standardavvikelse på dagsavkastningar, ×√252) och **Sharpe-kvot** ((annualiserad avkastning − fast riskfri ränta 0 %) / volatilitet). Båda räknas i ett **fast fönster bakåt från senaste kurs** ur fondens analyshistorik (ANA-1): **3 år** om historiken har en kurs på eller före den dagen och fönstret är tillräckligt tätt, annars **1 år** på samma villkor, annars otillräcklig data (ANA-4) — oberoende av hur länge fonden ägts och av hur lång historik skärmen laddat, så att måtten går att jämföra mellan fonder. Tillräckligt tätt betyder att kursen närmast före startdagen ligger högst **5 dagar** före den, att inget glapp mellan två kurser i fönstret är längre än **31 dagar**, och att minst **60 %** av fönstrets förväntade handelsdagar (≈ 252 × år, alltså 454 för 3 år och 152 för 1 år) finns som dagsavkastningar; ett mest glest eller håligt treårsfönster får därmed aldrig etiketten "3 år". Analyshistorikens marginal (ANA-1, 45 dagar) gör att treårsfönstret ryms även när senaste kursen är några veckor gammal. Fönstret står i etiketten ("Volatilitet (3 år)", "Sharpe-kvot (1 år)"). Bara kurspar högst **5 kalenderdagar** isär räknas som en dagsavkastning (helg plus helgdag, t.ex. påsk); längre luckor i kurshistoriken hoppas över i volatiliteten i stället för att räknas som en enda, för stor dag. Sharpe-kvotens avkastning är fönstrets **totala kursutveckling i årstakt** ((NAV sist / NAV först)^(365,2425 / dagar) − 1, samma årslängd som CAGR), så att en rörelse över en överhoppad lucka inte tappas. Är volatiliteten 0 (ingen kursrörelse i fönstret) visas Sharpe som "Ej definierad (ingen kursrörelse)" i stället för otillräcklig data (ingen division med noll). Sharpe-kvotens förklaring säger att riskfri ränta är satt till 0 %, så kvoten blir något högre än i fondbolagens egna siffror. ~~Måtten räknades på hela kurshistoriken skärmen laddat (sedan fondens första transaktion, från 0.80.0 på hela analyshistoriken), varje par av kurspunkter räknades som en handelsdag oavsett lucka, Sharpe-kvotens avkastning var dagsavkastningarnas medel × 252 och ~60 dagsavkastningar (~3 månader) räckte~~ *(ändrat i 0.80.1, issue #195 — måttet berodde på hur länge användaren ägt fonden, och luckor i kurscachen överskattade volatiliteten upp till √5)*. Måtten visas via delade `PeriodRow`/`ExpandableInfoRow` med utfällbar förklaring och ordlisttermer (ANA-5/ANA-6). ~~Neutralt språk, aldrig rådgivning (ANA-3).~~ *(borttaget, issue #59 — se ANA-9)* Inget nytt persisterat fält (härlett ur befintlig kurshistorik). |
| ANA-8 | En fjärde signal, **vinstsignal (S4)**, flaggar när ett innehavs orealiserade vinst mot GAV är minst **+50 %** (fast tröskel, dokumenterad i `FundAnalysisCalc`). Till skillnad från S1–S3 (ANA-2) är det ingen risksignal — den deltar **inte** i den sammanslagna statusen (ANA-3) och visas med en egen markering (`ProfitTakeBadge`, `ui/components/`, regel 4), skild från risk-trafikljuset, eftersom paletten (UI-1) redan har både den gula och gröna nivåfärgen upptagna. Otillräcklig data (samma gate som GAV-nyckeltalet, ANA-1) visar ingen signal (ANA-4). ~~Aldrig ett köp-/säljråd (ANA-3).~~ *(borttaget, issue #59 — se ANA-9)* issue #26. |
| ANA-9 | Fonddetalj föreslår för ett kvarvarande innehav **billigare, likvärdiga alternativ** — appens första rådgivande funktion (se ANA-3/ANA-5/ANA-6/ANA-7/ANA-8). En kandidat visas bara vid **identisk taggmängd och samma indexstatus** som innehavet (TP-21), **strikt lägre totalavgift** och ISIN-verifierad köpbarhet hos Handelsbanken (`FundNameMatcher`, samma princip som `ImportFundMatcher`, TP-13/issue #45) — rankad på **årsbesparing i kronor** (avgiftsskillnad × innehavets nuvarande värde, `FeeComparisonCalc`, `domain/usecase/`). Köpbarheten verifieras budgeterat (högst tre kandidater visas, högst tio prövas) och asynkront — jämförelsen blockerar aldrig Fonddetalj. Innehav utan ISIN, utan metadataträff eller utan känd avgift visar "kunde inte jämföras" (ANA-4-principen); inga kvalificerade alternativ visar ett lugnt "redan bland de billigaste" i stället för ett tomt kort. Kortet anger uttryckligen vad jämförelsen omfattar (avgift vid identisk exponering, inte innehav/avkastning/risk) och vad den inte gör. Resultatet (billigaste alternativets ISIN och avgift, plus jämförelsedatum — aldrig ett kronbelopp) persisteras på fondens `fund_metadata`-rad (Room 8→9, `cheapestAlternativeIsin`/`cheapestAlternativeFee`/`comparisonResolvedAtEpochDay`) varje gång jämförelsen körs, vilket driver portföljens samlade besparingspotential på Hem (HEM-6, issue #61). Samtliga **visade** alternativ sparas på fondens metadatarad (Room 13→14, `shownAlternativeIsins`, rangordnade som i kortet) och spelas in som förslag i facit (`SuggestionRecord` med `kind = FEE`, SET-5, issue #91/#93) — med samma NAV-utgångsläge som bytesplanens rader, men avseende **hela** positionen (ett avgiftsbyte byter andelsklass/fond, det storleksbestäms inte till ett gap som HEM-8:s byten). Varje alternativ får en egen rad, inte bara det billigaste: de är varandras alternativ och vilket som helst kan vara det användaren byter till — spelades bara det översta in gick de övriga aldrig att kvittera. Inspelningen görs av bakgrundsskanningen (`FundPriceUpdateWorker.scanComparisons`) för **alla** innehav med ett sparat jämförelseresultat, oavsett vem som räknade fram det, och är budgeterad per körning (störst innehavsvärde först). Den får uttryckligen **inte** hänga på omskanningens TTL-urval: Fonddetalj kör samma jämförelse vid varje skärmöppning och stämplar `comparisonResolvedAtEpochDay`, så just de fonder användaren tittar på blev då permanent överhoppade och kvitteringen dök aldrig upp för dem (issue #93). Ett råd spelas in för att det **gavs**, inte för att det råkade räknas om. Saknas endera fondens NAV spelas den raden **inte** in — utfallet mäts mot just de kurserna, och en rad som aldrig kan utvärderas skulle ändå räknas som ett givet råd; övriga alternativ spelas in ändå. Dedupspärren per dygn nycklas på sorten, så ett riskplansbyte och ett avgiftsbyte för samma fondpar aldrig blockerar varandra. De inspelade alternativen visas också på Beslut som rader med chipet **Avgift** i listan Byten (NAV-9, BYT-4) med Registrera säljet och Avstå (HEM-14), följer samma livscykel som planens byten (Registrera säljet → Sålt → Köpt) och räknas i flikens märke och i Översiktens "N beslut väntar" (HEM-13). Beslut räknar aldrig om jämförelsen: det visar den senaste inspelningen per fondpar, och bara när den är högst 7 dygn gammal (samma gräns som bytesplanen, HEM-8), innehavets senaste jämförelse fortfarande visar alternativet, och båda fondernas avgift och risknivå är kända och alternativet fortfarande är billigare – annars visas det inte (ANA-4-principen). Besparingen räknas på innehavets värde vid inspelningen; saknas värdet visas ingen besparing. Alternativen visas oavsett kontotyp, liksom på Fonddetalj. Har användaren följt ett alternativ visas det som genomfört tills en nyare inspelning av samma par ersätter det. |
| ANA-10 | Fonddetalj **leder med bytesbeslutet** (issue #85): under märkningarna överst (säljsignal-status ANA-3 + risknivå UI-10; fondnamnet står i toppraden, NAV-2) och den neutrala kontexttexten (ANA-6) ligger ett bytesavsnitt som samlar båda källorna appen har till ett bytesförslag för fonden — riskprofilens inspelade bytesplan (HEM-8) i **båda** riktningarna ("Byt till X" när fonden är säljkandidat, "Byt hit från Y" när den är köpkandidat, rangordning ur `planIndex`) och de billigare, likvärdiga alternativen (ANA-9). Varje förslag är en utfällbar rad (`ExpandableInfoRow`) med namn, risknivå och det tal som avgör (bytesbelopp respektive årsbesparing); utfälld visar den motiveringen och jämförelsediagrammet (ANA-11). Finns inget förslag anges **varför** — fonden ägs inte, eller planen kräver ISK/KF och en avvikelse mot målfördelningen — aldrig en tom yta. Analysens nyckeltal (ANA-1/ANA-7), signalförklaringarna (ANA-5) och ordlistan (ANA-6) ligger **hopfällda** i delade `ExpandableSection` under diagrammet. Fortfarande ingen åtgärdsknapp: appen genomför aldrig ett byte. ~~Ett förslag ur bytesplanen kan **kvitteras som genomfört** direkt på fondkortet (samma delade `FollowedToggleRow` och samma inspelade rad som Hem och Facit skriver mot, SET-5) — kvitteringen ligger utanför den utfällbara raden, så den går att göra utan att först fälla ut jämförelsen (issue #90). Efter kvitteringen erbjuds "Bevaka alternativ" (ANA-12) på samma villkor som på Hem — fondkortet och Hem startar samma bevakning av samma byte, aldrig två (issue #114). Sedan issue #91 kan även **varje visat billigare alternativ** (ANA-9) kvitteras — men bara det som har en inspelad rad att skriva mot.~~ *(ändrat i 0.68.0)* Ett förslag ur bytesplanen har **Följ** direkt på fondkortet, utanför den utfällbara raden så att det går utan att först fälla ut jämförelsen (issue #90): Följ öppnar säljformuläret förifyllt (BYT-2, samma som på Beslut, HEM-14) och kvitterar ingenting utan transaktion; ett förslag kvitterat i Facit (SET-5) eller redan pågående (BYT-1) har ingen Följ, och ett kvitterat erbjuder "Bevaka alternativ" (ANA-12) på samma villkor som på Beslut — fondkortet och Beslut startar samma bevakning av samma byte, aldrig två (issue #114). Även **varje visat billigare alternativ** (ANA-9) har Följ — men bara det som har en inspelad, inte kvitterad rad att registrera säljet för. Listan räknas om live vid varje skärmöppning medan inspelningen sker i bakgrundsskanningen, så ett alternativ som just dykt upp saknar rad; då visas **ingen** Följ för raden, aldrig en knapp som tyst inte kopplar till något (ANA-4-principen). Ett förslag användaren avstått från på Beslut (HEM-14) – ett byte ur planen eller ett billigare alternativ, men aldrig ett redan kvitterat – visas inte i bytesavsnittet; avsnittet säger i stället ~~"N förslag du avstått från visas inte här. Ångra under Avstådda på fliken Beslut."~~ "N förslag du hoppat över visas inte här. Ångra under Avslutade och överhoppade på fliken Beslut." *(0.86.0)*, och ett avstått byte ger inte texten om att planen inte föreslår något. |
| ANA-11 | Ett utfällt bytesförslag (ANA-10) visar ett **jämförelsediagram** med innehavets och den föreslagna fondens kursutveckling i samma `FundLineChart` (regel 4 — komponenten utökades med flera serier, ingen ny diagramvariant), **indexerade till 100** vid periodens första gemensamma dag (`ChartSeriesNormalizer`, `domain/usecase/`); rå NAV går inte att jämföra mellan två fonder på en gemensam y-axel. Har kandidaten kortare historik beskärs jämförelsen till den gemensamma perioden och märks som **delvis** (samma princip som HEM-2/ANA-4). Kandidatens kurshistorik hämtas **först när förslaget fälls ut** (ett nätverksanrop per kandidat, TP-14) och hålls bara i minnet — den skrivs aldrig till kurscachen, som är sanningen om bevakade fonder. Går den inte att hämta sägs det ut i stället för att ett tomt diagram ritas. |
| ANA-12 | Ett fondbyte är två handlingar med dagar emellan: säljen går ut, likviden landar T+1–T+3, och först då fattas köpbeslutet. Skärmen **Pågående byte** täcker den perioden (issue #114). Den startas av **säljtransaktionen** ("Bevaka alternativ" på säljraden i Händelser, SLD-5, eller bytesväljaren i formuläret och PDF-importen, BYT-2) med säljdag och likvid ur transaktionen och en koppling till den (`sellTransactionId`, BYT-1), eller ur ett **kvitterat** bytesförslag utan känd transaktion (HEM-8/ANA-10 — först efter kvitteringen; erbjuds den innan bytet gjorts mäter den dagar då pengarna låg kvar), och bär säljfond, säljdag, belopp, vald målnivå med filtret *Bara indexfonder* (ANA-13) och "dag N av X", där X är bevakningstiden (SET-8). Det finns **en** bevakning per säljtransaktion oavsett startväg; för en bevakning utan känd transaktion gäller samma fond och säljdag som nyckel. Skärmen **leder med jämförelsen**: säljfonden och samtliga bevakade alternativ i **ett** diagram (delade `FundLineChart`, regel 4 — samma flerserie-läge som ANA-11, indexerat till 100 vid periodens första gemensamma dag), följt av rubriken "Sedan säljdagen · nivå N" (med filtret "· indexfonder", ANA-13) och en rad per alternativ med namn, risknivå (`RiskBadge`, UI-10), avgift och det tal beslutet hänger på: **utvecklingen sedan säljdagen** i kr och % via delade `PeriodRow`. Nollpunkten är kandidatens NAV på säljdagen, ankrad en gång när historiken hämtas och därefter sparad (`navAtStart`) — den kan inte återskapas i efterhand, eftersom kandidaten per definition inte ligger i kurscachen (ANA-11). Saknas kurs den dagen ankras **första kända dagen efter** (aldrig före: en kurs från dagen innan hade mätt en utveckling som delvis skedde i den sålda fonden) och raden märks som delvis. Kandidathistoriken hämtas vid skärmöppning och hålls **bara i minnet**, aldrig i kurscachen (ANA-11); en kandidat vars historik inte går att hämta visas utan utveckling och med orsaken utskriven, aldrig som 0 % (ANA-4-principen), och försvinner aldrig ur listan. Appen genomför **fortfarande aldrig ett byte**: "Köpte den här" öppnar köpformuläret förifyllt, och det sparade köpet stänger bevakningen som köpt på köpdagen med köptransaktionen som koppling (`buyTransactionId`, BYT-2); ett köp registrerat i formuläret eller importen med valet *avslutar bevakning X* gör detsamma. Avslutet sätter `followed` på källförslaget **bara** när det faktiskt var den föreslagna fonden som köptes — facit (SET-5) mäter följda råd, och ett byte till något annat är inte rådet som följdes. Ett andra avslut skriver aldrig över det första. En bevakning som legat orörd längre än bevakningstiden (SET-8, standard 30 dygn sedan 1.0.0; ~~`WATCH_TTL_DAYS` (14 dygn)~~ *(ändrat i 1.0.0, issue #244)*) stängs som **utgången** av bakgrundskörningen; en stängd bevakning **raderas aldrig**, den bär vad användaren faktiskt gjorde och ingår därför i backup-kontraktet (NFR-1). |
| ANA-13 | Bevakningens alternativ (ANA-12) kommer från två håll: appen fyller listan **en gång** med de bäst rangordnade köpkandidaterna på bevakningens målnivå — samma pool och samma rangordning som bytesplanens köpkandidat (`FundMetadataRepository.findSwitchCandidates`, HEM-8: översta kvartilen på 12-månadersavkastning, därefter lägst avgift), högst `AUTO_CANDIDATES` (3) — och användaren kan lägga till egna ur Fondsök upp till taket `MAX_CANDIDATES` (5). **Målnivån väljs på skärmen** i kortet *Köp på risknivå* under säljkortet — sju nivåchips 1–7 (android-ui:s `ChoiceChips`, bock på den valda; ~~säljfondens egen nivå med en ram~~ *(ändrat i 1.10.0)*), en förklaringsrad — med riskprofil, när vald nivå är den profilen saknar mest på, "Nivå N: din riskprofil har X procentenheter för lite där" (gapet räknat som förvalet, med bytets egen likvid på ingen nivå, avrundat till hela procentenheter) följt av ~~var säljfondens ram ligger~~ "Säljfonden ligger på nivå N" *(1.10.0)*, och när en annan nivå är vald "Vald nivå N. Riskprofilen saknar mest på nivå M" — texten påstår aldrig att nivån *förvaldes*, eftersom bevakningen inte bär vem som valde den; utan profil, eller utan underviktad nivå, vilken nivå appen föreslår fonder på och vilken som är säljfondens — och strömbrytaren *Bara indexfonder* (delade `SwitchRow`); kortet visas bara medan bevakningen är öppen: förvald som i SLD-5/BYT-2 efter riskprofilen, ur ett förslag planradens nivå. Att välja en annan nivå sparar den, tar bort appens förslag och **behåller de handplockade**, och hämtar förslag på den nya nivån en gång per val — efter de handplockade, upp till taket, utan fonder som redan bevakas; ett svar för en nivå eller ett filter som hunnit ändras läggs aldrig till, och samma nivå igen gör ingenting. Valet **Bara indexfonder** begränsar appens förslag till indexfonder på nivån, med samma flöde: förslagen byts, de handplockade ligger kvar. Källan har inget filter för indexfonder och ger 20 fonder per sida sorterade på 1-årsavkastning, så med filtret bläddras nivån (högst fem sidor) tills det finns indexfonder nog att pröva — annars hade tomläget sagt att det saknas indexfonder som bara låg längre ned. Nivå och filter sparas på bevakningen, ingår i säkerhetskopian (SET-6) och går inte att ändra på en stängd bevakning; likviden räknas på den valda nivån (BYT-3). Taket är både en kostnads- och en beslutsgräns: varje kandidat är ett historikanrop mot en odokumenterad källa (TP-14) varje gång skärmen öppnas, och tio fonder är ingen jämförelse utan en ny sökning (samma beteenderesonemang som `MAX_SWITCHES_PER_PLAN`). Saknar bevakningen målnivå förväljs den när skärmen öppnas — samma förval som i SLD-5, med säljfondens risknivå uppslagen i metadatacachen först och källan vid behov — och sparas på bevakningen, bara där nivån saknas (en befintlig skrivs aldrig över), varefter förslagen hämtas; ger förvalet ingen nivå hämtas **inga** förslag alls — en gissad nivå hade gett alternativ på fel risk (ANA-4-principen). Går riskprofilens förslag inte att räkna (t.ex. utan nät) sparas **ingen** nivå — reserven hade annars blivit kvar för gott på ett tillfälligt fel — och tomläget erbjuder **Försök igen**, som räknar om förslaget. Är listan tom säger tomläget vilken av tre orsaker det gäller: risknivån för säljfonden är okänd, ingen av de bästa fonderna på nivån gick att köpa hos Handelsbanken — med filtret påslaget i stället *Inga köpbara indexfonder på nivå N* med uppmaningen att stänga av filtret, välja en annan nivå eller lägga till egna —, eller köpbarheten gick inte att kontrollera — bara det sista erbjuder **Försök igen**, som kör samma förslagshämtning en gång till. Omfyllning sker annars bara vid byte av nivå eller filter, eftersom den både kostar en källfråga per gång och kan byta ut de alternativ användaren just tittade på. En fond som redan bevakas i samma byte, eller säljfonden själv, erbjuds aldrig. Fondsöks katalogträffar saknar ofta ISIN (TP-21); går det inte att slå upp sägs det ut i stället för att en rad läggs till som aldrig kan visa någon utveckling. Bara **handplockade** alternativ går att ta bort — med **Radera** (felfärg) på kortet eller svep åt vänster, och båda frågar först ("Radera <fond>?") *(1.11.0)* — att plocka bort ett av appens förslag hade sett ut som ett val men bara dolt vad planen faktiskt föreslår. |
| ANA-14 | Fonddetaljs kursdiagram (en ensam kurva i kronor, TP-12) visar alltid **200-dagarssnittet** som en extra linje: för varje kurspunkt medelvärdet av kurserna under de 200 handelsdagarna (**290 kalenderdagar**) fram till och med den dagen *(ändrat i 0.79.4)*, ~~medelvärdet av kurserna under de 200 kalenderdagarna~~, samma snitt som S2 (ANA-2). Snittet räknas ur fondens analyshistorik (ANA-1, upp till tre år före köpet, för en bevakad fond utan köp tre år bakåt) medan kurvan visar tiden sedan första köpet (utan köp det senaste året), så också en nyss köpt fond och en kort period (1 mån) har en snittlinje från sin första punkt *(ändrat i 0.80.0, issue #214)* ~~Snittet räknas ur hela den laddade kurshistoriken (sedan första köpet)~~; en dag vars historik inte når 290 dagar bakåt får ingen punkt, och räcker historiken inte för någon dag visas varken linje eller förklaring (ANA-4). Linjen är **prickad** i dämpad färg utan yta — skild från kurslinjen (heldragen med yta) och jämförelsens streckade kopparlinje (ANA-11). Under diagrammet en förklaring med två rader: **Kurs** och **200-dagarssnitt**, var och en med sin linjesymbol och senaste värdet i kr till höger (tabulära siffror). Y-axeln rymmer både kurs och snitt, och diagrammets beskrivning för skärmläsare nämner snittets senaste värde (UI-3). Jämförelsediagram (ANA-11/ANA-12) och avkastningskurvan på Hem (HEM-9) visar inget snitt. *(0.66.0)* |
| ANA-15 | I **depå/AF** (SET-4) visar Fonddetaljs bytesavsnitt (ANA-10), där det annars står att bytesplanen inte föreslår något, texten "Riskprofilens bytesplan ges bara i ISK/KF. I en depå kostar ett byte skatt på vinsten:" och två rader (issue #199): **"Skatt om du byter allt"** med "ca −Z kr" = max(0, värde − kvarvarande anskaffningsvärde enligt genomsnittsmetoden) × 30 % och undertexten "vinst X kr × 30 %", samt **"Skatt per 10 000 kr som byts"** = 10 000 × vinstandelen av värdet × 30 %. Visas för ett innehav med känt värde; utan det står bara "Riskprofilens bytesplan ges bara i ISK/KF." — i depå/AF står aldrig att planen "inte föreslår något". Beräkningen i `TaxCalc.switchTax`, golden ur `fondmatte.py depa --value --cost`. |
---

## 9. Byten (livscykel)

| ID | Krav |
|---|---|
| BYT-1 | Ett fondbyte är **ett objekt med livscykel**, byggt på bevakningen (ANA-12): **Föreslaget** → (säljtransaktion) → **Sålt, väntar på likvid** → (köptransaktion) → **Köpt**; från Föreslaget kan det bli **Avstått** (HEM-14), från Sålt **Avbrutet** (användaren) eller **Utgånget** (bevakningstiden, SET-8, bakgrundskörningen). Tillstånden **härleds**, ingen tillståndskolumn finns: Föreslaget = planrad utan öppen bevakning; Sålt = öppen bevakning startad ur förslaget — samma inspelade rad eller samma fondpar i en tidigare inspelning (planraden är då *pågående* på både Beslut och Fonddetalj, erbjuds inte som "Sälj X" igen och räknas inte på flikens märke eller i Översiktens "N beslut väntar" — bevakningen är redan räknad, ett byte är ett; en fristående bevakning av säljfonden, SLD-5, märker inte raden); Köpt/Avbrutet/Utgånget = bevakningens avslut; Avstått = avståendet i HEM-14. Bevakningen bär kopplingen till säljtransaktionen som startade den och köptransaktionen som stängde den; kopplingen är okänd (null) för bevakningar från före 0.67.0 och för bevakningar startade utan transaktion, aldrig ett påhittat id. Säljkopplingen sätts av "Bevaka alternativ" i Händelser (SLD-5) och av bytesväljaren vid sälj (BYT-2); "Bevaka alternativ" ur ett förslag (Beslut, Fonddetalj) startar bevakningen **utan** transaktion med dagens datum och dedupar på fond + dag. Köpkopplingen sätts av bytesväljaren vid köp och av "Köpte den här", som går via köpformuläret (BYT-2); en bevakning stängd utan transaktion har `buyTransactionId` null. Det finns **en** bevakning per säljtransaktion oavsett startväg. Tas transaktionen bort (TRX-2) nollas kopplingen; bevakningen ligger kvar. Kopplingen ingår i säkerhetskopian (NFR-1). |
| BYT-2 | Transaktioner skrivs av **en** väg (`RecordTransaction`) — formuläret (TRX-1), PDF-importen (IMP-6) och Excel-importen (IMP-5) — så att bytets livscykel aldrig kan gå vid sidan av. Varje transaktion bär användarens svar på **bytesväljaren**; appen gissar aldrig utöver förvalen. Vid **sälj**: *Inget byte*, *Fristående bevakning* (som SLD-5: verklig säljdag, likvid = belopp − avgift, förvald målnivå efter riskprofilen eller annars säljfondens egen risknivå, och koppling till säljet) eller *för planrad N* (bevakningen startas ur raden med radens målnivå och raden blir pågående, BYT-1; finns raden inte längre startas den fristående; från Följ på ett billigare alternativ, ANA-9, erbjuds och förväljs det förslaget på samma sätt). Vid **köp**: *Inget byte* eller *avslutar bevakning X* (stängs som köpt på **köpdagen** med köptransaktionen som koppling; förslaget markeras som genomfört bara när fonden var den föreslagna, SET-5). **Förval:** sälj av säljfonden i exakt en öppen planrad förväljer raden, annars "Inget byte" — flera rader ger inget förval; köp av en bevakad kandidat eller den föreslagna fonden i den **enda** öppna bevakningen förväljer avslut; annars ges inget förval när något finns att koppla till — även ett köp av en annan fond frågas om, utan beloppsheuristik — och utan bevakning att koppla till är "Inget byte" förvalt och frågan utelämnas. Ett köp före säljdagen eller mot en utgången bevakning erbjuds aldrig som avslut. Spara är släckt tills en fråga utan förval besvarats. I PDF-importen väljs per rad, sälj före köp, och ett köp kan avsluta den bevakning en säljrad i samma import startar; Excel-importen har ingen väljare. Finns en öppen bevakning utan känd transaktion av säljfonden, samma eller en **annan** dag inom ± bevakningstiden (SET-8), frågas användaren om säljet är det bytet (frågan är då obligatorisk): ja kopplar bevakningen i samma skrivning som säljet och tar likviden ur det — från en annan dag flyttas säljdagen till säljets och kandidaternas nollpunkt ankras om, kandidaterna, även de egna, ligger kvar; nej sparar enligt valet. En koppling som hade gjort bevakningen utgången på säljdagen erbjuds inte, och i importen kopplas en bevakning av högst en säljrad. Hann bevakningen kopplas eller avslutas av något annat sparas säljet utan koppling och det sägs ut (formuläret stängs inte, texten står överst i formuläret och Spara släcks; importens kvitto räknar dem). Valet *Fristående bevakning* eller *för planrad N* kopplar en okopplad bevakning av samma fond och dag utan fråga (SLD-5) — för en planrad bara om bevakningen saknar förslag (den tar då över raden och målnivån) eller startats ur just den raden; en bevakning ur ett annat förslag lämnas och en ny startas ur raden. Följ på Beslut och Fonddetalj öppnar säljformuläret förifyllt (fond och typ låsta, dagens datum, senaste kurs, andelar ur förslagets belopp) och "Köpte den här" köpformuläret — ingen kvittering sker längre utan transaktion därifrån; Facits kryssruta är kvar som manuell rättning. Ett sälj av en fond utan ISIN kan inte bevakas men sparas. Efter varje transaktion räknas planen om (HEM-8, BYT-3). Ett sälj äldre än bevakningstiden (SET-8) får bara "Inget byte" i väljaren och startar ingen bevakning *(1.0.0, issue #244)*. |
| BYT-3 | Bytesplanen (HEM-8) räknar **likvid som väntar på köp** som värde på bevakningens målnivå — i nivåns vikt och i portföljens total — så ett gap som redan är finansierat av ett sälj inte fyller ett nytt sälj; likviden kan aldrig säljas. Räknas bara för öppna, inte utgångna bevakningar med känt belopp, känd målnivå och en säljtransaktion som finns — en bevakning ur ett förslag utan transaktion räknas inte, och en vars sälj tagits bort (TRX-2) inte heller. Köp **sedan säljdagen** i en bevakad kandidat, i förslagets köpfond eller i en fond på målnivån förbrukar likviden (köpets belopp inklusive avgift); ett köp förbrukas högst en gång totalt, äldsta bevakningen först, så likviden aldrig dubbelräknas mot innehaven — den kan däremot räknas för lågt (ett köp större än resten förs inte vidare), vilket på sin höjd ger ett förslag för ett gap som redan är fyllt. Likviden räknas på bevakningens **valda** målnivå (ANA-13): när användaren byter nivå på Pågående byte, eller en saknad nivå fylls i, räknas planen om (filtret *Bara indexfonder* påverkar inte likviden och ger ingen omräkning). Omräkningen efter transaktioner (BYT-2) hämtar bara inaktuella kurser och begärs en gång per import. |
| BYT-4 | Beslut visar varje byte på **en** rad i listan **Byten** (NAV-9) med ett tillståndschip – text på tonad behållare, tillståndet alltid i text (UI-3): ~~**Föreslaget** (ett byte i bytesplanen, primärbehållare), **Avgift** (ett billigare alternativ, ANA-9, tertiärbehållare), **Sålt · dag N av 14**~~ *(ändrat i 0.86.0)* **Sänker risken · steg N** / **Höjer risken · steg N** (ett byte i bytesplanen, efter om köpfondens nivå är lägre eller högre, "Byte · steg N" vid samma nivå; primärbehållare), **Sparar avgift · samma risk** *(ändrat: ~~"påverkar inte risken"~~ klipptes i chipet)* (ett billigare alternativ, ANA-9, tertiärbehållare), **Sålt · dag N av X · välj köpfond** (öppen bevakning, ANA-12, koppar; X är bevakningstiden, SET-8 — ~~14~~ *(ändrat i 1.0.0)*), **Köpt d MMM** (t.ex. "Köpt 7 okt", vinstton), **Avbrutet**, **Utgånget** och ~~**Avstått**~~ **Överhoppat** (ytvariant). Varje råd visas som sin **följd**: ett planbyte har rubriken "Säljfond → Köpfond, belopp" och effekten per risknivå efter steget (med en decimal som riskkortets staplar, "Nivå 5 41,0 % → 33,0 %, nivå 2 9,0 % → 17,0 %.", ur `SwitchEffectCalc`s kumulativa steg, HEM-17; "Flyttar pengar från nivå 5 till nivå 2." när effekten inte kan räknas), avgiftsändringen när den är minst 0,005 procentenheter och, för ett senare steg medan ett tidigare är öppet, "Gör steg N först."; ett billigare alternativ har "Samma sorts fond, 1,20 % → 0,20 % i avgift. Ca 1 840 kr/år.". Varje förslagsrad har en **infoknapp** (BYT-5). Föreslaget och Avgift har ~~**Registrera säljet**~~ **Jag har sålt** (öppnar säljformuläret förifyllt, BYT-2) och ~~**Avstå**~~ **Hoppa över** (HEM-14); ett förslag kvitterat i Facit visar i stället "Bevaka alternativ" (HEM-8) när säljfonden inte redan bevakas. Sålt visar ~~"Säljfond → välj köpfond", likviden som väntar ("18 400,00 kr väntar på likviden", utelämnas när beloppet är okänt), antalet bevakade alternativ, "Bäst sedan säljdagen: fond +1,8 %"~~ *(ändrat i 0.86.0)* "Säljfond → ?", likviden som väntar ("18 400 kr väntar.", utelämnas när beloppet är okänt), "Bäst hittills: fond +1,8 %" ur cachade kurser ("Ingen utveckling uppmätt än" när inget alternativ är utvärderat, ANA-4-principen) och ~~**Öppna bevakningen**~~ **Välj köpfond**. En öppen bevakning vars källförslag är en planrad eller ett billigare alternativ – samma inspelade rad eller samma fondpar – **ersätter** förslagsraden (en rad per byte~~, ursprunget "Bytesplan · byte N" eller "Billigare alternativ"~~); en fristående bevakning visas som Sålt~~ med ursprunget "Eget sälj"~~ *(ursprunget borttaget i 0.86.0)*. Ordning: Sålt, planens förslag i planens ordning, billigare alternativ. Köpt, Avbrutet och Utgånget visas i den hopfällda sektionen ~~"Avslutade och avstådda (N)"~~ **"Avslutade och överhoppade (N)"** *(0.86.0)* lika många dagar som bevakningstiden (SET-8; ~~**14**~~ *(ändrat i 1.0.0)*) efter stängningen, därefter bara i Facit; en öppen bevakning äldre än bevakningstiden som ännu inte stängts visas där som Utgånget. Sektionen förklarar "Avslutade byten visas här i X dagar, sedan i Facit. (X = bevakningstiden, SET-8) Ett överhoppat förslag hålls borta i 30 dagar." och har per rad chipet och "Säljfond → köpt fond" (eller "→ inget köp registrerat"), med **Ångra** bara på överhoppade. "N väntar på dig", flikens märke och Översiktens "N beslut väntar" (HEM-13) räknar Föreslaget + Avgift + Sålt ur samma lista, utan kvitterade förslag. |
| BYT-5 | **Infokortet** (issue #240): infoknappen (utropstecken i cirkel, uppläses "Mer om fonderna: X → Y") på ett förslag på Beslut (BYT-4) öppnar ett bottenark (`AppBottomSheet`, android-ui — Material3:s `ModalBottomSheet` används aldrig direkt) med chipet, "Du säljer för N kr." och effekten som på raden, köpfondens **faktakort** (`FundFactsCard`: märket "Vårt förslag", risk "N av 7", avgift per år, senaste året färgat som vinst/förlust, typ och fondbolag; ett saknat värde står som "okänt", aldrig 0, ANA-4-principen) med skälet till valet, och upp till **tre alternativ** (`FundFactsRow`: namn, "Risk N av 7 · typ", avgift och senaste året) med en förklaring av kolumnerna. För ett planbyte är alternativen de sparade kandidaterna för förslaget (HEM-8, #239) i rangordning utom den valda; för ett billigare alternativ de andra visade billigare alternativen till säljfonden (`shownAlternativeIsins`, ANA-9) utom köpfonden. Inga alternativ ger en text i stället för en tom lista. Arket läser bara cachen — metadatan ur metadatacachen, aldrig nätet — och laddas först när det öppnas. Footern har **Stäng** och, när förslaget kan registreras, **Jag har sålt X** (samma som radens knapp, HEM-14). |
| BYT-6 | **Notis när ett beslut väntar** (issue #311, med SET-11 på): bakgrundskörningen (TP-5) läser efter en lyckad planskanning samma källa som Beslut, flikmärket och "Att besluta" (`PendingDecisionsSource`) och visar **högst en notis per dag**, i prioritetsordning: **Bevakningen går snart ut** ("N dagar kvar att välja köpfond.", 3 dagar kvar med i dag inräknad), **Pengar väntar på köp** ("Du sålde för N dagar sedan. Välj köpfond.", efter 3 dagar) och **Nytt förslag i Fonder** ("N beslut väntar.", N = flikmärkets antal). Varje bevakning aviseras högst en gång per sort — efter "går snart ut" kommer inte "pengar väntar" för samma — och varje förslag (fondpar) högst en gång. Notisen innehåller **aldrig fondnamn eller belopp**, eftersom den syns på låsskärmen. Ett tryck öppnar fliken Beslut. En kanal, "Beslut". Regeln är en ren funktion i `:core` (`DecisionNoticePlanner`). Depå och AF har inga bytesförslag och får bara bevakningsnotiserna. Notisen visas också när kursuppdateringen misslyckats men planen räknats på cachen, så en bevakning som går ut aviseras även när källan är nere. Förslag som väntade redan när Notiser slogs på räknas som nya: första körningen kan säga "N beslut väntar." om dem. En avstängd kanal i telefonens inställningar räknas som att notiser inte får visas, så inget loggas som sagt. Ett tryck som startade appen följer inte med när appen öppnas igen från Senaste. |

---

## Följdkrav (planerade — se GitHub-issues)

Inga öppna följdkrav i backup-kedjan: Google-inloggningen (TP-6) byggdes i issue #106 och
molnbackupen (TP-7 steg 2, SET-7) i issue #110. Konsolstegen för båda — Firebase-projekt,
SHA-1 för debug- och releasenyckeln, medgivandeskärm och Drive API — är dokumenterade i
[docs/GOOGLE-SETUP.md](docs/GOOGLE-SETUP.md), tillsammans med releasesigneringen; beroendena är
deklarerade i versionskatalogen men avsiktligt inte inkopplade, eftersom `google-services`-pluginet
fäller bygget så länge `app/google-services.json` saknas.

## Historik

- **Belopp utan ören från 1 000 kr (ej släppt):** "412 860,00 kr" blir "412 860 kr" överallt utom i formulärets fält och på kurser per andel (**UI-20**). Mats beslut 4 i planen för en nybörjarvänligare app, 2026-12-02.
- **Notiser (ej släppt, #311):** appen kan säga till när ett beslut väntar – en bevakning som snart går ut, pengar som väntat på köp eller ett nytt förslag – högst en notis per dag, utan fondnamn och belopp, av som förval (**SET-11**, **BYT-6**). Valet ingår i säkerhetskopian (**SET-6**, **NFR-1** oförändrad formatversion).
- **Småfel i text och siffror (ej släppt):** kursen i transaktionsformuläret (och andelar/kurs i importen) skrivs med decimalkomma, minst två och högst sex decimaler ("325,00", inte "325.0"; `SwedishNumberFormat.formatPrice`), liksom kursdiagrammets kursaxel ("332,89") och antalet andelar i Händelser och importlistorna (TRX-1). Kapade texter kortas: bevakningstiden i Inställningar visar bara talen "14/30/60/90" (brödtexten säger dagar) (SET-8), Beslutschipet "Sparar avgift · samma risk" (BYT-4), formulärtiteln vid registrering från Följ är "Säljet"/"Köpet". Manifestets kommentar om Auto Backup beskriver komplementet, inte ett provisorium (NFR-1).
- **Snabbare under huven (#314):** Översikt, Innehav och Fonddetalj räknade portföljen på huvudtråden, 11–25 ms per uppdatering redan på en dator, och importen läste PDF:en där. Nu räknas allt på en bakgrundstråd (**NFR-7**), PdfBox laddas först vid första importen i stället för vid varje appstart (**TP-16**), och handelsdagskalendern känner svenska röda dagar, så att appen inte väntar på en kurs som aldrig sätts (**TP-17**). Inget synligt ändrat.
- **Börshandlade fonder (#304):** TP-14 förutsatte att Avanzas fondsök täcker allt som går att följa via ISIN; det ger inga ETF:er (`IE00BMFKG444` gav tomt svar 2026-12-02). Nya TP-22 och POR-11: ETF:er via Avanzas allmänna sök, bara noteringen i kronor, avgiften angiven för hand och märkt i HEM-5.
- **Samma textstorlek i de delade korten (1.11.5):** fondfaktakortet (`FundFactsCard`, `FundFactsRow`) och analyskorten i Fonddetalj (`AnalysisStatusBanner`, `AnalysisGuidanceCard`) låg utanför förbudslistan och hade kvar `bodyMedium`/`titleSmall`/`titleMedium` när skärmarna gick till `AppTheme.typography` i 1.11.1, så de hade mindre text än raderna runt omkring. Nu `body`/`itemTitle` som skärmarna. Inget krav-ID ändrat.
- **Förbudslistan som ReseApotekets (1.11.1, #280 F):** feature-koden tar textstilen ur `AppTheme.typography` (regel 4); 14 texter går från `bodyMedium`/`titleSmall` (14 sp) till `body`/`itemTitle` (16 sp), samma roll som motsvarande text på andra skärmar. Riskprofilens procentfält en tredjedel av raden, Fondsöks bock bibliotekets ikon, `material-icons-extended` borttaget. Förbudslistan stoppar det ReseApotekets gör plus `ToggleButton` och `Icons.`.
- **Radera en rad som i de andra apparna (1.11.0, #280 D):** Händelsers rad på android-ui 3.9.0:s `Foldout(delete)`: Radera sist i det utfällda, svep åt vänster, samma dialog, inget långtryck (TRX-2, UI-16). Pågående bytes handplockade alternativ raderas med Radera eller svep och frågar först (ANA-13). Följer android-ui #118.
- **Förklaringsraderna på bibliotekets läge (1.10.1, #280 E):** `ExpandableInfoRow` sparar inte längre sitt utfällda läge själv; android-ui:s `Foldout` med eget läge gör det (UI-3, UI-9 oförändrade). Granskat och kvar i Fonder: `PeriodRow` (ingen egen layout, bara kr/%-formatering och vinst/förlust-ton till `ValueRow`), `ApproxTaxRow` (skattens format), `ValueAsOfRow` (NAV-datumet), `FollowedToggleRow`, `ImportCompleteDialog` och `copyableFundName` (Fonders texter, flera anrop) – att lösa upp dem hade gett samma kod på flera ställen (regel 4). Ingen synlig ändring.
- **Dra ned och spara med prickar (1.9.5, #277):** dra-ned-indikatorn var den vågiga formen och syntes också vid automatiska uppdateringar, och sparaknappen hade en snurra. Nu är båda Kodhäst-prickarna (android-ui 3.2.0), och dra-ned-indikatorn syns bara när man själv drar (**UI-11**, **UI-19**, **NAV-6**).
- **Sista skillnaderna mot ReseApoteket och Dagboken (1.9.4):** laddningen (ramens `AppLoading` och importens `LoadingDialog`) är Kodhäst-prickarna i stället för den formskiftande indikatorn (`dotLoading`), tillståndsmärkena (risknivå, vinstläge, Besluts chip, fondfaktans märke) är helt rundade i stället för 10 dp (`smallTile`; UI-13 sa felaktigt 8 dp), och statusbannern i Fonddetalj är bibliotekets kort (22 dp, djupet) i stället för ett rått Material 3-kort med 12 dp hörn (**UI-12**, **UI-13**, **UI-17**, **ANA-3**). Nu skiljer bara färger och typsnitt.
- **Säljsignalens gula och prickens text (1.9.3):** den gula nivån var kopparaccenten, som i båda temana låg nära förlustens rödbruna – gul och röd prick gick knappt att skilja åt. Nu en egen bärnstensfärg (**UI-1**). Pricken (`StatusDot`) hade ingen text, så nivån bars bara av färgen på Innehav och Översikt; nu läses "Säljsignal: <nivå>" (**ANA-3**, **UI-3**).
- **Fondsöks val går till skärmen under (1.9.2):** referensfonden (**HEM-10**) och ett bevakat alternativ (**ANA-13**) som väljs i Fondsöks valläge sparades av valskärmens egen ViewModel, som rensades när skärmen stängdes direkt efter valet. En sparning som först slog upp fondens ISIN kunde då avbrytas, och felet (ISIN saknas, högst fem alternativ) hamnade på en ViewModel ingen skärm visade. Nu lämnas valet till Inställningar respektive Pågående byte, vars ViewModel sparar det och visar felet; ett val som ännu inte tagits emot överlever en rotation. Inget nytt synligt beteende utöver att felen nu syns.
- **Komponentgalleriet från biblioteket (1.9.1, #266 F7):** Fonders debug-galleri (Inställningar → Komponenter; sedan 1.10.0 avatarmenyn → Komponentgalleri) var en egen skärm som ritade en kopia av bibliotekets komponenter. Nu är det android-ui:s `ComponentGallery` med Fonders egna delar som `appSections` (belopp och andelar, kort/märken/val, analys och dialog, diagram), så att biblioteket och Fonder visar samma exempel av samma delar (**UI-13**). Release-bygget påverkas inte. Avvikelserna från android-ui som flytten (F1–F6) lämnade kvar, alla avsiktliga tills biblioteket ändras: diagrammets sex perioder är **chips på två rader**, inte segment (sex segment klipper det valda, UI-12); typen i ett förifyllt formulär från Följ är ett **låst fält** (`SelectField` med `enabled = false`); ~~en bortplockad bevakning visar ramens "Kunde inte hämta uppgifterna" eftersom `EntityDetailScreen` saknar egen felrubrik (NFR-6, ANA-12); `SelectField` läser inte upp `supportingText` (BYT-2).~~ *(rättat i 1.9.7 med android-ui 3.8.0: `errorTitle` och stödraden som läses)* `RiskCard` finns inte i galleriet – den kräver ett helt `RiskSummary`.
- **Facit, Pågående byte och importerna på bibliotekets ramar (1.9.0, #266 F6):** de sista skärmarna utan ram ritade egen lista, eget tomt och fel (`CenteredState`) och fick toppraden av navigationen (`SubPage`). Nu står Facit och importerna på android-ui:s listram (Facits förslag som hopfällbara rader i gruppen "Förslagen", fördelningen per horisont och plats i planen hopfälld i summeringskortet; importernas filval som ramens tomma läge och raderna som kort i en grupp, importknappen fast under listan) och Pågående byte på detaljramen; transaktionsformulärets "Inga bevakade fonder" är listramens tomma läge. En bevakning som inte finns visas som ramens läsfel utan "Försök igen", med sin egen text. Snurrorna (`CardTitleRow`, `WorkingIndicator`, `working` i `FundLineChart`) är borta (UI-19), Besluts och Facits kort har bibliotekets standardluft (`flushCardStyle` borta), och den kända dubbletten `ComparisonChart` är ett delat diagram i `ui/diagram/`. Inga beteenden för data eller beräkningar ändras (SET-5, ANA-11, ANA-12, IMP-4, IMP-6, NFR-6, UI-8).
- **Val, fält och hopfällbart från biblioteket (1.8.0, #266 F5):** Fonder hade egna kopior av `ChoiceChipRow`, `ConnectedChoiceButton`, `SelectField`, `LoadingDialog`, `ExpandableSection`, ett eget urklippsmodifierare och tillståndshjälpare i `ui/common`. Nu är valen android-ui:s `AppSegmentedChoice` (tema, kontotyp, bevakningstid, Händelsers filter, Köp/Sälj) och `ChoiceChips` (riskenkäten och diagrammets sex perioder, som bryts på flera rader i stället för att klippas), fältet `SelectField`, väntedialogen `LoadingDialog`, sektionerna `Foldout`, och fondnamnet kopieras med `copyOnLongPress` (**UI-12**, **UI-13**, **UI-16**, **UI-19**, **TRX-3**). `ExpandableInfoRow` är kvar som ett skal på `Foldout` med sparat läge och `onExpand`. Typen i ett förifyllt formulär från Följ visas som ett låst `SelectField`, eftersom segmentvalet saknar `enabled`. Tillståndshjälparna kommer från `ui-common` med `AppErrors` som felmappare. Ingen datamodell, backup eller beteende i beräkningar ändras.
- **Översikt, Innehav och Beslut på bibliotekets ramar (1.6.0, #266 F3):** de tre flikarna ritade egna listor med kort, snurror per kort och egna påminnelserader. Nu står Översikt och Beslut på android-ui:s detaljram och Innehav på listramen, i flikläge med Kodhäst-sidhuvudet; korten är bibliotekets sektionskort, påminnelserna banderoller, raderna värderader och andelarna staplar (android-ui 3.1.0). Mats beslut: en laddningsindikator i stället för en snurra per kort – ett kort utan värde säger "Hämtar …" (**NAV-6**, **NAV-7**, **NAV-9**, **HEM-12**, **HEM-13**, **POR-5**, **POR-8**, **POR-9**, **UI-5**, **UI-13**, **NFR-6**).
- **Kodhäst-igenkänningen (1.1.0, #252):** apparna fick avsändaren Kodhäst i sak 2026-11-14. Fonder höjer android-ui till 1.1.0 och slår på signaturen sist i Inställningar (**SET-9**), ordmärket på startskärmen, hästen i tomma lägens ikonruta och prickarna före avsnittsrubriker utan ikonruta, plus två kopparprickar i appikonen (**UI-17**, **UI-12**). Prickarna som laddning står av: Fonder behåller sin formskiftande laddning.
- **Nytt kodpaket (1.0.1, #253):** koden heter `se.kodhast.fonder` och hämtar android-ui 1.0.0 (`se.kodhast.ui`) från Kodhast. Appens id `se.partee71.fonder` står kvar, startikonen bär det gamla namnet genom ett alias, och databasen, backupen och inloggningen är orörda. Kursuppdateringen i bakgrunden köas om när appen öppnas första gången efter uppdateringen. Inget synligt beteende ändras.
- **Fondnamnet i Fonddetaljs topprad kopierbart (1.0.0, #248):** namnet överst i Fonddetalj var det enda fondnamnet utanför Transaktioner som inte gick att kopiera, eftersom toppraden ägs av android-ui. android-ui 0.10.0 ger toppraden `titleModifier`, och Fonddetalj sätter `copyableFundName` där (**UI-16**).
- **Bevakningstid går att välja (1.0.0, #244):** "Bevaka alternativ" på ett sälj äldre än 14 dagar öppnade Pågående byte, som stängdes igen efter en sekund — bevakningen var utgången redan när den startades. Nu erbjuds knappen bara för sälj inom bevakningstiden, och tiden väljs i Inställningar (14/30/60/90 dagar, standard 30, **SET-8**, **SLD-5**, **BYT-2**, i säkerhetskopian **NFR-1**).
- **Kopierbara fondnamn (0.87.0, #245):** fondnamn gick inte att kopiera, t.ex. för att söka på en alternativ fond hos banken. Nu kopierar ett långtryck namnet på alla ställen där en fond visas för sig (**UI-16**).
- **Enklare Beslut (0.86.0, #240):** Beslut visade en profilrad, tillståndschip som "Föreslaget" och en omräkningsknapp; det var svårt att se vad ett råd gjorde. Nu riskkortet (delat med Översikten, med Ändra mål) överst, varje råd som sin följd per risknivå med chip som "Sänker risken · steg 1", infokortet med fondens fakta och upp till tre alternativ (**BYT-5**), dra ned i stället för knappen och orden Jag har sålt / Hoppa över / Överhoppat (**NAV-9**, **BYT-4**, **HEM-8**, **HEM-13**, **HEM-14**, **ANA-10**, **UI-11**). Del 3 av #237.
- **Alternativen sparas per förslag (0.85.0, #239):** planskanningen hittade flera köpbara fonder per risknivå men sparade bara den valda. Nu sparas upp till tre alternativ per förslag med fondens fakta (**HEM-8**), i backup-kedjan (**NFR-1**); Room 21→22 med tabellen `suggestion_candidates`. Ingen synlig ändring än — infokortet kommer i #240.
- **Riskkort med målstreck (0.84.0, #238):** Hems riskkort (**HEM-7**) visade två staplar per nivå och inget besked om vad läget betydde. Nu en stapel per nivå med målstreck, läget i en mening och summan bytesplanen flyttar, räknat i `SwitchEffectCalc` (**HEM-17**) med golden-värden ur fondmatte. Fördelningen tar med likviden som väntar på köp (BYT-3), som planen redan gjorde; källan `PortfolioRiskSource` delas med Beslut (#240). Del 1 av #237.
- **Uppskattat datum syns och går att rätta (0.83.0, #222):** innehavsimportens uppskattade
  inköpsdatum (**IMP-2**) sparades som om det vore känt. Nu markeras det på transaktionen
  (`dateEstimated`, med i säkerhetskopian, **NFR-1**/**SET-6**), Händelser visar "· uppskattat datum"
  på raden och förklaringen och **Rätta datum** i den utfällda raden (**TRX-9**); en rättning tar bort
  markeringen.
- **Entydigt uppskattat inköpsdatum (0.82.1, #200):** **IMP-2** och **IMP-1** valde den kurspunkt
  i kurshistoriken som låg närmast snittkursen och markerade den säker vid ≤ 7 % avvikelse, även
  när kursen passerat nivån flera gånger. Nu väljs den senaste dagen inom toleransen, oberoende av
  sortering, och datumet är säkert bara när alla träffar ryms i 30 dagar; annars markeras det osäkert.
- **Skatten syns (0.82.0, #199):** skatt visades ingenstans. Nu visar Hem årets schablonskatt i
  ISK/KF (**HEM-16**), Händelsers årskort den ungefärliga skatten på årets vinst efter kvittning och
  schablonintäkten i depå/AF (**TRX-8**, **TRX-4** utökat) och Fonddetalj vad ett byte kostar i
  skatt i depå/AF (**ANA-15**). **SET-4** nämner att kontotypen styr skatten. Beräkningen i `TaxCalc`.
- **Periodrader utan gammal startkurs (0.81.1, #198):** **ANA-1** och **ANA-4** lät en period
  mäta från den senaste kursen före startdagen hur gammal den än var, och slutkursen var senaste
  NAV oavsett datum. Nu: startkursen högst 5 dagar före startdagen (annars otillräcklig data,
  även för momentum-medlet 3 mån), slutkursen senaste NAV på eller före idag med "per <datum>"
  när den är äldre än 5 dagar, och CAGR mellan de två NAV-dagarna. Golden `perioder.json` (`3m` för fond A).
- **Facit på samma dag och per horisont (0.81.0, #197):** **SET-5** tog ett enkelt snitt över
  förslag med olika ålder och jämförde säljfondens och köpfondens kurs från olika dagar. Nu mäts
  båda fonderna på samma dag (utgångsdagen sparas som `navEpochDay`, databasversion 20), och
  summeringen är träffandel och kronor, med procent bara per horisontband (över 6 månader i årstakt).
  **NAV-9** räknar kronorna på samma sätt.
- **Riskmåtten i ett fast fönster (0.80.1, #195):** **ANA-7** räknade volatilitet och Sharpe på
  hela analyshistoriken (före 0.80.0 sedan fondens första transaktion) och lät varje par av
  kurspunkter vara en handelsdag. Nu: 3 år bakåt från senaste kurs, annars 1 år, annars
  otillräcklig data, och ett fönster väljs bara om ankaret ligger högst 5 dagar före start, inget glapp
  överstiger 31 dagar och minst 60 % av handelsdagarna finns; bara kurspar
  högst 5 dagar isär i volatiliteten; Sharpe-täljaren är fönstrets totala utveckling i årstakt;
  fönstret i etiketten och riskfri ränta 0 % sagd i Sharpe-förklaringen. **ANA-1** säger nu att
  riskmåtten har eget fönster, och analyshistorikens marginal är 45 dagar i stället för 10. Golden `tools/fondmatte/riskfonster.json`.
- **Analysens historik (0.80.0, #214):** **ANA-1**, **ANA-2**, **ANA-14** och **TP-18** antog att
  analysen räknas på kurshistoriken sedan fondens första transaktion och att en bevakad fond utan
  köp bara behöver en färsk kurs. Signalerna, snittlinjen och riskmåtten handlar om fondens kurs:
  historiken läses och hämtas nu från första transaktionen eller tre år bakåt, det som ligger
  tidigast. "Sedan köp", GAV, CAGR, periodradernas kronor, diagrammets "Allt" och avkastningskurvan
  på Hem utgår fortfarande från köpet.
- **Fonddetalj på detaljramen (0.78.0, #174):** **NAV-2** antog en topprad med rubriken "Fond" och
  fondens namn överst i innehållet, och att innehållet visades med diagrammets snurra medan fonden
  lästes. Nu står namnet i toppraden och laddningen mitt på ytan. **NFR-6**: Fonddetaljs läsfel har
  ramens rubrik "Kunde inte hämta uppgifterna" i stället för "Kunde inte visa innehållet", och en
  fond som inte finns längre sägs ut i stället för att visas som en fond utan kurshistorik.
- **Knappar, kort, rader och avsnittsrubriker från android-ui (0.77.0, #174):** **UI-13** utökad med
  listrader, märken, avsnittsrubriker och avdelare. **NAV-9**: profilraden står på två rader och "N väntar på dig" i en
  pill i avsnittsrubriken, vars väntesnurra följer **NAV-6**.
- **Fält och dialoger från android-ui (0.76.0, #174):** Datumfältet använde plattformens
  datumväljare och visade `2026-10-20`; beslutet från #78 att undvika Compose-väljaren rivs upp.
  **UI-13**: datumet står på svenska ("tis 20 okt 2026") och väljaren är Material 3:s, som står kvar
  efter en rotation (UI-9). Textfält, dialoger och strömbrytarrader har bibliotekets utseende.
- **Målnivå i efterhand (0.70.0, #149):** **SLD-5** sade att inget nätverksanrop görs för att fylla
  en saknad målnivå, och **ANA-13** att en bevakning utan nivå aldrig får förslag. Det gäller nu
  bara starten: nivån slås upp när bevakningen öppnas och sparas, och tomläget säger varför listan
  är tom.
- **Byten B – väljaren i formulär och import (0.68.0, #144):** **BYT-3** gällande (likviden på väg
  i planen, omräkning efter varje transaktion). **BYT-2**: bytesväljaren i formuläret och PDF-importen
  — förval enligt få regler, annars en obligatorisk fråga med släckt Spara; en bevakning från en
  annan dag kopplas bara efter ja. **NAV-4**: formuläret får väljaren och ett förifyllt läge
  ("Registrera säljet" från Följ, "Registrera köpet" från "Köpte den här"). Antagandet från 0.67.0
  rivs upp igen: **HEM-14**/**ANA-10** — Följ kvitterar inte längre utan öppnar säljformuläret, och
  "Genomförd"-kryssrutan finns bara kvar i Facit (**SET-5**); **ANA-12** — "Köpte den här" går via
  köpformuläret och sätter `buyTransactionId`. **IMP-6**: sälj före köp och väljare per rad; ett köp
  kan avsluta bytet en säljrad i samma import startar. Raderna för 0.67.0 nedan står kvar som historik.
- **Byten A – transaktionerna driver bytet (0.67.0):** nytt avsnitt **9. Byten** (BYT-1–BYT-2;
  BYT-3 planerad till #144). Bevakningen bär säljtransaktionen och en sparad transaktion går via en
  enda skrivväg — men rör i sig inget byte än (väljaren kommer i #144). Ett tidigare antagande rivs
  upp: "följt" i **SET-5** var detsamma som att trycka Följ *innan* något köpts; nu sätts det av
  "Köpte den här" som stänger bytet (ANA-12), och Följ/Facits kryssruta är en manuell rättning.
  **HEM-8** tar hänsyn till avstådda par och räknas om efter Avstå/Ångra — men **inte** efter
  transaktioner, som först kräver likviden på väg (#144); en begärd omräkning hämtar inte längre
  alla kurser, bara inaktuella — bara "Räkna om bytesplanen" och Facits dra-ned forcerar;
  **HEM-14**:s "Avstådda (N)" hämtas ur den senaste inspelningen per par, inte ur den visade planen.
  **SLD-5**/**ANA-12**: en bevakning per säljtransaktion, inte per (fond, dag); en okopplad bevakning
  samma dag kopplas, en utgången blockerar som förut, inget annat gissas. **TRX-2** och **NFR-1**
  utökade med kopplingen.
- **Skärmdumpsjämförelse i CI:** **NFR-2** utökad – `build-and-test` kör `verifyRoborazziDebug` i
  stället för `testDebugUnitTest` (samma tester, en körning, jämförelsen påslagen) med 0,1 %
  pixeltolerans i `captureLightAndDark`; vid fel laddas diffbilderna upp som artifact
  (`screenshot-diffs`, 7 dagar). Inget synligt beteende ändrat, ingen persisterad data.
- **Nytt flöde steg 3c – Händelser som en lista (0.62.0):** Sålda fonder är inte längre en egen
  skärm. Nya kravrader **TRX-3** (filtret Alla/Köp/Sälj) och **TRX-4** ("Realiserat resultat i år").
  **TRX-1** raden visar datum, namn, typ och belopp med tecken; andelar och kurs i den utfällda delen.
  **SLD-1–SLD-5** flyttade till Händelsers säljrader: resultatet i undertexten och osäkert markerat i
  text redan i hopfällt läge (SLD-2), totalen i säljfiltrets kort (SLD-3), detaljer och "Bevaka
  alternativ" i den utfällda raden (SLD-4/SLD-5). **NAV-5** länken Sålda fonder struken;
  **ÖV-9/TP-15/POR-1** pekar på Händelser.
- **Nytt flöde steg 3b – fliken Beslut (0.61.0):** Ny kravrad **NAV-9** (fliken Beslut) och
  **HEM-13** ("Att besluta" på Översikten). Två tidigare beslut rivs upp: bytesplanen (HEM-8) och
  kortet för pågående byte (**HEM-11**, struken) ligger inte längre på Hem utan på Beslut, och
  påminnelsen om säkerhetskopia (**HEM-12**) står inte längre överst utan under
  avkastningsdiagrammet, enligt Översiktens mockup. **SET-5/NAV-7/NAV-8:** Facit är en skärm i
  stacken, inte längre fliken Beslut.
- **M3 Expressive steg 3a – flikrad och plusmeny (0.60.0):** Nya kravrader **NAV-7** (flytande
  flikrad, Inställningar bakom ikonen på Översikt, bakåt till Översikt), **NAV-8** (plusmenyn) och
  **UI-14** (navigeringens delade komponenter). **NAV-1** fyra flikar: Översikt, Innehav, Beslut
  (tills vidare Facit) och Händelser; **NAV-5** Sålda är ingen flik utan en länk från Händelser;
  **NAV-3/NAV-4** fondsök och transaktionsformuläret öppnas från plusmenyn i stället för var sin
  flytande knapp; **NAV-6/UI-8** chromet är flikens rubrikrad och `AppTopBar`. Nya delade
  `AppFloatingToolbar`, `AppFabMenu`, `AppTopBar`/`AppTabHeading` och en tonad `AppIconButton`;
  `ui-forbidden.txt` förbjuder `NavigationBar`, `FloatingActionButton` och `TopAppBar` i feature-kod.
  Alla rutter och argument är oförändrade (Inställningar och Sålda har samma rutter som förut).
  Märket på Beslut byggs i steg 3b. Ingen persisterad data ändrad.

- **M3 Expressive steg 2b – delade knappar, kort, fält och dialoger (0.59.0):** Ny kravrad **UI-13**.
  Skärmarna anropar inte längre Material 3 direkt: nya delade `AppCard`, `AppButton`/`AppIconButton`,
  `AppTextField`, `AppDialog`/`ConfirmDialog`/`LoadingDialog`, `CheckRow` (som `FollowedToggleRow` nu
  bygger på), `ItemRow` och `ProgressBar`, alla med skärmdump i ljust och mörkt. Importernas två
  likadana väntedialoger är en, Köp/Sälj väljs i knappgruppen (`ChoiceChipRow`), och bekräftelsen
  vid radering har en knapp i felfärgen. `ui-forbidden.txt` förbjuder nu även knappar, ikonknappar,
  textfält och dialoger i feature-kod, och regel 4-baslinjen i `ui-allowlist.txt` är tom (19 → 0
  rader). Kvar till steg 3: toppraden, `Scaffold`, plusknappen och navigeringsraden. Ingen
  persisterad data ändrad.

- **Manuell säkerhetskopia med påminnelse:** Ny kravrad **HEM-12** (påminnelseraden överst på
  Hem). **SET-7** och **TP-7**: den dygnsvisa molnbackupen struken — kopian till Drive och fil tas
  på begäran, och kortet visar senaste kopia med mål. Uppgraderade installationer avregistrerar
  det gamla periodiska jobbet vid appstart. Ny delad komponent `ReminderRow`. Ny enhetsmetadata i
  DataStore (senaste kopia: datum, mål, fingeravtryck, antal transaktioner) – medvetet utanför
  backup-kontraktet; backup-formatet är oförändrat.

- **Verkstads-PR:en – regel 4 och JVM-UI-tester:** Ny kravrad **NFR-5** (enhetlighetskontrollen).
  Dagbokens kontroller portade: `UiConsistencyTest` (Konsist) mot `ui-forbidden.txt`, hooken
  `regel4-check` och `cpdCheck` (PMD CPD), med baslinjer för befintliga brott (19 rader i
  `ui-allowlist.txt`) och kopior (66 filuppsättningar i `config/cpd-baseline.txt`). Robolectric
  och Roborazzi infrastruktur plus första Compose-testet i JVM (`EmptyStateTest`); skärmdumpsreferenser
  spelas in i ett senare steg. Inget synligt beteende ändrat, ingen persisterad data.

- **Uppdatering låg tre skärmar bort (#119):** Ny kravrad **UI-11** (dra ned för att uppdatera på
  de sex skärmar som visar hämtad data), **SET-2**:s "Uppdatera nu"-knapp struken och **TP-17**
  omskriven — den forcerade körningen finns kvar, den startas bara där datan syns i stället för
  under en inställningsrubrik. Delad `PullToRefreshContainer` (regel 4) och ett `refresh()` per
  ViewModel som återanvänder skärmöppningens egen kodväg. Ingen ny persisterad data.

- **Korten sa inte att de väntade (#118):** **NAV-6** utökad från chromets ensamma
  bakgrundsindikator till en väntesnurra per kort och per diagram, bunden till just de jobb som
  skriver kortets data. Körstatusen är därför mängdbaserad (`BackgroundWork`,
  `FundPriceRefreshScheduler.observeRunningWork`) i stället för ett enda booleskt "något kör" —
  annars hade en molnbackup snurrat fondkorten och snurran slutat betyda något. Två nya delade
  komponenter (`CardTitleRow`, `WorkingIndicator`) plus `working` i `FundLineChart`; två kort som
  saknade rubrik (Hems utvecklingskort, avgiftskortets total) fick en, eftersom snurran behöver en
  rad att sitta i som inte är den där beloppet ligger (UI-6). Rubrikraderna gjorde också korten
  några dp högre, vilket slog ut Hems riskkortstester: kortet är sista `item {}` i en `LazyColumn`
  och komponerades inte längre inom testviewporten. Hem fick därför den `testTag` UI-5 föreskriver
  för just det (`HEM_LIST_TEST_TAG`, samma mönster som Portfölj/Facit/Pågående byte) — testerna
  vilade tidigare på att korten råkade rymmas. Ingen ny persisterad data — allt härleds ur
  pågående arbete.

- **Bytet slutade där rådet gavs (#114):** Nya rader **ANA-12** (skärmen Pågående byte),
  **ANA-13** (kandidaturvalet), **HEM-11** (kortet på Hem) och **SLD-5** (fristående start ur
  en säljrad); **HEM-8**, **ANA-10** och **NFR-1** utökade. Room 14→15 med två nya tabeller,
  `switch_watches` och `switch_watch_candidates`, båda i backup-kontraktet.

  1. **Ett byte är två handlingar, inte en.** Appen kunde föreslå ett byte (HEM-8) och ta emot
     kvitteringen att det gjorts (SET-5) — men däremellan ligger T+1–T+3 dagar då likviden inte
     är framme och köpbeslutet ännu inte är fattat. För den perioden fanns ingen yta alls, och
     rådet var prissatt mot den dag det gavs.
  2. **Ett förslag är en fond, beslutet gäller flera.** Bytesplanens köpkandidat är *en* fond.
     I praktiken vägs ett par likvärdiga mot varandra innan likviden binds. Kandidaterna kommer
     därför ur samma pool och samma rangordning som planens egen (ANA-13) men visas som ett urval
     att välja **ur**, kompletterat med användarens egna, med ett tak på fem.
  3. **Nollpunkten kunde inte skjutas upp.** Utvecklingen ska mätas från säljdagen, men en
     kandidat är en fond appen aldrig ägt och ligger inte i kurscachen (ANA-11) — kursen just den
     dagen går inte att hämta i efterhand. Den ankras därför en gång vid första hämtningen och
     sparas (`navAtStart`), vilket är hela skälet till att bevakningarna är användardata och
     ingår i backup-kontraktet i stället för att vara härledd cache.
  4. **Kvitteringen får inte påstå mer än den vet.** Ett köp av en *annan* fond än den föreslagna
     sätter inte `followed` på förslaget: facit mäter följda råd, och ett byte till något annat är
     inte rådet som följdes. Bevakningen bär `boughtIsin`, så utfallet går att mäta senare — men
     att spela in det som ett eget råd i facit är ett eget issue, inte en bieffekt av det här.
  5. **Ett gammalt läge är fel på ett sätt gammal cache inte är.** Samma princip som
     `PLAN_TTL_DAYS`: en bevakning som legat orörd i mer än 14 dygn beskriver inte längre något
     som finns, och stängs som utgången av bakgrundskörningen. Den raderas aldrig — den bär vad
     användaren faktiskt gjorde.

- **Procenten överst hade ingen historik och ingen måttstock (#96):** Nya rader **HEM-9**
  (avkastningskurva som tredje kort) och **HEM-10** (indexjämförelse som skuggportfölj).
  Ingen schemaändring, ingen ny persisterad användardata.

  1. **En siffra utan väg dit.** Totalkortet visade "+12,4 %" och periodkortet tre
     punktmätningar (HEM-1). En portfölj som legat still på +12 % i ett halvår och en som just
     återhämtat sig från −8 % såg exakt likadana ut. Kurvan är samma mått som siffran, räknat om
     per NAV-dag — inte ett nytt avkastningsbegrepp bredvid det gamla, vilket ett regressionstest
     mot `PortfolioCalc.totalGainLossFraction` håller fast vid.
  2. **Alternativkostnaden saknades helt.** HEM-5/HEM-6 säger vad avgifterna kostar, men appen
     kunde inte svara på om de egna fondvalen var värda dem. Skuggportföljen lägger *samma*
     kassaflöden i en indexfond: delade insättningsdagar gör skillnaden mellan kurvorna till ett
     svar på just den frågan, i stället för en artefakt av när pengarna sattes in. En rå
     indexkurva bredvid hade jämfört ett kassaflödespåverkat mått med ett som inte är det.
  3. **Ingen indexdata finns — bara fond-NAV.** Referensen är därför en indexfond som proxy, och
     det är också det ärligare alternativet: en fond man kunnat köpa, med sin avgift redan i
     kursen, snarare än ett teoretiskt index utan kostnader. Fonden namnges alltid (UI-3).
  4. **Valet sparas, för att kurvan inte ska rita om sig själv.** Ett urval som härleds vid varje
     läsning kan byta fond så fort källans katalog ändras, och hela jämförelsehistoriken hade
     ändrats utan att något hänt i portföljen. `benchmarkIsin` är härledd cache — samma kategori
     som `fundFilterVocabulary` — och ligger därför utanför backup-kontraktet (NFR-1). Den dagen
     användaren själv får välja blir det ett annat, genuint fält som ska in i kontraktet.
  5. **Kurvorna nollställs mot den visade perioden (efterjustering).** Först ritades två
     ackumulerade avkastningar sedan respektive start rakt av, och i en enmånadsvy blev det två
     parallella band på olika höjd — portföljen på +45 %, indexfonden på +75 % — där periodens
     faktiska skillnad inte gick att läsa. Båda nollställs nu vid periodens första gemensamma
     dag, som kvot och inte som skillnad i procentenheter. Med "Allt" är basdagen första köpet
     (0 % per definition), så HEM-9:s koppling till totalkortets procent består.
  6. **Serierna indexeras inte till 100 som i ANA-11.** Indexering löser att två *kurser* inte
     går att jämföra på en gemensam y-axel; två avkastningskurvor är redan samma enhet, och att
     indexera dem hade räknat bort just den skillnad jämförelsen finns för. Y-axeln delar däremot
     kursdiagrammets intervallregel (#49) — den pads runt kurvans egna min/max i stället för att
     tvinga in nollinjen, så rörelsen fyller diagramhöjden; plus eller minus läses av på
     etiketternas tecken.
  7. **Referensfonden fick en väg fram redan första dagen.** Först satte bara backstopen
     skanningsflaggan, så en ny installation visade "Ingen indexjämförelse än" i upp till ett
     halvt dygn utan att något var fel. Hem ber nu om skanningen när ingen fond är vald — en
     gång, under eget arbetsnamn — och betalar därmed engångskostnaden när den faktiskt behövs.
  8. **Tre hämtningar blev en.** Hem läste redan samma fonds kurshistorik två gånger per
     emission (dag/vecka/månad + analysen); kurvan behövde en tredje. De slogs ihop till en
     hämtning med det vidaste fönstret, där varje läsare klipper till sitt eget i minnet —
     analysen räknar volatilitet på hela listan den får (ANA-7) och måste därför få exakt sitt.

- **Avgiftsbytena spelades aldrig in för de fonder man faktiskt tittar på (#93):** **ANA-9**
  utökad (alla visade alternativ sparas och spelas in), **ANA-10** utökad (kryssruta på varje
  alternativ). Room 13→14: `fund_metadata.shownAlternativeIsinsJson`.

  1. **Buggen.** #91 hängde inspelningen på `scanComparisons` urval, som bara tar innehav vars
     jämförelse hunnit bli **inaktuell** (30 dygn). Men Fonddetalj kör samma jämförelse vid
     varje skärmöppning och stämplar `comparisonResolvedAtEpochDay` — alltså blev just de
     fonder användaren öppnar permanent överhoppade, och kvitteringen dök aldrig upp för dem.
     Inspelningen hängde på "rådet räknades om" när den skulle hänga på "råd gavs".
  2. **Två pass med skilda urval.** Omskanningen är dyr och behåller sin TTL-gate och sin
     budget. Inspelningen går på **alla** innehav med ett sparat resultat, oavsett vem som
     räknade fram det, med en egen budget i antal rader per körning.
  3. **Alla visade alternativ, inte bara det billigaste.** De tre är varandras alternativ och
     vilket som helst kan vara det man byter till; bara det översta gick att kvittera. Därför
     sparas hela den visade listan på metadataraden — det billigaste ensamt räckte inte som
     underlag, och de övriga går inte att återskapa i efterhand.
  4. **Gamla rader gissar inte.** Migreringen sätter `'[]'`, inte en lista härledd ur
     `cheapestAlternativeIsin`: en gammal rad vet bara vilket alternativ som var billigast, och
     att fylla på med det hade sett ut som att jämförelsen visade ett alternativ när den visade
     tre. Nästa jämförelse fyller listan.

- **Avgiftsbytena hamnade i facit (#91):** **ANA-9** utökad (inspelning), **ANA-10** utökad
  (kvittering på fondkortet), **SET-5** utökad (två skilda summeringar), **SET-6**/**NFR-1**
  utökade med det nya fältet. Room 12→13: `suggestion_records.kind`.

  1. **Halva rådgivningen mättes inte.** ANA-9 har gett konkreta bytesråd sedan #59, men bara
     HEM-8:s riskplansbyten spelades in. Facit kunde alltså inte säga något alls om den sortens
     råd — och kryssrutan #90 medvetet lämnade utanför saknade en rad att skriva till.
  2. **Sorten är data, inte en etikett.** `SuggestionKind` (`RISK_PLAN`/`FEE`) styr både vilken
     summering raden räknas i och vilka vyer som ser den. Migreringen sätter `RISK_PLAN` på alla
     befintliga rader — varje rad som fanns då *är* ett bytesplansbyte.
  3. **Fyndet under förfiningen:** `observeLatestBatch` valde dygn och körning med `MAX()` utan
     hänsyn till sorten. Det vanligaste dygnet är just det där planen inte gav något men
     avgiftsskanningen spelade in en rad — då hade Hem visat avgiftsbytet som "1. Sälj X → Köp Y"
     i en plan det aldrig ingick i, eller ingen plan alls. Filtret sitter därför i **alla tre**
     nivåerna av frågan, och dedupspärren `existsForDay` nycklas på sorten av samma skäl.
  4. **Ingen kryssruta utan rad.** Alternativlistan räknas om live vid varje skärmöppning medan
     inspelningen sker i bakgrundsjobbet, så asymmetrin är väntad. Ett alternativ utan inspelad
     rad visas utan kvittering i stället för med en som tyst inte skriver någonstans.
  5. **Måtten slås aldrig ihop.** Ett avgiftsbyte görs för en känd besparing, ett riskplansbyte
     för ett förväntat utfall — samma skäl som redan höll "alla" och "enbart genomförda" isär.

- **"Genomförd" även på fondkortet (#90):** **ANA-10** utökad. Bytesplanens förslag gick att
  kvittera på Hem och i Facit men inte på fondkortet — trots att det är samma inspelade rad,
  och trots att det är på fondkortet man fattar beslutet. Facit (SET-5) mäter *följda* råd
  separat från alla givna råd, så en oåtkomlig kvittering är en systematisk underrapportering,
  inte bara en saknad knapp.

  1. **Delad komponent i stället för en tredje kopia.** Kryssrutan fanns redan i två egna
     varianter (Hem, Facit) med samma `toggleable`-på-hela-raden-resonemang. Den bor nu i
     `ui/components/FollowedToggleRow` och alla tre skärmarna använder den (regel 4).
  2. **Utanför den utfällbara raden.** `ExpandableInfoRow`s rubrik är en `clickable` som slår
     ihop sina barns semantik — en kryssruta där hade blivit en del av "fäll ut"-noden i
     stället för en egen växlare, och ett klick hade fällt ut raden i stället för att kvittera.
  3. **ANA-9:s billigare alternativ är medvetet utanför.** De spelas aldrig in som
     `SuggestionRecord`, så det finns ingen rad att skriva flaggan till — att göra dem
     kvitterbara kräver ny persisterad data och är en egen avvägning.

- **Bytesplanen på begäran (#88):** **HEM-8** utökad (knapp på riskkortet + automatisk omräkning),
  **SET-3**/**SET-4** utökade med sina respektive triggers.

  1. **Bara backstopen räknade.** `KEY_SCAN_SWITCH_PLAN` sattes uteslutande av den periodiska
     körningen var 12:e timme. Den som just svarat på riskprofilenkäten eller valt ISK/KF fick
     alltså "ingen plan" i upp till ett halvt dygn — utan att något var fel och utan att kunna
     göra något åt det.
  2. **Två vägar, inte en.** Händelsestyrt när planens *enda* användarstyrda indata ändras
     (målfördelning, kontotyp), plus en uttrycklig knapp för allt annat som kan ha ändrats
     (nya köp, kursrörelser). Båda går genom samma nya `triggerSwitchPlanScan`.
  3. **Eget unikt arbetsnamn.** "Uppdatera nu" (SET-2) kör `REPLACE` under sitt namn och hade
     annars kunnat avbryta en pågående skanning mitt i — och tvärtom. `KEEP` på det nya namnet
     gör dessutom ett andra tryck till en no-op i stället för en andra dyr körning.
  4. **`KEY_FORCE` följer med.** `runScans` gör ingenting om kursuppdateringen inte lyckades,
     och `refreshAll` hoppar över allt som redan är färskt. Utan force hade jobbet rapporterat
     framgång utan att ha räknat om något.
  5. **Tystnad är ett giltigt svar.** Avviker ingen nivå ≥ `MIN_GAP_PP` skrivs inget förslag.
     Knappen visar därför inget "klart"-kvitto som skulle antyda att ett råd räknats fram —
     bakgrundsindikatorn (NAV-6) är kvittot, och den förklarande texten står kvar.

- **Fondkortet blev ett beslutsstöd (#85):** Nya rader **ANA-10** (bytesavsnitt överst, resten i
  foldouts), **ANA-11** (jämförelsediagram mot föreslagen fond) och **UI-10** (risknivå överallt
  en fond visas); **NAV-2** ändrad — den radvisa kurstabellen är struken.

  1. **Beslutet låg utspritt.** Säljsignalen stod överst i analysen, de billigare alternativen
     långt ned, och riskprofilens bytesplan bara på Hem — fast det är den enda funktion som
     namnger vilken fond man ska sälja och vilken man ska köpa. Frågan man öppnar kortet för
     ("ska jag byta, och till vad?") krävde alltså tre olika vyer. Nu samlas båda källorna i ett
     avsnitt överst, och `SwitchPlanResolver` (utbruten ur `HemViewModel`) gör att fondkortet och
     Hem läser samma plan med samma regler — två kopior hade kunnat ge två olika råd om samma byte.
  2. **Risknivån fanns redan, men visades aldrig per fond.** Den låg i `FundMetadata.risk` och
     användes för att *räkna* (HEM-7/HEM-8) utan att någonsin visas, så ett bytesförslag gick inte
     att bedöma. Den delade `RiskBadge` bär siffran i text, aldrig som färg — paletten har redan
     trafikljuset upptaget av ANA-3 och vinstsignalen av ANA-8.
  3. **Ett förslag utan kurva måste tas på tro.** Jämförelsediagrammet indexerar båda fonderna
     till 100 vid periodens första gemensamma dag; utan indexering är kurvorna oläsbara
     tillsammans (12 kr mot 1 400 kr). Kandidatens historik hämtas lazily och hålls i minnet —
     den skrivs medvetet **inte** till `fund_prices`, som är sanningen om bevakade fonder.
  4. **Kurstabellen tillförde inget.** Flera tusen rader för en backfillad fond, med samma
     information som diagrammet redan visar bättre. Borttagen, och NAV-2 struken i samma ändring.
  5. **Ingen persisterad data ändras.** Allt läses ur befintliga tabeller (`fund_metadata`,
     `suggestion_records`) eller hålls i minnet, så backup-kontraktet (NFR-1) och
     `BackupSerializerTest`s fältvakt är oförändrade — ingen Room-migrering behövdes.

- **Säkerhetskopiering till fil (#82):** Ny rad **SET-6** — backup-kedjan som `BackupRepository`
  lovat sedan projektstart men aldrig levererat: stubben returnerade `Result.success(Unit)` utan
  att göra någonting, så NFR-1 var ett löfte utan täckning. Under tiden hann data som inte går
  att återskapa samlas: handinmatade och PDF-importerade transaktioner, riskprofilen, kontotypen
  och hela facit-inspelningen — vars `followed` är ett *val* och inte en mätning.

  1. **Steg 1 av TP-7, inte hela TP-7.** Molndelen kräver en OAuth-klient (Drive API, SHA-1 för
     båda nycklarna, scope `drive.appdata`) som måste sättas upp för hand. Den lokala filen
     kräver ingenting av det, och bygger ändå hela det som Drive sedan bara transporterar.
     Kontraktet är därför en **sträng**, inte en `Uri` eller en fil: `LocalBackupRepository`
     lämnar den till SAF i dag, Drive skriver samma sträng i morgon, formatet ändras inte.
     Noteringen om att Firebase blockerade backupen är samtidigt rättad — Firebase behövs bara
     för TP-6:s inloggning.
  2. **Formatet är byggt på domänmodellerna, inte Room-entiteterna.** Entiteterna följer schemat
     och ändras av migreringar; filformatet ska inte glida med dem. Ett fält som byter kolumnnamn
     ska kräva ett medvetet beslut i `BackupPayload`.
  3. **Fail closed på versionen.** `formatVersion` läses *innan* innehållet avkodas, så en fil
     från en nyare app avvisas med ett eget felmeddelande i stället för att läsas in med de fält
     den här versionen råkar känna igen. Utan den kontrollen hade dessutom en godtycklig
     JSON-fil avkodats till en payload med bara defaultvärden — alltså en "lyckad" återställning
     som tömmer allt.
  4. **En fältvakt mot tyst förlust.** `BackupSerializerTest` låser formatets nyckelmängd per
     modell. Läggs ett fält till i `Fund`/`Transaction`/`SuggestionRecord`/`RiskProfile` utan att
     tas med går testet sönder — i stället för att fältet försvinner ur varje framtida
     säkerhetskopia utan att någon märker det. Det är den enda mekanism som gör regel 1 svår att
     bryta av misstag.
  5. **Återställning ersätter, den slår inte ihop.** Det här är en återställning, inte en import:
     merge dubblerar transaktioner utan väg tillbaka, och IMP-1/IMP-6 täcker redan det fallet.
     Room-halvan körs i en transaktion så en halv återställning inte kan uppstå; DataStore skrivs
     efter databasen, eftersom omvänd ordning hade gett återställda inställningar till en portfölj
     som inte kom fram.
  6. **Cachen står utanför i båda riktningarna.** `fund_prices`, `fx_rates` och `fund_metadata`
     ingår inte i filen och töms inte av en återställning — en återställd fond behåller den
     kurshistorik som redan finns lokalt, och resten hämtas om av backstopen.
  7. **SET-1 fick sin väg tillbaka.** Farozonens text sa "molnbackup finns ännu inte"; nu
     uppmanar den att exportera först. Rundturstestet kör tömningen mitt i backup → restore, så
     det bevisar något annat än att en orörd databas är orörd.

  Ingen Room-migrering: schemat är oförändrat. `StubBackupRepository` och dess TODO-lista är
  borta — kontraktet står nu i `BackupPayload`, där det går att testa.

- **Facit för bytesplanen (#80):** Ny rad **SET-5** — en egen undersida från Inställningar som
  redovisar utfallet av HEM-8:s inspelade bytesförslag mot att ha behållit innehavet.
  Inspelningen har funnits sedan #70/#75 men ingenting läste den: raderna växte med varje
  backstop-körning, ingick i backup-kontraktet, gallrades efter två år — och försvann utan att
  någonsin ha visats.

  1. **Utfallsberäkningen** ligger i en ny ren, testbar `SwitchOutcomeCalc` (`domain/usecase/`),
     i samma anda som `SwitchPlanCalc`: meravkastning = köpfondens kursutveckling sedan
     förslagsdagen minus säljfondens, plus kronbeloppet på det belopp förslaget avsåg. Saknad
     kurs ger *ej utvärderat*, aldrig 0 — annars hade "vi vet inte än" lästs som "bytet gav
     ingenting". Ett NAV-utgångsläge på noll behandlas som saknad data i stället för att
     divideras med.
  2. **`followed` fick äntligen en skrivväg.** Kolumnen har funnits sedan tabellen skapades (Room 9→10) men
     sattes aldrig av någon. Nu finns "Genomförd" både på Hems bytesplan och på facit-raden — den
     senare därför att planen på Hem försvinner efter `PLAN_TTL_DAYS` och ett äldre förslag
     annars aldrig gick att markera i efterhand. **Ingen migrering behövdes.**
  3. **Två mått, aldrig ett.** Alla inspelade förslag mäter hur bra rådet var; enbart de
     genomförda mäter vad det faktiskt gav. De slås aldrig ihop.
  4. **Skärmen läser bara cachen.** `FundMetadataRepository.cachedMetadataFor` (ny, cache-bara)
     slår upp fondnamnen och kurserna kommer ur den lokala kurscachen. Köpsidans NAV — fonder
     appen aldrig ägt — fylls i budgeterat av `FundPriceUpdateWorker.scanOutcomeNavs` på den
     befintliga backstopen, samma princip som HEM-6/HEM-8. En redovisningsvy ska aldrig kosta en
     burst av nätverksanrop.
  5. **`PeriodRow` fick `stackValue`** (regel 4) — kronbeloppet på egen rad under procenten, i
     stället för en ny komponentvariant. Opt-in, så varje befintligt anropsställe renderar
     exakt som förut.

- **Kodgranskning av UI-lagret (#78):** Elva fynd i `ui/`, varav två som visade fel siffra
  eller fel färg. Fyra nya krav (UI-6–UI-9) formaliserar det som saknades.

  1. **Långa fondnamn klämde bort beloppet (UI-6).** `PeriodRow`s etikett saknade `weight`, och
     en `Row` mäter oviktade barn i tur och ordning — ett fondnamn som fyllde raden lämnade noll
     bredd till värdet, så HEM-5:s årsavgift och ANA-9:s besparing försvann ur vyn. Etiketten
     kapas nu med ellips i både `PeriodRow` och `ExposureBar`.
  2. **GAV-raden färgades grön även vid förlust (UI-3).** Raden skickade in GAV **per andel** —
     ett pris, alltid positivt — i beloppsplatsen, och `PeriodRow` färgade efter beloppet. Ett
     innehav 30 % under GAV visades som "−30,0 % · 100,00 kr" i grönt. Färgen tas nu ur
     procenten, och GAV-priset står i etiketten i stället för på den plats som bär vinst/förlust
     i kronor på varje annan rad.
  3. **Tangentbordet täckte formulären (UI-7).** Appen kör `enableEdgeToEdge`, där IME är en
     inset appen själv måste konsumera — `adjustResize` räcker inte på API 30+. Det fanns ingen
     inset-hantering alls, så Spara-knappen i transaktionsformuläret låg under tangentbordet.
  4. **Detaljskärmarna saknade rubrik och bakåtknapp (UI-8).** `TopAppBar` renderades bara för
     toppnivåflikarna, och ingen skärm hade en egen `Scaffold`.
  5. **"Databasen tömd" spelades upp igen.** Flaggan i `SettingsViewModel` nollställdes aldrig
     och speglades lokalt via ett `LaunchedEffect` — meddelandet kom tillbaka vid varje rotation
     och varje återbesök. Nu läses det ur tillståndet och kvitteras, och har därmed också en väg ut.
  6. **Dialogtillstånd tappades vid rotation (UI-9).** Bekräftelsedialogerna för radering och
     databastömning samt diagrammets valda period använde `remember`.
  7. **Fondsök erbjöd fonder som redan bevakas.** "Tillagd" byggde bara på sessionens egna
     tillägg; det härleds nu ur Room.
  8. **Diagramkedjan räknades om vid varje kurstick.** Punktlistan sorterades och mappades om i
     composition utan `remember`, vilket triggade periodfilter, `LaunchedEffect` och en ny
     Vico-transaktion även när det visade fönstret var oförändrat.
  9. **`DateField` läckte dialogen vid rotation** (`WindowLeaked`) och presenterade ett
     skrivskyddat textfält utan aktiverbar åtgärd för skärmläsare. Dialogen stängs nu vid
     `onDispose`, och komponenten presenteras som en knapp med etikett och värde.
  10. **Fondsök skilde inte nätverksfel från "inga träffar".** Sedan #75 returnerar
      `fetchFundCatalog()` null vid fel — signalen når nu UI:t som ett eget tillstånd.
  11. **Kursdiagrammet var osynligt för skärmläsare (UI-3:s anda).** Vico-canvasen har nu en
      `contentDescription` med vald period, antal punkter och kursspann.

  Ingen persisterad data och ingen migrering — rent presentationslager.


- **Tysta fel ur kodgranskningen av hela projektet (#75):** Inget nytt krav — buggar som alla
  gjorde fel *utan att synas*. De sex första delar grundmönster: frånvaro av data behandlades
  som ett svar.
  1. **NAV-datum en dag fel, och varje måndagskurs borttappad (TP-14).** Avanzas
     chart-stämplar är lokal midnatt i Stockholm, inte UTC — `AvanzaJsonParser` tolkade dem
     som UTC, daterade varje kurs en dag för tidigt och lät helgfiltret från #39 kasta
     måndagarna (de blev söndagar). Fondlista daterar samma fond rätt, så en fond som växlade
     källa fick två olika NAV på angränsande dagar.
  2. **`upsertFund` raderade ett bekräftat ISIN (NAV-2/TP-14).** `@Insert(REPLACE)` skrev hela
     raden, så en fond från katalogen (`isin = null`) nollade det ISIN användaren själv skrivit
     in — och därmed kurskedjan. Repositoryt slår nu ihop mot lagrad rad och bevarar
     `isin`/`fondlistaFundId` när det inkommande värdet är null.
  3. **Sparad avgiftsjämförelse tappades vid omhämtning (HEM-6/ANA-9).** `findByIsin`
     returnerade källans livesvar, som aldrig bär appens härledda fält — jämförelsen låg kvar
     i databasen men försvann på vägen ut, så Hem visade "0 av N jämförda" och 0 kr
     besparingspotential trots en färsk jämförelse. Returnerar nu den lagrade raden.
  4. **Nätverksfel tolkades som "fonden går inte att köpa" (ANA-9/HEM-8).** En misslyckad
     kataloghämtning gav en tom katalog, som blev ett `false` och cachades i 30 dygn — en enda
     offline-körning kunde tyst släcka både billigare-alternativ och hela bytesplanen en månad
     framåt. `fetchFundCatalog` returnerar nu **null vid fel** (samma princip som
     `fetchFundsForCompany`), och köpbarheten lämnas oavgjord i stället för att cachas.
  5. **Fondbyte i transaktionsformuläret lämnade kvar föregående fonds kurs (NAV-4).** Fältet
     nollas nu vid bytet och ett pågående uppslag avbryts — annars kunde en transaktion sparas
     till fel fonds NAV, med tyst fel i GAV, realiserat resultat och all analys.
  6. **En trasig inställningsfil låste appen på splash-skärmen (NFR-1).** DataStore saknade
     `ReplaceFileCorruptionHandler`, och flödena i `PreferencesRepository` fångade inga
     I/O-fel; en trunkerad fil (t.ex. efter en Auto Backup-återställning) kastade in i
     `MainViewModel.themeMode`, som splash-skärmen väntar på. Nu återställs standard­värden
     i stället, och Room-databasen förblir åtkomlig.

  Därefter elva fel av medelgrad, i samma granskning:

  7. **Riskavvikelsen på Hem räknades mot fel nämnare (HEM-7).** Målfördelningen summerar till
     1, men den faktiska fördelningen kom från `PortfolioExposureCalc`, vars andelar divideras
     med ett värde som *också* rymmer innehav med okänd risknivå — varje nivå såg därför
     underviktad ut. Ny `PortfolioRiskCalc.actualAllocation` normaliserar mot det
     klassificerade värdet, samma nämnare som riskmåttet redan använder.
  8. **"Datum för första köp" avsåg fel position (POR-6).** Datumet togs ur *alla* fondens
     transaktioner medan anskaffningsvärdet bara gäller kvarvarande lotter. En fond som sålts
     av helt och köpts igen visade "investerat sedan" flera år tillbaka, och ANA-1
     annualiserade "sedan köp" över år positionen inte funnits. `RemainingPosition` bär nu
     den äldsta kvarvarande lottens datum.
  9. **Offline-sorteringen förstod bara avgift (TP-21/ÖV-6).** Ett okänt `sortField` föll tyst
     till namnsortering — bytesplanens kandidatfråga (`developmentOneYear`) gav offline
     omvänt alfabetisk ordning, och eftersom sidan klipps till 20 rader *efter* sorteringen
     kom nivåns bästa fonder aldrig med. Dessutom vände `asReversed()` även null-hanteringen,
     så fonder med okänd avgift hamnade först i fallande ordning.
  10. **Vinst-/förlustfärgerna följde systemets tema, inte appens (UI-1).** `ReturnColors`/
      `StatusColors` läste `isSystemInDarkTheme()` i stället för det läge `FonderTheme`
      faktiskt applicerade: valde användaren "Ljust" på en telefon i mörkt läge ritades varje
      belopp och statusprick i en ljus lågkontrastfärg på vit bakgrund.
  11. **Billigare-alternativ-kortet kunde utebli helt (ANA-9).** Jobbet låste på det första
      icke-laddande tillståndet; för ett innehav med tom kurscache var analysen null just då
      och kortet dök aldrig upp, trots att kurserna landade sekunder senare.
  12. **Portföljvyn blockerades på nätverket (POR-1/POR-9).** Metadatauppslaget (ett
      sekventiellt anrop per ISIN) låg inne i tillståndsflödet, så vyn stod kvar i laddläge
      och visade "0,00 kr · Kurs saknas" så länge uppkopplingen hängde — trots att innehav
      och värden fanns lokalt. Metadata hämtas nu i ett eget flöde och fyller på när den
      landar.
  13. **Ett fel på ett oanvänt anrop fällde hela kurshämtningen (TP-14).** `AvanzaPriceSource`
      hämtade fondens valuta trots att punkterna alltid märks i kronor; svarade den endpointen
      fel slutade fonden uppdateras.
  14. **Ett otolkbart svar såg ut som "inga fonder" (TP-21/ÖV-6).** Fondlisteparsern gav en tom
      sida i stället för null, så offline-fallbacken hoppades över: fondsöket visade tomt trots
      full cache, och baslinjen för "källan ignorerade filtret" förgiftades till 0.
  15. **HTML-parsningen körde på anroparens tråd (TP-18).** En backfill kan vara flera MB HTML
      och startas från Fonddetalj/Portfölj/Fondsök — DOM-bygget frös UI:t. Parsningen ligger nu
      på en bakgrundsdispatcher, som HTTP-anropet redan gjorde.
  16. **Dubbeltryck importerade allt två gånger (IMP-1/NAV-4).** Varken importflödena eller
      transaktionsformuläret hade någon spärr, och knappen släcktes först när allt var skrivet
      — ett andra tryck gav dubbla andelar och dubbelt investerat belopp. Anropen är nu
      idempotenta under pågående skrivning.
  17. **"Töm databasen" lämnade kvar inspelade bytesförslag (SET-1).** `suggestion_records` är
      genuin användardata (samma skäl som att den ingår i backup-kontraktet) men rensades
      aldrig: Hem visade råd prissatta mot en portfölj som inte längre fanns, och dygnsdedupen
      spärrade en nyberäknad plan. `fund_metadata`/`fx_rates` rensas fortsatt medvetet inte —
      ren cache.

  Slutligen resten av granskningens fynd, inklusive bytesplanskedjan:

  18. **Bytesplanen räknade mot en omnormaliserad delportfölj (HEM-8).** Ett innehav utan känd
      `totalFee` föll ur *hela* beräkningen — även ur nämnaren och ur sin egen nivås vikt. En
      perfekt balanserad 50/50-portfölj såg då ut som 0/100 och fick ett byte som gjorde den
      75/25. Avgiften krävs nu bara för att *sälja* en position, inte för att räkna med den.
  19. **"Senaste inspelade planen" var hela senaste dygnet (HEM-8).** Backstopen kör var 12:e
      timme, så två körningar landar samma dygn; dygnsdedupen spärrar bara identiska
      sälj-/köp-par. Hem kunde därför visa två sammanslagna planer — samma fond såld två
      gånger, två rader med samma rangordning. Nytt fält `batchEpochMillis` (migrering 11→12)
      identifierar körningen; rader från före dess har 0 och grupperas per dygn som förut.
  20. **Rangordningen i UI:t var listpositionen (HEM-8).** Föll byte 0 bort visades byte 1 som
      "1." — fast planen är girig och sekventiell, så att följa byte 1 ensamt flyttar
      portföljen *bort* från målet. `planIndex` bärs nu till UI:t, och saknas det första bytet
      visas ingen plan alls.
  21. **Hem reagerade inte på ändrad riskprofil eller kontotyp (SET-3/SET-4).** Värdena lästes
      med `first()` inne i tillståndsflödet, så inget emitterades om vid en ändring — och
      eftersom bottennavigeringen sparar skärmens tillstånd kunde SET-4-gaten stå kvar på det
      gamla valet i upp till 12 timmar. Inställningarna ingår nu i flödet, och metadata hämtas
      i ett eget flöde (samma fix som punkt 12 gav Portfölj).
  22. **Skanningarna körde även när kursuppdateringen misslyckats (HEM-6/HEM-8).** De läste då
      ur en cache workern precis bevisat att den inte kunde uppdatera, och spelade in ett
      NAV-utgångsläge som var flera dagar gammalt — ett korrumperat facit som inte går att
      rätta i efterhand. Dessutom kördes hela skanningen om vid varje backoff-försök.
  23. **En ISIN-fond utan köphistorik fick aldrig någon kurs (TP-13/TP-14).** Grenvalet i den
      dagliga uppdateringen var villkorat på både ISIN *och* känt köpdatum; en bevakad men
      aldrig köpt ISIN-fond föll därför i grenen som frågar fondlista med ISIN:et som
      fondnyckel — samma dödläge som punkt 2 beskrev.
  24. **Besparingspotentialen kunde bli negativ (HEM-6).** Den sparade alternativavgiften är en
      ögonblicksbild; sjunker den egna avgiften under den inom jämförelsens TTL skrev Hem ut
      "du kan spara -180,00 kr per år". En icke-positiv besparing räknas nu som "inget
      billigare hittades".
  25. **En gulflaggad fond kunde bli helt utan vägledning (ANA-6).** Låg fonden under toppen
      *och* under GAV gav `AnalysisGuidance` en tom lista — samma utfall som "otillräcklig
      data", i just det läge där sammanhanget behövs mest. Ny kontextnyckel för det läget.
  26. **ISIN-fältet i Fonddetalj tappades vid rotation (NAV-2).** Ett handinskrivet ISIN
      återställdes tyst till maskinens förslag, som kan vara fel — sparades det utan omläsning
      hamnade fel ISIN på fonden.

  Och de fem sista punkterna ur granskningens ursprungliga lista:

  27. **Kandidatsökningen körde för varje målnivå (HEM-8).** En källfråga plus upp till tio
      köpbarhetsuppslag per nivå, var 12:e timme — för nivåer planen ändå aldrig köper på.
      Gapen räknas nu först (ur redan känd data, utan nätverk) och kandidater hämtas bara för
      **underviktade** nivåer, precis den budget `KEY_SCAN_SWITCH_PLAN` alltid dokumenterat.
  28. **Bytesplanen på Hem hade ingen färskhetsgräns (HEM-8).** Slutade backstopen köra låg ett
      gammalt "Sälj X → Köp Y" kvar, prissatt mot en portfölj som sedan dess rört sig. Nu gäller
      `SwitchPlanCalc.PLAN_TTL_DAYS` (7 dygn), samma princip som HEM-6:s jämförelse-TTL men
      snävare — ett bytesförslag åldras fortare än en avgiftsuppgift.
  29. **`suggestion_records` rensades aldrig (NFR-1).** Tabellen växte med varje
      backstop-körning och ingår i backup-kontraktet, så payloaden växte med den. Retention på
      två år (`SuggestionRecordRepository.RETENTION_DAYS`) körs efter inspelningen — ett tak mot
      obegränsad tillväxt, inte en gallring av användbar facit-historik. Hem läser dessutom
      bara den senaste körningens rader, via SQL i stället för genom att materialisera hela
      historiken vid varje emission.
  30. **Död API-yta på `SuggestionRecordDao` (kodhygien).** `observeAll()` är borttagen —
      produktionsläsaren är nu `observeLatestBatch()`, och `getAll()` är verifieringsfrågan
      testerna faktiskt använder.
  31. **`sellNavOf` härledde NAV via en division (kodhygien).** `currentValue / netShares`
      reproducerade exakt den kurs skanningen redan hade i handen, till priset av en
      nollvakt och ett flyttalsfel. Kursen läses nu direkt.
  32. **`SwitchPlanCalc.Plan.gapClosedPp` mätte inte det namnet sa (kodhygien).** Fältet
      summerade den *flyttade andelen av portföljen*, inte hur mycket av gapet som stängts —
      i granskningens överskjutningsfall rapporterade det `100.0` för en plan som lämnade
      avvikelsen oförändrad. Ingen produktionsläsare fanns; bara fyra enhetstester
      asserterade det, var och en bredvid `sellValueKr`-assertioner som redan bar samma
      information. Fältet är borttaget i stället för omdefinierat, och därmed också
      `Plan`-omslaget som inte längre hade något att bära: `plan()` returnerar bytena direkt.

  Migrering 11→12 (`batchEpochMillis`) med rundturstest; fältet är med i backup-kontraktet av
  samma skäl som resten av `suggestion_records`. I övrigt ingen ny persisterad data — men
  punkt 2, 6, 17 och 29 rör data som omfattas av kontraktet, och punkt 6 är precis den
  återställningsväg NFR-1 vilar på tills Drive-backup (TP-7) finns.

- **Handelsdagsmedveten kursuppdatering, bakgrundsindikator och "Värde per datum" (#27):**
  Kursuppdateringen räknas om kring handelsdagar i stället för fasta tidsintervall — ny ren
  domänfunktion `NavCalendar.expectedLatestNavDay` (TP-17) avgör vilket datums NAV som borde
  vara känt (helg → senaste vardagen, vardag före kl. 18 → föregående vardag), och
  `FundPriceRepository.isPriceStale` jämför mot den i stället för den gamla "senaste kurs <
  idag"-jämförelsen som gav falska hämtningar på helger och falskt "färskt" på kvällar. Ny
  `FundPriceRefreshScheduler` (`worker/`) koalescerar tre triggers till samma
  `FundPriceUpdateWorker` via WorkManagers unika arbetsnamn: launch-gate vid appstart (`KEEP`),
  en gles periodisk backstop (`UPDATE`, 12h i stället för de gamla 24h, TP-5), och en manuell
  forcerad körning (`REPLACE`) från Inställningar (SET-2, "Uppdatera nu" + "Senast
  uppdaterad"). `FundPriceUpdateWorker.refreshAll` hoppar nu över redan aktuella fonder om
  inte forcerad, vilket gör backstopen och launch-gaten billiga. En liten bakgrundsindikator
  (`WorkerStatusIcon`, NAV-6) visas i navigeringschromet när en uppdatering pågår. Portfölj och
  Hem visar dessutom "Värde per \<datum\>" (`ValueAsOfRow`, POR-7) bredvid värdet — `Holding`
  fick fältet `navEpochDay`, totalens datum är det äldsta bland ingående innehav (samma
  "svagaste länk"-princip som HEM-2) — så en normal endagsförskjutning mot en extern källa
  (t.ex. banken) blir begriplig i stället för att se ut som ett fel. Ingen ny persisterad
  användardata; senaste synk-tidsstämpeln i DataStore är ren cache-metadata utanför
  backup-kontraktet.
- **Volatilitet och Sharpe-kvot (#24):** Analys-sektionen fick två riskmått (ANA-7) beräknade
  ur befintlig NAV-historik utan tredjepartsbibliotek — annualiserad volatilitet
  (standardavvikelse på dagsavkastningar ×√252) och Sharpe-kvot (annualiserad avkastning delat
  på volatilitet, riskfri ränta 0 %). Ren domänlogik i `FundAnalysisCalc` (nya `KeyFigures`-fält,
  inget persisterat), otillräcklig historik och nollvolatilitet ger null i stället för gissning
  (ANA-4). UI återanvänder delade `PeriodRow` (utökad med förformaterat, neutralfärgat `valueText`)
  och `ExpandableInfoRow` från #22, plus två ordlisttermer. Nya format­hjälpmedel
  `MoneyFormat.percent`/`decimal`.

- **Pedagogiskt analyslager (#22):** Analys-sektionen fick förklaringar och kontext för
  nybörjare (ANA-5, ANA-6) utan nya råa indikatorer. Varje säljsignal och nyckeltal kan
  fällas ut med en klartextförklaring (vad måttet betyder och vad det *inte* betyder) via
  den nya delade `ExpandableInfoRow` (`ui/components/`, regel 4). Ett neutralt kontextkort
  härlett ur `AnalysisGuidance` (nytt rent domänlager, `domain/usecase/`) sätter signalerna
  i sammanhang — t.ex. "under toppen men fortfarande plus mot GAV" eller att en djup nedgång
  kan tala för att låta tiden verka snarare än att sälja i botten — plus en kort ordlista
  ("Så funkar analysen"). Ingen persisterad data, ingen migrering; språket är genomgående
  förklarande, aldrig ett köp-/säljråd (ANA-3).
- **Kurskälla (#2, #3):** Handelsbankens fondkurser hämtas från `handelsbanken.fondlista.se`
  (offentlig, ingen inloggning). Identitet: plattformens `FundId`, inte ISIN — se TP-9.
  Cache i Room, daglig uppdatering via WorkManager (TP-5), fondsök i UI (NAV-3, ÖV-2b).
- **Fondbolagsfilter (#3-uppföljning):** ~~sidans eget "Fondbolag"-filter visade sig inte
  filtrera fondlistan i praktiken (verifierat manuellt) — appen bygger därför en egen
  klient-side-filtrering (`FundCompanyMatcher`, TP-11) istället för att lita på servern.~~
  *(felaktig slutsats, rättad i #37 — filtret filtrerar; se posten längst ned.)*
- **Fondtransaktioner (#4):** ÖV-3 klar — transaktionsformulär (NAV-4), delade
  komponenter `SelectField`/`DateField` i `ui/components/` (regel 4), förbättrad
  transaktionsrad och ta-bort-flöde (TRX-1, TRX-2).
- **Värdeberäkning (#6):** ÖV-4 delvis klar — Portfölj visar nuvarande värde och
  vinst/förlust per innehav och totalt när kursen är känd, med grafiskt tydlig
  "kurs saknas ännu"-fallback annars (POR-3). Kurser hålls reaktiva via
  `FundPriceDao.observeLatest` (Room `Flow`) genom repository och ViewModel, så
  portföljen uppdateras direkt när en kurs cachas (POR-4). Historisk
  värdeutveckling/diagram är fortsatt planerat.
- **Diagram/kurshistorik (#7):** ÖV-5 klar — Fonddetalj visar senaste årets kurshistorik
  i diagram (`FundLineChart`, TP-12) och tabell (NAV-2), reaktivt via en ny
  `FundPriceDao.observeRange`/`observePriceHistory`-kedja (samma reaktiva mönster som
  #6). Google Drive-backup och Google-inloggning (kvarstår i följdkraven) väntar på att
  ett Firebase-projekt sätts upp för fonder.
- **Innehavsimport (#8):** ÖV-8 klar — import av Handelsbankens "Innehav Fonder"-Excel
  (IMP-1, IMP-2, TP-13). Exportens `.xlsx` identifierar fonder med ISIN, som saknas i
  fondlista-katalogen (TP-9) — `FundNameMatcher` föreslår i stället en katalogfond genom
  ordbaserad namnlikhet, och `PurchaseDateEstimator` uppskattar inköpsdatum genom att
  hitta dagen i kurshistoriken vars NAV ligger närmast radens snittkurs
  (anskaffningsvärde / antal). Båda kräver alltid en bekräftelse/korrigering-vy innan
  import — automatiken kan missa fonder som inte säljs via Handelsbankens plattform, och
  kurshistoriken räcker bara fem år tillbaka (se uppföljning nedan).
- **Flera inköpstillfällen per importrad (#8-uppföljning):** en exportrad är ofta ett
  aggregerat innehav byggt upp av flera köp vid olika tidpunkter, inte ett enda köp — att
  alltid skapa exakt en transaktion per rad gav en missvisande historik (IMP-3). Raden kan
  nu delas i flera inköpstillfällen (`ImportOccasion`), vart och ett med eget
  (uppskattat eller manuellt) datum och antal andelar; samma snittkurs (radens
  anskaffningsvärde / totalt antal) används för alla tillfällen eftersom källfilen bara
  ger en aggregerad kostnad. Summan av tillfällenas andelar valideras mot radens totala
  antal innan import tillåts för raden.
- **Fullständig kursuppdatering vid import (#8-uppföljning):** en matchad fond som redan
  bevakades sedan tidigare kunde ha en ofullständig cachad kurshistorik (t.ex. bara de
  senaste dagarna via den dagliga bakgrundsuppdateringen), vilket gjorde
  `PurchaseDateEstimator` mindre träffsäker. `refresh(fundId)` (senaste fem årens kurser)
  anropas därför alltid vid import för varje matchad rad, oavsett om fonden redan har en
  cachad kurs — inte bara första gången en fond läggs till (TP-13, jämför POR-4).
- **Stöd för ozippad exportfil (#8-uppföljning):** Handelsbankens faktiska export visade
  sig inte vara en riktig zip-baserad `.xlsx` (OOXML), utan bara kalkylbladets råa XML
  (samma schema som `xl/worksheets/sheet1.xml` i en uppackad `.xlsx`, aldrig zippad).
  `HoldingsImportParser.parse` avgör format via zip-magibytena och tolkar råXML direkt om
  filen inte är zippad (TP-13); filväljaren accepterar nu både xlsx- och XML-mimetyper.
- **Fem års kurshistorik, bättre fondmatchning och importmodal (#8-uppföljning):**
  `refresh()` hämtar nu fem års kurser i stället för ett (TP-13) — mer historik för
  `PurchaseDateEstimator` att söka i, särskilt för äldre innehav. Saknas en tillförlitlig
  träff antas inköpsdatumet vara fem år tillbaka i tiden i stället för dagens datum (samma
  gräns som söks inom, så gissningen aldrig hamnar utanför fönstret). `FundNameMatcher`
  använder nu även exportradens fondbolagsnamn som ledtråd — ger ett litet försprång åt
  kandidater från rätt bolag vid annars jämna namnträffar, utan att utesluta andra
  kandidater. En overlay-modal (IMP-4) visas medan matchning/kursuppdatering pågår,
  eftersom fem års historik per fond kan ta en stund att hämta.
- **Robustare fondbolagsledtråd (#8-uppföljning):** den första bolagsledtråden matchade
  exportens bolagsnamn mot katalogens separata fondbolagslista (Jaccard) och gav i praktiken
  sällan något utslag — t.ex. nådde "Handelsbanken Fonder AB" inte likhetströskeln mot
  katalogbolaget "Handelsbanken". `FundNameMatcher` jämför nu i stället fondbolagets
  **kärnnamn** (början av bolagsnamnet, `FundCompanyMatcher.coreBrandName`, t.ex.
  "Handelsbanken Fonder AB" → "Handelsbanken") direkt mot början av kandidatens fondnamn —
  eftersom både export- och katalogfondnamn normalt inleds med varumärket. Ger ett
  tillförlitligt försprång åt rätt bolags fonder (TP-13).
- **Kurshistorik via ISIN, sedan första köpet (#7-uppföljning):** ÖV-5/NAV-2 utökat —
  Fonddetalj visar nu hela historiken sedan fondens första köp, inte bara senaste året.
  `PurchaseDateEstimator`s kända begränsning (Handelsbankens 5-årscache räcker inte för
  äldre köp) löstes genom ett nytt, valfritt `isin`-fält på `Fund` (Room-migrering 2→3,
  TP-14) och en ISIN-baserad källkedja (`FundPriceRepository.refreshSince`/`suggestIsin`,
  i dag bara Avanzas odokumenterade fond-API — Nordnet/Morningstar undersöktes men
  saknade en bekräftat inloggningsfri sökväg från ISIN och är inte implementerade).
  Fonder från import får ISIN direkt från exportfilen (TP-13); fonder från fondsök
  föreslås ett ISIN via namnsökning i Fonddetalj, men det sparas först när användaren
  bekräftar/rättar det (samma "föreslå men kräv bekräftelse"-princip som IMP-2).
- **Sålda fonder och realiserat resultat (#10):** ÖV-9 klar — ny flik **Sålda** (NAV-5)
  visar realiserat resultat, beräknat med FIFO (äldsta köpet säljs först). Importflödet
  (#8) kan nu även skapa säljtransaktioner: varje inköpstillfälle i en importrad kan
  sättas till Köp eller Sälj (IMP-5) i stället för att alltid antas vara ett köp. En bugg i
  `PortfolioCalc` rättades samtidigt: kvarvarande `netInvested` för ett innehav byggde
  tidigare på kassaflödet (köp minus säljintäkter till säljpris) i stället för de
  kvarvarande andelarnas verkliga anskaffningskostnad — det gjorde orealiserad
  vinst/förlust (POR-3) missvisande efter en delförsäljning, särskilt med flera olika
  inköpspriser. Ingen ny persisterad data för resultatberäkningen — den härleds alltid ur
  befintliga transaktioner.
- **Sammanslagning av två parallella implementationer av #10 (#10-uppföljning):** samma
  feature byggdes oberoende av varandra i två sessioner samtidigt och landade båda i
  `master` innan de upptäcktes — en aggregerad per-fond-vy (`SaldaFonderScreen`,
  `FifoResultCalc`, ingen avgift) och en per-transaktion-vy med avgiftsstöd
  (`SoldFundsScreen`, `RealizedGainCalculator`) verifierad mot en riktig
  Handelsbanken-sälj-avräkningsnota. Efter avstämning med användaren behölls
  per-transaktion-vyn (mer detaljerad, stödjer avgift), men den aggregerade versionens
  bättre FIFO-modell för `PortfolioCalc.computeHoldings` (sant kvarvarande
  anskaffningsvärde via lot-tracking, i stället för ett kassaflödesbaserat närmevärde som
  gav fel resultat vid flera olika inköpspriser för samma fond) togs över och slogs samman
  med `RealizedGainCalculator` till en enda delad FIFO-motor (`compute` +
  `remainingPositions`) — så portföljens orealiserade resultat och "Sålda fonder"s
  realiserade resultat alltid bygger på samma sanning. Den verifierade
  `AvrakningsnotaPdfParser`-fixen (sälj-rader börjar med "Avslut", inte "Ut", och har
  negativa belopp/andelar) och avgiftsfältet (`Transaction.fee`, Room-migrering 3→4) togs
  med från per-transaktion-versionen, eftersom den aggregerade versionen saknade båda.
  `ui/salda/SaldaFonderScreen`/`SaldaFonderViewModel`/`FifoResultCalc`/`SoldFundResult`
  togs bort som redundanta. Portföljens "helt avsålda fonder visas inte"-fix (också
  byggd oberoende i samma session) bevarades ovanpå den sammanslagna motorn.
- **Fondmatchning via ISIN vid import, bredare täckning (#8-uppföljning):** verifierat mot
  en riktig export att `FundNameMatcher` bara hittade 1 av 7 rader — Handelsbankens
  fondlista-katalog (TP-9) innehåller i praktiken bara Handelsbankens egna fonder/XACT, inte
  AMF/Amundi/Franklin Templeton/Nordea m.fl., och den enda träffen matchade dessutom fel
  andelsklass (A10 i stället för radens A1). Ny `FundPriceRepository.findFundByIsin` (TP-14)
  slår upp fonden exakt via ISIN i samma källkedja som kurshistoriken (Avanza) — testat mot
  samma exportfil gav 6 av 6 unika ISIN en exakt träff, med rätt andelsklass. Importets
  matchningsordning är nu: (1) redan bevakad fond med samma ISIN, (2) exakt ISIN-träff via
  `findFundByIsin`, (3) `FundNameMatcher` mot Handelsbankens katalog som sista utväg. Fonder
  som bara hittas via ISIN saknar Handelsbanken-FundId — deras `Fund.fundId` blir ISIN:et
  självt, och kurshistorik hämtas alltid via `refreshSince` (aldrig `refresh()`).
- **Vidgat sökfönster för inköpsdatum vid ISIN-matchning (#8-uppföljning):** simulerat mot
  samma exportfil att Avanzas historik ofta sträcker sig mycket längre tillbaka än
  Handelsbankens femårsfönster (en fond hade data ända sedan 1994) — men med lägre
  upplösning ju längre tillbaka (dagligt inom ~1 år, veckovis inom ~8 år, därefter
  månadsvis). `PurchaseDateEstimator` sökte därför bara fem år tillbaka även för
  ISIN-matchade fonder, trots att källan kunde ge mer. Nytt sökfönster på 30 år för fonder
  med känt ISIN (TP-13) hittade i simuleringen ett annat, äldre datum för 2 av 7 rader — där
  femårsfönstret antingen missade helt eller gav en osäker träff. Fonder utan ISIN
  (Handelsbankens FundId-källa) söker fortfarande bara fem år tillbaka, oförändrat.
- **Import av PDF-avräkningsnotor, flera samtidigt (#8-uppföljning, ÖV-10):** en riktig
  avräkningsnota (Handelsbankens PDF-orderbekräftelse) gav exakt datum/kurs/antal andelar
  för en transaktion som `PurchaseDateEstimator` bara kunnat gissa på tidigare (samma fond
  som i det vidgade sökfönstret ovan — verklig köpdag visade sig vara 2020-03-13, inte
  gissningen 2019-12-31/2022-08-31). Ny `AvrakningsnotaPdfParser` (TP-16) läser en eller
  flera valda PDF-filer samtidigt (SAF-flerval), matchar varje transaktion mot en fond via
  samma prioritetsordning som Excel-importet (nu utbruten till delad `ImportFundMatcher`,
  regel 4) och importerar exakta transaktioner utan uppskattning (IMP-6–IMP-8). PDF-
  textextraktion via PdfBox-Android (TP-16), samma "isolerad + odokumenterat format"-princip
  som övriga källor i appen (TP-10/TP-13/TP-14).
- **Dagskurser fastnade på förra veckans NAV (bugg, TP-14):** Avanzas chart-anrop saknade
  `resolution=DAY`. För ett långt datumintervall (t.ex. "sedan köp", ~13 mån) nedsamplar
  Avanza då svaret till **veckopunkter**, så den nyaste NAV appen fick var förra hela veckans
  (t.ex. måndagens) — dagskurserna däremellan nådde aldrig cachen. Det visade sig som
  "Kurs ej uppdaterad" för **En dag**/**Senaste veckan** (POR-5/HEM-2) och att "Värde per
  \<datum\>" halkade efter flera dagar, trots att Avanza hade färskare dagsdata (bekräftat
  live 2026-07-20: utan parametern gav ett 13-månadersspann 58 veckopunkter t.o.m. 07-13,
  med `resolution=DAY` 260+ dagspunkter t.o.m. 07-16). Fixen tvingar daglig upplösning i
  `AvanzaClient.chartUrl` (utbruten till en ren, testbar byggare). Samtidigt clampas ett
  `to`-datum i framtiden till idag — Avanza svarar annars `400 Bad Request`. Ingen ändrad
  persisterad data; NAV-uträkningarna var korrekta, de matades bara med för gles historik.
- **Förtydligad "Sedan köp" (ANA-1/ANA-5):** raden lästes lätt som "min vinst" men mäter
  fondens **kursutveckling sedan förstaköpsdagen**, inte den egna avkastningen. För ett
  innehav som snittats upp skiljer den sig markant från portföljkortets vinst — verifierat
  live för CPR Invest Global Gold Mines: NAV på förstaköpsdagen (2025-06-10) var 1 259 kr,
  snittpriset (GAV) 1 517 kr, så fonden stigit ~40 % sedan första köpet medan den faktiska
  vinsten är +16 %. Ingen siffra ändrad (talet är korrekt och konsekvent med övriga
  periodrader); "Sedan köp" fick en egen utfällbar förklaring som skiljer fondens kurs från
  din vinst och pekar till GAV-raden, och de generiska periodraderna säger nu "kurs" i
  stället för "värde" för att inte förväxlas med innehavets värde.
- **"En dag"/vecka/månad förankras i senaste NAV i stället för "idag" (POR-5/HEM-2):**
  periodmåttet krävde tidigare en kurs daterad *idag* för "En dag" — en endagsförändring
  jämförde senaste NAV mot igår och blev tom ("Kurs ej uppdaterad") tills dagens NAV
  publicerats (kväll). Det gjorde raden tom hela dagen för **alla** fonder, och närmast
  permanent för utländska fonder vars NAV släpar 1–3 dagar (verifierat live 2026-07-21:
  svenska Handelsbanken Sverige/Nordea Småbolag hade senaste NAV 16–19/7, USD-fonderna
  16/7). Måttet ankras nu i **senaste kända NAV-dag** (referensdagen, senaste NAV på/före
  idag): "En dag" = referensdagen mot dagen före, vecka/månad mot 7/30 dagar före
  referensdagen. Raden visar därmed alltid den senaste faktiska rörelsen, och färskheten
  framgår av "Värde per \<datum\>" (POR-7). `StalePrice`/"Kurs ej uppdaterad" utgår helt —
  enda tom-läget är nu `InsufficientHistory` ("Otillräcklig data", för kort historik/en
  enda kurs). Fixar också en dold bugg där vecka/månad vid eftersläpande kurs jämförde mot
  ett fönster relativt "idag" (t.ex. en 2-dagarsrörelse märkt "senaste veckan"); fönstret
  räknas nu korrekt bakåt från referensdagen. Ingen persisterad data ändrad.
- **Töm databasen (SET-1):** en "farozon"-sektion i Inställningar låter användaren rensa
  all bevakad data i ett steg (fonder, transaktioner, cachade kurser) — användbart för att
  börja om från scratch under den här tidiga fasen, innan molnbackup (TP-7) finns att
  återställa från. `TransactionRepository.clearAll()` rensar alla tre tabeller atomiskt
  (`AppDatabase.withTransaction`) så en avbruten körning aldrig lämnar databasen i ett
  inkonsekvent tillstånd (t.ex. transaktioner kvar utan sin fond). Kräver bekräftelse i en
  dialog (samma mönster som transaktionsradering, TRX-2) eftersom åtgärden är permanent och
  irreversibel.
- **Hem — ny startskärm med dag/vecka/månadsresultat (#14):** ny toppnivåflik **Hem** (NAV-1,
  först i bottennavigeringen) blir appens startskärm och visar portföljens totala
  värde/vinst/procent (samma beräkning som Portfölj) plus förändring **idag, senaste veckan
  och senaste månaden** (HEM-1). Ny domänberäkning `PortfolioPerformanceCalc`
  (`domain/usecase/`) jämför nuvarande värde mot vad *dagens* antal andelar var värda vid
  periodens start (senaste kända NAV på eller före det datumet) — ett enkelt
  marknadsvärde-mått, inte en kassaflödesjusterad avkastning (TWR/MWR); köp/sälj inom
  perioden påverkar alltså inte beräkningen. Räcker inte ett innehavs kurshistorik tillbaka
  till periodens start markeras just den perioden som otillräcklig data (samma princip som
  POR-3/SLD-2/IMP-2); saknar något men inte alla innehav historik markeras portföljens total
  som delvis osäker i stället för att exkludera den helt eller låtsas att alla fonder är med
  (HEM-2). Samma beräkning utökar även Portföljens innehavsrader med dag/vecka/månad per fond
  (POR-5). Ny delad komponent `PeriodRow` (`ui/components/`, regel 4) återanvänds mellan Hem
  och Portföljs innehavsrader. Ingen ny persisterad data — förändringen härleds vid läsning
  ur befintlig kurshistorik/transaktioner, precis som `PortfolioCalc`.
- **Kodgranskning — daglig uppdatering, talformat och datasäkerhet:** en fullständig
  genomgång av projektet hittade att fonder matchade via ISIN (`findFundByIsin`, TP-14 —
  t.ex. AMF/Amundi/Nordea) aldrig fick sin dagliga kursuppdatering: `FundPriceUpdateWorker`
  och `PortfoljViewModel`s engångsuppdatering anropade alltid `refresh()`, som nycklas på
  Handelsbankens `FundId` och därför aldrig träffar sådana fonder. Båda använder nu samma
  gren som `FondDetaljViewModel`/`ImportHoldingsViewModel` redan hade (`refreshSince` när
  `Fund.isin != null`, med senaste kända köpdatum eller fem år tillbaka som sökfönster).
  `FundPriceRepository.refresh`/`refreshSince` returnerar nu om hämtningen lyckades, så
  `FundPriceUpdateWorker` kan be WorkManager köra om jobbet (`Result.retry()`) om samtliga
  fonder misslyckades i stället för att tyst vänta ett helt dygn. Vidare: `SwedishNumberFormat`
  (delad talparsning, regel 4) används nu konsekvent i transaktionsformuläret och båda
  importflödena — tidigare accepterade bara ett av inmatningsfälten svenskt decimalkomma,
  vilket kunde göra formuläret tyst ogiltigt på ett svenskt tangentbord (`KeyboardType.Decimal`
  ger ofta bara komma). Samma funktion hade också av misstag två identiska ersättningar av
  vanligt mellanslag i stället för att även hantera hårt mellanslag (U+00A0, vanligt i
  talformatering från webbsidor) — rättat. Androids **Auto Backup** aktiverat
  (`allowBackup="true"`) som interimistiskt skydd mot dataförlust tills Drive-backupen
  (TP-7) är byggd, se NFR-1. `HoldingsImportParser`s XML-tolkning härdad mot XXE. Inga
  synliga beteendeändringar i UI:t utöver att fler fonder nu faktiskt får uppdaterade
  kurser och fler giltiga inmatningar accepteras — inga nya krav-ID:n.
- **Analys — nyckeltal och säljsignaler (#16):** ny sektion **Analys** (avsnitt 8) i
  Fonddetalj för kvarvarande innehav — periodavkastning (YTD/3 mån/1 år/3 år/sedan köp),
  CAGR, GAV vs aktuell NAV och portföljandel (ANA-1), samt tre säljindikatorer (avstånd från
  52-veckorshögsta, NAV vs 200-dagars glidande medelvärde, 3-månadersmomentum mot övriga
  portföljen) summerade till en grön/gul/röd status med neutral triggertext, aldrig
  rådgivning (ANA-2/ANA-3). Otillräcklig kurshistorik markeras per nyckeltal/indikator i
  stället för att gissas (ANA-4). Ny domänberäkning `FundAnalysisCalc` (`domain/usecase/`) —
  ren, testbar, återanvänder `Holding.netInvested` (redan FIFO-korrekt, TP-15) för GAV i
  stället för en egen anskaffningsberäkning. Hem visar ett nytt summeringskort (HEM-4) med
  antal fonder per status och en klickbar lista över gul-/rödflaggade fonder som öppnar
  Fonddetalj. Delad `PeriodRow` (`ui/components/`, regel 4) utökad med ett procent-utan-kr-läge
  (CAGR/portföljandel har inget kr-belopp) i stället för en ny komponent; ny delad
  `AnalysisStatus.kt` (statusfärg/-titel/-triggertexter, `StatusDot`, `AnalysisStatusBanner`)
  återanvänds mellan Fonddetalj och Hem. `StatusColors` (`ui/theme/`) återanvänder befintlig
  grön/röd (`ReturnColors`) och den befintliga accentfärgen för gul (då mässing, sedan UI-1 koppar) — ingen ny
  hårdkodad färg, fast palett bevarad (UI-1). Ingen ny persisterad data — allt härleds ur
  befintlig kurshistorik/transaktioner vid läsning, precis som `PortfolioCalc`/
  `PortfolioPerformanceCalc`.
- **Inaktuell kurs gav falskt 0 för dag/vecka, plus första köp/inköpsvärde (#18):**
  rotorsak till att Portfölj/Hem kunde visa "+0,0 % · 0,00 kr" för idag/veckan trots en
  verklig kursrörelse: `PortfolioPerformanceCalc.holdingChange` letade efter periodens
  startkurs i samma kurshistorik som `currentValue` redan var beräknat ur — hade ingen ny
  kurs hunnit hämtas ännu låg både "nu"-priset och periodens startpris på exakt samma
  (inaktuella) rad, vilket alltid gav en förändring på noll i stället för ett ärligt
  "vet inte". Ny distinktion i `PortfolioPerformanceCalc` (`PeriodResult`/
  `PortfolioPeriodResult`, sealed types): `StalePrice` (senast kända kurs äldre än
  periodens start — visas som "Kurs ej uppdaterad") skild från `InsufficientHistory`
  (kursen är färsk men historiken når inte periodens start — samma "Otillräcklig data"
  som tidigare), se POR-5/HEM-2. *(`StalePrice` togs senare bort — periodmåttet ankras nu
  i senaste NAV i stället för "idag", se re-ankrings-posten sist i listan.)* `PortfoljViewModel`s engångsuppdatering triggar nu om även
  för fonder med en **inaktuell** (inte bara helt saknad) cachad kurs, så en gårdagens kurs
  faktiskt hämtas om vid öppning i stället för att aldrig uppdateras förrän nästa dagliga
  bakgrundsjobb (TP-5) hunnit köras. Vidare visar varje innehavsrad i Portfölj, och
  fondrubriken i Fonddetalj, nu **första köp-datum och kvarvarande FIFO-inköpsvärde**
  (POR-6) — `Holding` har fått fältet `firstPurchaseEpochDay`, härlett ur befintliga
  transaktioner (`PortfolioCalc.computeHoldings`), ingen ny persisterad data. Delad
  `PeriodRow` (regel 4) utökad med `unavailableReason`-parametern i stället för en ny
  komponent.
- **Import: långsam/redundant kurshämtning, PDF-flödet hämtade ingen kurs alls, "Import
  klar" utan stängknapp (#19):** Excel-importflödet (`ImportHoldingsViewModel`) hämtade
  tidigare om hela kurshistoriken (5 år, 30 för ISIN-matchade fonder) för **varje** rad vid
  import, även för fonder som redan hade en aktuell cachad kurs — nu hoppas hämtningen över
  när fonden redan har en färsk kurs (samma "senaste NAV < 1 dag gammal"-princip som #18,
  IMP-4). PDF-avräkningsnota-flödet (`ImportOrdersViewModel`) hämtade tidigare **ingen** kurs
  alls vid import — en nyimporterad fond fick därför ingen cachad kurs förrän något annat
  (Fonddetaljs eget init-block, eller nästa dagliga `FundPriceUpdateWorker`-körning) råkade
  hämta den, vilket gjorde att Portfölj/Hem inte visade dag/vecka/månad förrän fonden
  öppnats separat — flödet triggar nu samma kursuppdatering som Excel-flödet (IMP-8). Båda
  flödena använder nu `refreshFund`/`isPriceStale`, två delade hjälpfunktioner på
  `FundPriceRepository` (regel 4) som samlar den ISIN- vs Handelsbanken-FundId-gren som
  tidigare fanns separat i flera ViewModels — `PortfoljViewModel` omfaktorerad till samma
  hjälpfunktioner. En misslyckad kursuppdatering markerar nu raden ("Kurs kunde inte
  hämtas") i stället för att tystas ner, samma princip som IMP-2/POR-5/SLD-2. "Import
  klar" är nu en stängbar dialog (ny delad `ImportCompleteDialog`, regel 4, med antal
  importerade poster + en **Stäng**-knapp) i stället för en fullskärms tom-tillståndsvy vars
  enda väg ut var systemets bakåtknapp (IMP-9) — `AppNavigation.kt` trådar in
  `onDone = { navController.popBackStack() }` till båda importskärmarna, samma mönster som
  `TransactionFormScreen(onSaved = ...)` (sedan Navigation 3, #139: `backStack.popIfTop(key)`). Ingen ny/ändrad persisterad data.
- **Sålda: totalt realiserat resultat + hopfällbara kort (#21):** Sålda-skärmen visade
  tidigare bara enskilda sälj-rader utan någon summering, och varje kort visade alltid all
  detalj oavsett hur många säljtransaktioner som fanns. `SoldFundsUiState` har fått
  `totalRealizedGain`/`totalRealizedGainFraction` (summerat över `RealizedSale.realizedGain`/
  `costBasis`, samma "null om nämnaren är 0"-princip som `RealizedSale.realizedGainFraction`
  själv), visat i ett nytt summeringskort överst (SLD-3). Varje sälj-kort är nu hopfällbart
  (SLD-4) — stängt som standard visas bara fondnamn och realiserat resultat, expanderat
  visas andelar/datum/belopp/avgift/anskaffningsvärde och en ev. osäkerhetsvarning (SLD-2).
  Byggt som lokal state i `SoldFundsScreen` snarare än en delad `ui/components/`-variant —
  den befintliga `ExpandableInfoRow` (issue #22) löser ett annat problem (en alltid synlig
  rad med en utfällbar klartextförklaring), inte det här (en rad vars egna detaljer ska
  döljas/visas). `SoldFundsScreen` fick samma Content-uppdelning
  (`SoldFundsScreen`/`SoldFundsContent`) som Portfölj/Hem/Fonddetalj för testbarhet utan
  Hilt. Ingen ny/ändrad persisterad data.
- **Analys: vinstsignal + signal på varje portföljkort (#26):** de tre befintliga
  säljsignalerna (S1–S3, ANA-2) och den sammanslagna statusen (ANA-3) visades tidigare bara
  i Fonddetalj och som ett summeringskort på Hem — inte direkt på varje innehavsrad i
  Portfölj, appens primära lista för att bläddra innehav. `PortfoljViewModel` beräknar nu
  samma `FundAnalysisCalc.Analysis` per innehav som `HemViewModel` redan gjorde för sin
  summering (`PortfoljUiState.analysis`, samma princip som `performance`-kartan, POR-5) —
  ingen ny nätverksuppdatering, bara den lokala kurscachen. `HoldingRow` visar den
  återanvända `StatusDot` (regel 4) bredvid fondnamnet när tillräcklig data finns (POR-8).
  Ny fjärde signal **S4 "vinstsignal"** (`FundAnalysisCalc.ProfitTakeSignal`, ANA-8) flaggar
  när ett innehavs orealiserade vinst mot GAV (redan beräknad som `KeyFigures.gavFraction`)
  är minst +50 % — till skillnad från S1–S3 är det ingen risksignal utan en möjlighet, och
  deltar därför medvetet **inte** i `combineStatus`/`Analysis.status`. Den fasta paletten
  (UI-1) har redan både den gula (`StatusColors.gul`) och gröna (`StatusColors.gron` /
  `ReturnColors.gain`) nivåfärgen upptagna av risksignalerna, så vinstsignalen visas i
  stället med en ny delad `ProfitTakeBadge` (`ui/components/`, regel 4) — ikon + kort
  textetikett i stället för en färgad prick som skulle kunnat förväxlas med en befintlig
  risknivå. Neutralt språk, aldrig ett köp-/säljråd (samma princip som ANA-3). Inget nytt
  persisterat fält (härlett ur befintlig `Holding`/kurshistorik, precis som övriga
  `FundAnalysisCalc`).
- **"En dag" och "Senaste veckan" kunde tyst visa identiska (missvisande) tal (#35):**
  rotorsak: `FundPriceRepository.refresh`/`refreshSince` hämtade alltid ett **långt**
  kursfönster (Handelsbankens fasta femårsfönster respektive sedan första köpet) från
  odokumenterade källor (TP-10/TP-14) som i teorin kan samplas ner över långa intervall —
  fanns det en lucka i cachen strax före "idag", kunde `PortfolioPerformanceCalc.holdingChange`
  välja **samma**, för gamla, kursrad som närmaste kända pris för både dagens och veckans
  måldag, vilket gav två exakt lika (men felaktiga) belopp i stället för ett ärligt "vet
  inte". Fix i två delar (POR-5/HEM-2): (1) `HandelsbankenFundPriceRepository` hämtar nu
  alltid **även** ett kort, färskt fönster (60 dagar, `RECENT_WINDOW_DAYS`) utöver det långa
  intervallet och skriver in det i cachen, så de senaste dagarnas historik förblir tät
  oavsett källans samplingsbeteende — hoppas över för `refreshSince` när `since` redan
  ligger inom det korta fönstret. (2) `PortfolioPerformanceCalc.holdingChange` flaggar nu
  `InsufficientHistory` i stället för att beräkna ett värde om närmaste kända kurs ligger mer
  än `MAX_PRICE_GAP_DAYS` (5 dagar, bortom vanliga helger/röda dagar) före periodens måldag —
  ett skydd oavsett cacheorsak. Ingen ny/ändrad persisterad datamodell.
- **Fondlista-källan gav bara en tredjedel av vad den kan (#37):** tre antaganden om
  `handelsbanken.fondlista.se` visade sig fel vid en verifiering mot live-sidan (TP-18).
  **(1) `company` filtrerar.** `HandelsbankenFondlistaClient` hårdkodade `company=1`, med
  motiveringen (från #3-uppföljningen) att sidans filter ändå inte filtrerade fondlistan.
  Det gör det: `?company=1` ger 469 fonder, `?company=1372` (CPR Asset Management) 2, och
  helt utan parametern **1523** — hela plattformens katalog. Fondsök visade alltså 31 % av
  fonderna, och bolagsfiltret var en gissning på `SHB`-prefix/namnprefix i stället för
  källans egen sanning. Katalogen hämtas nu utan `company`, bolagsvalet med, och
  `FundCompanyMatcher.matches` är borta (TP-11); `coreBrandName` finns kvar för
  importmatchningen. **(2) Inget femårsfönster finns.** `refresh()` bad om `minusYears(5)`
  och både TP-13 och TP-14 motiverade hela Avanza-kedjan med "Handelsbankens fasta
  5-årsfönster". Ett anrop med `startdate=1990-01-01` gav 8892 dagliga, luckfria rader —
  taket var självpåtaget. `refresh(fundId, since)` hämtar nu hela spannet sedan första köpet,
  men bara som backfill: når cachen redan tillbaka till `since` räcker det korta färska
  fönstret, annars vore varje kursuppdatering ~3,6 MB. Eftersom källan varken samplar ner
  eller lämnar luckor är den separata förtätningshämtningen från #35 borttagen för
  fondlista-grenen (den finns kvar för Avanza, som behöver den). Avanza-kedjan är därmed
  reserv i stället för primär väg för gamla köp (TP-14), och importens två sökfönster
  (5 år / 30 år) har blivit ett. **(3) ISIN finns i källan.** TP-9 slog fast att källan inte
  exponerar ISIN; fondens egen sida gör det, i faktabladslänkens `Identifier`-parameter. Ny
  `FundPriceRepository.lookupIsin` läser det, så fonder tillagda via fondsök får ISIN direkt
  (i stället för att vänta på ett bekräftat namnförslag i Fonddetalj), och importmatchningen
  kan **verifiera** sin bästa namnkandidat mot radens ISIN innan den accepteras — det ger ett
  riktigt `FundId` och rätt andelsklass där flödet tidigare landade på `fundId == isin`.
  Fonddetaljs engångsuppdatering gick samtidigt från "bara om cachen är helt tom" till den
  delade staleness-regeln (TP-17, regel 4). Ingen ny/ändrad persisterad datamodell och ingen
  Room-migrering — `Fund.isin` fanns redan (migrering 2→3) och fylls nu bara oftare; backup
  är fortfarande en stub (`StubBackupRepository`, NFR-1), så fältet är täckt av
  DAO-rundturstest i väntan på den riktiga backup-kedjan.
- **Importerade fonder fastnade på Avanzas eftersläpande kurser (#39):** trots att #37/#38
  gjorde fondlista till primär källa nådde den aldrig fonder matchade via `findFundByIsin`
  (TP-13/TP-14) — deras `fundId` *är* ISIN:et, och `refreshSince` hoppade därför medvetet över
  fondlista (`fundId != isin`). Garden var riktig i sig (ett ISIN är inget giltigt
  `fundid`), men följden blev att hela importerade portföljer permanent låg kvar på
  Avanza-grenen: mätt mot en riktig portfölj 2026-07-27 visade appen 2026-07-23 för fyra
  fonder där fondlista redan hade 07-24, och katalogen visade sig innehålla fem av sex
  fonder (`0P00000T7M`, `0P0001KRE7`, `0P0000O30D`, `0P00000L4S`, `0P0000SD58`). Fix: nytt
  persisterat **`Fund.fondlistaFundId`** (Room-migrering 4→5) som slås upp lazily via bästa
  namnkandidat i katalogen **verifierad mot ISIN** (samma maskineri som importmatchningen,
  #38) och sparas på fonden. Fondens identitet och transaktionernas koppling rörs inte —
  kurserna cachas fortfarande under appens `fundId`, det uppslagna id:t är bara
  hämtningsnyckel. Katalogen memoiseras kort i minnet och misslyckade uppslag minns för
  processens livstid, så en fond som saknas i katalogen inte kostar två extra anrop per
  kursuppdatering.
- **Avanza levererade söndagsdaterade kurser som låste fast fonder (#39):** samma genomgång
  visade att källan ibland hoppar över en handelsdag och ger en helgdaterad punkt i stället
  (AMF Aktiefond Småbolag: `07-22 ons → 07-23 tors → 07-26 **sön**`). Någon NAV den dagen
  finns inte — och eftersom söndagen är *nyare* än senaste handelsdag blev
  `isPriceStale` (TP-17) falskt negativ: fonden ansågs färsk och slutade uppdateras helt,
  permanent låst på fel kurs. Det förklarade varför två fonder stod kvar på 07-26 medan
  resten stod på 07-23. `AvanzaJsonParser` förkastar nu helgdaterade punkter (vilken
  handelsdag de egentligen hör till går inte att veta, så de kastas hellre än placeras på en
  gissad dag), och migrering 4→5 rensar redan cachade helgrader — annars hade de fortsatt
  blockera uppdateringen. Villkoret `((epochDay % 7) + 10) % 7 >= 5` är skrivet för att tåla
  SQLites trunkerande modulo även för datum före 1970.
- **USD-fonder rasade 87 % efter att fondlista blev källa (#41):** #39/#40 gav
  ISIN-matchade fonder tillgång till fondlista — men fondlista noterar varje fond i **fondens
  egen valuta**, medan Avanza alltid ger värdet i kronor. Appen konverterar aldrig; hela
  värdekedjan antar kronor, vilket stämde så länge Avanza var enda källan för de fonderna.
  CPR Invest Global Gold Mines gick därför från 14 461 kr (+23,9 %) till 1 490 kr (−87,2 %)
  när 1878,75 SEK ersattes av 193,48 USD, och Franklin Gold från 35 332 kr till 3 702 kr —
  kvoten är precis USD/SEK. Diagrammet visade en tvär nedgång plus spikar där gamla
  SEK-rader låg kvar bland de nya USD-raderna. Verifierat mot bägge källorna: för rena
  SEK-fonder (AMF, Nordea Norden) är talen identiska, för USD-fonder skiljer de en växelkurs.
  Fix (TP-19): kurser som inte är i kronor cachas inte alls, utan lämnas till ISIN-kedjan som
  ger kronor — hellre gårdagens kurs i rätt valuta än dagens i fel (POR-3). Avanza-punkterna
  märks samtidigt `SEK` i stället för valutan ur `guide`, som är fondens egen och gjorde det
  omöjligt att sålla; en felmärkning som inte märktes så länge allt ändå var kronor.
  Migrering 5→6 rensar de felaktiga raderna, som annars legat kvar. SEK-noterade fonder
  behåller hela förbättringen från #39/#40.
- **Diagrammets x-axel visade råa epoch-dagar (#41):** `FundLineChart` skickar epoch-dagar som
  x-värden men lämnade Vicos nedre axel utan formaterare, så etiketterna blev "20535",
  "20557" i stället för datum. Fanns sedan issue #7 men syntes först nu. Axeln formaterar
  numera värdet som datum (`yy-MM-dd`, kort eftersom axeln är smal på en telefon).
- **Fondlistas kurser i annan valuta räknas om i stället för att kastas (#43):** #41/#42
  löste den akuta USD-buggen genom att förkasta kurser som inte var i kronor och falla
  tillbaka på Avanza — men det gjorde CPR, Franklin (USD) och Handelsbanken Sverige A1 SEK
  (saknas i fondlista-katalogen, bara A10 finns) permanent beroende av Avanzas eftersläpande
  data. Ny **Riksbanks-källa** (TP-20, `RiksbankFxClient`, öppet dokumenterat myndighets-API,
  verifierat 2026-07-28: `SEKUSDPMI`-serien m.fl., noterade per 1 enhet, historik från 1995)
  ger dagsnoterade växelkurser, cachade i `fx_rates` (historiskt oföränderliga — bara
  saknade dagar hämtas, aldrig om). `CurrencyConverter` (ren/testbar) räknar om fondlistas
  kurs till kronor: 193,48 USD × 9,73973 (2026-07-23) = 1884,44 kr, 0,3 % ifrån Avanzas
  1878,75 kr samma dag (växelkurstidpunkt, inte fel). Saknas en växelkurs för en dag (och
  ingen inom en kort marginal bakåt) utelämnas dagen i stället för att gissas (POR-3); går
  hämtningen inte alls faller fonden tillbaka på Avanza, som redan ger kronor. Ny Room-tabell
  `fx_rates` — kurscachen (`fund_prices`) töms samtidigt, eftersom Avanza och fondlista
  skiljer sig någon promille i växelkurstidpunkt och en otömd cache annars fått en konstlad
  nivåskillnad just där källan byter för en fond, vilket `PortfolioPerformanceCalc` skulle
  läsa som en verklig dagsrörelse. TP-19 uppdaterad: valutakonvertering är inte längre
  medvetet obyggd.
- **Handelsbanken Sverige A1 SEK mappades mot fel andelsklass (bugg, TP-9/TP-13/TP-18, #45):**
  #43:s changelog antog felaktigt att fonden "saknas i fondlista-katalogen, bara A10 finns" —
  den suffixlösa basfonden (`0P00000F8J`, ISIN `SE0000582033`) finns, men `FundNameMatcher`
  returnerade bara **den enda högst rankade kandidaten**. Jaccard-likheten gav syskonen
  "(A10 SEK)"/"(A9 SEK)"/"(B1 SEK)" högre poäng än basfonden (0,6 mot 0,5, båda över
  tröskeln 0,5) eftersom de delar suffix-tokenet "sek" med målnamnets "(A1 SEK)", medan
  basfonden saknar suffix helt. ISIN-verifieringen (`resolveFondlistaFundId`/
  `ImportFundMatcher`) prövade bara den felaktiga toppkandidaten, fann att ISIN inte
  stämde, och gav upp i stället för att pröva nästa rankade kandidat — samma
  andelsklassmönster återfinns i flera Handelsbanken-familjer ("Sverige 100 Index
  Criteria", "Sverige Index Criteria", "Sverige LM Index", "Sverige Selektiv"). Ny
  `FundNameMatcher.rankedMatches` returnerar alla kandidater över tröskeln, fallande
  sorterade; `bestMatch` är nu ett tunt skal ovanpå den. Både `resolveFondlistaFundId`
  och `ImportFundMatcher` provar upp till fem rankade kandidater i turordning innan de
  ger upp till ISIN-kedjan (TP-14).
- **Diagrammet zoomar nu in till senaste månaden som standard (TP-12, #47):**
  `FundLineChart` visade tidigare hela kurshistoriken redan från start — för en fond med
  flera års historik gjorde det den senaste tidens rörelse (och den senaste kursen) svår
  att se bland alla punkter. Vico stödjer initial zoom/skroll via `VicoZoomState`/
  `VicoScrollState`: `Zoom.x(30.0)` säkerställer att 30 _x_-enheter är synliga — x-värdena
  är epoch-dagar, så en enhet är en kalenderdag, vilket ger ungefär senaste månaden.
  `Zoom.max(Zoom.Content, Zoom.x(30.0))` faller tillbaka på hela historiken om den är
  kortare än så, i stället för att zooma in på en delvis tom yta. `Scroll.Absolute.End`
  skrollar till slutet av datan, så den senaste kursen alltid syns direkt. Hela
  historiken nås fortfarande genom att nypa ut eller dra i diagrammet — bara
  standardvyn ändras, inte vad som går att se.
- **Y-axeln tvingade alltid in noll (TP-12, #49):** Vicos standardintervall
  (`CartesianLayerRangeProvider.auto()`) sätter `minY = minY.coerceAtMost(0.0)` — för
  fondkurser, som alltid är positiva och sällan i närheten av noll, klämde det ihop
  kursens faktiska rörelse mot en avlägsen nollinje i stället för att fylla diagrammets
  höjd; kombinerat med förra ändringens månadszoom gjorde det särskilt små, men
  relevanta, rörelser i en enskild månad svåra att se. Ny `PriceRangeProvider`
  (`ui/diagram/FundLineChart.kt`) pads i stället runt kursens egna min/max (±10 % av
  intervallet, eller ±10 % av kursnivån vid en helt konstant kurs) — aldrig knuten till
  noll. Baseras fortfarande på hela historikens min/max, inte bara den synliga zoomade
  delen (Vico räknar om intervallet när modellen ändras, inte när användaren
  zoomar/skrollar) — en fond vars kurs rört sig mycket över åren kan därför fortfarande
  se förhållandevis flat ut i månadszoomen. Ren, testbar logik (`FundLineChartTest`).
- **Periodväljare på diagrammet — löser y-axelns kända begränsning (TP-12, #51):** #49
  dokumenterade att y-axelns padding baserades på *hela* historikens min/max, inte bara
  den zoomade vyn — Vico räknar bara om axlarna när modellen ändras, aldrig när
  användaren nyper/drar, så en fond med stor kursrörelse över flera år kunde fortfarande
  se platt ut i månadsvyn. Löst genom att byta strategi helt: i stället för att zooma
  Vico-vyn på hela historiken filtreras nu datan **innan** den når diagrammet.
  `ChartPeriodFilter` (`domain/usecase/`, ren/testbar) avgränsar punkterna till en vald
  period räknat bakåt från fondens senaste kända kurs (inte dagens datum — annars fick
  en fond utan färsk data ett tomt eller missvisande kort fönster). Fyra
  `FilterChip`-knappar under diagrammet (1 mån/3 mån/1 år/Allt, förvalt 1 mån) styr
  valet; `key(period)` runt `CartesianChartHost` nollställer nyp/drag-läget vid
  periodbyte, så vyn alltid börjar zoomad/skrollad rätt för den nya datamängden i
  stället för att ärva föregående periods läge. Eftersom både `PriceRangeProvider` och
  Vicos x-axel nu bara ser den valda periodens punkter räknas båda axlarna korrekt ut
  för exakt det fönster som visas — TP-12:s tidigare kända begränsning gäller inte
  längre.
- **Periodväljaren visade bara en liten del av perioden (bugg, TP-12, #53):** #51 gav
  `CartesianChartHost` ingen egen `zoomState`, så Vicos standard
  (`Zoom.max(Zoom.fixed(), Zoom.Content)`) gällde — den tillåter aldrig mer utzoomat än
  "naturligt" punktavstånd. För en period med fler punkter än vad som får plats i den
  bredden (framför allt "1 år"/"Allt", men även "3 mån" beroende på skärmbredd) visades
  därför bara svansen närmast slutet (dit `Scroll.Absolute.End` skrollar), inte hela den
  valda perioden — precis den bugg periodväljaren skulle lösa. Fix: `zoomState =
  rememberVicoZoomState(initialZoom = Zoom.Content)` utan `fixed()`-golvet, så
  diagrammet alltid visar ALLA punkter som skickats in oavsett antal. Nypa in för
  detaljer fungerar fortfarande (`maxZoom` opåverkad).
- **Köpdatum markeras i diagrammet (TP-12, #55):** `FondDetaljViewModel` exponerar nu
  fondens köpdagar (`KOP`-transaktioner) i `FondDetaljUiState.purchaseEpochDays`. Ny
  `PurchaseMarkerFilter` (ren/testbar) filtrerar dem till de som ingår i den period
  diagrammet just nu visar — kan vara flera tillfällen — och snappar var och en till
  närmaste kurspunkt: Vicos persistenta markörer (`CartesianChart.PersistentMarkerScope.at`)
  kräver ett x-värde som exakt matchar en punkt i serien, utan interpolering, så en köpdag
  som inte råkar sammanfalla med en cachad kursdag (helg, röd dag, lucka i historiken)
  skulle annars inte visa någon markör alls. `FundLineChart` ritar en vertikal linje och
  en kompakt datumetikett (accentfärgen `secondary`, sedan UI-1 koppar) vid varje sådan punkt.
- **Fondmetadata — grunden för en framtida fondrobot (TP-21, #57):** nytt datalager,
  ingen UI. Avanzas odokumenterade `fund-guide/list`-API (samma källa som TP-14) visade sig
  live vara en frågedriven screener, inte bara en lista — `AvanzaFundListRequestBuilder`
  bygger en payload ur `FundScreenQuery` (fondtyp/region/bransch/fondbolag/risknivå/
  maxavgift/fritext/sortering/offset), `AvanzaFundListParser` tolkar svaret till
  `FundMetadata` + en `FundFilterVocabulary` byggd enbart ur källans egna `filterCounts`
  (aldrig hårdkodade titlar). Ny `FundScreenFilter` (ren/testbar) återskapar källans
  verifierade filtersemantik (OR inom en dimension, AND mellan dimensioner) och används både
  för offline-frågor (`FundMetadataRepository.query`, ÖV-6) och som fallback när källan tyst
  ignorerar ett filter (samma träffantal som en obefiltrerad baslinje). Ny tabell
  `fund_metadata` (`FundMetadataEntity`/`FundMetadataDao`, Room-migrering 7→8) — härledd
  cache-data utanför backup-kontraktet, precis som `fx_rates`. Ny
  `resolveHandelsbankenAvailability` ISIN-verifierar en fonds köpbarhet hos Handelsbanken på
  begäran (samma prioritetsordning som `ImportFundMatcher`, aldrig i bulk eftersom
  fondlista-katalogens HTML saknar ISIN, TP-18d) — en kodgranskning under implementationen
  hittade och fixade en bugg där en ny livehämtning annars tyst skulle nollställt en redan
  uppslagen köpbarhet för en fond som råkade dyka upp i resultatet igen. Källans egna
  avkastnings-/riskmått lagras medvetet inte — `FundAnalysisCalc` förblir appens enda sanning
  för dem.
- **Billigare alternativ — appens första rådgivande funktion (ANA-9, TP-21, #59):** Fonddetalj
  föreslår för ett kvarvarande innehav fonder med identisk exponering men lägre avgift, byggt
  ovanpå #57:s fondmetadata-lager. `FundScreenQuery` (TP-21) utökades med fyra dimensioner
  källan använder men #57 inte täckte — `otherRegion` (en Taiwanfond saknar t.ex. helt
  `COMMON_REGION`, utan `otherRegion` hade regionfiltret blivit tomt och gett fel förslag),
  `alignment` (småbolag/hög utdelning), `interestType` (räntefonders valuta) och `misc` — alla
  med verifierat fungerande serverside-filter. Ny `FeeComparisonCalc` (ren/testbar,
  `domain/usecase/`) kräver **identisk taggmängd** (inte bara ett urval dimensioner) och samma
  `indexFund`-status som innehavet, eftersom källan saknar ett serverside-indexfilter
  (`indexFilter`/`indexFund` ignoreras tyst) — validerat mot verklig data: av 16 kandidater som
  matchade på fondtyp/region/avgift var de som föll bort vid en strikt taggmängdskontroll
  uteslutande aktivt förvaltade fonder som skiljde sig just på indexstatus. `maxTotalFee` visade
  sig vara inklusive gränsvärdet, så "strikt lägre avgift" och "annat ISIN" är egna explicita
  villkor i `rank()`, inte en bieffekt av frågan. `FundMetadataRepository.suggestCheaperAlternatives`
  slår upp innehavet exakt via ISIN (källans `name`-filter accepterar ett ISIN) genom ett nytt
  `findByIsin` — medvetet vid sidan av den befintliga `query()`, vars offline-fallback matchar
  fritext mot fondens *namn* (fel för ett ISIN-uppslag) och vars baslinjelogik för "källan
  ignorerar filtret tyst" bara är meningsfull för kategoriska frågor. Köpbarheten hos
  Handelsbanken verifieras budgeterat (högst tre kandidater visas, högst tio prövas) för att inte
  kosta obegränsat många sidhämtningar. `FondDetaljViewModel` kör jämförelsen som en egen
  engångsuppdatering (samma princip som prisuppdateringen) i stället för reaktivt vid varje
  NAV-tick. Innebar att ANA-3/ANA-5/ANA-6/ANA-7/ANA-8:s "aldrig rådgivning"-klausuler ströks —
  se respektive rad.

  En andra, snävare variant av baslinjeförorening upptäcktes av regressionstestet och fixades
  innan mergning: `candidateQuery` för ett innehav **utan egna dimension-taggar** ger en fråga
  utan kategoriskt filter (bara `maxTotalFee`), som — till skillnad från ett ISIN-uppslag — GÅR
  via `query()`. `query()` tolkade "inget kategoriskt filter" som "hela universumet" och skrev
  över baslinjen med kandidatfrågans (mindre) `totalNoFunds`. Fixat genom att bara sätta
  baslinjen när frågan är helt ofiltrerad (varken kategoriskt filter, `maxTotalFee` eller
  `nameContains`) — en `maxTotalFee`-fråga är en verifierat respekterad avgränsning, inte en
  ofiltrerad baslinje.

- **Portföljens totala fondavgift på Hem (#60):** Ny rad HEM-5 — ett kort som visar vad
  portföljens fondavgifter kostar i kronor per år, ovanpå fondmetadata-lagret (#57) och den
  delade avgift→kr-primitiven från ANA-9 (#59). Verifierat mot källan innan implementation:
  `totalFee` är förvaltning + handelskostnader (0,73 % = ongoingFee 0,66 + transactionFee 0,07
  för Handelsbanken Sverige Index Criteria), så #59 redan valde rätt fält. Namnuppslag mot
  Handelsbanken-fonder är opålitligt (andelsklass-suffix som "(A1 SEK)" ger ofta noll träffar
  på namn), men ISIN-uppslag ger exakt en träff — `Fund.isin` finns redan lokalt via import,
  så `metadataFor` behöver aldrig ett namnuppslag. Ny `FundMetadataRepository.metadataFor`
  slår upp fondmetadata cache-först per ISIN, via samma `findByIsin`-väg som
  `suggestCheaperAlternatives` (utanför `query()`, rör aldrig `lastKnownUnfilteredTotal` —
  regressionstestat). Ny `FundMetadataFreshness.FEE_TTL_DAYS` (30 dygn) täpper en lucka:
  fondmetadata skrivs annars bara över av en livehämtning via `query()`, men en
  cache-först-läsning gör aldrig en sådan — utan egen TTL hade avgiftstotalen kunnat visa
  godtyckligt gamla avgifter. Den delade beräkningen `FeeComparisonCalc.annualFeeKr(feePercent,
  holdingValue)` lyftes ut ur ANA-9:s besparingsformel så portföljtotalen och
  enskild-fond-besparingen inte kan glida isär till olika svar på samma räknestycke.
  Besparingspotential (vad portföljen kan spara genom byte) hörde ursprungligen hit men bröts
  ut till ett eget issue (#61) efter en kostnadsberäkning: en fullständig genomsökning kan
  kosta hundratals hämtningar mot Handelsbankens fondlista, vilket aldrig får ske automatiskt
  på startskärmen.

- **Hem: skroll och avgift per fond (#63):** Granskning efter #60 mergats hittade två
  problem. Hem var **den enda skärmen i appen utan skroll** — `HemContent` la fyra kort i en
  vanlig `Column(fillMaxSize())`; sex av sju skärmar använder redan `LazyColumn` eller
  `verticalScroll`. Uppskattat ur Material3s standardhöjder och kortens faktiska padding
  klipptes avgiftskortet redan **utan en enda flaggad fond** på en typisk telefonhöjd, eftersom
  `Scaffold`s topp-/bottenfält tar bort ~144 dp jämfört med en instrumenterad tests viewport.
  Just därför fångade inte testerna i #60 det: `assertExists()` läser semantikträdet, där en
  `Column` komponerar alla barn oavsett om de syns eller ej. Fixat genom att göra `HemContent`
  till en `LazyColumn` (samma mönster som `FondDetaljScreen`, regel 4). Ny kravrad **UI-5**
  kodifierar invarianten för framtida skärmar och kräver att skrollbarhetstester verifierar
  `performScrollTo().assertIsDisplayed()`, inte bara att en nod finns.

  Samtidigt: `PortfolioFeeCalc.byHolding` — nedbrytningen per innehav, redan beräknad, sorterad
  och enhetstestad i #60 — renderades ingenstans i `FeeCard`. Totalen var inte handlingsbar utan
  att veta vilken fond som kostade mest. HEM-5 utökad med en klickbar rad per innehav, samma
  mönster som HEM-4:s flaggade fonder, återanvänder `PeriodRow`.

- **Samlad besparingspotential med inkrementell ifyllnad via befintlig worker (#61):** Ny
  HEM-6. Omskrivet efter kodverifiering innan implementation — första utkastet ville bygga en
  ny worker, en ny schemaläggare och en skanningsknapp; repot hade redan allt det.
  `FundPriceUpdateWorker` itererar redan alla bevakade fonder på ett schema som redan är
  koalescerat (`FundPriceRefreshScheduler`), så jämförelsen (`scanComparisons`) rider med i
  stället för att duplicera mekaniken. En ny input-data-nyckel (`KEY_SCAN_COMPARISONS`) gör att
  bara den 12-timmars periodiska backstopen skannar — aldrig launch-gaten eller den manuella
  kursuppdateringen, eftersom en jämförelse kan kosta upp till ~50 hämtningar per innehav.
  Inkrementell ifyllnad (högst två innehav per körning, störst värde först) ersatte en
  skanningsknapp helt — med 12-timmarsintervallet räcker det för att en normalstor portfölj är
  genomsökt inom några dygn.

  Nyckelinsikten som gjorde persistensen säker: den sparade kandidaten
  (`cheapestAlternativeFee`) är **värdeoberoende** — `FeeComparisonCalc.rank()` sorterar på
  kronbesparing, men för ett givet innehav är `holdingValue` konstant över alla kandidater, så
  ordningen är identisk med "lägst avgift först". Kronbeloppet självt sparas medvetet inte —
  det räknas alltid om ur innehavets aktuella värde vid visning, annars blir det fel så fort
  NAV rör sig. Tre tillstånd hålls isär genomgående (data och UI): aldrig genomsökt
  (`comparisonResolvedAtEpochDay` null), genomsökt utan träff (satt datum, `cheapestAlternativeIsin`
  null) och genomsökt med träff — annars ser en outforskad portfölj ut som en optimal.

  Room-migrering 8→9 (tre nya kolumner på `fund_metadata`) — till skillnad från #60 och #63 en
  verklig regel 1-punkt, inte en no-op, med `Migration89Test` som bevisar att redan uppslagen
  köpbarhet (#57) överlever. `FundMetadataRepository.toEntityPreservingDerivedState`
  (omdöpt från `toEntityPreservingAvailability`) utökad att bevara även jämförelsefälten vid en
  ny livehämtning — annars skulle varje `query()`/`findByIsin()`-anrop tyst nollställa en redan
  gjord jämförelse, samma klass av bugg som `availableAtHandelsbanken` redan skyddades mot i
  #57.

- **Exponeringskarta i Portfölj (#66):** Ny **POR-9** — ren, ny domänfunktion
  `PortfolioExposureCalc` (`domain/usecase/`) bryter ner portföljens värde per fondtyp, region
  och index/aktivt förvaltat, viktat på innehavens aktuella värde. Ingen ny nätverkskod —
  återanvänder `FundMetadataRepository.metadataFor` (från #60), aldrig
  `suggestCheaperAlternatives` (samma avgränsning som HEM-5: att öppna Portfölj utlöser ingen
  köpbarhets- eller alternativskanning).

  Verifierat mot källan innan implementation (999 av 1499 fonder, två åtskilda skivor) att
  fondtypen måste läsas ur `TYPE`-taggens `title`, inte ur `FundMetadata.fundType` — fältet är
  en engelsk transportkod vars gruppering dessutom skiljer sig från taggens (`EQUITY_FUND`
  förekommer på fonder taggade både "Aktiefond" och "Alternativa"). Ett tidigare, mindre
  stickprov (200 fonder, från #57/#59) hade fel motivering för att utesluta `ALIGNMENT`/
  `INDUSTRY` (de är inte flervärdes, bara lågt täckta) och underskattade `MISC`/`INTEREST`s
  flervärdeshet (10,5 % respektive 2,9 %, mot 3,5 % totalt tidigare) — den nya, bredare
  verifieringen ersätter den gamla i POR-9-texten.

  Ny delad komponent `ExposureBar` (`ui/components/`) — en proportionell radlista i stället för
  ett nytt diagram-bibliotek: Vico (TP-12) är kartesiskt utan tårtdiagram-stöd, och en
  återhållsam textrad matchar appens stil bättre (regel 4). Varje dimensions okänd-hink
  (`Dimension.unknownValueKr`/`unknownCount`) visas sist och med en dämpad stapelfärg
  (`outline`), tydligt skild från de riktiga kategorierna.

  `PortfoljContent` skrevs om från en fast `Column { TotalCard; LazyColumn }` till en enda
  `LazyColumn` med `TotalCard`/`ExposureCard` som egna `item {}` — den gamla strukturen hade
  gjort exponeringskortet till ett fastnitat, icke-skrollbart element ovanför innehavslistan,
  exakt buggklassen UI-5 kodifierade efter #63. Ingen Room-migrering — ren härledning ur redan
  cachad `fund_metadata` och befintliga innehav/kurser, ett äkta regel 1-no-op.

  CI fångade ett testfel i PR:n (inte gissat, inte förbisett): skrollbarhetstestet för Portfölj
  återanvände HEM-4:s `onNodeWithText(...).performScrollTo()`-mönster rakt av, men Portföljs
  innehavsrader är en riktig lazy `items()`-lista (till skillnad från HEM-4:s flaggade fonder,
  som alla ligger under en enda icke-lazy `Column` i ett enda `item {}` och därför redan är
  komponerade). `performScrollTo()` kräver att noden redan finns i semantikträdet — den tionde,
  ännu okomponerade raden hittades aldrig. Fixat med en taggad `LazyColumn`
  (`PORTFOLJ_LIST_TEST_TAG`) och `performScrollToIndex`, som skrollar en genuint virtualiserad
  lista till rätt index innan den läses av. UI-5 uppdaterad med distinktionen mellan de två
  fallen så nästa lazy-lista-test inte gör samma antagande.

- **Riskprofil — målrisknivå och jämförelse mot innehavens faktiska risk (#68):** Ny **SET-3**
  (enkät + målnivå under Inställningar) och **HEM-7** (jämförelse på Hem) — den saknade
  förutsättningen fem tidigare issues (#57/#59/#60/#61/#66) alla sköt upp en riktig köp-/
  rebalanseringsrekommendation till: appen visste inget om användarens risktolerans.
  Rebalanseringen själv är fortfarande ett eget, senare issue — det här levererar bara profilen.

  Första utkastet ville bygga en **målallokering per fondtyp** ovanpå POR-9:s
  exponeringsdimensioner (t.ex. "Balanserad = 60 % aktiefond / 40 % räntefond"). Verifiering mot
  källan (999-fondsstickprovet från #66) visade att `FundMetadata.risk` redan finns på varenda
  fond, redan cachas (TP-21) och aldrig visades i UI:t — en målrisknivå (ett tal på en
  källdefinierad skala) blev alltså gratis given befintlig data, i stället för en helt påhittad
  fördelningsmatris. Löste samtidigt blandfondsproblemet: appen vet inte en blandfonds interna
  aktie-/räntefördelning, men på riskskalan har den bara en risksiffra som alla andra.

  Ny domän: `RiskProfileCalc` (`domain/usecase/`) — tre frågor (tidshorisont, reaktion vid en
  30 %-nedgång, primärt mål) poängsätts och mappas mot skalans faktiska nivåer, **aldrig**
  hårdkodade. Skalans nivåer (`FundMetadataRepository.knownRiskLevels`) är unionen av senast
  kända filtervokabulär (som bara fylls av Fondsök/ANA-9, ofta tom för en användare som aldrig
  öppnat dem) och redan cachade fonders egen `risk` (fylld redan av HEM-5/POR-9:s
  `metadataFor`-anrop, mer pålitligt populerad för en användare med innehav) — en genuin
  robusthetsvinst upptäckt under research, inte i det ursprungliga issuet. `PortfolioRiskCalc`
  räknar innehavens värdeviktade snitt, med samma precisionsdisciplin som ANA-1: måttet heter
  vad det är, inte "portföljens risk" (korrelation/diversifiering modelleras inte).

  Enkäten föreslår, användaren äger: målnivån går att sätta direkt i nivåväljaren utan att
  svara på en enda fråga, och ett eget val vinner alltid över förslaget. Både nivån och
  enkätsvaren persisteras separat i `PreferencesRepository` (DataStore) — svaren för sig, så en
  framtida ändring av poängsättningen inte tyst skriver om en gammal slutsats. Det här är den
  **första genuina användardatan** i DataStore sedan backupen stubbades (till skillnad från
  `lastPriceSyncEpochMillis`/`fundFilterVocabulary`, uttryckligen cache-metadata) — `StubBackupRepository`s
  TODO uppdaterad att nämna den explicit, och en `PreferencesRepositoryTest` (ny, DataStore
  fungerar direkt i ett JVM-test) bevisar rundturen i väntan på riktig Drive-backup (TP-7).

  Ny delad `ChoiceChipRow` (`ui/components/`) extraherad ur Inställningars tidigare privata
  `ThemeChip` — enkätens tre frågor och nivåväljaren återanvänder samma val-mönster som
  temaväljaren i stället för en egen variant (regel 4). Riskraden på Hem återanvänder `PeriodRow`s
  `valueText`-läge (samma användning som ANA-7:s riskmått) — en risknivå är en position på en
  skala, inte en andel, så #66:s `ExposureBar` hade varit fel komponent trots ytlig likhet.
  Ingen Room-migrering.
