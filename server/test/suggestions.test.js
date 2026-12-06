'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { DatabaseSync } = require('node:sqlite');
const { createUserStore } = require('../users');
const { createSuggestions, createSuggestionsApi, MAX_IMAGE_BYTES, MAX_WAITING } = require('../suggestions');
const { validateRecipe } = require('../lib/recipe-input');

const JPEG = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0, 16]), Buffer.from('JFIF\0pretend-photo'), Buffer.from([0xff, 0xd9])]);
const PNG = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.from('pretend-png-data-0000')]);

function setup() {
  const clock = { t: Date.UTC(2026, 11, 2, 10, 0, 0) };
  const db = new DatabaseSync(':memory:');
  const users = createUserStore(db, { now: () => clock.t });
  const made = [];       // the draft recipes the fakes were asked to make
  const pictures = [];
  let pictureFails = false;
  const suggestions = createSuggestions(db, users, {
    now: () => clock.t,
    saveRecipe: (id, data) => { const recipe = { id: 100 + made.length, ...data }; made.push({ id, data }); return recipe; },
    setRecipeImage: (recipeId, bytes) => { if (pictureFails) throw new Error('слика не успеа'); pictures.push({ recipeId, bytes }); },
  });
  const api = createSuggestionsApi(suggestions, users, validateRecipe);
  const user = (uid, provider = 'google.com') => users.upsertSession({ uid, provider });
  return { clock, db, users, suggestions, api, user, made, pictures, failPictures: (v) => { pictureFails = v; } };
}
const recipe = (extra = {}) => ({
  name: 'Баба-ена пита', description: 'вкусна', servings: 4, prepTimeMinutes: 20, cookTimeMinutes: 40, category: 'PASTA', tags: ['посно'],
  instructionSteps: ['замеси', 'испеки'], notes: null, ingredients: [{ name: 'Брашно', quantity: 500, unit: 'GRAM' }], ...extra,
});
const fails = (fn) => { try { fn(); } catch (e) { return { status: e.status, code: e.extra?.code, message: e.message }; } return null; };
const failsAsync = async (fn) => { try { await fn(); } catch (e) { return { status: e.status, code: e.extra?.code }; } return null; };
const send = (api, who, body) => api.handle('POST', '/api/suggestions', who, async () => body);

test('a suggestion is stored with its sender, newest first, and never published by itself', () => {
  const { suggestions, user, clock } = setup();
  const a = user('a');
  suggestions.add(a.id, validateRecipe(recipe({ name: 'Прв', visible: true })), { consent: true, senderName: '  Марија  ' });
  clock.t += 1000;
  suggestions.add(a.id, validateRecipe(recipe({ name: 'Втор' })), { consent: true });
  const list = suggestions.list('new');
  assert.deepEqual(list.map((s) => s.recipe.name), ['Втор', 'Прв']);
  assert.equal(list[1].senderName, 'Марија');
  assert.equal(list[0].senderName, null);
  assert.ok(!('visible' in list[1].recipe), 'a suggestion never carries a publish choice');
  assert.deepEqual(list.map((s) => s.status), ['new', 'new']);
  assert.equal(suggestions.countNew(), 2);
});

test('the person must agree that the recipe may be used; without that nothing is stored', () => {
  const { suggestions, user } = setup();
  const a = user('a');
  for (const consent of [undefined, false, 'true', 1, null]) {
    const e = fails(() => suggestions.add(a.id, validateRecipe(recipe()), { consent }));
    assert.deepEqual([e.status, e.code], [400, 'NO_CONSENT'], String(consent));
  }
  assert.equal(suggestions.countNew(), 0);
});

