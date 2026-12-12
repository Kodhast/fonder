# fondmatte – referensberäkningar för fondlogiken

Utvecklingsverktyg till skill [`fondmatematik`](../../.claude/skills/fondmatematik/SKILL.md). Ingenting
här körs i appen eller i CI; det räknar fram förväntade värden och data som appens tester och
issues bygger på.

```bash
uv venv /tmp/fm && . /tmp/fm/bin/activate          # eller python3 -m venv
uv pip install -r tools/fondmatte/requirements.txt  # pyxirr, empyrical-reloaded (≈ 1 min)
python -m unittest discover -s tools/fondmatte      # skriptens egna tester
```

## `fondmatte.py` – golden-värden

```bash
python tools/fondmatte/fondmatte.py golden tools/fondmatte/exempel.json
python tools/fondmatte/fondmatte.py isk 2026 400000 400000 400000 400000 --deposits 0
```

`golden` läser en fixtur och skriver ut giltig JSON (`null` där ett värde saknas eller inte är
ändligt). Fixturen har `end` (värderingsdag), `prices` (`{"fond": [["2025-01-02", 100.0], …]}`) och
`transactions` med appens fält: `date`, `fund`, `kind` (`BUY`/`SELL`), `units`, `price`, `fee` –
beloppet är alltid andelar × kurs, som i appens `Transaction`.

