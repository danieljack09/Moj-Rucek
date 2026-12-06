'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { DatabaseSync } = require('node:sqlite');
const { createUserStore } = require('../users');
const { createFavorites, createFavoritesApi, MAX_FAVORITES } = require('../favorites');

function setup() {
  const clock = { t: Date.UTC(2026, 11, 6, 10, 0, 0) };
  const db = new DatabaseSync(':memory:');
  // Only the columns the counts query needs; the real table lives in db.js.
  db.exec(`
    CREATE TABLE recipes (id INTEGER PRIMARY KEY, deleted INTEGER NOT NULL DEFAULT 0, visible INTEGER NOT NULL DEFAULT 1);
    INSERT INTO recipes (id, deleted, visible) VALUES (1, 0, 1), (2, 0, 1), (3, 0, 1), (8, 0, 0), (9, 1, 1);
  `);
  const users = createUserStore(db, { now: () => clock.t });
  const favorites = createFavorites(db, users, { now: () => clock.t });
  const user = (uid, provider = 'google.com') => users.upsertSession({ uid, provider });
  return { clock, db, users, favorites, user };
}

const fails = (fn) => { try { fn(); } catch (e) { return { status: e.status, code: e.extra?.code, extra: e.extra }; } return null; };

test('nobody favourited anything yet: no counts at all', () => {
  const { favorites } = setup();
  assert.deepEqual(favorites.counts(), {});
});

test('each account adds one to the recipes it sent', () => {
  const { favorites, user } = setup();
  favorites.replaceForUser(user('a').id, [1, 2]);
  favorites.replaceForUser(user('b').id, [2]);
  assert.deepEqual(favorites.counts(), { 1: 1, 2: 2 });
});

test('the same set sent again changes nothing (a reinstall must not count twice)', () => {
  const { favorites, user } = setup();
  const u = user('a').id;
  favorites.replaceForUser(u, [1, 2]);
  const again = favorites.replaceForUser(u, [1, 2]);
  assert.deepEqual(again, { added: 0, removed: 0, stored: 2 });
  assert.deepEqual(favorites.counts(), { 1: 1, 2: 1 });
});

test('repeats inside one request count once', () => {
  const { favorites, user } = setup();
  favorites.replaceForUser(user('a').id, [1, 1, 1]);
  assert.deepEqual(favorites.counts(), { 1: 1 });
  assert.deepEqual(favorites.listFor(user('a').id), [1]);
});

test('a recipe taken out of favourites drops the count again', () => {
  const { favorites, user } = setup();
  const a = user('a').id;
  favorites.replaceForUser(a, [1, 2]);
  favorites.replaceForUser(user('b').id, [1]);
  favorites.replaceForUser(a, [2]);
  assert.deepEqual(favorites.counts(), { 1: 1, 2: 1 });
});

test('an empty set removes everything that account had', () => {
  const { favorites, user } = setup();
  const a = user('a').id;
  favorites.replaceForUser(a, [1, 2, 3]);
  favorites.replaceForUser(a, []);
  assert.deepEqual(favorites.counts(), {});
  assert.deepEqual(favorites.listFor(a), []);
});

test('a withdrawn or deleted recipe has no count, even when it is in somebody\'s favourites', () => {
  const { favorites, user } = setup();
  favorites.replaceForUser(user('a').id, [1, 8, 9]);
  assert.deepEqual(favorites.counts(), { 1: 1 });
});

test('a recipe the catalog does not have is stored but never counted', () => {
  const { favorites, user } = setup();
  favorites.replaceForUser(user('a').id, [1, 4242]);
  assert.deepEqual(favorites.counts(), { 1: 1 });
  assert.deepEqual(favorites.listFor(user('a').id), [1, 4242]);
});

test('deleting an account takes its favourites with it', () => {
  const { favorites, users, user } = setup();
  favorites.replaceForUser(user('a').id, [1]);
  favorites.replaceForUser(user('b').id, [1]);
  assert.deepEqual(favorites.counts(), { 1: 2 });
  users.deleteByUid('a');
  assert.deepEqual(favorites.counts(), { 1: 1 });
});

test('one account cannot touch another account\'s set', () => {
  const { favorites, user } = setup();
  const a = user('a').id;
  const b = user('b').id;
  favorites.replaceForUser(a, [1, 2]);
  favorites.replaceForUser(b, [3]);
  assert.deepEqual(favorites.listFor(a), [1, 2]);
  assert.deepEqual(favorites.listFor(b), [3]);
});

