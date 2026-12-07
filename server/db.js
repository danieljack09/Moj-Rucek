'use strict';

const path = require('node:path');
const fs = require('node:fs');
const { DatabaseSync } = require('node:sqlite');
const { HttpError } = require('./lib/http-error');
const { lockedView } = require('./limits');
const { detectImage } = require('./lib/image-type');
const { recipeProblems } = require('./lib/review');
const { INGREDIENT_CATEGORIES, UNITS } = require('./constants');
const crypto = require('node:crypto');
const { createCollections } = require('./collections');

const DB_PATH = process.env.DB_PATH || path.join(__dirname, 'data', 'catalog.db');
fs.mkdirSync(path.dirname(DB_PATH), { recursive: true });

const db = new DatabaseSync(DB_PATH);
db.exec('PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON;');

db.exec(`
CREATE TABLE IF NOT EXISTS ingredients (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  name         TEXT NOT NULL,
  name_key     TEXT NOT NULL UNIQUE,   -- lowercased in JS: SQLite NOCASE doesn't fold Cyrillic
  category     TEXT NOT NULL,
  default_unit TEXT NOT NULL,
  deleted      INTEGER NOT NULL DEFAULT 0,
  updated_at   INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS recipes (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  name         TEXT NOT NULL,
  description  TEXT,
  servings     INTEGER NOT NULL DEFAULT 3,
  prep_minutes INTEGER NOT NULL DEFAULT 0,
  cook_minutes INTEGER NOT NULL DEFAULT 0,
  category     TEXT,
  tags         TEXT NOT NULL DEFAULT '[]',
  steps        TEXT NOT NULL DEFAULT '[]',
  notes        TEXT,
  deleted      INTEGER NOT NULL DEFAULT 0,
  updated_at   INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS recipe_ingredients (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  recipe_id  INTEGER NOT NULL REFERENCES recipes(id) ON DELETE CASCADE,
  name       TEXT NOT NULL,
  quantity   REAL NOT NULL,
  unit       TEXT NOT NULL,
  notes      TEXT,
  sort_order INTEGER NOT NULL DEFAULT 0
);

-- One picture per recipe, stored in the database itself so the nightly backup and a restore always carry it.
CREATE TABLE IF NOT EXISTS recipe_images (
  recipe_id  INTEGER PRIMARY KEY REFERENCES recipes(id) ON DELETE CASCADE,
  mime       TEXT NOT NULL,
  sha        TEXT NOT NULL,        -- first 16 hex characters of the SHA-256 of the bytes; part of the picture's address
  size       INTEGER NOT NULL,
  bytes      BLOB NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_ingredients_updated ON ingredients(updated_at);
CREATE INDEX IF NOT EXISTS idx_recipes_updated ON recipes(updated_at);
CREATE INDEX IF NOT EXISTS idx_recipe_ingredients_recipe ON recipe_ingredients(recipe_id);
`);

// Upgrade of a database that already has recipe_images without the framing columns (the point of the picture that stays in view when
// the app crops it to a circle: 0 = left/top edge, 0.5 = middle, 1 = right/bottom edge).
{
  const columns = db.prepare('PRAGMA table_info(recipe_images)').all().map((c) => c.name);
  if (!columns.includes('focus_x')) db.exec('ALTER TABLE recipe_images ADD COLUMN focus_x REAL NOT NULL DEFAULT 0.5');
  if (!columns.includes('focus_y')) db.exec('ALTER TABLE recipe_images ADD COLUMN focus_y REAL NOT NULL DEFAULT 0.5');
}

// "Checked" mark for the admin's review of the recipe collection. Admin-only: it never goes to the app and never touches updated_at.
{
  const columns = db.prepare('PRAGMA table_info(recipes)').all().map((c) => c.name);
  if (!columns.includes('reviewed')) db.exec('ALTER TABLE recipes ADD COLUMN reviewed INTEGER NOT NULL DEFAULT 0');
}

// Kitchen items a recipe needs besides its ingredients ("алуминиумска фолија", "хартија за печење"): a plain list of words shown in the
// app under "Исто така ќе ти треба:". No amounts, never on the shopping list, never part of "what can I cook". Public like the ingredients.
{
  const columns = db.prepare('PRAGMA table_info(recipes)').all().map((c) => c.name);
  if (!columns.includes('equipment')) db.exec("ALTER TABLE recipes ADD COLUMN equipment TEXT NOT NULL DEFAULT '[]'");
}

