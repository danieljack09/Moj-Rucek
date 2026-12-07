'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { recipeProblems, MANY_STEPS } = require('../lib/review');

const keys = new Set(['ориз', 'пилешко', 'сол']);
const good = () => ({
  category: 'PILESKO', prepTimeMinutes: 10, cookTimeMinutes: 20, imageUrl: '/img/1-aaaaaaaaaaaaaaaa.jpg',
  instructionSteps: ['а', 'б', 'в'],
  ingredients: [{ name: 'Ориз', quantity: 200, unit: 'GRAM' }, { name: 'Пилешко', quantity: 500, unit: 'GRAM' }, { name: 'сол', quantity: 0, unit: 'PIECE' }],
});
const codes = (r) => recipeProblems(r, keys).map((p) => p.code);

test('a complete recipe has no problems at all', () => {
  assert.deepEqual(recipeProblems(good(), keys), []);
});

test('each missing basic is named, and a picture is only information, not a warning', () => {
  assert.deepEqual(codes({ ...good(), category: null }), ['NO_CATEGORY']);
  assert.deepEqual(codes({ ...good(), prepTimeMinutes: 0, cookTimeMinutes: 0 }), ['NO_TIME']);
  assert.deepEqual(codes({ ...good(), instructionSteps: [] }), ['NO_STEPS']);
  assert.deepEqual(codes({ ...good(), instructionSteps: ['само еден'] }), ['FEW_STEPS']);
  assert.deepEqual(codes({ ...good(), instructionSteps: Array(MANY_STEPS + 1).fill('чекор') }), ['MANY_STEPS']);
  const noPicture = recipeProblems({ ...good(), imageUrl: null }, keys);
  assert.deepEqual(noPicture.map((p) => [p.code, p.level]), [['NO_PICTURE', 'info']]);
});

test('either preparation or cooking time is enough, and exactly the step limits are allowed', () => {
  assert.deepEqual(codes({ ...good(), prepTimeMinutes: 0, cookTimeMinutes: 15 }), []);
  assert.deepEqual(codes({ ...good(), prepTimeMinutes: 5, cookTimeMinutes: 0 }), []);
  assert.deepEqual(codes({ ...good(), instructionSteps: ['а', 'б'] }), []);
  assert.deepEqual(codes({ ...good(), instructionSteps: Array(MANY_STEPS).fill('чекор') }), []);
});

test('an ingredient that is not in the ingredient list is named, matched ignoring case and spaces', () => {
  const r = { ...good(), ingredients: [...good().ingredients, { name: ' Црвен пипер ', quantity: 1, unit: 'TEASPOON' }, { name: 'ОРИЗ ', quantity: 1, unit: 'GRAM' }] };
  const unknown = recipeProblems(r, keys).find((p) => p.code === 'UNKNOWN_INGREDIENT');
  assert.deepEqual(unknown.names, ['Црвен пипер']);
  assert.equal(unknown.level, 'warn');
  assert.match(unknown.text, /Црвен пипер/);
});

test('the same ingredient twice is flagged, whatever its letter case', () => {
  const r = { ...good(), ingredients: [{ name: 'Ориз', quantity: 1, unit: 'GRAM' }, { name: 'ориз', quantity: 2, unit: 'GRAM' }] };
  assert.deepEqual(recipeProblems(r, keys).find((p) => p.code === 'DUPLICATE_INGREDIENT').names, ['ориз']);
});

test('the same ingredient in different parts of the recipe (different notes) is not flagged; with the same note it is', () => {
  const two = (a, b) => ({ ...good(), ingredients: [{ name: 'Ориз', quantity: 300, unit: 'GRAM', notes: a }, { name: 'ориз', quantity: 20, unit: 'GRAM', notes: b }] });
  assert.deepEqual(codes(two('за тестото', 'за сосот')), []);
  assert.deepEqual(codes(two(null, 'за сосот')), []);
  assert.deepEqual(recipeProblems(two('за тестото', ' За тестото '), keys).find((p) => p.code === 'DUPLICATE_INGREDIENT').names, ['ориз']);
  assert.deepEqual(recipeProblems(two(null, ''), keys).find((p) => p.code === 'DUPLICATE_INGREDIENT').names, ['ориз']);
});

test('a quantity far above anything sensible for its unit is flagged, right at the limit is not', () => {
  const big = (quantity, unit) => ({ ...good(), ingredients: [{ name: 'Ориз', quantity, unit }] });
  assert.deepEqual(codes(big(5001, 'GRAM')), ['BIG_QUANTITY']);
  assert.deepEqual(codes(big(5000, 'GRAM')), []);
  assert.deepEqual(codes(big(21, 'TABLESPOON')), ['BIG_QUANTITY']);
  assert.deepEqual(codes(big(21, 'KILOGRAM')), ['BIG_QUANTITY']);
  assert.deepEqual(codes(big(61, 'PIECE')), ['BIG_QUANTITY']);
  assert.deepEqual(codes(big(0, 'GRAM')), [], '"to taste" (no amount) is fine');
});

test('several problems come back together, in a steady order', () => {
  const r = { category: null, prepTimeMinutes: 0, cookTimeMinutes: 0, imageUrl: null, instructionSteps: [], ingredients: [{ name: 'Непознато', quantity: 1, unit: 'GRAM' }] };
  assert.deepEqual(codes(r), ['NO_CATEGORY', 'NO_TIME', 'NO_STEPS', 'UNKNOWN_INGREDIENT', 'NO_PICTURE']);
});

test('odd input never throws', () => {
  assert.doesNotThrow(() => recipeProblems({}, keys));
  assert.deepEqual(codes({ ingredients: 'x', instructionSteps: null }).includes('NO_STEPS'), true);
});
