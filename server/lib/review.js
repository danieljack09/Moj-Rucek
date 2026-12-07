'use strict';

// What the admin panel flags while a collection of recipes is being checked. Pure functions, no database.
//
// A problem is { code, level, text, names? }: level 'warn' = probably worth fixing, level 'info' = just worth knowing
// (a missing picture is 'info', so a collection without pictures does not look broken everywhere).

const keyOf = (name) => String(name).trim().toLowerCase();

/** The most of one ingredient a single recipe line should plausibly ask for, by unit; more than this is flagged as a likely typo. */
const BIG_QUANTITY = {
  GRAM: 5000, KILOGRAM: 20, MILLILITER: 5000, LITER: 20,
  TABLESPOON: 20, TEASPOON: 20, CLOVE: 20, HEAD: 20, PIECE: 60, PACKAGE: 20, CAN: 20,
};
const MANY_STEPS = 12;

const list = (names) => names.join(', ');

/**
 * @param recipe       { category, prepTimeMinutes, cookTimeMinutes, instructionSteps, ingredients: [{name, quantity, unit}], imageUrl }
 * @param ingredientKeys  a Set of the lowercased names in the ingredient list (the catalog)
 */
function recipeProblems(recipe, ingredientKeys) {
  const problems = [];
  const lines = Array.isArray(recipe.ingredients) ? recipe.ingredients : [];
  const steps = Array.isArray(recipe.instructionSteps) ? recipe.instructionSteps : [];

  if (!recipe.category) problems.push({ code: 'NO_CATEGORY', level: 'warn', text: 'Нема категорија' });
  if (!(Number(recipe.prepTimeMinutes) + Number(recipe.cookTimeMinutes) > 0)) problems.push({ code: 'NO_TIME', level: 'warn', text: 'Нема време' });
  if (steps.length === 0) problems.push({ code: 'NO_STEPS', level: 'warn', text: 'Нема чекори' });
  else if (steps.length === 1) problems.push({ code: 'FEW_STEPS', level: 'warn', text: 'Само еден чекор' });
  else if (steps.length > MANY_STEPS) problems.push({ code: 'MANY_STEPS', level: 'warn', text: `Премногу чекори (${steps.length})` });

  const unknown = [...new Set(lines.filter((l) => !ingredientKeys.has(keyOf(l.name))).map((l) => String(l.name).trim()))];
  if (unknown.length) problems.push({ code: 'UNKNOWN_INGREDIENT', level: 'warn', text: `Не е во листата на намирници: ${list(unknown)}`, names: unknown });

  // The same ingredient twice is a mistake only when nothing tells the two lines apart. Different notes mean different parts
  // of the recipe ("за тестото" / "за сосот", "сок" / "кора"), which is how a recipe is written, not an error.
  const seen = new Set();
  const duplicates = new Set();
  for (const l of lines) {
    const k = keyOf(l.name) + '\u0000' + keyOf(l.notes ?? '');
    if (seen.has(k)) duplicates.add(String(l.name).trim());
    seen.add(k);
  }
  if (duplicates.size) problems.push({ code: 'DUPLICATE_INGREDIENT', level: 'warn', text: `Се повторува: ${list([...duplicates])}`, names: [...duplicates] });

  const big = lines.filter((l) => BIG_QUANTITY[l.unit] != null && Number(l.quantity) > BIG_QUANTITY[l.unit]).map((l) => String(l.name).trim());
  if (big.length) problems.push({ code: 'BIG_QUANTITY', level: 'warn', text: `Многу голема количина: ${list(big)}`, names: big });

  if (!recipe.imageUrl) problems.push({ code: 'NO_PICTURE', level: 'info', text: 'Нема слика' });
  return problems;
}

module.exports = { recipeProblems, BIG_QUANTITY, MANY_STEPS };
