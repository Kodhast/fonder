# Fonder – projektets grundregler

> Fondbevakning (Android/Kotlin · Compose · MVVM · Hilt · Room · DataStore).
> Håller koll på fonder: kurser, transaktioner, värde och utveckling — med molnbackup.
> Kravspecifikation: [KRAVLISTA.md](KRAVLISTA.md) · Arkitektur: [ARKITEKTUR.md](ARKITEKTUR.md)

Filen gäller vid varje ändring. Detaljerna står i skills i `.claude/skills/` (i projekttrådar
`<namn>`, eller `fonder:<namn>` vid krock med ett annat repo) och i pluginen `android:`.

**Svarslängd:** håll chattsvar minimala – inga sammanfattningar, ingen upprepning av vad som gjordes, inga rubriker/listor om inte nödvändigt. Kod, commits och PR-beskrivningar skrivs normalt.
**Modellval:** skill `android:ai-model-choice` (enda källan).

**Plan före kod bara för större ändringar** (nytt beteende, flera lager, datamodell, vägval): plan i
ett issue och Mats ok ("kör" eller `plan-godkänd`). Små fixar och dokument direkt till PR med raden
`Liten ändring: <varför>`. Osäker → större. Skill `android:arbetsregler`.

Visuell identitet: **Nordisk blå** (#1F4E79) med **kopparaccent** (#B4552F ljust / #FFB59A mörkt),
M3 Expressive, rubriker i **Space Grotesk**, belopp med **tabulära siffror**. Fast palett, ingen
dynamisk färg. Skill **ui-style**.

## De fem icke-förhandlingsbara reglerna

Gå igenom alla fem innan arbetet är klart.

1. **Datasäkerhet – backup/restore får aldrig tappa data.** Fonder, transaktioner och inställningar
   överlever en backup → restore-rundtur. Nytt eller ändrat persisterat fält eller entitet → in i hela
   backup-kedjan och täckt av rundturstest. Skills **data-safety-backup** och **room-migrations**.
2. **Tester på alla nivåer** (enhet, instrument, migrering). Befintliga tester uppdateras och tas
   aldrig bort för att bli gröna; flaky tester är buggar som görs deterministiska. Skill
   **testing-strategy**.
3. **Kraven hålls aktuella.** Synligt beteende ändrat → [KRAVLISTA.md](KRAVLISTA.md) i samma ändring
   (nytt läggs till, borttaget stryks med `~~…~~ *(borttaget)*`). Skill **requirements-kravlista**.
4. **Återanvänd generiska komponenter.** Diagram, kort, tomma tillstånd och liknande finns en gång i
   `ui/components/` eller `ui/diagram/`; utöka den delade delen i stället för att bygga en variant.
   Ingen kopierad logik i något lager – inte heller i tester, byggfiler och CI-flöden. Hooken
   `regel4-check`, `UiConsistencyTest` och `cpdCheck` fäller bygget; undantag bara i
   `ui-allowlist.txt` med motivering och Mats ok. Brotten från före kontrollerna är en baslinje som
   bara får krympa. Skill **shared-ui-components**.
5. **CI-budget.** En PR kostar ~8 Actions-minuter, plus instrumenttesterna bara när PR:en rör koden
   de testar. Release-bygge (R8) och lint hör inte till PR-flödet. Nya beroenden får inte fördubbla
   byggtiden – ange effekten i PR:en. Skill **ci-budget** (vad som körs när och vad det kostar).

## Processregel: mockup före ny GUI

Ny skärm, ny delad komponent eller tydligt ändrat utseende → mockup i Fonders designspråk med
påhittad data (aldrig Mats riktiga innehav) och Mats ok innan kod. Länken under **Design** i issuet.
Skills **android:mockup** och **android-projekt** → Mockup.

## Innan du skriver ny kod

1. **Sök efter befintligt mönster:** grannfiler, delade komponenter, repository-metoder.
2. **Följ arkitekturen:** MVVM, `StateFlow<UiState>`, repository som enda sanning, Hilt, fel mappas
   i repository-lagret.
3. **Svenska** i allt användarvänt (`strings.xml`); kod och identifierare på engelska;
   commit-meddelanden får vara svenska.

## PR-flöde

Innan du är klar: de fem reglerna och mockupen gås igenom; `android:granskare` och `/code-review` körs på diffen och
igen på rättningarna. Stommen står i **android:arbetsflode**, Android-delen i
**android:implement-issue**. PR:er mot `master`, en i taget; parallella PR:er krockar nästan alltid på
`KRAVLISTA.md`, `README.md` och `versionName`. Funktions-PR:en höjer versionen (`version.properties`,
README:s versionsrad och versionshistorik; **android:release** → Versionshöjning). Release bara på
uttrycklig begäran; efter ett bygge som ger en APK länkas release-sidan, aldrig APK:n.

Agenten `fonder-byggare` tar skärmar, komponenter, use cases, nätverkskällor och CI-filer;
`fonder-arkitekt` Room-schema, migreringar, backup-kedjan och arkitekturval. Går ett steg fel två
gånger flyttas det upp en nivå.

## Bygg & test

```bash
./gradlew :core:test                    # domänen (ren JVM, sekunder)
./gradlew :app:compileDebugKotlin       # kompilera
./gradlew :app:testDebugUnitTest        # enhetstester, Robolectric, UiConsistencyTest
./gradlew :app:verifyRoborazziDebug     # samma + skärmdumpsjämförelse (som CI)
./gradlew :app:recordRoborazziDebug     # spela in referenser – bara vid avsiktlig visuell ändring
./gradlew cpdCheck                      # copy-paste-detektor
./gradlew spotlessApply                 # kodstil, före push – inte i CI
./gradlew :app:connectedDebugAndroidTest  # instrumenttester (kräver emulator/enhet)
node <claude-android>/plugins/android/checks/doc-checks.mjs .            # dokumentkontroller
node <claude-android>/plugins/android/hooks/regel4-check.mjs --verify .    # regel 4 + baslinjen
python tools/fondmatte/fondmatte.py golden <fixtur>  # förväntade värden (skill fondmatematik)
```

Android SDK finns i `/opt/android-sdk` (hooken `android-start` säger om den saknas; installera då,
skill **testing-strategy**). Kör det du ändrat före varje push.

## Arkitektur i korthet

`Compose → ViewModel (StateFlow<UiState>) → Repository → Room/DataStore`. Två moduler: `:core` (ren
Kotlin/JVM, `domain/model` och rena use cases) och `:app`. Paketträd, dataflöde och datamodell:
[ARKITEKTUR.md](ARKITEKTUR.md) (enda källan).

## Agenter och skills

Listade med när de används i [.claude/README.md](.claude/README.md). Agenterna svarar bara med
kortrapporten i sin fil. **Lång session:** vid komprimering behålls ändrade filer, issue- och
PR-nummer, körda testkommandon med resultat och öppna ❌ från granskningen.