// Ingredient categories: the app's built-in ones (fixed, they have icons in the app) plus the admin's own. An ingredient in an own category is
// shown in the app under that category's "app group" (one of the built-in ones), so no app update is needed.
db.exec(`
CREATE TABLE IF NOT EXISTS ingredient_categories (
  key        TEXT PRIMARY KEY,
  label      TEXT NOT NULL,
  app_group  TEXT NOT NULL,
  builtin    INTEGER NOT NULL DEFAULT 0,
  sort_order INTEGER NOT NULL DEFAULT 0
);
`);
{
  const ins = db.prepare('INSERT OR IGNORE INTO ingredient_categories (key, label, app_group, builtin, sort_order) VALUES (?,?,?,1,?)');
  Object.entries(INGREDIENT_CATEGORIES).forEach(([key, label], i) => ins.run(key, label, key, i));
}

// Strictly increasing timestamps, so "updated since X" never misses a change
// made in the same millisecond as a previous one.
let lastTs = 0;
function now() {
  lastTs = Math.max(Date.now(), lastTs + 1);
  return lastTs;
}

function transaction(fn) {
  db.exec('BEGIN IMMEDIATE');
  try {
    const result = fn();
    db.exec('COMMIT');
    return result;
  } catch (err) {
    db.exec('ROLLBACK');
    throw err;
  }
}

// Recipe collections (Месо, Посно, ...): a recipe may be in several.
const collections = createCollections(db, { now, transaction, HttpError, detectImage });

// Which recipes phones may see. A recipe that is not visible is withdrawn from the public catalog (phones get a bare "deleted" note and drop it),
// so a collection can be imported and checked before anyone sees it. Added now: the recipes that exist at this moment start hidden.
{
  const columns = db.prepare('PRAGMA table_info(recipes)').all().map((c) => c.name);
  if (!columns.includes('visible')) {
    db.exec('ALTER TABLE recipes ADD COLUMN visible INTEGER NOT NULL DEFAULT 1');
    db.prepare('UPDATE recipes SET visible = 0, updated_at = ? WHERE deleted = 0').run(now());
  }
}

// ---------- ingredients ----------

let appGroupCache = null;
/** The app-facing category of a stored category key: its app group, or "other" for a key that no longer exists. */
function appGroupOf(key) {
  if (!appGroupCache) appGroupCache = new Map(db.prepare('SELECT key, app_group FROM ingredient_categories').all().map((r) => [r.key, r.app_group]));
  return appGroupCache.get(key) ?? 'DRUGO';
}

const ingredientOut = (r) => ({
  id: r.id,
  name: r.name,
  category: appGroupOf(r.category),
  defaultUnit: r.default_unit,
  deleted: !!r.deleted,
  updatedAt: r.updated_at,
});

const byName = (a, b) => a.name.localeCompare(b.name, 'mk');
const keyOf = (name) => name.trim().toLowerCase();
/** Ingredient names are stored with a capital first letter: "домати" → "Домати". */
const capitalize = (name) => {
  const n = name.trim();
  return n.charAt(0).toLocaleUpperCase('mk') + n.slice(1);
};

function listIngredients() {
  return db
    .prepare('SELECT * FROM ingredients WHERE deleted = 0')
    .all()
    .map(ingredientOut)
    .sort(byName);
}

function saveIngredient(id, { name, category, defaultUnit }) {
  name = capitalize(name);
  return transaction(() => {
    const ts = now();
    const key = keyOf(name);
    if (id == null) {
      // Re-adding a previously deleted name revives that row instead of failing UNIQUE.
      const existing = db.prepare('SELECT id, deleted FROM ingredients WHERE name_key = ?').get(key);
      if (existing) {
        if (!existing.deleted) throw new HttpError(409, 'Намирницата веќе постои.');
        db.prepare(
          'UPDATE ingredients SET name=?, name_key=?, category=?, default_unit=?, deleted=0, updated_at=? WHERE id=?'
        ).run(name, key, category, defaultUnit, ts, existing.id);
        return ingredientOut(db.prepare('SELECT * FROM ingredients WHERE id=?').get(existing.id));
      }
      const res = db
        .prepare('INSERT INTO ingredients (name, name_key, category, default_unit, updated_at) VALUES (?,?,?,?,?)')
        .run(name, key, category, defaultUnit, ts);
      return ingredientOut(db.prepare('SELECT * FROM ingredients WHERE id=?').get(res.lastInsertRowid));
    }
    // A soft-deleted row may still hold this key; only a live one counts as a clash.
    const clash = db.prepare('SELECT id, deleted FROM ingredients WHERE name_key = ? AND id != ?').get(key, id);
    if (clash && !clash.deleted) throw new HttpError(409, 'Друга намирница со ова име веќе постои.');
    if (clash) db.prepare('UPDATE ingredients SET name_key = ? WHERE id = ?').run(`${key}#deleted-${clash.id}`, clash.id);
    const res = db
      .prepare('UPDATE ingredients SET name=?, name_key=?, category=?, default_unit=?, updated_at=? WHERE id=? AND deleted=0')
      .run(name, key, category, defaultUnit, ts, id);
    if (res.changes === 0) throw new HttpError(404, 'Не е пронајдено.');
    return ingredientOut(db.prepare('SELECT * FROM ingredients WHERE id=?').get(id));
  });
}

