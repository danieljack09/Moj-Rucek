'use strict';

// Imports a recipe collection (the "moj_rucek_macedonian_recipes" JSON) into the server through the admin API.
//
//   node server/tools/import-recipes.js dry-run <recipes.json>
//       Reads the file and shows how every recipe would be stored. Touches nothing, needs no password.
//
//   node server/tools/import-recipes.js import <recipes.json> <password-file> [--images] [--keep-tests]
//       Removes the "ТЕСТ – " test recipes (unless --keep-tests), adds every recipe that has ingredients and steps
//       (a recipe whose name already exists is skipped, so the command can be repeated), and with --images also
//       downloads each recipe's picture and uploads it.
//
// The password is read from a file you create yourself (and delete afterwards), so it never has to be typed in a chat.

const fs = require('node:fs');
const path = require('node:path');
const { detectImage } = require('../lib/image-type');

const BASE = process.env.RUCEK_URL || 'https://rucek.display.mk';
const TEST_PREFIX = 'ТЕСТ – ';
const MAX_IMAGE_BYTES = 2 * 1024 * 1024;

// ---------- mapping the file's wording onto the app's units ----------

const PIECE_WORDS = new Set(['парче', 'парчиња', 'бр']);

/** One ingredient line [name, quantity, unit] -> { name, quantity, unit, notes } in the app's units. */
function mapLine([rawName, rawQty, rawUnit]) {
  const name = capitalize(String(rawName).trim());
  const q = Number(rawQty);
  const u = String(rawUnit).trim();
  let quantity = q;
  let unit;
  let notes = null;
  switch (u) {
    case 'g': unit = 'GRAM'; break;
    case 'kg': unit = 'KILOGRAM'; break;
    case 'ml': unit = 'MILLILITER'; break;
    case 'l': unit = 'LITER'; break;
    case 'лажица': case 'лажици': unit = 'TABLESPOON'; break;
    case 'лажичка': case 'лажички': unit = 'TEASPOON'; break;
    case 'лажичка и пол': unit = 'TEASPOON'; quantity = q * 1.5; break;
    case 'по вкус': unit = 'PIECE'; quantity = 0; notes = 'по вкус'; break;       // no amount: never blocks a recipe
    case 'шолја': unit = 'MILLILITER'; quantity = q * 250; notes = q + ' шолја'; break;
    case 'чаша': unit = 'MILLILITER'; quantity = q * 200; notes = q + ' чаша'; break;
    case 'половина': unit = 'PIECE'; quantity = q * 0.5; notes = 'половина'; break;
    default:
      // "чешне" only for garlic (лук), "главица" only for onion (кромид); anywhere else the word stays as a note on a piece.
      if ((u === 'чешне' || u === 'чешниња') && name.toLowerCase() === 'лук') { unit = 'CLOVE'; break; }
      if ((u === 'главица' || u === 'главици' || u === 'голема главица') && name.toLowerCase() === 'кромид') {
        unit = 'HEAD'; if (u === 'голема главица') notes = 'голема'; break;
      }
      unit = 'PIECE';                                                               // heads, cloves, bunches, leaves, stalks, small/large ...
      if (!PIECE_WORDS.has(u)) notes = u;                                           // keeps the original word on the line
  }
  return { name, quantity, unit, notes };
}

function capitalize(s) {
  return s ? s.charAt(0).toUpperCase() + s.slice(1) : s;
}

// ---------- recipe category: the file's five groups -> the app's eleven ----------

const has = (text, words) => words.some((w) => text.includes(w));

