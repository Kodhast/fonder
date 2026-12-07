// kodhast-db med Fonders db.config.json mot emulatorn: export, stats och import ger samma dokument tillbaka för varje
// samling – samma väg som veckobackupen (backup.yml) och en återläsning av den. Datan är påhittad.
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { Timestamp } from 'firebase-admin/firestore';
import { compareDocuments, exportData, importData, isIdentical, loadConfig, openFirestore, userStats } from '@kodhast/db/tools';
import { COLLECTIONS, STAMP_MILLIS, validDocuments } from './documents.mjs';

const config = loadConfig(new URL('../../db.config.json', import.meta.url).pathname);
const UID = 'agare-verktyg';
let db;

const clear = () => db.recursiveDelete(db.collection(config.root));

before(async () => {
  db = openFirestore(config, { test: true, projectId: 'demo-fonder' });
  await clear();
  const docs = validDocuments(Timestamp.fromMillis(STAMP_MILLIS));
  await db.doc(`users/${UID}`).set(docs.user);
  for (const name of COLLECTIONS) {
    const [id, data] = docs[name];
    await db.doc(`users/${UID}/${name}/${id}`).set(data);
  }
});

after(clear);

test('export tar med varje samling och stats räknar dem', async () => {
  const exported = await exportData(db, config, { user: UID });
  const names = exported.documents.map((d) => d.path.split('/').at(-2));
  assert.deepEqual(names.filter((n) => n !== 'users').sort(), [...COLLECTIONS].sort());
  assert.equal(exported.schemaVersion, 1);
  const [stats] = await userStats(db, config, { user: UID });
  for (const name of COLLECTIONS) assert.equal(stats.counts[name], 1, name);
});

test('export → import → export ger samma dokument', async () => {
  const before = await exportData(db, config, { user: UID });
  await clear();
  await importData(db, config, before, { user: UID });
  const after = await exportData(db, config, { user: UID });
  assert.ok(isIdentical(compareDocuments(before.documents, after.documents)));
});

test('en samling som inte står i db.config.json stoppar exporten i stället för att tappas', async () => {
  await db.doc(`users/${UID}/okand/1`).set({ a: 1 });
  await assert.rejects(exportData(db, config, { user: UID }));
  await db.doc(`users/${UID}/okand/1`).delete();
});
