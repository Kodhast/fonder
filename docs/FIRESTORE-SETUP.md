# Firestore-uppsättning för Fonder

Engångsuppsättningen i konsolerna för databasen `fonder` (ARKITEKTUR.md → ADR-002, issue #341). Den behövs först
för deploy av `firestore.rules`, veckobackupen (`backup.yml`) och skarp körning av `tools/db`; testerna kör bara mot
emulatorn (`demo-fonder`) och behöver ingenting här. Projektet är det delade `dagboken-711d2` (visningsnamn Kodhäst).

| # | Vad | Var |
|---|---|---|
| 1 | Projektets visningsnamn **Kodhäst** (id:t står kvar) | [Projektinställningar](https://console.firebase.google.com/project/dagboken-711d2/settings/general) |
| 2 | Appnamnet på Googles medgivandeskärm **Kodhäst** | [Branding](https://console.cloud.google.com/auth/branding?project=dagboken-711d2) |
| 3 | Blaze och budget med larm vid 50 och 100 kr/mån | [Billing](https://console.cloud.google.com/billing?project=dagboken-711d2) → Budgets & alerts |
| 4 | Databasen `fonder`: Native mode, plats `europe-west1`, start i produktionsläge (allt stängt tills rules deployas) | [Firestore](https://console.firebase.google.com/project/dagboken-711d2/firestore) → Create database |
| 5 | Tjänstekonton och nycklar (tabellen nedan) | [Service accounts](https://console.cloud.google.com/iam-admin/serviceaccounts?project=dagboken-711d2) och [IAM](https://console.cloud.google.com/iam-admin/iam?project=dagboken-711d2) |
| 6 | Repohemligheterna | [Fonder → Settings → Secrets → Actions](https://github.com/Kodhast/fonder/settings/secrets/actions) |
| 7 | Deploya rules: Actions → **Firestore-regler** → Run workflow med `deploy` ikryssad | [rules.yml](https://github.com/Kodhast/fonder/actions/workflows/rules.yml) |
| 8 | Valfritt: larm i Cloud Monitoring på läsningar per minut för databasen `fonder` | [Alerting](https://console.cloud.google.com/monitoring/alerting?project=dagboken-711d2) |

**Budgeten stoppar inte av sig själv.** Googles budgetar skickar larm men stänger inte av något; ett automatiskt stopp
kräver en funktion som kopplar bort betalningen när larmet kommer. Skyddet i första hand är db-bibliotekets spärr
(`CallBrake`) och gränsen på listfrågor i rules; larmen ger besked inom ett dygn.

## Tjänstekonton

En nyckel per syfte, så att den som bara behöver läsa inte kan skriva. Rollerna gäller hela projektet, alltså också
Dagbokens databas, om de inte begränsas med ett IAM-villkor på databasen
(`resource.name == "projects/dagboken-711d2/databases/fonder"`; overifierat hur konsolen visar det).

| Konto | Roll | Nyckeln läggs som | Används av |
|---|---|---|---|
| `fonder-db-lasare` | Cloud Datastore Viewer | repohemlighet `FIREBASE_SERVICE_ACCOUNT` och miljövariabel med samma namn i Claude-miljön | `backup.yml`, `tools/db` (get, query, stats, export) |
| `fonder-db-skrivare` | Cloud Datastore User | bara miljövariabeln `FIREBASE_SERVICE_ACCOUNT_RW` i Claude-miljön | `tools/db import` (rätta en post) |
| `fonder-rules` | Firebase Rules Admin och Service Usage Consumer (Firebase-verktyget kontrollerar att Firestore-API:t är på) | repohemlighet `FIREBASE_RULES_SERVICE_ACCOUNT` | `rules.yml` (deploy) |

Nyckeln laddas ner som JSON (Keys → Add key → JSON) och klistras in som den är; base64 av den godtas också. Klistra
aldrig in en nyckel i chatten. Därtill repohemligheten **`BACKUP_PASSPHRASE`**: en lång lösenfras som också sparas i
lösenordshanteraren – utan den går veckobackupen inte att läsa. **Repot är publikt, så artifacten kan laddas ner av
vem som helst med ett GitHub-konto**; krypteringen är hela skyddet. Ta därför minst 30 slumpade tecken (eller sex–sju
slumpade ord) från lösenordshanteraren. Lägg in den först när appen flyttat datan (steg D): `kodhast-db export` vägrar en tom databas, så backupen blir annars röd varje vecka fram till dess; utan hemligheten hoppar den schemalagda körningen över.

## Återläsa en veckobackup

Ladda ner artifacten `firestore-backup` från en körning av [backup.yml](https://github.com/Kodhast/fonder/actions/workflows/backup.yml) och kör i `tools/db` (där `*.json` är git-ignorerat, så klartexten aldrig hamnar i git):

```bash
cd tools/db
# låsfilen hämtar Kodhast/db via ssh; https bara för det här kommandot, ingen global ändring
GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=url.https://github.com/.insteadOf GIT_CONFIG_VALUE_0=ssh://git@github.com/ npm ci
gpg --decrypt fonder-firestore.json.gpg > backup.json            # lösenfrasen ur lösenordshanteraren
npm run db -- import --in backup.json --replace --dry-run        # visar vad som skrivs och tas bort
npm run db -- import --in backup.json --replace                  # databasen blir exakt backupen
rm backup.json fonder-firestore.json.gpg                         # persondata
```

Utan `--replace` slås backupen ihop med det som finns: dokument som kommit till efter backupen (också felaktiga)
ligger kvar.