function inferCategory(r) {
  const text = (r.ingredients || []).map((i) => String(i[0]).toLowerCase()).join(' | ');
  const group = r.category;
  if (group === 'риба') return 'RIBA';
  if (group === 'месни' || group === 'традиционални') {
    if (has(text, ['пилешк', 'пилешко', 'кокошк', 'кокошка', 'мисирк'])) return 'PILESKO';
    if (has(text, ['мелено'])) return 'MELENO_MESO';
    if (has(text, ['свинск', 'свиско', 'бекон', 'сланина', 'шунка'])) return 'SVINSKO';
    if (has(text, ['телешк', 'говед', 'јагнеш', 'јагне', 'овчи', 'кози'])) return 'TELESKO';
    if (has(text, ['риба', 'пастрм', 'шаран', 'бракница', 'ослич'])) return 'RIBA';
  }
  if (group === 'пити_тесто') return 'DRUGI_JADENJA';
  if (has(text, ['грав', 'леќа', 'наут', 'боранија'])) return 'GRAV_I_LEKJA';
  if (has(text, ['ориз'])) return 'ORIZ';
  if (has(text, ['спагети', 'макарони', 'тестенин', 'паста', 'лазањ', 'фиде'])) return 'PASTA';
  if (has(text, ['компир'])) return 'KOMPIR';
  if (group === 'зеленчукови') return 'BEZ_MESO';
  return 'DRUGI_JADENJA';
}

// ---------- one recipe -> the admin API's shape ----------

function hostOf(url) {
  try { return new URL(url).host.replace(/^www\./, ''); } catch { return null; }
}

function mapRecipe(r) {
  const tags = [];
  if (r.diet) tags.push(r.diet);
  if (r.difficulty) tags.push(r.difficulty);
  const source = r.source_url ? hostOf(r.source_url) : null;
  const notes = ((source ? 'Извор: ' + source + '. ' : '') + (r.editorial_note || '')).trim().slice(0, 1000);
  return {
    name: r.name.trim(),
    category: inferCategory(r),
    servings: r.servings || 3,
    prepTimeMinutes: r.prep_minutes || 0,
    cookTimeMinutes: r.cook_minutes || 0,
    description: null,
    tags,
    notes: notes || null,
    instructionSteps: r.steps.map((s) => s.trim()).filter(Boolean),
    ingredients: r.ingredients.map(mapLine),
  };
}

function loadRecipes(file) {
  const data = JSON.parse(fs.readFileSync(file, 'utf8'));
  const all = data.recipes || [];
  const usable = all.filter((r) => Array.isArray(r.steps) && r.steps.length > 0 && Array.isArray(r.ingredients) && r.ingredients.length > 0);
  return { all, usable, skipped: all.filter((r) => !usable.includes(r)) };
}

function dryRun(file) {
  const { all, usable, skipped } = loadRecipes(file);
  const mapped = usable.map((r) => ({ source: r, recipe: mapRecipe(r) }));
  const count = (f) => mapped.reduce((m, x) => { const k = f(x); m[k] = (m[k] || 0) + 1; return m; }, {});
  console.log(`Recipes in the file: ${all.length}; usable (ingredients and steps): ${usable.length}; skipped: ${skipped.length}`);
  skipped.forEach((r) => console.log(`  skipped: ${r.id} ${r.name} (${r.source_status})`));
  console.log('Categories:', count((x) => x.recipe.category));
  console.log('Units:', mapped.reduce((m, x) => { x.recipe.ingredients.forEach((l) => { m[l.unit] = (m[l.unit] || 0) + 1; }); return m; }, {}));
  console.log('With a picture link:', usable.filter((r) => r.image_url).length, 'of', usable.length);
  const hosts = {};
  usable.forEach((r) => { if (r.image_url) { const h = hostOf(r.image_url); hosts[h] = (hosts[h] || 0) + 1; } });
  console.log('Picture sources:', hosts);
  console.log('\nExample:', JSON.stringify(mapped[0].recipe, null, 1).slice(0, 1400));
  const out = path.join(process.env.CLAUDE_JOB_DIR || '.', 'tmp', 'import-preview.json');
  try { fs.writeFileSync(out, JSON.stringify(mapped.map((x) => x.recipe), null, 1)); console.log('\nFull preview written to', out); } catch { /* optional */ }
}

// ---------- the real import ----------

