'use strict';

const crypto = require('node:crypto');

const EXT_BY_MIME = { 'image/jpeg': 'jpg', 'image/png': 'png', 'image/webp': 'webp' };
const MAX_IMAGE_BYTES = 2 * 1024 * 1024;
const MAX_COLLECTIONS_PER_RECIPE = 10;

/** The key of the "Сите рецепти" tile: it has a name, subtitle and picture like a group, but no recipe is ever put in it. */
const ALL_KEY = 'all';

/** The groups the Recipes screen offers. Kept by key; the admin may rename them and give each a picture, but not add or remove them. */
const DEFAULTS = [
  { key: 'meso', name: 'Месо', subtitle: 'Пилешко, свинско, телешко, мелено месо.' },
  { key: 'posno', name: 'Посно', subtitle: 'Грав, леќа, зеленчукови манџи, посни сарми.' },
  { key: 'riba', name: 'Риба', subtitle: 'Риба и морски плодови.' },
  { key: 'testenini', name: 'Тестенини', subtitle: 'Макарони, шпагети, лазањи, рижото.' },
  { key: 'tradicionalni', name: 'Традиционални јадења', subtitle: 'Македонски и балкански специјалитети.' },
  { key: ALL_KEY, name: 'Сите рецепти', subtitle: 'Целата колекција на рецепти.' },
];

/**
 * Recipe collections ("Месо", "Посно", ...): a recipe can be in several. Takes the database and what it needs from the store
 * (the change clock, a transaction helper, the error type and the picture checker), so it can be tested on its own.
 */
