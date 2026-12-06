'use strict';

// The collections store and the recipe checks, without the web server in front: each rule must hold here too, not only behind a check that
// happens to run earlier. Own process (node --test runs each file separately), so the database path is set before db.js is loaded.

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'rucek-collections-'));
process.env.DB_PATH = path.join(dir, 'c.db');
const store = require('../db');
const { validateRecipe } = require('../lib/recipe-input');
test.after(() => { try { store.db.close(); fs.rmSync(dir, { recursive: true, force: true }); } catch { /* the folder may still be locked on Windows */ } });

const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64');
const body = (name, extra = {}) => ({
  name, description: null, servings: 2, prepTimeMinutes: 5, cookTimeMinutes: 10, category: 'PASTA', tags: [], instructionSteps: ['чекор'], notes: null,
  ingredients: [{ name: 'Паста', quantity: 100, unit: 'GRAM', notes: null }], ...extra,
});
const refused = (fn) => { try { fn(); } catch (e) { return e.status; } return null; };

test('a recipe takes at most 10 groups, and only a list of known keys', () => {
  const r = store.saveRecipe(null, body('Една', { collections: ['riba'] }));
  assert.equal(refused(() => store.saveRecipe(r.id, body('Една', { collections: new Array(11).fill('meso') }))), 400, '11 choices, even if all the same');
  assert.equal(refused(() => store.saveRecipe(r.id, body('Една', { collections: 'meso' }))), 400, 'not a list');
  assert.equal(refused(() => store.saveRecipe(r.id, body('Една', { collections: ['meso', 'nema'] }))), 400, 'one unknown key');
  assert.deepEqual(store.getRecipe(r.id).collections, ['riba'], 'and nothing was changed by the refused saves');
});

test('the shape of the choice is checked when the recipe form is read', () => {
  const ok = { ...body('Форма'), servings: 2 };
  assert.deepEqual(validateRecipe({ ...ok, collections: ['meso'] }).collections, ['meso']);
  assert.equal(validateRecipe(ok).collections, undefined, 'saying nothing leaves them as they are');
  for (const bad of ['meso', { 0: 'meso' }, [1], [null], new Array(11).fill('a'), ['x'.repeat(41)]]) {
    assert.throws(() => validateRecipe({ ...ok, collections: bad }), (e) => e.status === 400, JSON.stringify(bad));
  }
});

test('the admin count of a group leaves out deleted recipes', () => {
  const a = store.saveRecipe(null, body('Остана', { collections: ['posno'] }));
  const b = store.saveRecipe(null, body('Отиде', { collections: ['posno'] }));
  assert.equal(store.collections.listAdmin().find((c) => c.key === 'posno').recipeCount, 2);
  store.deleteRecipe(b.id);
  assert.equal(store.collections.listAdmin().find((c) => c.key === 'posno').recipeCount, 1, 'a deleted recipe is no longer counted');
  assert.ok(store.getRecipe(a.id));
});

test('a group picture may weigh 2 MB at most and must be a real image', () => {
  const exactly = Buffer.concat([PNG, Buffer.alloc(store.collections.MAX_IMAGE_BYTES - PNG.length, 7)]);
  assert.equal(exactly.length, store.collections.MAX_IMAGE_BYTES);
  assert.match(store.collections.setImage('riba', exactly).imageUrl, /^\/cimg\/riba-/, 'exactly 2 MB is fine');
  assert.equal(refused(() => store.collections.setImage('riba', Buffer.concat([exactly, Buffer.from([0])]))), 413, 'one byte more is not');
  assert.equal(refused(() => store.collections.setImage('riba', Buffer.from('not an image at all'))), 400);
  assert.equal(refused(() => store.collections.setImage('riba', Buffer.alloc(0))), 400);
  assert.equal(refused(() => store.collections.setImage('nema', PNG)), 404);
  assert.ok(store.collections.list().find((c) => c.key === 'riba').imageUrl, 'the refused ones left the good picture in place');
});
