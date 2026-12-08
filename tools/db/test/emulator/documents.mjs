// Testernas påhittade dokument: ett per samling med varje fält satt. Delas av rules- och verktygstesterna och – utan
// stämpeln – av Kotlin-codecsens test (`FonderCodecsTest` i :core), så att alla tre prövar samma wire-format.
import { readFileSync } from 'node:fs';

/** Fast tidpunkt för updatedAt och markören. */
export const STAMP_MILLIS = 1_765_000_000_000;

/** Fixturen precis som codecs skriver den (ADR-002 punkt 3): `{ user, <samling>: [id, data] }`, utan updatedAt. */
const fixture = JSON.parse(readFileSync(new URL('../fixtures/documents.json', import.meta.url), 'utf8'));

/**
 * Ett dokument per samling med varje fält satt (påhittat), som steg B:s codecs skriver dem: `[id, data]`, användar-
 * dokumentet som `user`. [stamp] är tidsstämpeln i den SDK som skriver (klientens eller adminens `Timestamp`).
 */
export const validDocuments = (stamp) => Object.fromEntries(Object.entries(fixture).map(([name, value]) => [
  name,
  name === 'user' ? { ...value, updatedAt: stamp } : [value[0], { ...value[1], updatedAt: stamp }],
]));

/** Brotten mot rules (`violations.json`, delade med FonderRulesTest i :core). */
const violations = JSON.parse(readFileSync(new URL('../fixtures/violations.json', import.meta.url), 'utf8'));

/** Ett fallvärde ur `violations.json`: `$text` och `$repeat` byggs ut, `$missing` blir `undefined` (fältet tas bort). */
const expand = (value) => {
  if (Array.isArray(value)) return value.map(expand);
  if (value === null || typeof value !== 'object') return value;
  if (value.$missing) return undefined;
  if ('$text' in value) return 'x'.repeat(value.$text);
  if ('$repeat' in value) return Array.from({ length: value.$repeat }, () => expand(value.of));
  return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, expand(v)]));
};

/** `[samling, fält, ogiltigt värde]`; `undefined` = fältet tas bort (krävs). */
export const violationCases = violations.fields.map(([name, key, value]) => [name, key, expand(value)]);

/** Dokument-id i de numeriska samlingarna: `{ valid, invalid }`. */
export const LONG_IDS = violations.longIds;

export const COLLECTIONS = ['funds', 'transactions', 'switchWatches', 'suggestionRecords', 'suggestionDismissals', 'settings'];