// ---------- ingredient categories (admin) ----------

const isIngredientCategory = (key) => typeof key === 'string' && !!db.prepare('SELECT 1 FROM ingredient_categories WHERE key = ?').get(key);

function categoryOut(r, count) {
  return { key: r.key, label: r.label, appGroup: r.app_group, builtin: !!r.builtin, count };
}

function listIngredientCategories() {
  const counts = new Map(db.prepare('SELECT category, COUNT(*) AS n FROM ingredients WHERE deleted = 0 GROUP BY category').all().map((r) => [r.category, r.n]));
  return db.prepare('SELECT * FROM ingredient_categories ORDER BY builtin DESC, sort_order, key').all().map((r) => categoryOut(r, counts.get(r.key) ?? 0));
}

function categoryLabelOf(raw) {
  const label = capitalize(String(raw ?? ''));
  if (!label) throw new HttpError(400, 'Името на категоријата е задолжително.');
  if (label.length > 40) throw new HttpError(400, 'Името на категоријата е предолго.');
  return label;
}

function requireBuiltinGroup(key) {
  const row = typeof key === 'string' ? db.prepare('SELECT builtin FROM ingredient_categories WHERE key = ?').get(key) : null;
  if (!row || !row.builtin) throw new HttpError(400, 'Групата во апликацијата мора да биде една од вградените категории.');
}

function labelTaken(label, exceptKey) {
  return db.prepare('SELECT key, label FROM ingredient_categories').all().some((c) => c.key !== exceptKey && keyOf(c.label) === keyOf(label));
}

function addIngredientCategory({ label, appGroup }) {
  label = categoryLabelOf(label);
  return transaction(() => {
    requireBuiltinGroup(appGroup);
    if (labelTaken(label, null)) throw new HttpError(409, 'Категорија со тоа име веќе постои.');
    const order = db.prepare('SELECT COALESCE(MAX(sort_order), 0) AS m FROM ingredient_categories').get().m + 1;
    const key = 'C' + order;
    db.prepare('INSERT INTO ingredient_categories (key, label, app_group, builtin, sort_order) VALUES (?,?,?,0,?)').run(key, label, appGroup, order);
    appGroupCache = null;
    return categoryOut(db.prepare('SELECT * FROM ingredient_categories WHERE key = ?').get(key), 0);
  });
}

function updateIngredientCategory(key, { label, appGroup }) {
  label = categoryLabelOf(label);
  return transaction(() => {
    const row = db.prepare('SELECT * FROM ingredient_categories WHERE key = ?').get(key);
    if (!row) throw new HttpError(404, 'Не е пронајдено.');
    if (row.builtin) throw new HttpError(400, 'Вградените категории не можат да се менуваат.');
    requireBuiltinGroup(appGroup);
    if (labelTaken(label, key)) throw new HttpError(409, 'Категорија со тоа име веќе постои.');
    db.prepare('UPDATE ingredient_categories SET label = ?, app_group = ? WHERE key = ?').run(label, appGroup, key);
    // The app shows these ingredients under another group now: let phones fetch them again.
    if (row.app_group !== appGroup) db.prepare('UPDATE ingredients SET updated_at = ? WHERE category = ? AND deleted = 0').run(now(), key);
    appGroupCache = null;
    const count = db.prepare('SELECT COUNT(*) AS n FROM ingredients WHERE category = ? AND deleted = 0').get(key).n;
    return categoryOut(db.prepare('SELECT * FROM ingredient_categories WHERE key = ?').get(key), count);
  });
}

