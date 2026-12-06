'use strict';

const { HttpError } = require('./lib/http-error');
const { detectImage } = require('./lib/image-type');

const MAX_IMAGE_BYTES = 2 * 1024 * 1024;
/** A guard for the disk, not a limit per person: this many unreviewed suggestions at once is far more than anyone will read. */
const MAX_WAITING = 1000;
const MAX_SENDER_NAME = 60;
const STATUSES = ['new', 'accepted', 'rejected'];

class SuggestionError extends HttpError {
  constructor(status, code, message, extra = {}) {
    super(status, message, { code, ...extra });
  }
}

/**
 * Recipes that people suggest from the app. A suggestion is only stored, never shown to anyone but the admin; the admin turns it into a
 * hidden draft recipe (accept) or turns it down. Takes the database, the user store (a deleted account takes its suggestions with it),
 * and the two recipe functions it needs to make a draft, so it can be tested alone.
 */
function createSuggestions(db, users, { saveRecipe, setRecipeImage, now = Date.now } = {}) {
  db.exec(`
    CREATE TABLE IF NOT EXISTS recipe_suggestions (
      id          INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id     TEXT NOT NULL,
      created_at  INTEGER NOT NULL,
      status      TEXT NOT NULL DEFAULT 'new',
      sender_name TEXT,
      data        TEXT NOT NULL,
      image_mime  TEXT,
      image_bytes BLOB,
      decided_at  INTEGER,
      recipe_id   INTEGER
    );
    CREATE INDEX IF NOT EXISTS idx_suggestions_status ON recipe_suggestions(status, created_at);
  `);

  users.onDelete((userId) => db.prepare('DELETE FROM recipe_suggestions WHERE user_id = ?').run(userId));

  const byId = (id) => db.prepare('SELECT * FROM recipe_suggestions WHERE id = ?').get(id);
  const out = (r) => ({
    id: r.id,
    createdAt: r.created_at,
    status: r.status,
    senderName: r.sender_name,
    recipe: JSON.parse(r.data),
    hasImage: r.image_bytes != null,
    recipeId: r.recipe_id,
  });

  function required(id) {
    const row = byId(id);
    if (!row) throw new HttpError(404, 'Не е пронајдено.');
    return row;
  }

  return {
    /**
     * @param recipe  an already checked recipe (see lib/recipe-input.js)
     * @param extra   { senderName, image: Buffer|null, consent }
     */
    add(userId, recipe, { senderName, image, consent } = {}) {
      if (consent !== true) throw new SuggestionError(400, 'NO_CONSENT', 'Мора да се согласиш рецептот да може да се користи во апликацијата.');
      const name = typeof senderName === 'string' ? senderName.trim().slice(0, MAX_SENDER_NAME) : '';
      let mime = null;
      let bytes = null;
      if (image != null) {
        if (!Buffer.isBuffer(image) || image.length === 0) throw new SuggestionError(400, 'BAD_IMAGE', 'Сликата не може да се прочита.');
        if (image.length > MAX_IMAGE_BYTES) throw new SuggestionError(413, 'IMAGE_TOO_LARGE', 'Сликата е преголема (најмногу 2 MB).');
        const kind = detectImage(image);
        if (!kind) throw new SuggestionError(400, 'BAD_IMAGE', 'Сликата мора да биде JPEG, PNG или WebP.');
        mime = kind.mime;
        bytes = image;
      }
      const waiting = db.prepare("SELECT COUNT(*) AS n FROM recipe_suggestions WHERE status = 'new'").get().n;
      if (waiting >= MAX_WAITING) throw new SuggestionError(503, 'TOO_MANY_WAITING', 'Моментално не примаме нови предлози. Обиди се подоцна.');
      const { visible, collections, ...data } = recipe;   // a suggestion is never published by itself, and the owner decides its groups
      const res = db.prepare(
        'INSERT INTO recipe_suggestions (user_id, created_at, status, sender_name, data, image_mime, image_bytes) VALUES (?,?,?,?,?,?,?)'
      ).run(userId, now(), 'new', name || null, JSON.stringify(data), mime, bytes);
      return { id: Number(res.lastInsertRowid) };
    },

    /** [status] is new, accepted, rejected or all; newest first. */
    list(status = 'new') {
      if (status !== 'all' && !STATUSES.includes(status)) throw new HttpError(400, 'Невалиден статус.');
      const rows = status === 'all'
        ? db.prepare('SELECT * FROM recipe_suggestions ORDER BY created_at DESC, id DESC').all()
        : db.prepare('SELECT * FROM recipe_suggestions WHERE status = ? ORDER BY created_at DESC, id DESC').all(status);
      return rows.map(out);
    },

    countNew() {
      return db.prepare("SELECT COUNT(*) AS n FROM recipe_suggestions WHERE status = 'new'").get().n;
    },

    image(id) {
      const row = byId(id);
      return row && row.image_bytes ? { mime: row.image_mime, bytes: Buffer.from(row.image_bytes) } : null;
    },

    /** Makes a hidden draft recipe from the suggestion (with its picture) and marks it accepted. Runs without pauses, so a double click cannot make two. */
    accept(id) {
      const row = required(id);
      if (row.status === 'accepted') throw new SuggestionError(409, 'ALREADY_ACCEPTED', 'Овој предлог е веќе прифатен.', { recipeId: row.recipe_id });
      const recipe = saveRecipe(null, { ...JSON.parse(row.data), visible: false });
      db.prepare("UPDATE recipe_suggestions SET status = 'accepted', decided_at = ?, recipe_id = ? WHERE id = ?").run(now(), recipe.id, id);
      let imageProblem = null;
      if (row.image_bytes) {
        try { setRecipeImage(recipe.id, Buffer.from(row.image_bytes)); } catch (e) { imageProblem = e.message; }
      }
      return { recipeId: recipe.id, imageProblem };
    },

    reject(id) {
      const row = required(id);
      if (row.status !== 'new') throw new SuggestionError(409, 'NOT_NEW', 'Овој предлог е веќе одлучен.');
      db.prepare("UPDATE recipe_suggestions SET status = 'rejected', decided_at = ? WHERE id = ?").run(now(), id);
      return { ok: true };
    },

    /** Removes a suggestion for good, with its picture. An accepted one only loses the suggestion: the draft recipe stays. */
    remove(id) {
      required(id);
      db.prepare('DELETE FROM recipe_suggestions WHERE id = ?').run(id);
      return { ok: true };
    },
  };
}