| Del | Innehåll | Oberoende källa |
|---|---|---|
| `portfolio` | marknadsvärde, kedjad TWR (total, årstakt och `twr_annualized_act365`), XIRR (ACT/365F) med och utan avgifter, beteendegapet (`xirr_excluding_fees` − `twr_annualized_act365`), totalresultatet (`net_deposits`, `total_gain`) appens "Varav orealiserat" (`remaining_cost_average`, `unrealized_average_cost_as_app`) och FIFO som referens (`unrealized_fifo`), och `*_partial` när ett innehav saknat kurs | pyxirr för XIRR; TWR skriven efter `PortfolioReturnSeriesCalc` |
| `funds` | total avkastning, seriens CAGR och max drawdown över hela serien; volatilitet, Sharpe och Sortino som `FundAnalysisCalc` i fönstret `risk_window_years` (3 år bakåt från senaste kurs, annars 1, annars `null`; ett fönster väljs bara om ankaret ligger högst 5 dagar före start, inget glapp överstiger 31 dagar och minst 60 % av 252 × år finns som giltiga avkastningar) på kurspar högst 5 dagar isär (`samples`; volatilitet 0 ger Sharpe `null`). Sharpe = `window_annualized_return` (fönstrets totala utveckling i årstakt) / volatilitet. Punkterna sorteras på datum först. Fixtur `riskfonster.json` (issue #195): knappt två års vardagar, påsken 2025 (5 dagar, räknas) och en lucka på 17 dagar i juli 2025 (hoppas över) | empyrical-reloaded |
| `funds.<fond>.periods` | periodraderna som appen visar dem: `day`/`week`/`month` (POR-5, ankrade i senaste NAV-dag, startkurs högst 5 dagar före måldagen), `ytd`/`3m`/`1y`/`3y`/`since_purchase` (ANA-1, från `end`). `fraction` = fondens kursutveckling, `amount` = värdeförändringen på de andelar som faktiskt ägts, dag för dag (`value_change`, issue #193); för `since_purchase` positionens vinst mot anskaffningsvärdet med genomsnittsmetoden. `null` = otillräcklig historik | skriven efter `PositionValueChangeCalc`; oberoende kontroll i testet: från tomt innehav = slutvärde − nettoköp |
| `funds.<fond>.sma_200` | 200-dagarssnittet som kalenderfönster på 290 dagar (≈ 200 handelsdagar), som `MovingAverageCalc`: medel av kurserna i `[d − 290, d]`, bara om serien når `d − 290`; `count`, `first_date`/`first`, `latest` och hela `series`; `latest` `null` när historiken inte räcker. Fixtur `sma.json` (400 vardagar med helgluckor) | enkelt medelvärde; `MovingAverageCalcTest` |
| `facit` | bara för en fixtur med `suggestions` (och `prices`, utan `transactions`): utfallet per förslag (`rows`: mätdag = senaste dag båda fonderna har en kurs, tidigast förslagsdagen och efter `nav_date`; `days`, `horizon`, `excess`, `excess_kr`, `relative` = (1 + köp) / (1 + sälj) − 1, `annualized` = `relative` i årstakt), `all`/`followed` (träffandel, median, kronsumma) och `by_horizon` (< 30, 30–182, > 182 dagar; median, över 182 dagar i årstakt). Fixtur `facit.json` (issue #197) | `SwitchOutcomeCalcTest` |
| `switch_effect` | bara för en fixtur med `level_values` (klassificerat värde per risknivå i kronor), `target` (målfördelningen), `pending` (likvid som väntar på köp per målnivå, BYT-3) och `moves` (`from`, `to`, `amount`; `null` = okänt belopp): andel per nivå mot målet (nämnaren = värdet plus likviden), läget (`IN_LINE` när ingen nivå avviker minst 5 pp, annars snittet mot målet: minst 0,25 nivå över `TOO_MUCH_RISK`, under `TOO_LITTLE_RISK`, däremellan `MIXED`), `total_to_move` varje bytes effekt kumulativt (ett belopp större än nivåns värde flyttar bara det som finns) – ett okänt belopp gör det och alla senare steg `null` – och `reaches_target_after_plan` (ingen nivå 5 pp eller mer från målet efter sista steget). Fixtur `byteseffekt.json` (issue #238) | `SwitchEffectCalcTest` |
| `new_money` | bara för en fixtur med `new_money` (lista med fall: `name`, `amount`, `positions` med `fund`, `value` – `null` = innehav utan kurs, 0 = inget innehav –, `target` och `share_price` för en ETF som köps i hela andelar, ev. `whole_shares`): per fall `allocation` (fyllnadsnivån `level`, per fond `gap`, `raw_buy`, `buy` i ören, `units`, `weight_before`/`weight_after`, `deviation_before_kr`; ETF-resten som `moved_kr`/`moved_to` eller `leftover_kr`; `status` `missing_price` med `funds` när en kurs saknas) och `target_vs_current` (mål mot nuläge utan belopp). Bara fonder i målet – innehav utanför filtreras av anroparen. Fixtur `nyapengar.json` (issue #306) | L löst med aktiv mängd (appen sorterar); `NewMoneyCalcTest` |
| `rebalance` | bara för en fixtur med `rebalance` (lista med fall: `name`, `positions` som för `new_money`): per fall `status` – `advice` med `out_of_band`, `bands_pp`, `legs` (`fund`, `side` sell/buy, `kr`, `units` för ETF), `sold`, `bought`, `moved_kr`/`moved_to`, `leftover_kr`; `in_band`; `below_minimum` med `largest_leg_kr`; `missing_price`; `nothing_invested`; `no_funds`. 5/25-bandet inklusivt, minsta ben 1 000 kr. Fixtur `ombalansering.json` (issue #351) | Säljen räknas för sig, köpen med `new_money`; `RebalanceCalcTest` |
| `look_through` | bara för en fixtur med `look_through` (lista med fall: `name`, `today`, `funds` med `id`, `name`, `value` i kronor, `holdings`/`countries`/`sectors` som `[[nyckel, namn, vikt 0–1], …]` eller `null` = uppgift saknas, `portfolio_date`): per sort `entries` (andel av fonderna **med** uppgift, fallande, nyckeln vid lika), `top_keys` (5), `other_fraction` (Övriga), `known_fraction`, `covered_value_kr`/`covered_fraction` och `missing` (fonder utan uppgift med andel av hela portföljen); `overlaps` (summan av min-vikten per gemensamt bolag, fondpar med överlapp > 0), `coverage` (de kända bolagens vikt per fond), `oldest_portfolio_date` och `stale` (äldre än 100 dagar). Fond med värde ≤ 0 räknas inte. Fixtur `genomlysning.json` (issue #307) | `PortfolioLookThroughCalcTest` |
| `realized_average_cost` | realiserat resultat per sälj med genomsnittsmetoden, köpavgiften i anskaffningsvärdet – appens regel sedan #192 | Skatteverkets regel; `RealizedGainCalculator` |
| `realized_fifo` | samma med appens regel före #192: FIFO, köpavgiften utanför – kvar som referens | – |

Sålda andelar utan känt köp redovisas i `uncovered_units`, som i appen.

Skatt (issue #199, skill `fondmatematik`), utan fixtur:

```bash
python tools/fondmatte/fondmatte.py isk 2026 480000 495000 510000 515000 --precise   # ISK/KF, kvartalsvärden 1–4; --precise = full precision för JUnit
python tools/fondmatte/fondmatte.py depa --gains 12400 -2400 --jan1 250000 --value 65500 --cost 50000
```

`depa` skriver årets realiserade skatt efter kvittning (`realized`), skatten på schablonintäkten
0,4 % av värdet 1 januari (`standard_income_tax`) och, med `--value`/`--cost`, skatten på ett byte
(`switch.tax_all`, `switch.per_amount` per 10 000 kr) i full precision – golden för `TaxCalcTest`.
Kvartalsvärdena räknas som i appen med `value_at_period_start`: andelarna före dagen × senaste kurs
på eller före dagen före (högst 5 dagar gammal), dagens värde för ett kvartal som inte börjat.

Värdena klistras in i JUnit-testet för motsvarande objekt i `domain/usecase/` med fixturen som
indata (tolerans `1e-9`). `exempel.json` är en påhittad portfölj med två fonder, köp, delsälj och
avgifter – den visar att FIFO och genomsnittsmetoden skiljer 23 kr på första säljet
(köpavgiften) och 438 kr på det andra. `perioder.json` har ett köp mitt i perioden och en fond som
sålts helt och köpts igen; `periodkop.json` (issue #193) har köp och sälj inom dag/vecka/månad/3 mån –
kursen på transaktionsdagarna är transaktionens kurs, så periodradernas kronor går att räkna för hand
(månad 858 kr, vecka 588, dag 156, 3 mån 933, sedan köp 856). Nya fixturer har alltid påhittad data, aldrig riktiga innehav.

## `fi_innehav.py` – Finansinspektionens fondinnehav

```bash
python tools/fondmatte/fi_innehav.py hamta 2026Q2 --dir /tmp/fi       # ≈ 7 MB
python tools/fondmatte/fi_innehav.py sok /tmp/fi/Fondinnehav_2026Q2.zip "sverige index"
python tools/fondmatte/fi_innehav.py fond /tmp/fi/Fondinnehav_2026Q2.zip SE0003788587 --top 10
python tools/fondmatte/fi_innehav.py overlapp /tmp/fi/Fondinnehav_2026Q2.zip SE0001466368 SE0003788587
python tools/fondmatte/fi_innehav.py genomlysning /tmp/fi/Fondinnehav_2026Q2.zip SE0001466368=0.5 SE0024245476=0.5
```

Överlapp = Σ min(vikt i A, vikt i B) över värdepapper med samma ISIN och positiv vikt; derivat,
valutaterminer och likvida medel (rader utan ISIN) räknas inte. Genomlysning väger ihop fondernas
innehav per land, bransch och värdepapper med portföljvikterna (skalas till 1), och lägger rader
utan ISIN, det fonden inte redovisat som innehav och (för belånade fonder vars innehav summerar
över 100 %) skulder och belåning på egna rader, så att summan blir 100 %.
Branschen tas ur GICS-koden (`Branschkod_instrument`), eftersom fondbolagen skriver namnen olika.

Kända begränsningar: bara **svenskregistrerade** fonder (inte LU/IE), ett kvartal i taget med
ca 3,5 månaders fördröjning, och fondens ISIN är fondens, inte andelsklassens. I 2026Q2 saknar 38
av 726 fonder ISIN (hitta dem med `sok`, men de går inte att jämföra) och 49 redovisar inga
innehav, t.ex. swapbaserade ETF:er – skriptet varnar för dem. Lägg ZIP-filen utanför repot.