test('a bad list is refused and nothing is stored', () => {
  const { favorites, user } = setup();
  const u = user('a').id;
  favorites.replaceForUser(u, [1]);
  for (const bad of [undefined, null, 'x', {}, [0], [-1], [1.5], ['2'], [null]]) {
    const e = fails(() => favorites.replaceForUser(u, bad));
    assert.equal(e.status, 400, `expected 400 for ${JSON.stringify(bad)}`);
    assert.equal(e.code, 'BAD_DATA');
  }
  assert.deepEqual(favorites.listFor(u), [1]);   // untouched
});

test('too many favourites at once is refused and nothing is stored', () => {
  const { favorites, user } = setup();
  const u = user('a').id;
  favorites.replaceForUser(u, [1]);
  const tooMany = Array.from({ length: MAX_FAVORITES + 1 }, (_, i) => i + 1);
  const e = fails(() => favorites.replaceForUser(u, tooMany));
  assert.equal(e.status, 413);
  assert.equal(e.code, 'TOO_MANY');
  assert.equal(e.extra.max, MAX_FAVORITES);
  assert.deepEqual(favorites.listFor(u), [1]);
});

// ---------- the routes ----------

test('PUT stores the caller\'s own set and answers with counts only', async () => {
  const { clock, favorites, users, user } = setup();
  const api = createFavoritesApi(favorites, users);
  favorites.replaceForUser(user('b').id, [1]);
  const r = await api.handle('PUT', '/api/favorites', { uid: 'a', provider: 'google.com' }, async () => ({ recipeIds: [1, 2] }), { now: () => clock.t });
  assert.equal(r.status, 200);
  assert.deepEqual(r.body, { counts: { 1: 2, 2: 1 }, serverTime: clock.t });
  assert.deepEqual(favorites.listFor(users.findByUid('a').id), [1, 2]);
});

test('the answer never says who favourited anything', async () => {
  const { favorites, users, user } = setup();
  const api = createFavoritesApi(favorites, users);
  favorites.replaceForUser(user('a').id, [1]);
  const r = await api.handle('GET', '/api/favorites', { uid: 'a', provider: 'google.com' }, async () => ({}));
  assert.deepEqual(Object.keys(r.body).sort(), ['counts', 'serverTime']);
  const text = JSON.stringify(r.body);
  assert.ok(!text.includes('usr_'), 'no user id in the answer');
  assert.ok(!text.includes('uid'), 'no uid in the answer');
});

test('GET works for an account that has no favourites and opens no session', async () => {
  const { favorites, users, user } = setup();
  const api = createFavoritesApi(favorites, users);
  favorites.replaceForUser(user('a').id, [1, 2]);
  const r = await api.handle('GET', '/api/favorites', { uid: 'nobody', provider: 'anonymous' }, async () => ({}));
  assert.deepEqual(r.body.counts, { 1: 1, 2: 1 });
  assert.equal(users.findByUid('nobody'), null);
});

test('only the two favourite routes are handled', () => {
  const { favorites, users } = setup();
  const api = createFavoritesApi(favorites, users);
  assert.ok(api.handles('GET', '/api/favorites'));
  assert.ok(api.handles('PUT', '/api/favorites'));
  assert.ok(!api.handles('POST', '/api/favorites'));
  assert.ok(!api.handles('GET', '/api/favorites/1'));
  assert.ok(!api.handles('GET', '/api/sync'));
});

test('a guest does not count: a reinstall makes a new guest, and the same person would be counted twice', () => {
  const { favorites, user } = setup();
  const g1 = user('guest-1', 'anonymous');
  favorites.replaceForUser(g1.id, [1]);
  assert.deepEqual(favorites.counts(), {}, 'a guest alone adds nothing');
  const g2 = user('guest-2', 'anonymous');   // the reinstall
  favorites.replaceForUser(g2.id, [1]);
  assert.deepEqual(favorites.counts(), {}, 'and neither does the second one');
  const me = user('me', 'google.com');
  favorites.replaceForUser(me.id, [1]);
  assert.deepEqual(favorites.counts(), { 1: 1 }, 'a signed-in account counts once');
});

test('a guest who signs in is counted from then on, once (the account id stays)', () => {
  const { favorites, user } = setup();
  const g = user('guest-3', 'anonymous');
  favorites.replaceForUser(g.id, [2]);
  assert.deepEqual(favorites.counts(), {});
  const same = user('guest-3', 'google.com');   // linked: same uid, now a real provider
  assert.equal(same.id, g.id);
  assert.deepEqual(favorites.counts(), { 2: 1 });
});