test('a picture must be a real JPEG, PNG or WebP of at most 2 MB', () => {
  const { suggestions, user } = setup();
  const a = user('a');
  const add = (image) => suggestions.add(a.id, validateRecipe(recipe()), { consent: true, image });
  assert.ok(add(JPEG).id);
  assert.ok(add(PNG).id);
  const exactly = Buffer.concat([JPEG, Buffer.alloc(MAX_IMAGE_BYTES - JPEG.length)]);
  assert.equal(exactly.length, MAX_IMAGE_BYTES);
  assert.ok(add(exactly).id, 'exactly 2 MB is allowed');
  for (const bad of [Buffer.from('просто текст'), Buffer.from('<svg xmlns="http://www.w3.org/2000/svg"/>'), Buffer.from('GIF89a....'), Buffer.alloc(0), 'не е бафер']) {
    assert.equal(fails(() => add(bad)).status, 400, String(bad).slice(0, 20));
  }
  const over = Buffer.concat([JPEG, Buffer.alloc(MAX_IMAGE_BYTES)]);
  assert.deepEqual([fails(() => add(over)).status, fails(() => add(over)).code], [413, 'IMAGE_TOO_LARGE']);
  assert.equal(suggestions.countNew(), 3, 'only the three good ones were stored');
});

test('there is no limit per person or per day, only a guard for the disk on how many wait unreviewed', () => {
  const { suggestions, user, clock } = setup();
  const a = user('a');
  for (let i = 0; i < 40; i++) suggestions.add(a.id, validateRecipe(recipe({ name: 'Р' + i })), { consent: true });
  assert.equal(suggestions.countNew(), 40, 'one person, one day, forty suggestions: all accepted');
  clock.t += 1;
  const b = user('b');
  for (let i = 40; i < MAX_WAITING; i++) suggestions.add(b.id, validateRecipe(recipe({ name: 'Р' + i })), { consent: true });
  const refused = fails(() => suggestions.add(b.id, validateRecipe(recipe()), { consent: true }));
  assert.deepEqual([refused.status, refused.code], [503, 'TOO_MANY_WAITING']);
  suggestions.reject(suggestions.list('new')[0].id);
  assert.ok(suggestions.add(b.id, validateRecipe(recipe()), { consent: true }).id, 'a decided one makes room');
});

test('the list can be filtered by status, and a strange status is refused', () => {
  const { suggestions, user } = setup();
  const a = user('a');
  const ids = ['А', 'Б', 'В'].map((name) => suggestions.add(a.id, validateRecipe(recipe({ name })), { consent: true }).id);
  suggestions.accept(ids[0]);
  suggestions.reject(ids[1]);
  assert.deepEqual(suggestions.list('new').map((s) => s.recipe.name), ['В']);
  assert.deepEqual(suggestions.list('accepted').map((s) => s.recipe.name), ['А']);
  assert.deepEqual(suggestions.list('rejected').map((s) => s.recipe.name), ['Б']);
  assert.equal(suggestions.list('all').length, 3);
  assert.equal(fails(() => suggestions.list('x')).status, 400);
  assert.equal(suggestions.countNew(), 1);
});

test('accepting makes a HIDDEN draft recipe with the sender\'s text and picture, and marks the suggestion accepted', () => {
  const { suggestions, user, made, pictures } = setup();
  const a = user('a');
  const id = suggestions.add(a.id, validateRecipe(recipe({ name: 'Баба-ена пита' })), { consent: true, image: JPEG }).id;
  const res = suggestions.accept(id);
  assert.deepEqual(res, { recipeId: 100, imageProblem: null });
  assert.equal(made.length, 1);
  assert.equal(made[0].id, null, 'a new recipe, not an edit');
  assert.equal(made[0].data.visible, false, 'a draft: not shown to anyone');
  assert.equal(made[0].data.name, 'Баба-ена пита');
  assert.deepEqual(made[0].data.instructionSteps, ['замеси', 'испеки']);
  assert.deepEqual(pictures, [{ recipeId: 100, bytes: JPEG }]);
  const [s] = suggestions.list('accepted');
  assert.equal(s.recipeId, 100);
  assert.equal(suggestions.countNew(), 0);
});

