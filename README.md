# Fonder – Android

App för att hålla koll på fonder: ladda kurser, registrera transaktioner, räkna ut värde
och visa utveckling i diagram — med datan sparad i ditt Google-konto (Firestore, #341).

> Version: 2.3.1 (följer `versionName`/[KRAVLISTA.md](KRAVLISTA.md))

**Kravspecifikation:** [KRAVLISTA.md](KRAVLISTA.md) · **Utvecklingsregler:** [CLAUDE.md](CLAUDE.md)

> **Bidrar du (eller en AI-assistent) med kod?** Läs [CLAUDE.md](CLAUDE.md) först — den
> samlar projektets fyra icke-förhandlingsbara regler: datasäkerhet (backup/restore),
> tester på alla nivåer, aktuell kravlista och återbruk av delade komponenter.

---

## Status

Projektet är i **tidig fas**. Grunden (arkitektur, tema, Room/DataStore, navigering,
repository-kontrakt, CI) finns; slutfunktionerna byggs som egna issues:

- [x] Kurskälla från Handelsbanken utan inloggning (spike #2 → implementerad i #3)
- [x] Fondtransaktioner (köp/sälj) (#4)
- [x] Värdeberäkning, nuvarande värde (#6)
- [x] Historisk värdeutveckling i tabell och diagram (#7)
- [x] Import av befintliga innehav (Handelsbanken-Excel) (#8)
- [x] Kurshistorik sedan första köpet, utan datumtak (#7-uppföljning, källan utnyttjad fullt ut i #37)
- [x] Import av exakta transaktioner från PDF-avräkningsnotor, flera samtidigt (#8-uppföljning)
- [x] Import av köp och sälj från Avanzas transaktionsexport (Excel eller CSV), rader som redan
      finns förvalda som bortvalda (IMP-10, IMP-11, #305, 1.15.0)
- [x] Import av Avanzas avräkningsnotor (PDF) med courtage (IMP-12)
- [x] Töm databasen från Inställningar, med bekräftelse (SET-1)
- [x] Realiserat resultat (genomsnittsmetoden, som K4) och avgifter vid försäljning, på säljraderna i Händelser (#10, sedan 0.62.0 ingen egen vy)
- [x] Hem — startskärm med portföljens dag/vecka/månadsresultat (#14)
- [x] Analys — nyckeltal och säljsignal-status per innehav, summeringskort på Hem (#16)
- [x] Fondmetadata (avgift, kategori, risk) — sökbart datalager, grund för en framtida
      fondrobot (#57)
- [x] Billigare alternativ till ett innehav — appens första rådgivande funktion, i Fonddetalj
      (ANA-9, #59)
- [x] Portföljens totala fondavgift per år, kort på Hem (HEM-5, #60)
- [x] Samlad besparingspotential, persisterad jämförelse med inkrementell bakgrundsifyllnad
      (HEM-6, #61)
- [x] Exponeringskarta i Portfölj — andel per fondtyp, region, index/aktivt (POR-9, #66)
- [x] Riskprofil — enkät, målrisknivå och jämförelse mot innehavens faktiska risk (SET-3/HEM-7, #68)
- [x] Fondkortet som beslutsstöd — byte överst, foldouts, risknivå överallt och
      jämförelsediagram mot föreslagen fond (ANA-10/ANA-11/UI-10, #85)
- [x] Bytesplanen räknas om på begäran — knapp på riskkortet plus automatiskt vid ändrad
      riskprofil/kontotyp (HEM-8/SET-3/SET-4, #88)
- [x] "Genomförd"-kvittering även på fondkortets bytesförslag, via delad komponent (ANA-10, #90)
- [x] Avgiftsbytena spelas in i facit och kan kvitteras, redovisade skilt från bytesplanens
      byten (ANA-9/ANA-10/SET-5, #91) — varje visat alternativ, oberoende av jämförelsens
      TTL (#93)
- [x] Riskprofil som målfördelning över flera risknivåer, i stället för en enda nivå (SET-3/HEM-7/POR-9, #71)
- [x] Bytesplan i ISK: rangordnade fondbyten mot målfördelningen, med facit-inspelning (SET-4/HEM-8, #70)
- [x] Säkerhetskopiering till fil — export/återställning av all användardata via SAF (SET-6, #82)
- [x] Google-inloggning — Firebase Auth + Credential Manager, i avatarmenyn (NAV-7)
      (TP-6, #106)
- [x] ~~Google Drive-backup — hela backup-kontraktet till `appDataFolder` på begäran
      (TP-7 steg 2 / SET-7, #110)~~ *(borttagen i #341 steg E: datan ligger i kontot i Firestore,
      med krypterad veckobackup; kopian till fil finns kvar. Har du bara en Drive-kopia och ingen
      data på telefonen: återställ den med 1.15.1 innan du uppdaterar)*
- [x] ~~Påminnelse på Hem när data ändrats sedan senaste säkerhetskopian till fil (HEM-12)~~ *(borttagen efter #341 steg E)*
- [x] Fliken Beslut — pågående byten, bytesplanen och vägen till Facit på ett ställe, med antal
      på flikens kopparmärke och i Översiktens "Att besluta" (NAV-9, HEM-13)
- [x] Jämförelse — dina fonder mot ränta, Stockholmsbörsen, världsindex och ett eget val, i kronor och
      procentenheter per period, med Facit för bytena (HEM-21, #359)
- [x] Följ och Avstå på bytesförslagen — ett avstått fondpar döljs i 30 dagar och kan ångras
      (HEM-14)
- [x] Billigare alternativ som egna förslag på Beslut, med Följ och Avstå, i flikens antal och i
      "Att besluta"; avstådda förslag döljs även i Fonddetalj (ANA-9, ANA-10, HEM-13, HEM-14, NAV-9)
- [x] Byten: bevakningen kopplad till sälj- och köptransaktionen, bytesväljaren i formulär och
      PDF-import, likvid på väg i bytesplanen och omräkning efter varje transaktion
      (BYT-1–BYT-3, #143/#144)
- [x] Vad fonderna äger på Innehav — största bolag, länder och branscher räknat genom fonderna och
      samma bolag i flera fonder som undre gräns (POR-13, POR-14, TP-23, #307)
- [x] Handlar hos Handelsbanken eller Avanza — bytesförslag och billigare alternativ prövas mot vald
      bank, hos Avanza utan fondlista (SET-13, #308, 1.14.0)
- [x] Flytten på Målportfölj — flyttat, kvar att sälja och på väg mellan bankerna, härlett ur
      målportföljen (HEM-19, #309, 1.14.0)

---

## Design

Visuell identitet **Nordisk blå** (primär `#1F4E79` ljust, `#9CC4F0` mörkt) med
kopparaccent (`#B4552F` ljust, `#FFB59A` mörkt) i **Material 3 Expressive**, **fast palett** (ingen dynamisk färg), ljust + mörkt
tema. Rubriker i **Space Grotesk**; belopp med **tabulära siffror**. Avkastning visas med
semantisk färg **och** tecken/pil (aldrig färg ensam).

---

## Kom igång

### Förutsättningar

- Android Studio (senaste), JDK 21, Android SDK API 37 (compileSdk), minSdk 30

### Bygg och kör

```bash
./gradlew :app:assembleDebug
```

Öppna i Android Studio och kör på en enhet/emulator (API 30+).

### Google Services

Google-inloggningen (TP-6) och Firestore (NFR-8) kräver en `google-services.json`
från Firebase Console i `app/`. Filen är **incheckad** — `google-services`-pluginet läser
den vid varje bygge, så utan den i repot går CI inte att köra. Drive-backupen (#110) är
borttagen sedan #341 steg E.

Signeringsnycklar (`*.jks`, `*.keystore`) får **aldrig** checkas in — CI har en grind som
fäller bygget om någon gör det. Undantaget är `app/debug.keystore`, som är avsiktligt
incheckad med Androids kända standardlösenord.

Uppsättningen — Firebase-projekt, SHA-1-fingeravtryck och OAuth-medgivandeskärm — är
dokumenterad steg för steg i **[docs/GOOGLE-SETUP.md](docs/GOOGLE-SETUP.md)**.

---

## Releasebygge och signering

Releasebygget signeras med `app/fonder.jks` (git-ignorerad). Lösenord läses ur
`local.properties` eller miljövariabler — saknas de byggs `release` osignerat i stället
för att fela.

**local.properties (lokalt, git-ignorerad):**
```properties
signing.storePassword=<lösenord>
signing.keyAlias=fonder
signing.keyPassword=<lösenord>
```

**GitHub Secrets (CI):** `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`,
`SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`. `.github/workflows/release.yml` avkodar
keystoren, bygger och publicerar en signerad APK — hela släppet går därmed att köra från
telefonen. Releasen görs bara från `master` när CI (`ci-ok`) är grönt på commiten, och kör lint
och instrumenttesterna om de inte redan körts gröna för samma kod (skill `ci-budget`). Se [docs/GOOGLE-SETUP.md](docs/GOOGLE-SETUP.md) för hur nyckeln skapas och
läggs upp.

---

## Versionshistorik

Raden skrivs i funktions-PR:en som höjer versionen (CLAUDE.md → PR-flöde) och sammanfattar det
**användarsynliga** som kommit sedan föregående version. Den är avsiktligt kort — motiven
bakom besluten står i [KRAVLISTA.md](KRAVLISTA.md), som uppdateras löpande när varje
ändring landar. Tabellen börjar vid 0.51.0; för allt före det är KRAVLISTAs `Historik`
den fullständiga källan.

| Version | Innehåll |
|---|---|
| 2.3.1 | **Valbar rad från biblioteket** (android-ui #156, 5.9.0 → 5.13.0): Jämförelsens referensrader står på bibliotekets `RadioRow` i stället för en egen rad; radens hörn är 10 dp som andra rader i kort (var 16 dp). Inget annat ändrat. |
| 2.3.0 | **Jämförelse** (#359): ny skärm från Översikten med dina fonder mot ränta, Stockholmsbörsen, världsindex och ett eget val, i kronor och procentenheter för vald period, ett diagram mot en referens i taget och Facit för bytena. Översikten har bara sin egen kurva och en länk dit. I Inställningar ersätter raden Jämförelse raderna Jämförelsefond och Facit, och på Beslut har kvitterade förslag länken Visa facit. |
| 2.2.0 | **Målportföljen är appens enda mål.** Utan målportfölj är första rådet att sätta en (#352). Bytesförslagen mot riskprofilen blir ett val i Inställningar, av som förval (#352). Målportfölj visar målet mot riskprofilen (#352). **Säljråd först när en fond ligger utanför sitt 5/25-band**: ställ tillbaka hela portföljen, räknas i märket och notisen och kan hoppas över i 30 dagar (#351). En fond utanför målet kan **behållas** utan att spärra säljrådet (#356). |
| 2.1.0 | **Avanzas avräkningsnota** (#350): Importera transaktioner tar också PDF:en Avanza skickar efter ett köp – datum, antal, kurs och courtage som avgift, fondmatchning och dubblettkontroll som för övriga filer (IMP-12, IMP-6, IMP-7). Säljnotan är inte verifierad mot en riktig fil. |
| 2.0.0 | **Fonderna sparas i ditt Google-konto** (#341): inloggning krävs innan flikarna visas, och första starten flyttar telefonens data till kontot (Firestore) efter en sparad kopia, kontrollerad post för post (TP-6, NFR-9, TP-4, NFR-8). **Drive-backupen är borta** – kopian till fil finns kvar, och kontots data säkerhetskopieras krypterat varje vecka (SET-7 struken, TP-7, SET-6). Påminnelsen om säkerhetskopia på Översikt är borta (HEM-12 struken, #348). Har du bara en Drive-kopia och ingen data på telefonen: återställ den med 1.15.1 innan du uppdaterar. |
| 1.15.1 | **Sälj ur importen på rätt fond** (#339): en fond tillagd via Fondsök utan ISIN fick inte importens sälj när katalogen inte svarade – säljet hamnade på en ny dubblett och innehavet låg kvar. Bevakade fonder utan ISIN prövas nu först (TP-13). |
| 1.15.0 | **Importera transaktioner från Avanza** (#305): plusmenyns och Inställningars import heter nu Importera transaktioner och tar Avanzas transaktionsexport (Excel eller CSV) bredvid Handelsbankens avräkningsnotor – köp och sälj med courtage, övriga rader redovisade per typ (IMP-6, IMP-7, IMP-10). En rad som redan finns bland transaktionerna är förvald som bortvald och märkt (IMP-11). |
| 1.14.0 | **Enklare för nybörjare och Avanza:** Översikt säger "Du har tjänat/tappat" med ett råd och en knapp (HEM-1, HEM-13), Fonddetalj leder med innehavet och ett råd (ANA-10), Innehav visar fondlistan först (POR-12) och **vad fonderna äger** – största bolag, länder och branscher genom fonderna och samma bolag i flera fonder (POR-13, POR-14, TP-23, #307), belopp utan ören från 1 000 kr (UI-20). **Målportfölj** per fond och kalkylatorn **Nya pengar** (SET-12, HEM-18, ANA-16, #323). **ETF:er** via Avanza (TP-22, POR-11, #318) och **Avanzas fonder i Fondsök**, Avanza förvalt (#328). **Ändra en transaktion** utan att bryta bytet (TRX-10, #319). **Notiser** när ett beslut väntar, av som förval (SET-11, BYT-6, #320). **Facit** på det verkliga säljbeloppet (SET-5, #325). **Handlar hos** Handelsbanken eller Avanza: bytesförslag och billigare alternativ bara bland fonder som går att köpa hos banken (SET-13, #308). **Flytten** på Målportfölj: flyttat, kvar att sälja och på väg mellan bankerna; ersätter kortet "Utanför målet" (HEM-19, #309). ISK-parametrar för 2027 (#313), småfel i text och siffror (#316), periodvalet på en rad, helt "1." i bytesplanen och säljets färg efter resultatet i Händelser (TRX-1, UI-12, #334), beräkningar och PDF-import utanför huvudtråden (#315). Backupen får bankvalet; äldre filer läses och ger Handelsbanken. |
| 1.13.2 | **Lika kort överallt** (android-ui #145, 5.7.0): 16 dp mellan kort och grupper (också fondens detaljvy och beslutsskärmen), radhörn 10 inuti kort; inställningarnas grupper är `SettingsGroup`. android-ui 5.6.0 → 5.7.0. |
| 1.13.1 | **Snackbar vid utloggning** (android-ui #142, avatarmenyerna lika i alla appar): efter Logga ut visar appen snackbaren "Du är utloggad." (NAV-7, TP-6). |
| 1.13.0 | **Snackbar vid ny version** (android-ui #142): när en nyare release finns visar appen en snackbar "Ny version X finns" med åtgärden **Hämta**, en gång per version (NAV-10). android-ui 5.4.0 → 5.6.0. |
| 1.12.5 | Pågående bytes svep åt vänster på ett handplockat alternativ använder bibliotekets `SwipeToDelete(delete)` med frågan inbyggd, i stället för dialogens läge skrivet för hand (android-ui #140). Inget synligt ändrat. |
| 1.12.4 | **Händelser snyggare** (TRX-1): datumkolumnen borta, en etikett per månad och dagen först i undertexten ("28 nov · Sälj · vinst …"), så att fondnamnet får hela bredden. **Ikonerna** kommer från android-ui:s gemensamma Lucide-uppsättning; appens 11 egna kopior är borta (#297). android-ui 5.1.0 → 5.4.0. |
| 1.12.3 | **Profilbilden i avataren** (NAV-7): inloggad visar avataren Google-kontots bild i stället för initialerna; initialerna bara när kontot saknar bild. |
| 1.12.2 | **Pluppen på avataren** (NAV-7): inloggad en grön plupp när appen har internet – samma gröna i alla Kodhäst-appar – och en grå ihålig ring utan nät; utloggad ingen. Ny behörighet `ACCESS_NETWORK_STATE` (TP-8). android-ui 4.0.0 → 5.1.0. |
| 1.12.1 | **En primär knapp per vy** (android-ui 4.0.0, D-3): knapparna utan uttalad variant är tonade i stället för fyllda – Inställningarnas Välj jämförelseindex, Exportera och Säkerhetskopiera till Drive, och Hämta i Om. Spara (ISIN) och importens slutknapp är fyllda som förut. Inga beteendeändringar. android-ui 3.14.0 → 4.0.0. |
| 1.12.0 | **Ny version finns** (NAV-10): en prick efter versionen i sidhuvudet när en nyare release finns, "Ny version X finns" under Om i kontomenyn och Hämta i Om. android-ui 3.12.0 → 3.14.0 (3.13.0: `SwipeToDelete` med frågan inbyggd, inget synligt ändrat). |
| 1.11.5 | **Samma textstorlek i fondfaktakortet och analyskorten** som på skärmarna runt omkring (16 sp i stället för 14 sp, `AppTheme.typography`). Inga beteendeändringar. |
| 1.11.4 | **android-ui 3.12.0**: tidsväljarens rullhjul visar talen i appens typsnitt med tabulära siffror och i storlekar som får plats (45 sp i mitten, 32 sp ovanför och under), och rubriken "Välj tid" har samma stil som övriga dialoger. Inga beteendeändringar. android-ui 3.11.1 → 3.12.0. |
| 1.11.3 | **android-ui 3.11.1**: mildare oskärpa under sidhuvudet (8 dp som tonar ut över 24 dp i stället för 16 dp över 32 dp), så raden under sidhuvudet går att läsa. Inga beteendeändringar. android-ui 3.11.0 → 3.11.1. |
| 1.11.2 | **android-ui 3.11.0**: menyer, dialoger och väljare får kant och tonad skugga som snackbaren; dialogerna blir 56 dp smalare. Inga beteendeändringar. android-ui 3.9.0 → 3.11.0. |
| 1.11.1 | **Förbudslistan som ReseApotekets** (fonder #280 F): feature-koden tar textstilen ur `AppTheme.typography` (brödtext och belopp i rader `body`, rubriker i kort `itemTitle`) i stället för `MaterialTheme.typography` – några texter på Beslut, Facit, Riskprofil, importen, transaktionsformuläret, Pågående byte och Händelsers belopp går från 14 till 16 sp, som samma sorts text på de andra skärmarna och i de andra apparna. Riskprofilens procentfält tar en tredjedel av raden i stället för 100 dp. Fondsöks bock är bibliotekets ikon, och `material-icons-extended` är inget beroende längre. Förbudslistan stoppar nu också `MaterialTheme.typography`, `fontWeight`, literal bredd/storlek/clip, `LazyColumn`, `Scaffold`, `Snackbar`, `RadioButton`, `SegmentedButton`, `ToggleButton`, `Slider`, `SwipeToDismissBox`, Expressive-opt-in och `Icons.` i feature-kod |
| 1.11.0 | **Radera en rad som i de andra apparna** (fonder #280 D, android-ui #118, TRX-2, ANA-13, UI-16): Händelsers rad står på android-ui 3.9.0:s `Foldout` med chevron; Radera står sist i det utfällda efter "Bevaka alternativ", och svep åt vänster begär samma radering. Båda frågar i "Radera transaktion?". Långtrycket raderar inte längre. I Pågående byte heter ett handplockat alternativs knapp Radera (felfärg) och frågar först; svep åt vänster på kortet gör samma sak |
| 1.10.1 | **Förklaringsraderna på bibliotekets läge** (fonder #280 E, ingen synlig ändring): `ExpandableInfoRow` håller inte längre sitt eget utfällda läge utan använder android-ui:s `Foldout` med sparat läge och `onExpand`. `PeriodRow`, `ApproxTaxRow`, `ValueAsOfRow`, `FollowedToggleRow`, `ImportCompleteDialog` och `copyableFundName` stannar: de har redan ingen egen layout, bara Fonders formatering och texter, och används på två eller fler ställen |
| 1.10.0 | **Avatarmenyn och riskvalet från biblioteket** (fonder #280 C, NAV-7, TP-6, SET-9, SET-10, ANA-13): kugghjulet på Översikt är ersatt av avataren i sidhuvudet på alla flikar, med Inställningar, Om Fonder (egen vy), Logga in/Logga ut och – i debugbygget – Komponentgalleri, som i ReseApoteket och Dagboken. Google-kontot och Om-kortet har flyttat ur Inställningar. Köpnivån i Pågående byte väljs med bibliotekets chips 1–7; säljfondens nivå står i texten under i stället för som en ram (Fonders egen `RiskLevelPicker` är borta) |
| 1.9.7 | **android-ui 3.6.0 → 3.8.0** (fonder #280 B): en borttagen bytesbevakning har åter rubriken "Bevakningen finns inte" (NFR-6, ANA-12, bibliotekets `errorTitle`); dialoger och ark suddar innehållet bakom (när enheten har oskärpa mellan fönster påslagen), listor och detaljer suddar överkanten under sidhuvudet när de rullats, och tidsväljaren är rullhjul i stället för urtavla. Omtagna skärmdumpar: bara komponentgalleriet (bibliotekets nya delar) |
| 1.9.6 | **Versionen i sidhuvudet** (NAV-7, android-ui #95): versionen står litet efter appnamnet i flikarnas sidhuvud, som i de andra Kodhäst-apparna. android-ui 3.2.0 → 3.3.0 |
| 1.9.5 | **Dra ned och spara med prickar** (UI-11, UI-19, NAV-6): dra-ned-indikatorn och sparaknappen är Kodhäst-prickarna i stället för snurror, och dra-ned-indikatorn syns bara när du själv drar (android-ui 3.2.0). |
| 1.9.4 | **Samma utseende som ReseApoteket och Dagboken** (UI-12, UI-13, UI-17): laddningen är Kodhäst-prickarna, tillståndsmärkena är runda och statusbannern i Fonddetalj är ett vanligt kort med 22 dp hörn. Bara färger och typsnitt skiljer nu. |
| 1.9.3 | **Säljsignalens gula går att skilja från den röda** (UI-1, ANA-3): den gula nivån är en egen bärnstensfärg i stället för kopparaccenten, och pricken läses av skärmläsaren ("Säljsignal: Bör ses över") på Innehav, Översikt och Fonddetalj. |
| 1.9.2 | **Valet i Fondsök tappas inte längre** (HEM-10, ANA-13): referensfonden som väljs från Inställningar och alternativet som läggs till i Pågående byte sparas av skärmen man kommer tillbaka till. Förut sparade valskärmen själv och stängdes direkt, så en sparning som väntade på fondens ISIN kunde avbrytas, och felen "ISIN saknas" och "taket nått" syntes aldrig. |
| 1.9.1 | **Komponentgalleriet är bibliotekets** (UI-13, bara debug-bygget): Inställningar → Komponenter visar android-ui:s `ComponentGallery` med alla delade komponenter först och Fonders egna (belopp och andelar, kort, märken och val, analys, diagram) som `appSections` efter – ingen kopia av bibliotekets delar längre. Ingen ändring i release-bygget. |
| 1.9.0 | **Facit, Pågående byte och importerna från biblioteket** (SET-5, ANA-12, IMP-4, IMP-6, UI-8, UI-19): de sista underskärmarna står på bibliotekets list- och detaljramar, som i ReseApoteket och Dagboken. Facit visar förslagen som hopfällbara rader i en grupp, med fördelningen per horisont och plats i planen hopfälld i summeringen. Importerna börjar med filvalet som ett tomt läge och visar raderna som kort med importknappen fast under. Inga snurror i kort eller diagram längre – ett jämförelsediagram som hämtas säger "Hämtar …". Besluts kort har bibliotekets vanliga luft. |
| 1.8.0 | **Val, fält och hopfällbart från biblioteket** (UI-12, UI-13, UI-16, UI-19, TRX-3, android-ui 3.1.0): valen är bibliotekets – tema, kontotyp, bevakningstid, Händelsers filter och Köp/Sälj är segmentval i stället för en knappgrupp som skrollar i sidled, och riskenkätens svar och diagrammets sex perioder är chips som bryts på flera rader i stället för att klippas. Fondväljarna och importens väntedialog (nu med Kodhäst-prickarna) är bibliotekets, liksom långtrycks-kopieringen av fondnamn och de hopfällbara sektionerna (Analys, ordlistan, Avslutade och överhoppade, Facits radkort). Typen i ett förifyllt formulär från Följ visas som ett låst fält. Tillståndshjälparna (`itemsOrEmpty`, `catchAsListError`, `RetrySignal` m.fl.) kommer från `ui-common`; de lokala kopiorna är borta. |
| 1.7.0 | **Inställningar från biblioteket** (SET-1–SET-10, UI-13): Inställningar står på bibliotekets `SettingsPage` med en grupprubrik över varje kort (Google-konto, Utseende, Portfölj, Data, Säkerhetskopiering, Farozon, Om appen). Kontot är bibliotekets kontorad med "Logga ut" som frågar först, valen (tema, kontotyp, bevakningstid) är segmentknappar, och Riskprofil, Facit och importerna är rader med pil. Ingen snurra i korten – bakgrundsjobb syns som prickarna i toppraden. Om-kortet visar versionen och Kodhästs signatur. |
| 1.6.0 | **Översikt, Innehav och Beslut från biblioteket** (NAV-6, HEM-12, HEM-13, POR-5, POR-8, POR-9, UI-13, android-ui 3.1.0): de tre flikarna står på bibliotekets ramar och kort, som i ReseApoteket och Dagboken. En laddningsindikator i sidhuvudet i stället för en snurra per kort – ett kort vars värde är på väg säger "Hämtar …". Översikten börjar med banderollen "N beslut väntar", och kugghjulet till Inställningar sitter i dess sidhuvud. Innehav visar fonderna som en lista med perioderna på en rad, och exponeringen och riskkortets nivåer är bibliotekets staplar. Djupare skärmar har prickarna före rubriken. Värderaderna (`PeriodRow`) är bibliotekets, så de är lite större även i Facit, Händelser och fondfaktakortet. |
| 1.5.0 | **Navigationen från biblioteket** (NAV-6, NAV-7, NAV-8, UI-14, android-ui 3.0.0): flikarna har Kodhäst-sidhuvudet med Fonders ikon och namn, och rubriken krymper när man rullar; prickarna före rubriken hoppar medan kurserna uppdateras, i stället för snurran i rubrikraden. Flikraden har en ljus ton, plusmenyns val har ikoner, och skärmbytena glider in som i ReseApoteket och Dagboken. |
| 1.4.0 | **Samma form som ReseApoteket och Dagboken** (UI-12, UI-13, android-ui 3.0.0): korten har bibliotekets 22 dp hörn (förut 18) och bibliotekets standardluft; fält, menyer, dialoger och ark har bibliotekets former. Fonder sätter ingen egen form eller kortstil längre. Färger och typsnitt är desamma. |
| 1.3.0 | **Djup och tryckkänsla** (UI-18, android-ui 1.4.1): knappar, valda chips och flikar, kryss, stegare, växlar, fältet i fokus, meddelanden, menyer och dialoger får ljuskant, svagt skimmer och mjuk blåtonad skugga, och knappar sjunker in när de trycks. Korten får en hårfin blå kant och mjuk skugga i stället för den grå konturen. Färgerna är desamma. |
| 1.2.0 | Fonder ser ut som ReseApoteket och Dagboken men behåller sina färger: större knappar utan formbyte, flikraden med vald flik i blått och plusknappen i koppar sist i raden, som öppnar en meny med samma fyra val; tonad tillbakapil, bibliotekets kryssrader på importen och "Försök igen" när en import eller ett pågående byte inte gick att läsa (#261). Textstilar och avstånd hämtas ur android-ui:s roller och steg, utan att något syns (#261 del 2). Facits rader fälls ut från rubriken som appens övriga utfällbara delar och läses upp som utfällda eller hopfällda (#261 del 3). |
| 1.1.0 | Avsändaren Kodhäst syns: signaturen "En kodhäst-app" sist i Inställningar, ordmärket på startskärmen (Android 12+), hästen i tomma lägen, två prickar före avsnittsrubriker och två kopparprickar i appikonen. Fonders färger och laddning är desamma (#252). |
| 1.0.1 | Nytt kodpaket `se.kodhast.fonder` och android-ui 1.0.0 från Kodhast. Inget nytt för användaren: appens id är detsamma, så appen uppdateras ovanpå den gamla och ikonen ligger kvar. **Öppna appen en gång efter uppdateringen**, för först då köas kursuppdateringen i bakgrunden om (#253). |
| 1.0.0 | Bevakningstiden för pågående byten går att välja i Inställningar (14, 30, 60 eller 90 dagar, standard 30). "Bevaka alternativ" i Händelser visas bara för sälj inom den tiden, så Pågående byte hoppar inte längre tillbaka efter en sekund (#244). Fondnamnet i Fonddetaljs topprad går också att kopiera med långtryck (#248). |
| 0.87.0 | Fondnamn går att kopiera: håll fingret på namnet i infokortet, bevakningen, Fonddetaljs byten och alternativ, Portföljen, Översikten och Fondsök (Transaktioner undantaget, där långtryck tar bort). |
| 0.86.0 | Enklare Beslut: riskkortet med Ändra mål överst (eller Sätt ett mål), varje råd visas som sin följd per risknivå ("Sänker risken · steg 1", "Sparar avgift · påverkar inte risken"), ett infokort med köpfondens fakta och upp till tre alternativ, dra ned i stället för knappen Räkna om bytesplanen, och orden Jag har sålt / Hoppa över / Överhoppat (#240). |
| 0.85.0 | Intern: varje förslag i bytesplanen sparas med upp till tre andra köpbara fonder på samma risknivå (avgift, risk, kategori, typ, fondbolag och 12-månadersavkastning) och tar dem med i säkerhetskopian – underlaget för infokortet på Beslut (#239). Databasen uppgraderas till version 22. |
| 0.84.0 | Riskkortet på Översikten har en stapel per risknivå med ett streck för målet, en mening om läget (för mycket risk, för lite, fel mix eller i linje) och hur mycket bytesplanen flyttar. Likvid som väntar på köp räknas nu på sin målnivå, som i bytesplanen (#238). |
| 0.83.0 | Köp vars datum importen uppskattat ur kurshistoriken märks "uppskattat datum" i Händelser, och i den utfällda raden går datumet att rätta med datumväljaren – märkningen försvinner då. Databasversion 21 (#222). |
| 0.82.2 | Intern: komponentbiblioteket android-ui 0.9.2 med rättningar – Ångra får sina 5 s från att meddelandet syns, "Försök igen" under en pågående läsning visar inte den avbrutna läsningen som fel, och redigeringens meny visas först när det sparade är läst. Utseendet är oförändrat (#224). |
| 0.82.1 | Importens uppskattade inköpsdatum är deterministiskt: bland dagar nära snittkursen väljs den senaste, och datumet markeras som säkert bara när alla träffar ligger inom 30 dagar – annars ombeds användaren välja datum (#200). |
| 0.82.0 | Skatten syns: Hem visar årets ungefärliga schablonskatt i ISK/KF med snittunderlag, skattefri nivå och årets parametrar; Händelsers årskort visar i depå/AF årets vinster och förluster, skatten på vinsten efter kvittning och skatten på schablonintäkten den 1 januari; Fonddetalj visar i depå/AF vad ett byte kostar i skatt i stället för att bytesplanen inte föreslår något (#199). |
| 0.81.1 | Analysens periodrader mäter inte längre från en månader gammal startkurs: saknas kurs inom 5 dagar före periodens start visas otillräcklig data, en äldre slutkurs anges som "per ÅÅÅÅ-MM-DD" och CAGR räknas mellan de två kursdagarna (#198). |
| 0.81.0 | Facit jämför sälj- och köpfonden på samma dag: varje förslag sparar dagen båda kurserna gäller och mäts till den senaste dag båda fonderna har en kurs ("mätt till ÅÅÅÅ-MM-DD · N dagar", annars "Ej utvärderad ännu"). Summeringen visar träffandel ("3 av 5 bättre") med kronsumman i stället för ett snitt över förslag med olika ålder, en ny del "Per horisont" (under 1 månad, 1–6 månader med median, över 6 månader i årstakt) och median per plats i planen. Databasversion 20 (#197). |
| 0.80.1 | Volatilitet och Sharpe-kvot i Analys räknas nu i ett fast fönster: de senaste 3 åren av fondens kurshistorik, eller det senaste året om treårsfönstret är för kort, för glest (minst 60 % av handelsdagarna måste finnas) eller har hål över en månad – oavsett hur länge du ägt fonden – och fönstret står i etiketten ("Volatilitet (3 år)"). Luckor på mer än 5 dagar i kurshistoriken räknas inte längre som en enda dag, och Sharpe-kvotens avkastning är fondens totala kursutveckling i fönstret i årstakt, så att en rörelse över en lucka inte tappas. En fond med kortare kurshistorik än ett år hos källan visar "otillräcklig data" för volatilitet och Sharpe. En fond vars kurs inte rört sig visar Sharpe som "Ej definierad (ingen kursrörelse)". Analysens kurshistorik hämtas tre år och 45 dagar bakåt (tidigare 10 dagar), så att treårsfönstret ryms även när senaste kursen är några veckor gammal. Sharpe-förklaringen säger att riskfri ränta är satt till 0 % (#195). |
| 0.80.0 | Säljsignalerna S1/S2, 200-dagarssnittet i Fonddetaljs diagram och riskmåtten räknas på fondens kurs upp till tre år bakåt, även för en fond köpt nyligen eller bara bevakad – tidigare gav en fond köpt för mindre än ~9,5 månader sedan "otillräcklig data" för S2 och ingen snittlinje. Periodraderna i Analys visar därmed fondens kursutveckling även för perioder som börjar före köpet, medan kronorna, "sedan köp", GAV och diagrammens "Allt" fortfarande utgår från köpet. Kurshistoriken hämtas en gång tre år bakåt per fond (ca 300 kB från fondlista), därefter bara de senaste 60 dagarna; en fond yngre än tre år hämtas helt högst en gång per appstart (#214). |
| 0.79.4 | 200-dagarssnittet (S2 i Analys och snittlinjen i Fonddetaljs diagram) räknas nu över 290 kalenderdagar (≈ 200 handelsdagar) i stället för 200 kalenderdagar (~137 handelsdagar), så att det stämmer med texterna i appen. Snittet kräver därmed ca 290 dagars historik: en fond som ägts kortare tid än ca 9,5 månader visar S2 och snittlinjen först då (otillräcklig data dessförinnan). |
| 0.79.3 | Kronbeloppen i periodraderna (dag/vecka/månad på Hem och Portfölj, i år/3 mån/1 år/3 år i Analys) är nu värdeförändringen på de andelar som faktiskt ägts, dag för dag – tidigare räknades kursrörelsen på dagens antal andelar, så andelar köpta mitt i perioden fick "avkastning" från före köpet. "Sedan köp" i kronor är positionens vinst mot anskaffningsvärdet, samma tal som GAV-raden (#193). |
| 0.79.2 | "Sedan köp", CAGR och säljsignalerna räknas från positionens startdatum på alla tre skärmarna – Hem och Portfölj räknade tidigare från fondens första transaktion, så en fond som sålts av helt och köpts igen kunde visa andra siffror och annan signalfärg än i Fonddetalj (#194). |
| 0.79.1 | Anskaffningsvärde och realiserat resultat räknas med **genomsnittsmetoden** (Skatteverkets regel för fondandelar, K4) i stället för FIFO, och köpavgiften ingår i anskaffningsvärdet (#192). Påverkar säljradernas resultat i Händelser, "Realiserat resultat i år", innehavens inköpsvärde, GAV och "Varav orealiserat". Inget nytt sparas. |
| 0.79.0 | Totalkortet på Hem och Portfölj visar **totalresultatet** (värde + uttag − insättningar, avgifter inräknade, även helt sålda fonder) som huvudtal, **årsavkastning (pengaviktad, XIRR)** efter ett år och orealiserat resultat på kvarvarande andelar som underordnad rad, med en utfällbar förklaring (#191). Tidigare dolde kortet realiserade förluster och avgifter. |
| 0.78.3 | Kopierad kod sammanslagen till delade delar – analysen av innehaven, importradernas huvud och testernas fakes och fixturer – och kopieringskontrollen (`cpdCheck`) har ingen baslinje längre (#175). Appen ser ut och fungerar som förut. |
| 0.78.2 | Skärmarna skickar händelser till sina ViewModels (sealed events och `onEvent()`), och alla compose-rules-regler är påslagna i kodstilen (#176). Appen ser ut och fungerar som förut. |
| 0.78.1 | Domänen i en egen ren Kotlin-modul, `:core` (#171): modellerna och de rena beräkningarna med sina tester. Appen fungerar som förut. |
| 0.78.0 | Fonddetalj på android-ui:s detaljram (#174): fondens namn står i den lilla toppraden, laddningen visas mitt på skärmen och ett läsfel har "Försök igen"; en fond som inte finns längre sägs ut. Avsnitten står 12 dp isär, "Ska du byta?" är en avsnittsrubrik i 20 sp och grupprubrikerna i versaler. |
| 0.77.0 | Knappar, kort, rader och avsnittsrubriker från android-ui 0.8.0 (#174): Fonders egna AppButton, AppCard, ItemRow och StateChip är borta. Besluts rader har rubriken i 16 sp och chipet med ursprunget ovanför, profilraden står på två rader, avsnittsrubrikerna är 20 sp med antalet i en pill och Facit-raden har en pil; Inställningars kortrubriker är 16 sp. Översiktens kugghjul är 48 dp. |
| 0.76.0 | Fälten och dialogerna från android-ui 0.7.0 (#174): textfälten har kortets yta och ljusare kontur, datum visas som "tis 20 okt 2026" och väljs i Material 3-datumväljaren, dialogerna har 18 dp hörn och ljusare yta, och strömbrytaren *Bara indexfonder* har bibliotekets rad. Riskprofilens andelsfält har etiketten "Andel" (UI-13). |
| 0.75.0 | Listorna på android-ui 0.7.0 (#174): Händelser och Fondsök står på listramen – Händelser med stor rubrik som fälls ihop, filtret och resultatkortet kvar, Fondsök med fälten fasta och träffarna i ett kort. Läsfel på Händelser, Innehav, Beslut, Facit, Fondsök, Fonddetalj och Översikt har "Försök igen". Tomma Översikten, Innehav och Händelser har knappar till fondsöken, transaktionsformuläret, importerna och säkerhetskopian. Bakåtpilen följer temat. |
| 0.74.0 | Transaktionsformuläret har Spara uppe i toppraden, aktiv först när något ändrats (ett förifyllt sälj från Följ direkt); bakåt med osparade ändringar frågar "Släng ändringar?", fel visas under fältet, ett sparfel som snackbar och ett läsfel med "Försök igen". Vid sälj står innehavet med "Sälj alla andelar", och fler andelar än innehavet går inte att spara. Utan bevakade fonder leder "Bevaka en fond" till fondsök. Påminnelsen om säkerhetskopia på Hem blinkar inte längre bort när en ändring kommer medan den räknas om (NAV-4, TRX-5, TRX-6, UI-15, NFR-6, HEM-12, #174). |
| 0.73.0 | Riskprofilen har Spara uppe i toppraden, aktiv först när något ändrats och summan är 100 %; bakåt med osparade ändringar frågar "Släng ändringar?", ett sparfel visas som snackbar och ett läsfel har "Försök igen" (SET-3, UI-15, NFR-6, #174). |
| 0.72.6 | Intern: komponentbiblioteket android-ui 0.6.0; skalet stöder skärmar byggda på bibliotekets ramar (ingen extra rubrik, bakgrundsindikatorn i ramens topprad, tangentbordet tas inte med två gånger), och debug-bygget har ett komponentgalleri under Inställningar. Ingen synlig ändring i release-bygget (#174). |
| 0.72.5 | Ett misslyckat sparande i transaktionsformuläret sägs under Spara i stället för att appen kraschar, formuläret står kvar med inmatningen, och Spara är släckt medan transaktionen sparas (NFR-6, #185). |
| 0.72.4 | Intern: Hem, Fonddetalj och Pågående byte har sitt lästa innehåll som android-ui:s `DetailUiState`, riskprofilen går via `EditorState`/`EditorLoader`, och inloggningens och säkerhetskopians fel tas ur samma felmappning med oförändrade texter (NFR-6, #173). En detaljskärm eller riskprofil som inte går att läsa visar ett fel i stället för att appen kraschar, ett misslyckat sparande av riskprofilen sägs under Spara, och Spara är släckt medan profilen läses eller sparas. Ingen synlig ändring i övrigt. |
| 0.72.3 | Intern: listskärmarnas tillstånd (Händelser, Beslut, Facit, Fondsök, Portfölj) och felen går via komponentbiblioteket android-ui (`ListUiState`, `UiError`), och datalagrets fel mappas på ett ställe till en svensk text per fel (NFR-6, #173). En lista som inte går att läsa ur databasen visar ett fel i stället för att appen kraschar. Ingen synlig ändring i övrigt. |
| 0.72.2 | Intern: temat går via komponentbiblioteket android-ui (`AppTheme`) med Fonders palett, former och Space Grotesk-typskala; avstånden i skärmarna tas ur `Spacing`, och regel 4-kontrollen fäller nya literala avstånds-dp. Ingen synlig ändring. |
| 0.72.1 | Intern: bara `di/` väljer coroutine-dispatcher (`DispatchersModule`), övrig kod får den injicerad och importens filläsning flyttad från skärmen till ViewModel; regel 4-kontrollen fäller nya `Dispatchers.` utanför `di/`; listor, kartor och mängder i skärmtillstånden är oföränderliga och tillstånden märkta `@Immutable`, och listorna har `contentType`; navigeringen efter sparat i riskprofilen och transaktionsformuläret kvitteras till ViewModel, så att den sker exakt en gång även vid rotation, och regel 4-kontrollen fäller `Channel(` och `.receiveAsFlow(` i `ui/`. Appen riktar sig mot Android 16 (targetSdk 36). Effekter anropar alltid den senaste callbacken. Ingen synlig ändring. |
| 0.72.0 | **Handelsbankens fondlista fungerar igen** (TP-18, NAV-3, TP-13, ANA-13, #155): Handelsbankens fondlista släpper bara in webbläsare. Appen löser nu kontrollen själv i en osynlig webbläsare och använder nyckeln den får i flera dygn. Fondsök, importens fondmatchning och kollen av vilka fonder som går att köpa hos Handelsbanken fungerar då igen. |
| 0.71.1 | **Köpbara alternativ igen** (TP-21, ANA-13, #153): Pågående byte sa att ingen av de bästa fonderna gick att köpa hos Handelsbanken på nästan varje risknivå. Det var Handelsbankens fondlista som svarade med en robotkontroll, och appen läste det som "går inte att köpa" och kom ihåg det i 30 dygn. Nu räknas ett sådant svar som att köpbarheten inte gick att kontrollera, och de felaktigt sparade neja glöms vid uppdateringen så fonderna prövas igen. |
| 0.71.0 | **Pågående byte – välj nivå och bara indexfonder** (ANA-12, ANA-13, SLD-5, BYT-2, BYT-3, #150): på Pågående byte väljer du vilken risknivå likviden ska köpa på. När du registrerar ett fristående sälj är nivån förvald efter din riskprofil – den nivå som ligger längst under målet, räknat som om likviden inte låg någonstans än – och utan riskprofil är den säljfondens egen nivå som förut; ett byte ur bytesplanen behåller planens nivå. Väljer du en annan nivå byts appens förslag ut mot förslag på den nya nivån, medan de fonder du själv lagt till ligger kvar, och bytesplanen räknas om eftersom likviden räknas på den valda nivån. Med "Bara indexfonder" föreslås bara indexfonder; finns ingen köpbar indexfond på nivån säger skärmen det. Nivån och filtret följer med i säkerhetskopian. |
| 0.70.0 | **Pågående byte – varför alternativen saknas** (ANA-13, SLD-5, #149): en bevakning som startades utan känd risknivå får nivån i efterhand när skärmen öppnas — säljfondens risknivå slås upp och sparas, och sedan hämtas förslagen. Är listan ändå tom säger skärmen varför: risknivån är okänd, ingen av de bästa fonderna på nivån går att köpa hos Handelsbanken, eller det gick inte att kontrollera just nu — i det sista fallet med knappen Försök igen. |
| 0.69.0 | **Byten C – ett byte, en rad** (BYT-4, NAV-9, HEM-13, HEM-14, ANA-9, #145): Beslut visar listan Byten i stället för avsnitten Pågående byte, Förslag och Billigare alternativ, som kunde visa samma byte tre gånger. Varje byte står på en rad med ett tillståndschip – Föreslaget, Avgift, Sålt · dag N av 14 – och Registrera säljet/Avstå eller Öppna bevakningen. Köpta, avbrutna och utgångna byten ligger i 14 dagar i den hopfällda sektionen "Avslutade och avstådda" tillsammans med de avstådda förslagen. Översiktens "Att besluta" säger "N föreslagna · M sålda, väntar på köp · K billigare alternativ"; samma antal som flikmärket. |
| 0.68.0 | **Byten B – väljaren i formulär och import** (BYT-2, BYT-3, HEM-8, ANA-12, SET-5, SLD-5, TRX-2, #144): när ett sälj eller köp registreras — i formuläret eller i PDF-importen — svarar du på om det hör till ett byte: *Inget byte*, *Fristående bevakning* eller *för planrad N* vid sälj, *avslutar bevakning X* vid köp. Sälj av en fond planen vill sälja och köp av en bevakad kandidat är förvalda; ett köp av något annat medan ett byte pågår frågar alltid, utan gissning. Köpet stänger bytet på köpdagen med köptransaktionen som koppling; ett sälj som hör till en bevakning du startade en annan dag kopplas bara efter att du svarat ja, och då mäts alternativen om från säljdagen. Bytesplanen räknar nu med likviden som väntar på köp och räknas om efter varje transaktion, så den föreslår inte nästa sälj för ett gap du redan finansierat. Följ på Beslut och Fonddetalj öppnar "Registrera säljet" förifyllt (fond och typ låsta, dagens datum, senaste kurs, andelar ur förslagets belopp), "Köpte den här" köpformuläret med bytet förvalt; "Genomförd"-kryssrutan finns bara kvar i Facit. Väljaren är en vanlig rullgardin ("Byte" / "Hör till byte") med en förklaring under, och Spara är släckt tills en fråga utan förval besvarats. I PDF-importen står säljen före köpen och varje rad har samma väljare. |
| 0.67.0 | **Transaktionerna driver bytet** (BYT-1–BYT-2, HEM-8, HEM-14, ANA-12, SLD-5, SET-5, TRX-2, NFR-1, #143): ett pågående byte som startas från Händelser är kopplat till säljtransaktionen, så samma sälj inte kan få två bevakningar; "Bevaka alternativ" ur ett förslag på Beslut eller Fonddetalj startar fortfarande utan transaktion och dedupas på fond och dag. Kopplingen till köptransaktionen finns i datamodellen men sätts först i #144. "Bevaka alternativ" på Händelser kopplar en bevakning du redan startat ur ett förslag samma dag i stället för att starta en till. Bytesplanen räknas om efter Avstå/Ångra och lämnar avstådda byten utanför så listan alltid är 1..n; ett avstått byte går att ångra även efter att planen räknats om utan det, och ett byte som är klart tar planen med sig direkt i stället för att ligga kvar en vecka. Tar du bort en transaktion ligger bevakningen kvar utan koppling. Kopplingarna följer med i säkerhetskopian; en äldre kopia läses som okopplade bevakningar. Ingen synlig ändring i formulär eller import än – väljarna, omräkningen efter transaktioner och likviden på väg (BYT-3) kommer i #144, Beslut-listan i #145. |
| 0.66.1 | **Navigation 3** (TP-2): navigeringen bygger nu på Jetpack Navigation 3 med en egen bakåtstack per flik som överlever rotation och processdöd – samma flikar, bakåt och plusmeny som förut, ingen synlig ändring. Instrumenttest med Hilt bevisar Innehav → Fonddetalj och Beslut → Pågående byte på enhet (#139). |
| 0.66.0 | **200-dagarssnitt i kursdiagrammet** (ANA-14, ANA-2): Fonddetaljs kursdiagram visar 200-dagarssnittet som en prickad linje, med en förklaring under diagrammet som visar senaste kurs och senaste snitt i kronor. Snittet är detsamma som säljsignalen S2 jämför mot och räknas ur hela historiken, så också 1 mån har en snittlinje. Räcker historiken inte visas ingen linje. |
| 0.65.0 | **Resultatet på Beslut** (NAV-9, SET-5): raden "Hur gick det?" visar nu vad de förslag du följt har gett i kronor mot att ha behållit innehavet, färgat som vinst eller förlust, bredvid antalet ("Facit · 7 följda förslag  +4 210,00 kr"). Beloppet är samma som Facits rader "Genomförda" tillsammans. Utan mätbart resultat visas bara antalet. |
| 0.64.0 | **Billigare alternativ på Beslut** (ANA-9, ANA-10, NAV-9, HEM-13, HEM-14): de billigare alternativen till dina fonder visas nu också på Beslut, under bytesplanen, ett kort per alternativ med fondparet, avgifterna och besparingen per år samt Följ och Avstå. Ett följt alternativ visar "Genomförd" och "Bevaka alternativ", ett avstått hamnar under "Avstådda (N)". Öppna alternativ räknas i flikens märke och i "Att besluta" ("2 bytesförslag · 1 billigare alternativ · 1 pågående byte"). Ett avstått förslag visas inte heller i Fonddetalj, som i stället säger hur många som avståtts. |
| 0.63.0 | **Följ och Avstå på förslagen** (HEM-14, HEM-8, NAV-9, HEM-13): varje bytesförslag på Beslut har knapparna Följ och Avstå. Följ markerar förslaget som genomfört, som "Genomförd" förut, och erbjuder sedan "Bevaka alternativ". Avstå döljer förslaget och tar det ur antalet på flikens märke och i "Att besluta" – även när planen räknas om nästa dag – i 30 dagar. Längst ned på Beslut finns raden "Avstådda (N)" där ett avstående kan ångras. Avståendena följer med i säkerhetskopian. Jämförelsekurvan i diagrammen (index, alternativ) är nu streckad och kopparfärgad så att den syns tydligt mot den egna kurvan. |
| 0.62.0 | **Händelser som en lista** (TRX-1, TRX-3, TRX-4, SLD-1–SLD-5, NAV-5): Sålda fonder är ingen egen skärm längre. Händelser visar alla köp och sälj i en lista med filtret Alla · Köp · Sälj och ett kort med årets realiserade resultat; ett sälj visar sin vinst eller förlust direkt i raden (osäkert markerat i text), och ett tryck fäller ut andelar, belopp, avgift, anskaffningsvärde och "Bevaka alternativ". Totalen sedan start står i säljfiltret. |
| 0.61.0 | **Fliken Beslut** (NAV-9, HEM-13): det som väntar på dig samlas på en egen flik – pågående byten med det alternativ som gått bäst sedan säljdagen, bytesplanens förslag mot din riskprofil med "Genomförd" och "Bevaka alternativ" som förut, knappen "Räkna om bytesplanen" och raden "Hur gick det?" till Facit, som nu öppnas som en egen skärm med bakåtpil. Raden överst visar vilken riskprofil och kontotyp förslagen räknas mot, med en genväg till riskprofilen. Fliken bär ett kopparmärke med antalet öppna förslag och pågående byten, och Översikten visar samma antal i raden "Att besluta" under värdet. Översikten visar därefter jämförelsen mot index och påminnelsen om säkerhetskopia; bytesplanen och kortet för pågående byte har flyttat till Beslut. |
| 0.60.0 | **Ny navigering: fyra flikar och en plusmeny** (NAV-1, NAV-7, NAV-8, UI-14): flikarna heter nu Översikt, Innehav, Beslut och Händelser och ligger i en flytande flikrad längs nederkanten, där den valda fliken visar sitt namn. Plusknappen bredvid fäller ut Ny transaktion, Importera avräkningsnota, Importera innehav och Bevaka ny fond – samma knapp på alla flikar i stället för en egen på Portfölj och Transaktioner. Inställningar öppnas med kugghjulet på Översikt och Sålda fonder med länken på Händelser. Beslut visar tills vidare Facit. Bakåt från en flik går till Översikt. |
| 0.59.0 | **Samma knappar, kort, fält och dialoger överallt** (UI-13): alla skärmar använder appens delade komponenter i stället för egna – knappar som byter form när de trycks ned, kort med svag kontur, konturerade fält med 12 dp hörn och dialoger där en radering bekräftas med en knapp i felfärgen. Köp/Sälj väljs i samma knappgrupp som övriga val, kryssraderna i importen är klickbara på hela raden, och importens väntan visas i en gemensam dialog med den formskiftande laddningsindikatorn. |
| 0.58.0 | **Nytt utseende: Nordisk blå och koppar i Material 3 Expressive** (UI-1, UI-12): ny fast palett i blått med kopparaccent i ljust och mörkt läge, mjukare former (kort 18 dp, dialoger 28 dp, fält 12 dp), valrader som sammanhängande knappgrupper, en formskiftande laddningsindikator i stället för snurran, tjockare exponeringsstaplar och en tonad yta under kurskurvan. Påminnelseraden om säkerhetskopian är nu neutralt tonad. Vinst- och förlustfärgerna är oförändrade. |
| 0.57.0 | **Säkerhetskopia med påminnelse** (HEM-12, SET-7): den automatiska dygnsvisa molnbackupen är borttagen — du säkerhetskopierar till Google Drive eller fil när du vill, och Hem visar överst en rad när något ändrats sedan senaste kopian ("3 nya transaktioner · senast …"), med en knapp som leder rakt till säkerhetskopieringen. Inställningar visar när och vart den senaste kopian togs. Det gamla bakgrundsjobbet avregistreras vid uppgradering. |
| 0.56.0 | **Dra ned för att uppdatera** (UI-11, #119): Hem, Portfölj, Fonddetalj, Pågående byte, Facit och Fondsök uppdateras nu med en dragning — där datan faktiskt visas. Knappen "Uppdatera nu" i Inställningar är borttagen; vägen dit var lämna skärmen, skrolla till kortet, trycka och gå tillbaka, medan gesten alla andra appar har inte gjorde något. Varje skärm hämtar det just den visar: Hem och Portfölj forcerar en kursuppdatering, Fonddetalj fondens historik, Pågående byte kandidaternas kurvor, Facit bytesplansskanningen och Fondsök fondkatalogen. "Senast uppdaterad" står kvar i Inställningar. Snurran är samma signal som korten använder, så den slutar när datan faktiskt landat |
| 0.55.0 | **Väntesnurra på korten** (NAV-6, #118): varje kort och varje diagram visar nu en liten snurra i rubriken medan just dess data hämtas eller räknas om — totalen och innehavsraderna när kurserna uppdateras, exponeringskartan och avgiftskortet när fondmetadatan slås upp, riskkortet när bytesplanen skannas, avkastningskurvan när referensfonden hämtas, backup-kortet när molnkopian körs. Tidigare fanns bara en indikator högst upp i appen, som sa att *något* pågick men inte vad; ett kort med nollor gick därför inte att skilja från ett kort där appen faktiskt inte vet. Snurran är bunden till just de jobb som skriver kortets data, så en molnbackup inte får fondkorten att snurra |
| 0.54.0 | **Tidsviktad avkastningskurva** (HEM-9/HEM-10, #116): diagrammet på Hem mäter nu hur dina fonder faktiskt utvecklats, i stället för avkastningen på insatt kapital räknad om per dag. Insättningar, uttag och byten flyttar inte längre kurvan, så periodsiffrorna går att jämföra med varandra — tidigare kunde "5 år" visa någon enstaka procent samtidigt som 1 år och 3 år såg utmärkta ut, bara för att en stor påfyllning låg strax efter femårsfönstrets startdag. Kurvan slutar därför inte längre på samma procent som totalen överst: den siffran är vad du tjänat på insatt kapital, kurvan är hur fonderna gick, och texten under diagrammet säger det. Indexjämförelsen mäts med samma mått som förut |
| 0.53.0 | **Pågående byte** (ANA-12/ANA-13, #114): mellan att du sålt och att likviden är framme kan du nu bevaka ett par alternativa fonder att byta till. Bevakningen startas från ett kvitterat bytesförslag på Hem eller fondkortet, eller fristående från en säljrad i Sålda fonder. Appen fyller listan med köpkandidater på rätt risknivå — samma urval som bytesplanen använder — och du lägger till egna ur Fondsök, upp till fem. Skärmen visar säljfonden och alla alternativ i samma diagram, och per rad vad fonden gjort **sedan säljdagen** i kronor och procent. "Köpte den här" stänger bevakningen; appen genomför fortfarande aldrig ett byte. Hem visar ett kort för en pågående bevakning med den kandidat som gått bäst |
| 0.52.0 | **Molnbackup till Google Drive** (TP-7 steg 2 / SET-7, #110): säkerhetskopieringskortet i Inställningar skriver nu hela innehållet till en dold mapp i din Drive — automatiskt en gång per dygn, och på begäran med en knapp. Kortet visar när den senaste kopian togs, och säger till när Drive behöver din tillåtelse. Det är den första återställningsvägen appen både kan sköta åt dig och själv verifiera; filexporten finns kvar och fungerar utan konto och utan nätverk. Återställning från Drive ersätter all data och ligger bakom samma bekräftelse som filåterställningen. De fem senaste kopiorna behålls |
| 0.51.0 | **Google-inloggning** i Inställningar via Firebase Auth och Credential Manager (TP-6, #106): kortet visar inloggad adress och "Logga ut", eller "Inte inloggad" och en inloggningsknapp. Ett avbrutet kontoval visas aldrig som ett fel. Inloggningen flyttar ingen data i sig — den är förutsättningen för molnbackup till Drive (TP-7 steg 2), vilket kortets text säger rakt ut. Auto Backup begränsas samtidigt till databasen och inställningarna; tidigare kopierades appens hela datakatalog, vilket nu även hade omfattat den sparade inloggningen (NFR-1) |

---

## Arkitektur

`Compose → ViewModel (StateFlow<UiState>) → Repository → Room / DataStore`. Paketträd, dataflöde,
kurskällor, datamodell och byggkonfiguration står i [ARKITEKTUR.md](ARKITEKTUR.md).

---

## Tester

- **Enhet (JVM):** `domain/` i modulen `:core` (`./gradlew :core:test`; PortfolioCalc, RealizedGainCalculator — genomsnittsmetoden inkl.
  delförsäljning, köp- och säljavgift, FundAnalysisCalc — periodavkastning, CAGR,
  GAV, portföljandel och säljsignalerna S1–S3 kring sina trösklar, MoneyFormat), `data/network/`
  (HTML-/JSON-parsning mot verkliga sid-/API-fixturer, inkl. Avanzas fond-API),
  `data/imports/` (Excel- och PDF-parsning mot verkliga fixturer — köp- **och**
  sälj-avräkningsnota, PDF-textextraktionen fejkad via `PdfTextExtractor` så testerna
  slipper PDF-biblioteket), `data/repository/` (cache/fallback-logik med fejkade
  HTTP-källor) och ViewModels (Turbine).
- **Instrument:** Room DAO-rundtur (`androidTest`), inklusive `FundPriceDao`, migreringstester
  (`Migration12Test`, `Migration23Test`, `Migration34Test`). Repositoryerna mot Firestore och backup-rundturen
  testas på JVM mot db-bibliotekets fejk (`FirestoreTransactionRepositoryTest`, `BackupRoundTripTest`, #341 steg C).

> Formell `MigrationTestHelper`-baserad migreringstest saknas — migreringstesterna bygger
> i stället det gamla schemat med rå SQL och öppnar via den riktiga `AppDatabase`, vilket ändå
> fångar en felaktig migrering via Rooms schemaverifiering. Schema-JSON:erna checkas in från
> version 15 (`app/schemas/`); sedan `Migration1516Test` läses det gamla schemats satser ur
> den frysta JSON:en i stället för att skrivas av (skill `room-migrations`).

Kör i **GitHub Actions** (`.github/workflows/android.yml`) vid PR/push mot `master` – enhets- och instrumenttester bara när koden de testar ändrats; lint och release-bygget (R8) veckovis i `quality.yml` och vid release (NFR-2, NFR-4, skill `ci-budget`).
