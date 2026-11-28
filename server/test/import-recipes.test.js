'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { mapLine, inferCategory, mapRecipe } = require('../tools/import-recipes');
const { UNITS, RECIPE_CATEGORIES } = require('../constants');

test('weights and volumes keep their units; spoons stay spoons', () => {
  assert.deepEqual(mapLine(['брашно', 500, 'g']), { name: 'Брашно', quantity: 500, unit: 'GRAM', notes: null });
  assert.equal(mapLine(['масло', 2, 'l']).unit, 'LITER');
  assert.equal(mapLine(['сол', 2, 'лажици']).unit, 'TABLESPOON');
  assert.equal(mapLine(['сол', 1, 'лажица']).unit, 'TABLESPOON');
  assert.equal(mapLine(['пипер', 3, 'лажички']).unit, 'TEASPOON');
  assert.equal(mapLine(['пипер', 1, 'лажичка']).unit, 'TEASPOON');
  const half = mapLine(['сол', 1, 'лажичка и пол']);
  assert.equal(half.unit, 'TEASPOON');
  assert.equal(half.quantity, 1.5);
});

test('"чешне" is only for garlic and "главица" only for onion; elsewhere the word stays as a note on a piece', () => {
  assert.equal(mapLine(['лук', 2, 'чешниња']).unit, 'CLOVE');
  assert.equal(mapLine(['лук', 1, 'чешне']).unit, 'CLOVE');
  assert.equal(mapLine(['кромид', 2, 'главици']).unit, 'HEAD');
  assert.equal(mapLine(['кромид', 1, 'главица']).unit, 'HEAD');
  const big = mapLine(['кромид', 1, 'голема главица']);
  assert.equal(big.unit, 'HEAD');
  assert.equal(big.notes, 'голема');
  const leek = mapLine(['праз', 2, 'главици']);
  assert.deepEqual([leek.unit, leek.notes], ['PIECE', 'главици']);
  const garlicHead = mapLine(['лук', 1, 'главица']);
  assert.deepEqual([garlicHead.unit, garlicHead.notes], ['PIECE', 'главица']);
  const parsley = mapLine(['магдонос', 1, 'врска']);
  assert.deepEqual([parsley.unit, parsley.notes], ['PIECE', 'врска']);
  assert.deepEqual([mapLine(['јајце', 2, 'парчиња']).unit, mapLine(['јајце', 2, 'парчиња']).notes], ['PIECE', null]);
});

test('"по вкус" has no amount, and cups become millilitres with the original wording kept', () => {
  const salt = mapLine(['сол', 1, 'по вкус']);
  assert.equal(salt.quantity, 0);
  assert.equal(salt.notes, 'по вкус');
  const cup = mapLine(['вода', 1, 'чаша']);
  assert.deepEqual([cup.unit, cup.quantity, cup.notes], ['MILLILITER', 200, '1 чаша']);
  assert.equal(mapLine(['кромид', 1, 'половина']).quantity, 0.5);
});

test('every unit and category the importer produces is one the server accepts', () => {
  const lines = [['а', 1, 'g'], ['а', 1, 'kg'], ['а', 1, 'ml'], ['а', 1, 'l'], ['а', 1, 'лажица'], ['а', 1, 'лажичка'], ['лук', 1, 'чешне'],
    ['кромид', 1, 'главица'], ['а', 1, 'по вкус'], ['а', 1, 'шолја'], ['а', 1, 'врска'], ['а', 1, 'мал']];
  lines.forEach((l) => assert.ok(mapLine(l).unit in UNITS, l.join(' ')));
  const sample = { category: 'месни', ingredients: [['пилешко филе', 1, 'kg']] };
  assert.ok(inferCategory(sample) in RECIPE_CATEGORIES);
});

test('the category is guessed from the main ingredient, fish stays fish, pies stay "other dishes"', () => {
  const r = (category, ...names) => ({ category, ingredients: names.map((n) => [n, 1, 'g']) });
  assert.equal(inferCategory(r('месни', 'пилешко филе', 'ориз')), 'PILESKO');
  assert.equal(inferCategory(r('месни', 'мелено месо')), 'MELENO_MESO');
  assert.equal(inferCategory(r('месни', 'свинско месо')), 'SVINSKO');
  assert.equal(inferCategory(r('месни', 'телешко месо')), 'TELESKO');
  assert.equal(inferCategory(r('риба', 'пастрмка')), 'RIBA');
  assert.equal(inferCategory(r('пити_тесто', 'кори', 'компири')), 'DRUGI_JADENJA');
  assert.equal(inferCategory(r('зеленчукови', 'тиквички')), 'BEZ_MESO');
  assert.equal(inferCategory(r('зеленчукови', 'бел грав')), 'GRAV_I_LEKJA');
  assert.equal(inferCategory(r('традиционални', 'бел грав', 'кромид')), 'GRAV_I_LEKJA');
  assert.equal(inferCategory(r('традиционални', 'сирење')), 'DRUGI_JADENJA');
});

test('a whole recipe maps to the admin API shape, with the source named in the notes', () => {
  const m = mapRecipe({
    name: ' Тавче-гравче ', category: 'традиционални', servings: 4, prep_minutes: 15, cook_minutes: 120, diet: 'посно', difficulty: 'средно',
    ingredients: [['бел грав', 500, 'g'], ['кромид', 2, 'главици']], steps: ['Прв чекор.', '  '],
    source_url: 'https://www.macedonium.org/x', editorial_note: 'Редактирана верзија.',
  });
  assert.equal(m.name, 'Тавче-гравче');
  assert.equal(m.category, 'GRAV_I_LEKJA');
  assert.deepEqual(m.instructionSteps, ['Прв чекор.']);
  assert.deepEqual(m.tags, ['посно', 'средно']);
  assert.match(m.notes, /^Извор: macedonium\.org\./);
  assert.equal(m.ingredients.length, 2);
});