/** Deletes an own category. Its ingredients must go somewhere: [moveTo] is required while any ingredient still uses it. */
function deleteIngredientCategory(key, moveTo) {
  return transaction(() => {
    const row = db.prepare('SELECT * FROM ingredient_categories WHERE key = ?').get(key);
    if (!row) throw new HttpError(404, 'Не е пронајдено.');
    if (row.builtin) throw new HttpError(400, 'Вградените категории не можат да се бришат.');
    const live = db.prepare('SELECT COUNT(*) AS n FROM ingredients WHERE category = ? AND deleted = 0').get(key).n;
    const any = db.prepare('SELECT COUNT(*) AS n FROM ingredients WHERE category = ?').get(key).n;
    if (any > 0) {
      if (live > 0 && !moveTo) throw new HttpError(409, `Во категоријата има ${live} намирници. Избери каде да се преместат.`, { count: live });
      const target = moveTo || 'DRUGO';
      if (target === key || !isIngredientCategory(target)) throw new HttpError(400, 'Невалидна категорија за преместување.');
      db.prepare('UPDATE ingredients SET category = ?, updated_at = ? WHERE category = ?').run(target, now(), key);
    }
    db.prepare('DELETE FROM ingredient_categories WHERE key = ?').run(key);
    appGroupCache = null;
    return { ok: true, moved: live };
  });
}

/** Moves many ingredients to one category in one go; only rows that really change are touched (and re-synced). */
function moveIngredients(ids, category) {
  if (!Array.isArray(ids) || ids.length === 0 || ids.length > 500 || !ids.every((i) => Number.isInteger(i))) throw new HttpError(400, 'Невалиден избор.');
  if (!isIngredientCategory(category)) throw new HttpError(400, 'Невалидна категорија.');
  return transaction(() => {
    const upd = db.prepare('UPDATE ingredients SET category = ?, updated_at = ? WHERE id = ? AND deleted = 0 AND category != ?');
    let moved = 0;
    for (const id of ids) moved += Number(upd.run(category, now(), id, category).changes);
    return { moved };
  });
}

/** Everything about how the recipes use ingredient names: key -> { names, units, recipes: Map(id -> name) }. Live recipes only. */
function recipeLineUsage() {
  const rows = db.prepare(
    'SELECT ri.name AS name, ri.unit AS unit, r.id AS rid, r.name AS rname FROM recipe_ingredients ri JOIN recipes r ON r.id = ri.recipe_id WHERE r.deleted = 0'
  ).all();
  const usage = new Map();
  for (const l of rows) {
    const k = keyOf(l.name);
    if (!usage.has(k)) usage.set(k, { names: new Map(), units: new Map(), recipes: new Map() });
    const u = usage.get(k);
    u.names.set(l.name.trim(), (u.names.get(l.name.trim()) ?? 0) + 1);
    u.units.set(l.unit, (u.units.get(l.unit) ?? 0) + 1);
    u.recipes.set(l.rid, l.rname);
  }
  return usage;
}
const mostCommon = (counts) => [...counts.entries()].sort((a, b) => b[1] - a[1])[0]?.[0];

/** The ingredient list as the admin sees it: the real category, the group shown in the app, how many recipes use it, and "no category". */
function listIngredientsAdmin() {
  const usage = recipeLineUsage();
  return db.prepare('SELECT * FROM ingredients WHERE deleted = 0').all().map((r) => ({
    ...ingredientOut(r),
    category: r.category,
    appCategory: appGroupOf(r.category),
    recipeCount: usage.get(keyOf(r.name))?.recipes.size ?? 0,
    noCategory: r.category === 'DRUGO',
  })).sort(byName);
}

/** The unit an ingredient is most naturally counted in, from how recipes use it: spoons and heads/cloves are not a pantry unit. */
const pantryUnitFor = (unit) => (unit === 'TABLESPOON' || unit === 'TEASPOON' ? 'GRAM' : unit === 'HEAD' || unit === 'CLOVE' ? 'PIECE' : unit);

/** Names the recipes use that are not in the ingredient list (so they have no category), most used first. */
function missingIngredients() {
  const known = new Set(db.prepare('SELECT name_key FROM ingredients WHERE deleted = 0').all().map((r) => r.name_key));
  const out = [];
  for (const [key, u] of recipeLineUsage()) {
    if (known.has(key)) continue;
    const name = mostCommon(u.names);
    out.push({
      name: capitalize(name), key, recipeCount: u.recipes.size,
      suggestedUnit: UNITS[pantryUnitFor(mostCommon(u.units))] ? pantryUnitFor(mostCommon(u.units)) : 'PIECE',
      examples: [...u.recipes.values()].slice(0, 3),
    });
  }
  return out.sort((a, b) => b.recipeCount - a.recipeCount || a.name.localeCompare(b.name, 'mk'));
}