test('accepting twice makes only one draft; a suggestion without a picture asks for none', () => {
  const { suggestions, user, made, pictures } = setup();
  const a = user('a');
  const id = suggestions.add(a.id, validateRecipe(recipe()), { consent: true }).id;
  suggestions.accept(id);
  const again = fails(() => suggestions.accept(id));
  assert.deepEqual([again.status, again.code], [409, 'ALREADY_ACCEPTED']);
  assert.equal(made.length, 1);
  assert.equal(pictures.length, 0);
});

test('a picture that cannot be saved does not lose the recipe: the draft exists and the problem is reported', () => {
  const { suggestions, user, made, failPictures } = setup();
  const a = user('a');
  const id = suggestions.add(a.id, validateRecipe(recipe()), { consent: true, image: JPEG }).id;
  failPictures(true);
  const res = suggestions.accept(id);
  assert.equal(res.imageProblem, 'слика не успеа');
  assert.equal(made.length, 1);
  assert.equal(suggestions.list('accepted').length, 1);
});

test('a rejected suggestion can still be accepted later; rejecting works only on a new one', () => {
  const { suggestions, user, made } = setup();
  const a = user('a');
  const id = suggestions.add(a.id, validateRecipe(recipe()), { consent: true }).id;
  assert.deepEqual(suggestions.reject(id), { ok: true });
  const again = fails(() => suggestions.reject(id));
  assert.deepEqual([again.status, again.code], [409, 'NOT_NEW']);
  assert.equal(suggestions.accept(id).recipeId, 100, 'the admin changed their mind');
  assert.equal(made.length, 1);
  assert.equal(fails(() => suggestions.reject(id)).status, 409, 'an accepted one cannot be rejected');
});

test('unknown suggestions are 404 everywhere', () => {
  const { suggestions } = setup();
  for (const op of [() => suggestions.accept(99), () => suggestions.reject(99), () => suggestions.remove(99)]) assert.equal(fails(op).status, 404);
  assert.equal(suggestions.image(99), null);
});

test('removing deletes the suggestion and its picture for good; an accepted one only loses the suggestion', () => {
  const { suggestions, user, made } = setup();
  const a = user('a');
  const withPicture = suggestions.add(a.id, validateRecipe(recipe()), { consent: true, image: JPEG }).id;
  assert.deepEqual(suggestions.image(withPicture), { mime: 'image/jpeg', bytes: JPEG });
  suggestions.remove(withPicture);
  assert.equal(suggestions.image(withPicture), null);
  assert.equal(suggestions.list('all').length, 0);
  const accepted = suggestions.add(a.id, validateRecipe(recipe()), { consent: true }).id;
  suggestions.accept(accepted);
  suggestions.remove(accepted);
  assert.equal(made.length, 1, 'the draft recipe made from it is not touched');
  assert.equal(suggestions.list('all').length, 0);
});

test('deleting an account deletes the suggestions of that account only', () => {
  const { suggestions, user, users } = setup();
  const a = user('a'); const b = user('b');
  suggestions.add(a.id, validateRecipe(recipe({ name: 'Од А' })), { consent: true, image: JPEG });
  suggestions.add(b.id, validateRecipe(recipe({ name: 'Од Б' })), { consent: true });
  users.deleteByUid('a');
  assert.deepEqual(suggestions.list('all').map((s) => s.recipe.name), ['Од Б']);
});

// ---------- the app's endpoint ----------

test('the endpoint answers only to POST /api/suggestions', () => {
  const { api } = setup();
  assert.equal(api.handles('POST', '/api/suggestions'), true);
  for (const [m, p] of [['GET', '/api/suggestions'], ['PUT', '/api/suggestions'], ['POST', '/api/suggestions/1'], ['POST', '/api/sync']]) assert.equal(api.handles(m, p), false, m + ' ' + p);
});

