// firestore.rules mot Firebase-emulatorn (databasen fonder, projektet demo-fonder): ägarkontrollen, gränsen på
// listfrågor och varje samlings fält. Körs med `npm run test:emulator` i tools/db (rules.yml). Datan är påhittad.
import { after, before, beforeEach, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { deleteApp, initializeApp } from 'firebase/app';
import {
  collection, connectFirestoreEmulator, deleteDoc, doc, getDoc, getDocs, getFirestore, limit, query, setDoc, setLogLevel, terminate, Timestamp,
} from 'firebase/firestore';
import { COLLECTIONS, STAMP_MILLIS, validDocuments } from './documents.mjs';

const PROJECT = 'demo-fonder';
const DATABASE = 'fonder';
const OWNER = 'agare';
const OTHER = 'annan';

const [host, port] = (process.env.FIRESTORE_EMULATOR_HOST ?? '').split(':');
const clients = [];

// Nekade skrivningar är det testerna väntar sig; SDK:ns loggrad för varje sådan är brus.
setLogLevel('silent');

/** En klient med inloggad användare [uid] (eller utloggad med null) mot den namngivna databasen i emulatorn. */
function client(uid) {
  if (!port) throw new Error('FIRESTORE_EMULATOR_HOST saknas – kör `npm run test:emulator`');
  const app = initializeApp({ projectId: PROJECT, apiKey: 'demo-nyckel', appId: '1:1:web:1' }, `rules-${uid}-${clients.length}`);
  const db = getFirestore(app, DATABASE);
  connectFirestoreEmulator(db, host === 'localhost' ? '127.0.0.1' : host, Number(port), uid ? { mockUserToken: { sub: uid } } : {});
  clients.push({ app, db });
  return db;
}

async function denied(promise) {
  await assert.rejects(promise, (e) => e.code === 'permission-denied', 'väntade att rules nekar');
}

const valid = () => validDocuments(Timestamp.fromMillis(STAMP_MILLIS));
const now = () => Timestamp.fromMillis(STAMP_MILLIS);
const path = (uid, name, id) => `users/${uid}/${name}/${id}`;

let owner;
let other;
let anonymous;

before(() => {
  owner = client(OWNER);
  other = client(OTHER);
  anonymous = client(null);
});

after(async () => {
  for (const { app, db } of clients) {
    await terminate(db);
    await deleteApp(app);
  }
});

beforeEach(async () => {
  await setDoc(doc(owner, `users/${OWNER}`), valid().user);
});

describe('ägaren', () => {
  test('skriver och läser användardokumentet och ett dokument med varje fält i varje samling', async () => {
    for (const name of COLLECTIONS) {
      const [id, data] = valid()[name];
      await setDoc(doc(owner, path(OWNER, name, id)), data);
      assert.ok((await getDoc(doc(owner, path(OWNER, name, id)))).exists(), name);
    }
    assert.equal((await getDoc(doc(owner, `users/${OWNER}`))).data().schemaVersion, 1);
  });

  test('godtar saknade valfria fält och okända fält', async () => {
    await setDoc(doc(owner, path(OWNER, 'funds', 'X1')), { name: 'Bara namnet' });
    await setDoc(doc(owner, path(OWNER, 'transactions', '1')), {
      fundId: 'X1', type: 'SALJ', epochDay: 1, shares: 1, pricePerShare: 1, nyttFaltFranNyareApp: 'ok',
    });
    await setDoc(doc(owner, path(OWNER, 'settings', 'app')), {});
  });

  test('raderar sina dokument', async () => {
    const [id, data] = valid().funds;
    await setDoc(doc(owner, path(OWNER, 'funds', id)), data);
    await deleteDoc(doc(owner, path(OWNER, 'funds', id)));
  });

  test('listar med gräns upp till 10 000, aldrig utan gräns eller över', async () => {
    for (const name of COLLECTIONS) {
      const ref = collection(owner, `users/${OWNER}/${name}`);
      await getDocs(query(ref, limit(10_000)));
      await denied(getDocs(ref));
      await denied(getDocs(query(ref, limit(10_001))));
    }
  });
});

describe('andra', () => {
  test('en annan användare läser, listar och skriver inget hos ägaren', async () => {
    const [id, data] = valid().funds;
    await setDoc(doc(owner, path(OWNER, 'funds', id)), data);
    await denied(getDoc(doc(other, `users/${OWNER}`)));
    await denied(getDoc(doc(other, path(OWNER, 'funds', id))));
    await denied(getDocs(query(collection(other, `users/${OWNER}/funds`), limit(10))));
    await denied(setDoc(doc(other, path(OWNER, 'funds', 'X2')), data));
    await denied(deleteDoc(doc(other, path(OWNER, 'funds', id))));
  });

  test('utloggad når ingenting', async () => {
    await denied(getDoc(doc(anonymous, `users/${OWNER}`)));
    await denied(setDoc(doc(anonymous, `users/${OWNER}`), valid().user));
  });

  test('samlingar och sökvägar som inte står i rules är stängda', async () => {
    await denied(setDoc(doc(owner, `users/${OWNER}/fund_prices/1`), { nav: 1 }));
    await denied(setDoc(doc(owner, `users/${OWNER}/funds/X1/sub/1`), { a: 1 }));
    await denied(setDoc(doc(owner, 'publikt/1'), { a: 1 }));
  });
});

describe('användardokumentet', () => {
  test('kräver schemaVersion som heltal från 1', async () => {
    await denied(setDoc(doc(owner, `users/${OWNER}`), {}));
    await denied(setDoc(doc(owner, `users/${OWNER}`), { schemaVersion: 0 }));
    await denied(setDoc(doc(owner, `users/${OWNER}`), { schemaVersion: '1' }));
  });

  test('flyttmarkören har bara sina fält, och antal per samling', async () => {
    const marker = { completedAt: now(), counts: { funds: 6, transactions: 120, switchWatches: 2, suggestionRecords: 8, suggestionDismissals: 1, settings: 1 }, appVersion: '2.0.0' };
    await setDoc(doc(owner, `users/${OWNER}`), { schemaVersion: 1, roomMigration: marker });
    await denied(setDoc(doc(owner, `users/${OWNER}`), { schemaVersion: 1, roomMigration: { ...marker, extra: 1 } }));
    await denied(setDoc(doc(owner, `users/${OWNER}`), { schemaVersion: 1, roomMigration: { ...marker, completedAt: 'igår' } }));
    await denied(setDoc(doc(owner, `users/${OWNER}`), { schemaVersion: 1, roomMigration: { ...marker, counts: { okand: 1 } } }));
    await denied(setDoc(doc(owner, `users/${OWNER}`), { schemaVersion: 1, roomMigration: { ...marker, counts: { funds: -1 } } }));
  });
});

describe('id', () => {
  test('numeriska samlingar kräver id 1..2^53-1 utan inledande nolla', async () => {
    const [, data] = valid().transactions;
    await setDoc(doc(owner, path(OWNER, 'transactions', '9007199254740991')), data);
    for (const bad of ['0', '017', 'abc', '9007199254740992', '-1', '1.5']) {
      await denied(setDoc(doc(owner, path(OWNER, 'transactions', bad)), data));
    }
    for (const name of ['switchWatches', 'suggestionRecords']) {
      await denied(setDoc(doc(owner, path(OWNER, name, 'x')), valid()[name][1]));
    }
  });

  test('inställningarna har bara dokumentet app', async () => {
    await denied(setDoc(doc(owner, path(OWNER, 'settings', 'annat')), {}));
  });
});

describe('fälten', () => {
  const tooLong = 'x'.repeat(501);
  /** [samling, fält, ogiltigt värde]; undefined = fältet tas bort (krävs). */
  const cases = [
    ['funds', 'name', undefined], ['funds', 'name', tooLong], ['funds', 'name', 3],
    ['funds', 'isin', tooLong], ['funds', 'currency', 1], ['funds', 'fondlistaFundId', tooLong], ['funds', 'instrumentType', 'AKTIE'], ['funds', 'manualFeePercent', -0.1],
    ['funds', 'manualFeePercent', 101], ['funds', 'manualFeePercent', '0,2'], ['funds', 'updatedAt', 'idag'],
    ['transactions', 'fundId', undefined], ['transactions', 'type', 'BYTE'], ['transactions', 'type', undefined],
    ['transactions', 'epochDay', 1.5], ['transactions', 'epochDay', undefined], ['transactions', 'shares', '1'],
    ['transactions', 'pricePerShare', undefined], ['transactions', 'fee', '0'], ['transactions', 'dateEstimated', 'nej'],
    ['switchWatches', 'sellIsin', undefined], ['switchWatches', 'proceedsKr', '1'], ['switchWatches', 'sourceRecordId', 1.5],
    ['switchWatches', 'closedAtEpochDay', '1'], ['switchWatches', 'boughtIsin', tooLong], ['switchWatches', 'buyTransactionId', 1.5], ['switchWatches', 'sellFundName', tooLong], ['switchWatches', 'soldAtEpochDay', undefined],
    ['switchWatches', 'targetLevel', 8], ['switchWatches', 'targetLevel', 0], ['switchWatches', 'closeReason', 'SALD'],
    ['switchWatches', 'candidates', Array.from({ length: 21 }, (_, i) => ({ isin: `I${i}`, name: 'n' }))],
    ['switchWatches', 'candidates', 'lista'], ['switchWatches', 'sellTransactionId', '17'], ['switchWatches', 'indexOnly', 1],
    ['suggestionRecords', 'planIndex', undefined], ['suggestionRecords', 'suggestedAtEpochDay', undefined], ['suggestionRecords', 'sellIsin', undefined],
    ['suggestionRecords', 'buyIsin', tooLong], ['suggestionRecords', 'buyNavAtSuggestion', '1'], ['suggestionRecords', 'switchValueKr', '1'],
    ['suggestionRecords', 'batchEpochMillis', 1.5], ['suggestionRecords', 'candidates', Array.from({ length: 21 }, () => ({}))], ['suggestionRecords', 'sellNavAtSuggestion', undefined],
    ['suggestionRecords', 'kind', 'OKAND'], ['suggestionRecords', 'followed', 'ja'], ['suggestionRecords', 'navEpochDay', 1.5],
    ['suggestionDismissals', 'dismissedAtEpochDay', undefined], ['suggestionDismissals', 'kind', 'RISK'], ['suggestionDismissals', 'buyIsin', undefined], ['suggestionDismissals', 'sellIsin', 3],
    ['settings', 'accountType', 'IPS'], ['settings', 'themeMode', 'SVART'], ['settings', 'switchWatchTtlDays', 0],
    ['settings', 'switchWatchTtlDays', 3651], ['settings', 'notificationsEnabled', 'på'], ['settings', 'tradingPlatform', tooLong],
    ['settings', 'chosenBenchmarkIsin', 1], ['settings', 'fundSearchChoice', tooLong],
    ['settings', 'riskProfile', { targetAllocation: { 8: 1 } }], ['settings', 'riskProfile', { targetRiskLevel: 9 }],
    ['settings', 'riskProfile', { answers: { horizon: 'ALLTID' } }], ['settings', 'riskProfile', 'hög'],
    ['settings', 'targetPortfolio', { weights: 'alla' }],
    ['settings', 'targetPortfolio', { weights: Array.from({ length: 1001 }, (_, i) => ({ fundId: `F${i}`, weight: 0.001 })) }],
  ];

  for (const [name, key, value] of cases) {
    test(`${name}.${key} = ${value === undefined ? '(saknas)' : JSON.stringify(value).slice(0, 30)} nekas`, async () => {
      const [id, data] = valid()[name];
      const bad = { ...data };
      if (value === undefined) delete bad[key];
      else bad[key] = value;
      await denied(setDoc(doc(owner, path(OWNER, name, id)), bad));
    });
  }

  test('högst 40 fält på toppnivå', async () => {
    const [id, data] = valid().funds;
    const extra = Object.fromEntries(Array.from({ length: 40 - Object.keys(data).length }, (_, i) => [`x${i}`, i]));
    await setDoc(doc(owner, path(OWNER, 'funds', id)), { ...data, ...extra });
    await denied(setDoc(doc(owner, path(OWNER, 'funds', id)), { ...data, ...extra, enForMycket: 1 }));
  });
});