/** Adds many names to the ingredient list at once under one category; names already there are skipped. */
function addMissingIngredients(items, category) {
  if (!Array.isArray(items) || items.length === 0 || items.length > 500) throw new HttpError(400, 'Невалиден избор.');
  if (!isIngredientCategory(category)) throw new HttpError(400, 'Невалидна категорија.');
  let added = 0;
  let skipped = 0;
  for (const it of items) {
    const name = typeof it?.name === 'string' ? it.name.trim() : '';
    if (!name || name.length > 100 || !(it.defaultUnit in UNITS)) { skipped++; continue; }
    try { saveIngredient(null, { name, category, defaultUnit: it.defaultUnit }); added++; }
    catch (e) { if (e instanceof HttpError && e.status === 409) skipped++; else throw e; }
  }
  return { added, skipped };
}

function deleteIngredient(id) {
  const res = db.prepare('UPDATE ingredients SET deleted=1, updated_at=? WHERE id=? AND deleted=0').run(now(), id);
  if (res.changes === 0) throw new HttpError(404, 'Не е пронајдено.');
}

/**
 * Imports the app's built-in ingredient list (seed-ingredients.json) so the admin
 * panel shows everything the app already suggests. Insert-only: a name that already
 * has a row (live or deleted) is left alone, so edits and deletions are never undone.
 */
function seedIngredients() {
  let seed;
  try {
    seed = JSON.parse(fs.readFileSync(path.join(__dirname, 'seed-ingredients.json'), 'utf8'));
  } catch {
    return 0;
  }
  return transaction(() => {
    const exists = db.prepare('SELECT 1 FROM ingredients WHERE name_key = ?');
    const ins = db.prepare('INSERT INTO ingredients (name, name_key, category, default_unit, updated_at) VALUES (?,?,?,?,?)');
    let added = 0;
    for (const s of seed) {
      if (exists.get(keyOf(s.name))) continue;
      ins.run(capitalize(s.name), keyOf(s.name), s.category, s.defaultUnit, now());
      added++;
    }
    return added;
  });
}
const seeded = seedIngredients();
if (seeded) console.log(`Seeded ${seeded} built-in ingredients.`);

/** Capitalizes names stored before capitalization was enforced; bumps updated_at so apps re-sync them. */
function capitalizeExistingIngredients() {
  return transaction(() => {
    const upd = db.prepare('UPDATE ingredients SET name = ?, updated_at = ? WHERE id = ?');
    let changed = 0;
    for (const r of db.prepare('SELECT id, name FROM ingredients').all()) {
      const fixed = capitalize(r.name);
      if (fixed !== r.name) { upd.run(fixed, now(), r.id); changed++; }
    }
    return changed;
  });
}
const capitalized = capitalizeExistingIngredients();
if (capitalized) console.log(`Capitalized ${capitalized} ingredient names.`);

// ---------- recipes ----------

const parseJsonList = (s) => {
  try {
    const v = JSON.parse(s);
    return Array.isArray(v) ? v : [];
  } catch {
    return [];
  }
};

const EXT_BY_MIME = { 'image/jpeg': 'jpg', 'image/png': 'png', 'image/webp': 'webp' };
const MAX_IMAGE_BYTES = 2 * 1024 * 1024;

/** The address of a recipe's picture ("/img/12-0123456789abcdef.jpg"), or null. The address changes whenever the picture does. */
function imageUrlOf(recipeId) {
  const row = db.prepare('SELECT sha, mime FROM recipe_images WHERE recipe_id = ?').get(recipeId);
  return row ? `/img/${recipeId}-${row.sha}.${EXT_BY_MIME[row.mime]}` : null;
}

/** A position inside the picture, 0 to 1 (rounded to 3 decimals); anything else is refused. Missing means the middle. */
function parseFocusValue(v) {
  if (v === undefined || v === null || v === '') return 0.5;
  if (typeof v !== 'number' && typeof v !== 'string') throw new HttpError(400, 'Невалидна положба на сликата.');   // no arrays, objects, booleans
  const n = Number(v);
  if (!Number.isFinite(n) || n < 0 || n > 1) throw new HttpError(400, 'Невалидна положба на сликата.');
  return Math.round(n * 1000) / 1000;
}