test('a signed-in account, a guest too, can send a suggestion; it is stored under their own user', async () => {
  const { api, suggestions, user, db } = setup();
  const res = await send(api, { uid: 'g', provider: 'anonymous' }, { ...recipe(), consent: true, senderName: 'Гостин' });
  assert.equal(res.status, 201);
  assert.ok(res.body.id);
  const guest = user('g', 'anonymous');
  assert.equal(db.prepare('SELECT user_id FROM recipe_suggestions WHERE id = ?').get(res.body.id).user_id, guest.id);
  const res2 = await send(api, { uid: 'google-person', provider: 'google.com' }, { ...recipe({ name: 'Втор' }), consent: true });
  assert.equal(res2.status, 201);
  assert.equal(suggestions.countNew(), 2);
});

test('the recipe is checked like in the admin form: bad ones are refused and nothing is stored', async () => {
  const { api, suggestions } = setup();
  const who = { uid: 'a', provider: 'google.com' };
  const bads = [
    { ...recipe(), name: '   ' }, { ...recipe(), ingredients: [] }, { ...recipe(), category: 'НЕ_ПОСТОИ' },
    { ...recipe(), ingredients: [{ name: 'Нешто', quantity: 1, unit: 'ЛИТРИ' }] }, { ...recipe(), ingredients: [{ name: 'Нешто', quantity: -1, unit: 'GRAM' }] },
    { ...recipe(), servings: 0 }, { ...recipe(), ingredients: Array.from({ length: 101 }, () => ({ name: 'А', quantity: 1, unit: 'GRAM' })) },
  ];
  for (const b of bads) assert.equal((await failsAsync(() => send(api, who, { ...b, consent: true }))).status, 400, JSON.stringify(b).slice(0, 50));
  for (const notAnObject of [null, 'text', 5, [1, 2]]) assert.equal((await failsAsync(() => send(api, who, notAnObject))).status, 400);
  assert.equal(suggestions.countNew(), 0);
});

test('a picture comes as base64 text: it must be valid, real and not too large', async () => {
  const { api, suggestions } = setup();
  const who = { uid: 'a', provider: 'google.com' };
  const ok = await send(api, who, { ...recipe(), consent: true, imageBase64: JPEG.toString('base64') });
  assert.equal(ok.status, 201);
  assert.deepEqual(suggestions.image(ok.body.id), { mime: 'image/jpeg', bytes: JPEG });
  assert.equal((await failsAsync(() => send(api, who, { ...recipe(), consent: true, imageBase64: 'ова не е base64!!' }))).status, 400);
  assert.equal((await failsAsync(() => send(api, who, { ...recipe(), consent: true, imageBase64: 42 }))).status, 400);
  assert.equal((await failsAsync(() => send(api, who, { ...recipe(), consent: true, imageBase64: Buffer.from('просто текст').toString('base64') }))).status, 400);
  const big = Buffer.concat([JPEG, Buffer.alloc(MAX_IMAGE_BYTES)]).toString('base64');
  assert.equal((await failsAsync(() => send(api, who, { ...recipe(), consent: true, imageBase64: big }))).status, 413);
  assert.equal(suggestions.countNew(), 1, 'only the good one is stored');
});

test('without the agreement the endpoint refuses, even for a perfect recipe', async () => {
  const { api, suggestions } = setup();
  const e = await failsAsync(() => send(api, { uid: 'a', provider: 'google.com' }, recipe()));
  assert.deepEqual([e.status, e.code], [400, 'NO_CONSENT']);
  assert.equal(suggestions.countNew(), 0);
});

test('a person cannot choose the collections of their suggestion: the owner decides, so none reach the draft', async () => {
  const { api, user, suggestions, made } = setup();
  const res = await send(api, { uid: 'a', provider: 'google.com' }, { ...recipe(), consent: true, collections: ['meso', 'posno'] });
  const stored = suggestions.list('new')[0].recipe;
  assert.equal('collections' in stored, false, 'not even kept in the stored suggestion');
  suggestions.accept(res.body.id);
  assert.equal('collections' in made[0].data, false, 'so the accepted draft starts in no collection');
  assert.equal(made[0].data.visible, false);
});
