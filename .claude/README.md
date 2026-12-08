# Claude-uppsättningen i Fonder

Översikt över agenter, modellval, skills och hooks i `.claude/`. Reglerna står i
[CLAUDE.md](../CLAUDE.md); den här filen läses vid behov, så att CLAUDE.md – som laddas vid
varje uppgift – hålls kort.

## Agenter (`.claude/agents/`)

| Agent | När |
|---|---|
| `fonder-byggare` | Skärmar, komponenter, use cases, nätverkskällor, workers och CI-filer enligt en klar plan (Opus · medium). |
| `fonder-arkitekt` | Room-entiteter, migreringar, backup-kedjan, DataStore och arkitekturval (Opus · high). |

Från pluginen (generella, läser Fonders delar ur repot):

| Agent | När |
|---|---|
| `android:granskare` | Före varje PR: granskar diffen mot de fem reglerna och mockup-regeln, rapporterar i en tabell (sessionens modell · medium). Fonders kontrollpunkter: `android-projekt` → Granskning. |
| `android:ci-doktor` | Vid rött CI: läser loggar och testrapporter, föreslår fix (Sonnet · medium). Fonders felklasser: `ci-budget` → Felklasser. |
| `android:testskrivare` | Skriver/utökar tester och fixturer – när tre eller fler testnivåer berörs (Sonnet · medium). Fonders regler: `testing-strategy` → För testskrivaren. |
| `android:db-inspektor` | Frågor om faktisk data i Firestore-databasen `fonder` via `tools/db`, bara läsning – innehållet stannar i agenten (Haiku · low). Fonders delar: `android-projekt` → Databasen. |

Modell och effort står i varje agents frontmatter (`model`, `effort`) och gäller när
agenten startas utan annat besked.

**Kortrapport:** agenternas svar hamnar i huvudsessionens kontext och kostar där. Varje agent
svarar bara med mallen i sin fil – inga referat av det den läst, ingen upprepning av
uppdraget, högst ~15 rader om inte fynden kräver mer.

## Modellval

Modellen väljs efter uppgiftens komplexitet – för sessionen och för varje agent. **Opus är
standard.** Frontmatterns modell är agentens standard; huvudsessionen anger `model` när
agenten startas, efter uppgiften. Sessionen byter själv via `/model`, eller låter en billigare
agent ta rutindelarna.

Vilken modell som tar vad, och kostnadsspärrarna för Fable 5.2, står i skill
`android:ai-model-choice` (pluginen) – Opus 5.5 är standard.

Skills `android:refine-issue` och `android:implement-issue` sätter och följer **Agent · modell · effort** per
issue utifrån skillen (Fonders agenter: `android-projekt` → Issues).

## Skills (`.claude/skills/`)

De generella Android/Kotlin-skillsen kommer från pluginen (se nedan). De projektspecifika är
**anpassade till Fonder**, inte kopierade rakt av — Dagbokens migreringstester går mot
`MigrationTestHelper`, medan Fonders bygger det gamla schemat för hand. Läs skillen, inte Dagbokens motsvarighet.

| Skill | När |
|---|---|
| `android-projekt` | Fonders delar av pluginens `android:`-skills (se nedan) – ladda alltid tillsammans med dem; mockupens data, länk och skärmdumpar; avsnitten Arbetsflöde, Issues och Release till `android:implement-issue`, `android:refine-issue` och `android:release`. |
| `android-data-layer` | Repository/Room/DAO – cachen i Room och de gamla användartabellerna som flytten läser (till steg F). Användardatan i Firestore: `android:firestore-data-layer`. |
| `data-safety-backup` | Regel 1 — persisterad data, backup-kontraktet, rundturen. |
| `testing-strategy` | Regel 2 i Fonder — nivåer, fakes, kommandon och den flakiness som redan bitit. Det generella: `android:testing-strategy`. |
| `requirements-kravlista` | Regel 3 — ID-serier, hur en kravrad skrivs här, historiken. |
| `shared-ui-components` | Regel 4 — katalogen i `ui/components/` och `ui/diagram/`. |
| `room-migrations` | Schemaändringar, defaultvärden och migreringstesterna. |
| `ci-budget` | Regel 5 i Fonder — vad som körs när i CI (enda tabellen), felklasser och kända problem. Det generella: `android:ci-budget`. |
| `ui-style` | Designspråket — nordisk blå, koppar, M3 Expressive, vinst/förlust, Space Grotesk, tabulära siffror, former. |
| `diagram` | `FundLineChart` i `ui/diagram/` och diagrammatematiken i `domain/usecase/` (Vico 3.3.1). |
| `data-privacy-security` | Ekonomisk persondata, loggning, nätverkskällor, Firestore, hemligheter, minify. |
| `fondmatematik` | Definitionerna bakom varje siffra (TWR, XIRR, årstakt, risk, genomsnittsmetoden, ISK/depå, SRI, avgifter, facit) och golden-värden ur `tools/fondmatte`. |

