'use strict';

// Checking and tidying a recipe that someone typed in: used by the admin panel's recipe form and by recipe suggestions from the app,
// so a suggestion can never pass something the admin form would refuse.

const { HttpError } = require('./http-error');
const { RECIPE_CATEGORIES, UNITS } = require('../constants');

const bad = (msg) => new HttpError(400, msg);
const str = (v, max) => (typeof v === 'string' ? v.trim().slice(0, max) : '');
const optStr = (v, max) => str(v, max) || null;
const int = (v, min, max, label) => {
  const n = Number(v);
  if (!Number.isInteger(n) || n < min || n > max) throw bad(`${label}: невалидна вредност.`);
  return n;
};

function validateRecipe(b) {
  if (!b || typeof b !== 'object' || Array.isArray(b)) throw bad('Невалиден рецепт.');
  const name = str(b.name, 150);
  if (!name) throw bad('Името е задолжително.');
  if (b.category != null && b.category !== '' && !(b.category in RECIPE_CATEGORIES)) throw bad('Невалидна категорија.');
  if (b.visible !== undefined && typeof b.visible !== 'boolean') throw bad('Невалидна вредност за видливост.');
  const lines = Array.isArray(b.ingredients) ? b.ingredients : [];
  if (lines.length === 0) throw bad('Додади барем една состојка.');
  if (lines.length > 100) throw bad('Премногу состојки.');
  const ingredients = lines.map((l, i) => {
    const lname = str(l?.name, 100);
    const qty = Number(l?.quantity);
    if (!lname) throw bad(`Состојка ${i + 1}: недостасува име.`);
    if (!Number.isFinite(qty) || qty < 0 || qty > 1_000_000) throw bad(`Состојка ${i + 1}: невалидна количина.`);
    if (!(l.unit in UNITS)) throw bad(`Состојка ${i + 1}: невалидна единица.`);
    return { name: lname, quantity: qty, unit: l.unit, notes: optStr(l.notes, 200) };
  });
  if (b.collections !== undefined && (!Array.isArray(b.collections) || b.collections.length > 10 || !b.collections.every((k) => typeof k === 'string' && k.length <= 40))) {
    throw bad('Невалиден избор на групи.');
  }
  const list = (v, max, maxLen) =>
    (Array.isArray(v) ? v : []).map((s) => str(s, maxLen)).filter(Boolean).slice(0, max);
  return {
    name,
    description: optStr(b.description, 1000),
    servings: int(b.servings ?? 3, 1, 100, 'Порции'),
    prepTimeMinutes: int(b.prepTimeMinutes ?? 0, 0, 10000, 'Време за подготовка'),
    cookTimeMinutes: int(b.cookTimeMinutes ?? 0, 0, 10000, 'Време за готвење'),
    category: b.category || null,
    tags: list(b.tags, 20, 40),
    instructionSteps: list(b.instructionSteps, 60, 1000),
    notes: optStr(b.notes, 1000),
    equipment: list(b.equipment, 20, 60),   // "Исто така ќе ти треба:" kitchen items, no amounts
    visible: b.visible,          // undefined = leave as it is (an edit) / hidden (a new recipe)
    collections: b.collections,  // undefined = leave as they are (an edit) / none (a new recipe); the keys themselves are checked by the store
    ingredients,
  };
}

module.exports = { validateRecipe, bad, str, optStr, int };