/** The app's side: POST /api/suggestions with the sign-in token. The recipe is checked by [validateRecipe] first. */
function createSuggestionsApi(suggestions, users, validateRecipe) {
  return {
    handles: (method, path) => method === 'POST' && path === '/api/suggestions',

    /** @returns {Promise<{status:number, body:object}>} or throws an HttpError */
    async handle(method, path, who, readBody) {
      if (!this.handles(method, path)) throw new HttpError(404, 'Не е пронајдено.');
      const userId = users.upsertSession(who).id;
      const body = await readBody();
      if (!body || typeof body !== 'object' || Array.isArray(body)) throw new HttpError(400, 'Невалиден предлог.');
      const recipe = validateRecipe(body);
      let image = null;
      if (body.imageBase64 != null) {
        if (typeof body.imageBase64 !== 'string' || !/^[A-Za-z0-9+/]+={0,2}$/.test(body.imageBase64)) {
          throw new SuggestionError(400, 'BAD_IMAGE', 'Сликата не може да се прочита.');
        }
        if (body.imageBase64.length > Math.ceil(MAX_IMAGE_BYTES / 3) * 4 + 8) throw new SuggestionError(413, 'IMAGE_TOO_LARGE', 'Сликата е преголема (најмногу 2 MB).');
        image = Buffer.from(body.imageBase64, 'base64');
      }
      const added = suggestions.add(userId, recipe, { senderName: body.senderName, image, consent: body.consent });
      return { status: 201, body: added };
    },
  };
}

module.exports = { createSuggestions, createSuggestionsApi, SuggestionError, MAX_IMAGE_BYTES, MAX_WAITING };
