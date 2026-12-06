'use strict';

const { HttpError } = require('./lib/http-error');

/** One account can favourite at most this many catalog recipes; a bigger list is refused, nothing is stored. */
const MAX_FAVORITES = 2000;

class FavoritesError extends HttpError {
  constructor(status, code, message, extra = {}) {
    super(status, message, { code, ...extra });
  }
}

/**
 * How many people favourited each catalog recipe.
 *
 * The phone sends the WHOLE set of catalog recipes it has in favourites, and the server stores it as
 * (user, recipe) pairs. Pairs, not a plain +1/-1 counter: only pairs make the number survive a repeated
 * upload, a reinstall or a restored backup without counting the same person twice.
 *
 * What leaves this module is only ever a number per recipe. No endpoint tells anyone WHO favourited a
 * recipe, and no answer names an account; the pairs exist so the count can be correct, nothing else.
 *
 * Only recipes from the catalog are counted. A recipe a user wrote themselves never reaches the server,
 * so it has no count at all (the app hides the number for those).
 *
 * Takes the database, the user store (a deleted account takes its favourites with it) and a clock, so it
 * can be tested alone.
 */
function createFavorites(db, users, { now = Date.now } = {}) {
  db.exec(`
    CREATE TABLE IF NOT EXISTS recipe_favorites (
      user_id    TEXT NOT NULL,
      recipe_id  INTEGER NOT NULL,
      created_at INTEGER NOT NULL,
      PRIMARY KEY (user_id, recipe_id)
    );
    CREATE INDEX IF NOT EXISTS idx_recipe_favorites_recipe ON recipe_favorites(recipe_id);
  `);

  const selectMine = db.prepare('SELECT recipe_id FROM recipe_favorites WHERE user_id = ?');
  const insert = db.prepare('INSERT OR IGNORE INTO recipe_favorites (user_id, recipe_id, created_at) VALUES (?, ?, ?)');
  const removeOne = db.prepare('DELETE FROM recipe_favorites WHERE user_id = ? AND recipe_id = ?');
  const removeMine = db.prepare('DELETE FROM recipe_favorites WHERE user_id = ?');
  // Only signed-in accounts count. A guest is an anonymous account that is lost when the app is deleted: the reinstall is a NEW guest,
  // so the same person would be counted twice. (A guest who signs in keeps the same id and is counted from then on, once.)
  // Only recipes phones may actually see are counted: a withdrawn or deleted one must not keep a number.
  const selectCounts = db.prepare(`
    SELECT f.recipe_id AS id, COUNT(*) AS n
    FROM recipe_favorites f
    JOIN recipes r ON r.id = f.recipe_id
    JOIN users u ON u.id = f.user_id
    WHERE r.deleted = 0 AND r.visible = 1 AND u.kind = 'REGISTERED'
    GROUP BY f.recipe_id
  `);

  // A deleted account takes its favourites with it; the counts drop by one straight away.
  users.onDelete((userId) => removeMine.run(userId));

  function transaction(fn) {
    db.exec('BEGIN IMMEDIATE');
    try {
      const r = fn();
      db.exec('COMMIT');
      return r;
    } catch (e) {
      db.exec('ROLLBACK');
      throw e;
    }
  }

  /** The request's list of ids, checked: positive whole numbers, no repeats, not too many. */
  function checkIds(value) {
    if (!Array.isArray(value)) throw new FavoritesError(400, 'BAD_DATA', 'Невалидни податоци.');
    if (value.length > MAX_FAVORITES) {
      throw new FavoritesError(413, 'TOO_MANY', 'Премногу омилени рецепти.', { max: MAX_FAVORITES });
    }
    const ids = new Set();
    for (const raw of value) {
      if (!Number.isInteger(raw) || raw <= 0) throw new FavoritesError(400, 'BAD_DATA', 'Невалидни податоци.');
      ids.add(raw);
    }
    return ids;
  }

  return {
    MAX_FAVORITES,

    /** How many people favourited each live, published recipe: { [recipeId]: count }. Recipes nobody favourited are left out. */
    counts() {
      const out = {};
      for (const row of selectCounts.all()) out[String(row.id)] = row.n;
      return out;
    },

    /** The catalog recipes [userId] has in favourites right now (ids, ascending). Used by the tests and by nothing else. */
    listFor(userId) {
      return selectMine.all(userId).map((r) => r.recipe_id).sort((a, b) => a - b);
    },

    /**
     * Makes the stored set for [userId] exactly [recipeIds]. Repeating the same call changes nothing,
     * which is what keeps the counts honest across reinstalls and restored backups.
     * @returns how many pairs were added and removed.
     */
    replaceForUser(userId, recipeIds) {
      const wanted = checkIds(recipeIds);
      return transaction(() => {
        const t = now();
        const had = new Set(selectMine.all(userId).map((r) => r.recipe_id));
        let added = 0;
        let removed = 0;
        for (const id of wanted) {
          if (!had.has(id)) { insert.run(userId, id, t); added += 1; }
        }
        for (const id of had) {
          if (!wanted.has(id)) { removeOne.run(userId, id); removed += 1; }
        }
        return { added, removed, stored: wanted.size };
      });
    },
  };
}

/**
 * The two favourite routes as a plain function of the already verified identity `who` ({ uid, provider }),
 * so the part that decides WHOSE set is touched can be tested without Firebase.
 *
 * Neither answer carries anything but numbers: `{ counts: { "<recipe id>": <how many people> }, serverTime }`.
 */
function createFavoritesApi(favorites, users) {
  const ROUTES = new Set(['GET /api/favorites', 'PUT /api/favorites']);
  return {
    handles: (method, path) => ROUTES.has(method + ' ' + path),

    /** @returns {Promise<{status:number, body:object}>} or throws an HttpError */
    async handle(method, path, who, readBody, { now = Date.now } = {}) {
      if (method === 'GET' && path === '/api/favorites') {
        return { status: 200, body: { counts: favorites.counts(), serverTime: now() } };
      }
      if (method === 'PUT' && path === '/api/favorites') {
        const userId = users.upsertSession(who).id;
        const body = await readBody();
        favorites.replaceForUser(userId, body && body.recipeIds);
        return { status: 200, body: { counts: favorites.counts(), serverTime: now() } };
      }
      throw new HttpError(404, 'Не е пронајдено.');
    },
  };
}

module.exports = { createFavorites, createFavoritesApi, FavoritesError, MAX_FAVORITES };