De generella skillsen och agenterna kommer från pluginen `android@claude-android` och heter `android:<namn>`
i sessionen: `android-dev` (baslinje, ladda alltid), `compose-expert`, `kotlin-coroutines`,
`kotlin-flows`, `navigation-3`, `accessibility-compose`, `android-gradle-logic`, `firebase-auth`,
`mockup` (mockup före ny GUI), `refine-issue` (förfina en idé eller bugg till ett planerat
issue), `implement-issue` (genomföra ett issue hela vägen till PR, med merge-kontroll först),
`release` (endast vid uttrycklig release; versionshöjningen i funktions-PR:en), `testing-strategy` och
`ci-budget` (det generella i regel 2 och 5), `firestore-data-layer` (datalagret på Kodhast/db) och `db-access`
(`tools/db` från sessionen) samt Googles `android-intent-security` (manifest, `PendingIntent`,
Intents) och `firebase-security-rules-auditor` (`firestore.rules`, ADR-002).
Pluginen är generell; Fonders delar och nuvarande avvikelser står i `android-projekt`, och där
de krockar gäller projektets regler.

## Hooks och inställningar (`.claude/settings.json`)

- **Regel 4** kontrolleras av pluginens hook `regel4-check` (claude-android #57) direkt efter
  varje filändring (PostToolUse), med samma mönster som bygget
  (`app/src/test/resources/ui-forbidden.txt`), och som **Stop-hook** innan Claude avslutar en tur:
  alla filer som ändrats mot `origin/master` går igenom, och en träff gör att Claude ombeds rätta
  först (högst en gång i följd). Repots scope, texter och baslinje står i `.claude/regel4.json`.
- **Sessionsstarten** i molnet (SDK och `sdk.dir`, `GPR_TOKEN`, Maven Central-spegeln mot 429)
  sköts av pluginens hook `android-start` (claude-android #55), gemensam för alla Android-repon.
  SDK:n installeras av miljöns setup-skript med claude-android `scripts/android-sdk.sh`.
- **`settings.json`** sätter `LC_ALL=C.UTF-8` (testnamn med å/ä/ö), tillåter de läsande
  GitHub- och sessionsverktygen utan fråga och hindrar läsverktyget från att öppna
  signeringsnycklar (`*.jks`, `keystore.properties`), service accounts och `.env`.
  `app/google-services.json` och `app/debug.keystore` är incheckade och ingen hemlighet.

## Verktyg för fondlogiken

- **`tools/fondmatte/`** (Python, bara i sessionen): `fondmatte.py golden` räknar förväntade värden
  till JUnit-testerna med pyxirr och empyrical-reloaded, `fi_innehav.py` läser Finansinspektionens
  fondinnehav för överlapp och genomlysning. Installation och kommandon i
  [tools/fondmatte/README.md](../tools/fondmatte/README.md); när de används står i skill `fondmatematik`.
- **MCP-servern `avanza`** (`.mcp.json`, påslagen via `enabledMcpjsonServers` i `settings.json`):
  inofficiell, läsande åtkomst till Avanzas publika fond- och kursdata (avanza-mcp 2.1.0, startas med
  `uvx`; `--exclude-newer` låser även de indirekta beroendena till versionerna som fanns det datumet,
  så att en ny paketversion inte körs i sessionen utan en ändring i repot). För att slå upp en fond eller kontrollera parsrarna i `data/network` – aldrig med
  användarens innehav, och aldrig i BankID-läget. Saknas `uv` lokalt: `pip install uv`, eller låt bli.

## Gemensam plugin

`.claude/settings.json` slår på pluginen `android@claude-android` från det privata repot
[Kodhast/claude-android](https://github.com/Kodhast/claude-android) (`extraKnownMarketplaces`
+ `enabledPlugins`), som bär de generella Android-skillsen ovan. Lokalt (Android Studio, CLI)
installeras den därifrån. Molnsessioner får den via miljöns setup-skript, som klonar repot till
`/home/user/claude-android`. Repospecifikt hör aldrig hemma i pluginen – det står i `android-projekt`.