/** The framing point of a recipe's picture, or null when it has no picture. */
function imageFocusOf(recipeId) {
  const row = db.prepare('SELECT focus_x AS x, focus_y AS y FROM recipe_images WHERE recipe_id = ?').get(recipeId);
  return row ? { x: row.x, y: row.y } : null;
}

/** Stores (or replaces) the picture of a recipe. Only real JPEG, PNG or WebP files up to 2 MB are accepted. [focus] = { x, y } (default: the middle). */
function setRecipeImage(recipeId, buffer, focus = {}) {
  if (!Buffer.isBuffer(buffer) || buffer.length === 0) throw new HttpError(400, 'Нема слика.');
  if (buffer.length > MAX_IMAGE_BYTES) throw new HttpError(413, 'Сликата е преголема (најмногу 2 MB).');
  const kind = detectImage(buffer);
  if (!kind) throw new HttpError(400, 'Сликата мора да биде JPEG, PNG или WebP.');
  const sha = crypto.createHash('sha256').update(buffer).digest('hex').slice(0, 16);
  const fx = parseFocusValue(focus.x);
  const fy = parseFocusValue(focus.y);
  return transaction(() => {
    const exists = db.prepare('SELECT id FROM recipes WHERE id = ? AND deleted = 0').get(recipeId);
    if (!exists) throw new HttpError(404, 'Не е пронајдено.');
    const ts = now();
    db.prepare(
      `INSERT INTO recipe_images (recipe_id, mime, sha, size, bytes, updated_at, focus_x, focus_y) VALUES (?,?,?,?,?,?,?,?)
       ON CONFLICT(recipe_id) DO UPDATE SET mime=excluded.mime, sha=excluded.sha, size=excluded.size, bytes=excluded.bytes,
         updated_at=excluded.updated_at, focus_x=excluded.focus_x, focus_y=excluded.focus_y`
    ).run(recipeId, kind.mime, sha, buffer.length, buffer, ts, fx, fy);
    db.prepare('UPDATE recipes SET updated_at = ? WHERE id = ?').run(ts, recipeId);   // the app picks the change up at its next sync
    return { imageUrl: imageUrlOf(recipeId), imageFocusX: fx, imageFocusY: fy };
  });
}

/** Moves the framing point of an existing picture without sending it again (the address stays, the recipe counts as changed). */
function setRecipeImageFocus(recipeId, focus) {
  const fx = parseFocusValue(focus.x);
  const fy = parseFocusValue(focus.y);
  return transaction(() => {
    const exists = db.prepare('SELECT id FROM recipes WHERE id = ? AND deleted = 0').get(recipeId);
    if (!exists) throw new HttpError(404, 'Не е пронајдено.');
    const res = db.prepare('UPDATE recipe_images SET focus_x = ?, focus_y = ?, updated_at = ? WHERE recipe_id = ?').run(fx, fy, now(), recipeId);
    if (res.changes === 0) throw new HttpError(404, 'Рецептот нема слика.');
    db.prepare('UPDATE recipes SET updated_at = ? WHERE id = ?').run(now(), recipeId);
    return { imageUrl: imageUrlOf(recipeId), imageFocusX: fx, imageFocusY: fy };
  });
}

/** Removes the picture of a recipe (nothing happens when it has none). */
function removeRecipeImage(recipeId) {
  return transaction(() => {
    const exists = db.prepare('SELECT id FROM recipes WHERE id = ? AND deleted = 0').get(recipeId);
    if (!exists) throw new HttpError(404, 'Не е пронајдено.');
    const res = db.prepare('DELETE FROM recipe_images WHERE recipe_id = ?').run(recipeId);
    if (res.changes > 0) db.prepare('UPDATE recipes SET updated_at = ? WHERE id = ?').run(now(), recipeId);
    return { imageUrl: null, imageFocusX: null, imageFocusY: null };
  });
}

/** The picture served at an address, only while that address is still the current one for that recipe. */
function getRecipeImage(recipeId, sha) {
  const row = db.prepare(
    `SELECT i.mime, i.sha, i.bytes FROM recipe_images i JOIN recipes r ON r.id = i.recipe_id WHERE i.recipe_id = ? AND r.deleted = 0 AND r.visible = 1`
  ).get(recipeId);
  if (!row || row.sha !== sha) return null;
  return { mime: row.mime, sha: row.sha, bytes: Buffer.from(row.bytes) };
}

