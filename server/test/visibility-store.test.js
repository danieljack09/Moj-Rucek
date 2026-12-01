'use strict';

// The data layer behind /api/generations and the public list: a hidden recipe must be as good as unknown there.
// Own process (node --test runs each file separately), so the database path can be set before db.js is loaded.

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'rucek-visibility-'));
process.env.DB_PATH = path.join(dir, 'v.db');
const store = require('../db');
test.after(() => { try { store.db.close(); fs.rmSync(dir, { recursive: true, force: true }); } catch { /* the folder may still be locked on Windows */ } });

const JPEG = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0, 16]), Buffer.from('JFIF\0pretend-photo-data-of-a-jpeg'), Buffer.from([0xff, 0xd9])]);
const body = (name, extra = {}) => ({
  name, description: null, servings: 2, prepTimeMinutes: 5, cookTimeMinutes: 10, category: 'PASTA', tags: [], instructionSteps: ['чекор'], notes: null,
  ingredients: [{ name: 'Паста', quantity: 100, unit: 'GRAM', notes: null }], ...extra,
});

test('a recipe saved without a choice is hidden; a hidden one is unknown to the lookups behind the unlocks and the public list', () => {
  const hidden = store.saveRecipe(null, body('Скриен'));
  const shown = store.saveRecipe(null, body('Видлив', { visible: true }));

  assert.deepEqual(store.getRecipesByIds([hidden.id, shown.id]).map((r) => r.name), ['Видлив'], 'a hidden recipe cannot be looked up by id');
  assert.deepEqual(store.listRecipes().map((r) => r.name), ['Видлив']);
  assert.deepEqual(store.allRecipesFull().map((r) => r.name), ['Видлив'], 'the list a Paid account unlocks everything from');
  assert.deepEqual(store.listRecipesAdmin().map((r) => [r.name, r.visible]).sort(), [['Видлив', true], ['Скриен', false]], 'but the admin sees both');
  assert.equal(store.getRecipe(hidden.id).name, 'Скриен', 'and can open the hidden one');
});

test('publishing makes a recipe available to those lookups at once, withdrawing removes it again', () => {
  const r = store.saveRecipe(null, body('Менлив'));
  assert.deepEqual(store.getRecipesByIds([r.id]), []);
  store.setRecipeVisible(r.id, true);
  assert.deepEqual(store.getRecipesByIds([r.id]).map((x) => x.name), ['Менлив']);
  store.setRecipeVisible(r.id, false);
  assert.deepEqual(store.getRecipesByIds([r.id]), []);
});

test('the picture of a hidden recipe cannot be fetched, with the right address either', () => {
  const r = store.saveRecipe(null, body('Со слика'));
  const url = store.setRecipeImage(r.id, JPEG).imageUrl;
  const sha = /-([0-9a-f]{16})\./.exec(url)[1];
  assert.equal(store.getRecipeImage(r.id, sha), null);
  store.setRecipeVisible(r.id, true);
  assert.ok(store.getRecipeImage(r.id, sha));
  store.setRecipeVisible(r.id, false);
  assert.equal(store.getRecipeImage(r.id, sha), null);
});