function createCollections(db, { now, transaction, HttpError, detectImage }) {
  db.exec(`
    CREATE TABLE IF NOT EXISTS collections (
      key         TEXT PRIMARY KEY,
      name        TEXT NOT NULL,
      subtitle    TEXT,
      sort_order  INTEGER NOT NULL,
      image_mime  TEXT,
      image_sha   TEXT,
      image_bytes BLOB,
      updated_at  INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS recipe_collections (
      recipe_id INTEGER NOT NULL REFERENCES recipes(id) ON DELETE CASCADE,
      key       TEXT NOT NULL REFERENCES collections(key) ON DELETE CASCADE,
      PRIMARY KEY (recipe_id, key)
    );
    CREATE INDEX IF NOT EXISTS idx_recipe_collections_key ON recipe_collections(key);
  `);
  const insertDefault = db.prepare('INSERT OR IGNORE INTO collections (key, name, subtitle, sort_order, updated_at) VALUES (?,?,?,?,?)');
  DEFAULTS.forEach((c, i) => insertDefault.run(c.key, c.name, c.subtitle, i, now()));

  const imageUrl = (r) => (r.image_sha ? `/cimg/${r.key}-${r.image_sha}.${EXT_BY_MIME[r.image_mime]}` : null);
  const out = (r) => ({ key: r.key, name: r.name, subtitle: r.subtitle, sortOrder: r.sort_order, imageUrl: imageUrl(r) });
  const row = (key) => db.prepare('SELECT * FROM collections WHERE key = ?').get(key);
  const required = (key) => {
    const r = typeof key === 'string' ? row(key) : null;
    if (!r) throw new HttpError(404, 'Не е пронајдено.');
    return r;
  };

  return {
    MAX_IMAGE_BYTES,

    /** What phones get with the catalog. */
    list() {
      return db.prepare('SELECT * FROM collections ORDER BY sort_order').all().map(out);
    },

    /** Only the real groups, the ones a recipe can be put in (not the "Сите рецепти" tile). */
    listGroups() {
      return this.list().filter((c) => c.key !== ALL_KEY);
    },

    /** The admin's view: also how many recipes are in each (all that are not deleted, published or not). */
    listAdmin() {
      const counts = new Map(db.prepare(
        `SELECT rc.key AS key, COUNT(*) AS n FROM recipe_collections rc JOIN recipes r ON r.id = rc.recipe_id WHERE r.deleted = 0 GROUP BY rc.key`
      ).all().map((x) => [x.key, Number(x.n)]));
      return this.list().map((c) => ({ ...c, recipeCount: counts.get(c.key) ?? 0 }));
    },

    update(key, { name, subtitle }) {
      required(key);
      const n = typeof name === 'string' ? name.trim().slice(0, 40) : '';
      if (!n) throw new HttpError(400, 'Името е задолжително.');
      const s = typeof subtitle === 'string' ? subtitle.trim().slice(0, 120) : '';
      db.prepare('UPDATE collections SET name = ?, subtitle = ?, updated_at = ? WHERE key = ?').run(n, s || null, now(), key);
      return out(row(key));
    },

    setImage(key, buffer) {
      required(key);
      if (!Buffer.isBuffer(buffer) || buffer.length === 0) throw new HttpError(400, 'Нема слика.');
      if (buffer.length > MAX_IMAGE_BYTES) throw new HttpError(413, 'Сликата е преголема (најмногу 2 MB).');
      const kind = detectImage(buffer);
      if (!kind) throw new HttpError(400, 'Сликата мора да биде JPEG, PNG или WebP.');
      const sha = crypto.createHash('sha256').update(buffer).digest('hex').slice(0, 16);
      db.prepare('UPDATE collections SET image_mime = ?, image_sha = ?, image_bytes = ?, updated_at = ? WHERE key = ?').run(kind.mime, sha, buffer, now(), key);
      return out(row(key));
    },

    removeImage(key) {
      required(key);
      db.prepare('UPDATE collections SET image_mime = NULL, image_sha = NULL, image_bytes = NULL, updated_at = ? WHERE key = ?').run(now(), key);
      return out(row(key));
    },

    /** The picture at an address, only while that address is the current one. */
    getImage(key, sha) {
      const r = typeof key === 'string' ? row(key) : null;
      if (!r || !r.image_bytes || r.image_sha !== sha) return null;
      return { mime: r.image_mime, sha: r.image_sha, bytes: Buffer.from(r.image_bytes) };
    },

    /** The keys of the collections a recipe is in, in the order the screen shows them. */
    keysOf(recipeId) {
      return db.prepare(
        'SELECT rc.key AS key FROM recipe_collections rc JOIN collections c ON c.key = rc.key WHERE rc.recipe_id = ? ORDER BY c.sort_order'
      ).all(recipeId).map((x) => x.key);
    },

    /** Makes the recipe belong to exactly these collections. Unknown keys are refused before anything changes. */
    setForRecipe(recipeId, keys) {
      if (!Array.isArray(keys) || keys.length > MAX_COLLECTIONS_PER_RECIPE) throw new HttpError(400, 'Невалиден избор на групи.');
      const unique = [...new Set(keys)];
      for (const k of unique) if (typeof k !== 'string' || k === ALL_KEY || !row(k)) throw new HttpError(400, 'Непозната група.');
      db.prepare('DELETE FROM recipe_collections WHERE recipe_id = ?').run(recipeId);
      const ins = db.prepare('INSERT INTO recipe_collections (recipe_id, key) VALUES (?, ?)');
      for (const k of unique) ins.run(recipeId, k);
    },

    /** Adds many recipes to one collection (or takes them out); returns how many really changed. Those recipes count as changed for phones. */
    bulk(ids, key, add) {
      required(key);
      if (key === ALL_KEY) throw new HttpError(400, 'Во „Сите рецепти“ не се додаваат рецепти.');
      if (!Array.isArray(ids) || ids.length === 0 || ids.length > 500 || !ids.every((i) => Number.isInteger(i))) throw new HttpError(400, 'Невалиден избор.');
      if (typeof add !== 'boolean') throw new HttpError(400, 'Невалидна вредност.');
      return transaction(() => {
        const exists = db.prepare('SELECT 1 FROM recipe_collections WHERE recipe_id = ? AND key = ?');
        const alive = db.prepare('SELECT 1 FROM recipes WHERE id = ? AND deleted = 0');
        const touch = db.prepare('UPDATE recipes SET updated_at = ? WHERE id = ?');
        let changed = 0;
        for (const id of ids) {
          if (!alive.get(id)) continue;
          const has = !!exists.get(id, key);
          if (add && !has) db.prepare('INSERT INTO recipe_collections (recipe_id, key) VALUES (?, ?)').run(id, key);
          else if (!add && has) db.prepare('DELETE FROM recipe_collections WHERE recipe_id = ? AND key = ?').run(id, key);
          else continue;
          touch.run(now(), id);
          changed++;
        }
        return { changed };
      });
    },
  };
}

module.exports = { createCollections, DEFAULTS, ALL_KEY, MAX_COLLECTIONS_PER_RECIPE };