function recipeOut(r) {
  const lines = db
    .prepare('SELECT * FROM recipe_ingredients WHERE recipe_id = ? ORDER BY sort_order, id')
    .all(r.id)
    .map((l) => ({ name: l.name, quantity: l.quantity, unit: l.unit, notes: l.notes, sortOrder: l.sort_order }));
  return {
    id: r.id,
    name: r.name,
    description: r.description,
    servings: r.servings,
    prepTimeMinutes: r.prep_minutes,
    cookTimeMinutes: r.cook_minutes,
    category: r.category,
    collections: collections.keysOf(r.id),
    tags: parseJsonList(r.tags),
    instructionSteps: parseJsonList(r.steps),
    notes: r.notes,
    ingredients: lines,
    equipment: parseJsonList(r.equipment),
    imageUrl: r.deleted ? null : imageUrlOf(r.id),
    imageFocusX: r.deleted ? null : (imageFocusOf(r.id)?.x ?? null),
    imageFocusY: r.deleted ? null : (imageFocusOf(r.id)?.y ?? null),
    deleted: !!r.deleted,
    updatedAt: r.updated_at,
  };
}

/** The recipes phones may see (visible and not deleted); the admin uses listRecipesAdmin. */
function listRecipes() {
  return db
    .prepare('SELECT * FROM recipes WHERE deleted = 0 AND visible = 1')
    .all()
    .map(recipeOut)
    .sort(byName);
}

/** The recipe list as the admin sees it: each recipe with its "checked" mark and the problems found in it. */
function listRecipesAdmin() {
  const keys = new Set(db.prepare('SELECT name_key FROM ingredients WHERE deleted = 0').all().map((r) => r.name_key));
  return db.prepare('SELECT * FROM recipes WHERE deleted = 0').all().map((r) => {
    const out = recipeOut(r);
    return { ...out, reviewed: !!r.reviewed, visible: !!r.visible, problems: recipeProblems(out, keys) };
  }).sort(byName);
}

/** Marks a recipe checked (or not). Deliberately leaves updated_at alone: it is the admin's own note, phones need not fetch anything. */
function setRecipeReviewed(id, reviewed) {
  const res = db.prepare('UPDATE recipes SET reviewed = ? WHERE id = ? AND deleted = 0').run(reviewed ? 1 : 0, id);
  if (res.changes === 0) throw new HttpError(404, 'Не е пронајдено.');
  return { id, reviewed: !!reviewed };
}

/** Publishes or withdraws one recipe. Phones must hear about it, so the change stamp moves (only when the state really changes). */
function setRecipeVisible(id, visible) {
  const want = visible ? 1 : 0;
  const row = db.prepare('SELECT visible FROM recipes WHERE id = ? AND deleted = 0').get(id);
  if (!row) throw new HttpError(404, 'Не е пронајдено.');
  if (row.visible !== want) db.prepare('UPDATE recipes SET visible = ?, updated_at = ? WHERE id = ?').run(want, now(), id);
  return { id, visible: !!visible };
}

/** Publishes or withdraws many recipes at once; returns how many really changed. */
function setRecipesVisible(ids, visible) {
  if (!Array.isArray(ids) || ids.length === 0 || ids.length > 500 || !ids.every((i) => Number.isInteger(i))) throw new HttpError(400, 'Невалиден избор.');
  if (typeof visible !== 'boolean') throw new HttpError(400, 'Невалидна вредност.');
  const want = visible ? 1 : 0;
  return transaction(() => {
    const upd = db.prepare('UPDATE recipes SET visible = ?, updated_at = ? WHERE id = ? AND deleted = 0 AND visible != ?');
    let changed = 0;
    for (const id of ids) changed += Number(upd.run(want, now(), id, want).changes);
    return { changed };
  });
}

function getRecipe(id) {
  const r = db.prepare('SELECT * FROM recipes WHERE id = ? AND deleted = 0').get(id);
  if (!r) throw new HttpError(404, 'Не е пронајдено.');
  return recipeOut(r);
}

/** Full details of the recipes that exist, are not deleted and are visible, in the order of [ids]. A hidden recipe is as good as unknown. */
function getRecipesByIds(ids) {
  const out = [];
  for (const id of ids) {
    const r = db.prepare('SELECT * FROM recipes WHERE id = ? AND deleted = 0 AND visible = 1').get(id);
    if (r) out.push(recipeOut(r));
  }
  return out;
}

function allRecipesFull() {
  return listRecipes();
}

