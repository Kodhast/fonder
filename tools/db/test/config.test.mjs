// db.config.json, firebase.json och firestore.rules håller samma samlingar och samma databas (ADR-002). Ingen emulator.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { loadConfig } from '@kodhast/db/tools';

const root = new URL('../../../', import.meta.url);
const config = loadConfig(new URL('../db.config.json', import.meta.url).pathname);
const rules = readFileSync(new URL('firestore.rules', root), 'utf8');
const firebase = JSON.parse(readFileSync(new URL('firebase.json', root), 'utf8'));

/** Samlingarna under users/{uid} som rules öppnar, i filens ordning. */
const ruleCollections = [...rules.matchAll(/^\s*match \/(\w+)\/\{id\} \{/gm)].map((m) => m[1]);

test('verktygen pekar på Fonders databas i det delade projektet', () => {
  assert.equal(config.projectId, 'dagboken-711d2');
  assert.equal(config.databaseId, 'fonder');
  assert.equal(config.root, 'users');
});

test('firebase.json deployar rules bara till databasen fonder, och den ligger i EU', () => {
  assert.deepEqual(firebase.firestore, [{ database: config.databaseId, location: 'europe-west1', rules: 'firestore.rules' }]);
});

test('rules och db.config.json har samma samlingar', () => {
  const configured = config.collections.filter((c) => c.name !== config.root).map((c) => c.name);
  assert.deepEqual(ruleCollections, configured);
  for (const c of config.collections.slice(1)) assert.equal(c.path, `users/{uid}/${c.name}`, `${c.name} ligger direkt under användaren`);
});

test('markörens antal räknar exakt samlingarna', () => {
  const counts = rules.match(/c\.keys\(\)\.hasOnly\(\[([^\]]+)\]\)/)[1].match(/'(\w+)'/g).map((s) => s.slice(1, -1));
  assert.deepEqual(counts, ruleCollections);
});