async function importAll(file, passwordFile, { images, keepTests }) {
  const password = fs.readFileSync(passwordFile, 'utf8').trim();
  const login = await fetch(BASE + '/admin/api/login', {
    method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ password }),
  });
  if (!login.ok) { console.error('Login failed (' + login.status + '). Check the password file.'); process.exit(1); }
  const cookie = login.headers.get('set-cookie').split(';')[0];
  const call = (method, p, body, extra = {}) => fetch(BASE + '/admin/api' + p, {
    method, headers: { cookie, ...(body && !extra.raw ? { 'content-type': 'application/json' } : {}), ...(extra.headers || {}) },
    body: body ? (extra.raw ? body : JSON.stringify(body)) : undefined,
  });

  let existing = await (await call('GET', '/recipes')).json();

  if (!keepTests) {
    const tests = existing.filter((r) => r.name.startsWith(TEST_PREFIX));
    for (const t of tests) await call('DELETE', '/recipes/' + t.id);
    console.log(`Removed ${tests.length} test recipes.`);
    existing = existing.filter((r) => !r.name.startsWith(TEST_PREFIX));
  }

  const byName = new Map(existing.map((r) => [r.name.toLowerCase(), r]));
  const { usable } = loadRecipes(file);
  let added = 0, already = 0, failed = 0;
  const ids = new Map();   // source id -> server recipe
  for (const src of usable) {
    const recipe = mapRecipe(src);
    const have = byName.get(recipe.name.toLowerCase());
    if (have) { already++; ids.set(src.id, have); continue; }
    const res = await call('POST', '/recipes', recipe);
    if (res.ok) { added++; ids.set(src.id, await res.json()); }
    else { failed++; console.error(`  FAILED ${src.id} ${recipe.name}: ${res.status} ${(await res.text()).slice(0, 160)}`); }
  }
  console.log(`Recipes: ${added} added, ${already} already there, ${failed} failed.`);

  if (!images) return;
  let uploaded = 0, hadPicture = 0, noLink = 0;
  const problems = [];
  for (const src of usable) {
    const rec = ids.get(src.id);
    if (!rec) continue;
    if (rec.imageUrl) { hadPicture++; continue; }
    if (!src.image_url) { noLink++; continue; }
    try {
      const got = await fetch(src.image_url, { signal: AbortSignal.timeout(25000), headers: { 'user-agent': 'Mozilla/5.0 (recipe import)' } });
      if (!got.ok) throw new Error('HTTP ' + got.status);
      const bytes = Buffer.from(await got.arrayBuffer());
      if (bytes.length > MAX_IMAGE_BYTES) throw new Error('over 2 MB (' + Math.round(bytes.length / 1024) + ' KB)');
      if (!detectImage(bytes)) throw new Error('not a JPEG, PNG or WebP picture');
      const up = await call('PUT', '/recipes/' + rec.id + '/image', bytes, { raw: true, headers: { 'content-type': 'application/octet-stream' } });
      if (!up.ok) throw new Error('server said ' + up.status + ' ' + (await up.text()).slice(0, 100));
      uploaded++;
    } catch (e) {
      problems.push(`${src.id} ${src.name}: ${e.message}`);
    }
    await new Promise((r) => setTimeout(r, 150));
  }
  console.log(`Pictures: ${uploaded} uploaded, ${hadPicture} already had one, ${noLink} have no link, ${problems.length} problems.`);
  problems.forEach((p) => console.log('  ' + p));
}

async function main() {
  const [mode, file, passwordFile, ...flags] = process.argv.slice(2);
  if (mode === 'dry-run' && file) return dryRun(file);
  if (mode === 'import' && file && passwordFile) {
    return importAll(file, passwordFile, { images: flags.includes('--images'), keepTests: flags.includes('--keep-tests') });
  }
  console.error('Usage:\n  node server/tools/import-recipes.js dry-run <recipes.json>\n  node server/tools/import-recipes.js import <recipes.json> <password-file> [--images] [--keep-tests]');
  process.exit(2);
}

if (require.main === module) main().catch((e) => { console.error(e.message); process.exit(1); });

module.exports = { mapLine, mapRecipe, inferCategory, loadRecipes };