function writeRecipeLines(recipeId, ingredients) {
  db.prepare('DELETE FROM recipe_ingredients WHERE recipe_id = ?').run(recipeId);
  const ins = db.prepare(
    'INSERT INTO recipe_ingredients (recipe_id, name, quantity, unit, notes, sort_order) VALUES (?,?,?,?,?,?)'
  );
  ingredients.forEach((l, i) => ins.run(recipeId, l.name, l.quantity, l.unit, l.notes, i));
}

function saveRecipe(id, d) {
  return transaction(() => {
    const ts = now();
    const cols = [d.name, d.description, d.servings, d.prepTimeMinutes, d.cookTimeMinutes, d.category,
      JSON.stringify(d.tags), JSON.stringify(d.instructionSteps), d.notes, JSON.stringify(d.equipment ?? []), ts];   // a suggestion saved before equipment existed has none
    let recipeId = id;
    if (id == null) {
      const res = db
        .prepare(
          `INSERT INTO recipes (name, description, servings, prep_minutes, cook_minutes, category, tags, steps, notes, equipment, updated_at, visible)
           VALUES (?,?,?,?,?,?,?,?,?,?,?,?)`
        )
        .run(...cols, d.visible ? 1 : 0);   // a new recipe is a draft until it is published
      recipeId = Number(res.lastInsertRowid);
    } else {
      const res = d.visible === undefined
        ? db.prepare(
          `UPDATE recipes SET name=?, description=?, servings=?, prep_minutes=?, cook_minutes=?, category=?,
             tags=?, steps=?, notes=?, equipment=?, updated_at=? WHERE id=? AND deleted=0`
        ).run(...cols, id)
        : db.prepare(
          `UPDATE recipes SET name=?, description=?, servings=?, prep_minutes=?, cook_minutes=?, category=?,
             tags=?, steps=?, notes=?, equipment=?, updated_at=?, visible=? WHERE id=? AND deleted=0`
        ).run(...cols, d.visible ? 1 : 0, id);
      if (res.changes === 0) throw new HttpError(404, 'Не е пронајдено.');
    }
    writeRecipeLines(recipeId, d.ingredients);
    if (d.collections !== undefined) collections.setForRecipe(recipeId, d.collections);   // undefined = leave as they are
    return recipeOut(db.prepare('SELECT * FROM recipes WHERE id=?').get(recipeId));
  });
}

function deleteRecipe(id) {
  const res = db.prepare('UPDATE recipes SET deleted=1, updated_at=? WHERE id=? AND deleted=0').run(now(), id);
  if (res.changes === 0) throw new HttpError(404, 'Не е пронајдено.');
  db.prepare('DELETE FROM recipe_images WHERE recipe_id = ?').run(id);   // a deleted recipe keeps no picture
}

// ---------- public catalog for the app ----------

/** Everything changed at or after `since` (epoch ms), including deletions. since=0 → full catalog. */
function catalogSince(since, { locked = false } = {}) {
  const serverTime = now();
  const ingredients = db
    .prepare('SELECT * FROM ingredients WHERE updated_at >= ? AND updated_at < ? ORDER BY id')
    .all(since, serverTime)
    .map(ingredientOut);
  const recipes = db
    .prepare('SELECT * FROM recipes WHERE updated_at >= ? AND updated_at < ? ORDER BY id')
    .all(since, serverTime)
    .map((row) => {
      // Deleted or not published: phones only learn that it is gone (so one that has it drops it). Nothing about its content is revealed.
      if (row.deleted || !row.visible) return { id: row.id, deleted: true, updatedAt: row.updated_at, locked: false };
      const r = recipeOut(row);
      return locked ? lockedView(r) : { ...r, locked: false };
    });
  // Clients store `serverTime` and send it back as `since`; anything stamped
  // before it is already included, anything later is picked up next time.
  return { serverTime, ingredients, recipes, collections: collections.list() };
}


module.exports = {
  db,
  collections,
  HttpError,
  listIngredients, saveIngredient, deleteIngredient,
  isIngredientCategory, listIngredientCategories, addIngredientCategory, updateIngredientCategory, deleteIngredientCategory,
  moveIngredients, listIngredientsAdmin, missingIngredients, addMissingIngredients,
  listRecipes, listRecipesAdmin, setRecipeReviewed, setRecipeVisible, setRecipesVisible, getRecipe, saveRecipe, deleteRecipe,
  catalogSince,
  getRecipesByIds, allRecipesFull,
  setRecipeImage, setRecipeImageFocus, removeRecipeImage, getRecipeImage, MAX_IMAGE_BYTES,
};
