'use strict';

// Smoke tests against the real server process (no Google access needed: only paths that fail before any key fetch).

const test = require('node:test');
const assert = require('node:assert/strict');
const { spawn } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

let nextPort = 3300 + Math.floor(Math.random() * 400);

async function startServer(env = {}, attempt = 1) {
  try { return await startServerOnce(env); }
  catch (err) {
    // a port that something else on the machine already uses: try the next ones instead of failing the test
    if (attempt < 5 && /EADDRINUSE|address already in use/i.test(String(err.message))) return startServer(env, attempt + 1);
    throw err;
  }
}
async function startServerOnce(env = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'rucek-test-'));
  const port = nextPort++;
  const child = spawn(process.execPath, [path.join(__dirname, '..', 'server.js')], {
    env: { PATH: process.env.PATH, PORT: String(port), DB_PATH: path.join(dir, 'test.db'), ADMIN_PASSWORD: 'test-password-123', ...env },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let out = '';
  child.stdout.on('data', (d) => (out += d));
  child.stderr.on('data', (d) => (out += d));
  const deadline = Date.now() + 10_000;
  while (!out.includes('Accounts:')) {
    if (child.exitCode !== null) throw new Error('server exited early:\n' + out);
    if (Date.now() > deadline) throw new Error('server did not start:\n' + out);
    await new Promise((r) => setTimeout(r, 50));
  }
  const base = `http://127.0.0.1:${port}`;
  return {
    base, log: () => out,
    async stop() { child.kill(); await new Promise((r) => child.once('exit', r)); fs.rmSync(dir, { recursive: true, force: true }); },
  };
}
const call = async (srv, method, p, headers = {}) => {
  const res = await fetch(srv.base + p, { method, headers });
  return { status: res.status, body: await res.json().catch(() => null) };
};

test('accounts not configured: /api/session and /api/me answer 503, the rest still works', async () => {
  const srv = await startServer();
  try {
    assert.match(srv.log(), /Accounts: off/);
    assert.equal((await call(srv, 'POST', '/api/session', { authorization: 'Bearer a.b.c' })).status, 503);
    assert.equal((await call(srv, 'GET', '/api/me', { authorization: 'Bearer a.b.c' })).status, 503);
    assert.equal((await call(srv, 'GET', '/health')).status, 200);
    const cat = await call(srv, 'GET', '/api/catalog?since=0');
    assert.equal(cat.status, 200);
    assert.deepEqual(Object.keys(cat.body).sort(), ['collections', 'ingredients', 'recipes', 'serverTime']);
  } finally { await srv.stop(); }
});

test('accounts configured: no or bad credentials are 401, wrong methods are 404, no network is touched', async () => {
  const srv = await startServer({ FIREBASE_PROJECT_ID: 'test-project' });
  try {
    assert.match(srv.log(), /Accounts: on \(project test-project\)/);
    assert.equal((await call(srv, 'POST', '/api/session')).status, 401);
    assert.equal((await call(srv, 'GET', '/api/me')).status, 401);
    assert.equal((await call(srv, 'POST', '/api/session', { authorization: 'Bearer not-a-jwt' })).status, 401);
    assert.equal((await call(srv, 'POST', '/api/session', { authorization: 'Basic abc' })).status, 401);
    assert.equal((await call(srv, 'GET', '/api/session')).status, 404);
    assert.equal((await call(srv, 'POST', '/api/me')).status, 404);
    const r = await call(srv, 'POST', '/api/session', { authorization: 'Bearer not-a-jwt' });
    assert.ok(r.body.error && !/jwt|malformed/i.test(r.body.error)); // vague message
  } finally { await srv.stop(); }
});

test('App Check without a project number stays off; an invalid mode falls back to off', async () => {
  const a = await startServer({ FIREBASE_PROJECT_ID: 'p', APPCHECK_MODE: 'monitor' });
  try { assert.match(a.log(), /App Check stays off/); assert.match(a.log(), /App Check: off/); } finally { await a.stop(); }
  const b = await startServer({ FIREBASE_PROJECT_ID: 'p', FIREBASE_PROJECT_NUMBER: '123', APPCHECK_MODE: 'bogus' });
  try { assert.match(b.log(), /must be off, monitor or enforce/); assert.match(b.log(), /App Check: off/); } finally { await b.stop(); }
  const c = await startServer({ FIREBASE_PROJECT_ID: 'p', FIREBASE_PROJECT_NUMBER: '123' });
  try { assert.match(c.log(), /App Check: monitor/); } finally { await c.stop(); }
});

test('the admin login limiter keys on the real client address (CF-Connecting-IP)', async () => {
  const srv = await startServer();
  try {
    const attempt = (ip) => fetch(srv.base + '/admin/api/login', {
      method: 'POST', headers: { 'content-type': 'application/json', 'cf-connecting-ip': ip }, body: JSON.stringify({ password: 'wrong' }),
    }).then((r) => r.status);
    for (let i = 0; i < 5; i++) assert.equal(await attempt('8.8.8.8'), 401);
    assert.equal(await attempt('8.8.8.8'), 429);   // that client is locked out...
    assert.equal(await attempt('9.9.9.9'), 401);   // ...but another one behind the same Cloudflare edge is not
  } finally { await srv.stop(); }
});

test('DELETE /api/me needs a valid sign-in: without one it is 401 (503 when accounts are off), other methods stay 404', async () => {
  const off = await startServer();
  try { assert.equal((await call(off, 'DELETE', '/api/me', { authorization: 'Bearer a.b.c' })).status, 503); } finally { await off.stop(); }
  const srv = await startServer({ FIREBASE_PROJECT_ID: 'test-project' });
  try {
    assert.equal((await call(srv, 'DELETE', '/api/me')).status, 401);
    assert.equal((await call(srv, 'DELETE', '/api/me', { authorization: 'Bearer not-a-jwt' })).status, 401);
    assert.equal((await call(srv, 'DELETE', '/api/session', { authorization: 'Bearer x' })).status, 404);
    assert.equal((await call(srv, 'PUT', '/api/me')).status, 404);
  } finally { await srv.stop(); }
});

test('the new list endpoints need a sign-in (503 when accounts are off, 401 without a valid token), wrong methods are 404', async () => {
  const off = await startServer();
  try {
    assert.equal((await call(off, 'POST', '/api/generations', { authorization: 'Bearer a.b.c' })).status, 503);
    assert.equal((await call(off, 'GET', '/api/unlocks', { authorization: 'Bearer a.b.c' })).status, 503);
  } finally { await off.stop(); }
  const srv = await startServer({ FIREBASE_PROJECT_ID: 'test-project' });
  try {
    assert.equal((await call(srv, 'POST', '/api/generations')).status, 401);
    assert.equal((await call(srv, 'POST', '/api/generations', { authorization: 'Bearer not-a-jwt' })).status, 401);
    assert.equal((await call(srv, 'GET', '/api/unlocks')).status, 401);
    assert.equal((await call(srv, 'GET', '/api/unlocks', { authorization: 'Bearer not-a-jwt' })).status, 401);
    assert.equal((await call(srv, 'GET', '/api/generations')).status, 404);
    assert.equal((await call(srv, 'POST', '/api/unlocks')).status, 404);
  } finally { await srv.stop(); }
});

async function adminCookie(srv) {
  const res = await fetch(srv.base + '/admin/api/login', {
    method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ password: 'test-password-123' }),
  });
  return res.headers.get('set-cookie').split(';')[0];
}
const RECIPE = {
  name: 'Тест рецепт', description: 'тајниот опис', servings: 3, prepTimeMinutes: 5, cookTimeMinutes: 20, category: 'PASTA',
  tags: ['брзо'], instructionSteps: ['сецкај', 'вари'], notes: 'тајна забелешка',
  visible: true,   // the recipes of these tests are published ones; a recipe saved without this starts hidden
  ingredients: [{ name: 'Паста', quantity: 300, unit: 'GRAM' }],
};
async function addRecipe(srv) {
  const cookie = await adminCookie(srv);
  const res = await fetch(srv.base + '/admin/api/recipes', { method: 'POST', headers: { 'content-type': 'application/json', cookie }, body: JSON.stringify(RECIPE) });
  assert.equal(res.status, 201);
}

test('"Исто така ќе ти треба" kitchen items are saved, edited, and public even with CATALOG_LOCKED=1; a recipe without them has an empty list', async () => {
  const srv = await startServer({ CATALOG_LOCKED: '1' });
  try {
    const cookie = await adminCookie(srv);
    const post = (body) => fetch(srv.base + '/admin/api/recipes', { method: 'POST', headers: { 'content-type': 'application/json', cookie }, body: JSON.stringify(body) });
    const withItems = await (await post({ ...RECIPE, equipment: [' Алуминиумска фолија ', '', 'Хартија за печење'] })).json();
    assert.deepEqual(withItems.equipment, ['Алуминиумска фолија', 'Хартија за печење']);
    const without = await (await post({ ...RECIPE, name: 'Без прибор' })).json();
    assert.deepEqual(without.equipment, []);

    const put = await fetch(srv.base + '/admin/api/recipes/' + withItems.id, { method: 'PUT', headers: { 'content-type': 'application/json', cookie }, body: JSON.stringify({ ...RECIPE, equipment: ['Стапчиња за раженчиња'] }) });
    assert.deepEqual((await put.json()).equipment, ['Стапчиња за раженчиња']);

    const recipes = (await call(srv, 'GET', '/api/catalog?since=0')).body.recipes;
    assert.deepEqual(recipes.find((r) => r.id === withItems.id).equipment, ['Стапчиња за раженчиња']);
    assert.deepEqual(recipes.find((r) => r.id === without.id).equipment, []);
  } finally { await srv.stop(); }
});

test('the public catalog sends everything by default (with locked:false), as before', async () => {
  const srv = await startServer();
  try {
    await addRecipe(srv);
    const r = (await call(srv, 'GET', '/api/catalog?since=0')).body.recipes[0];
    assert.equal(r.description, 'тајниот опис');
    assert.deepEqual(r.instructionSteps, ['сецкај', 'вари']);
    assert.equal(r.locked, false);
  } finally { await srv.stop(); }
});

test('with CATALOG_LOCKED=1 the public catalog keeps name, times and ingredients but not description, steps, notes or tags', async () => {
  const srv = await startServer({ CATALOG_LOCKED: '1' });
  try {
    await addRecipe(srv);
    const text = JSON.stringify((await call(srv, 'GET', '/api/catalog?since=0')).body);
    for (const secret of ['тајниот опис', 'сецкај', 'вари', 'тајна забелешка', 'брзо']) assert.ok(!text.includes(secret), secret);
    const r = JSON.parse(text).recipes[0];
    assert.equal(r.name, 'Тест рецепт');
    assert.equal(r.cookTimeMinutes, 20);
    assert.equal(r.ingredients[0].name, 'Паста');
    assert.equal(r.locked, true);
    assert.deepEqual(r.instructionSteps, []);
  } finally { await srv.stop(); }
});

test('changing a plan by hand needs the admin login and a real registered user', async () => {
  const srv = await startServer();
  try {
    const put = (cookie, body) => fetch(srv.base + '/admin/api/users/plan', {
      method: 'PUT', headers: { 'content-type': 'application/json', ...(cookie ? { cookie } : {}) }, body: JSON.stringify(body),
    }).then((r) => r.status);
    assert.equal(await put(null, { userId: 'usr_x', plan: 'PAID' }), 401);
    const cookie = await adminCookie(srv);
    assert.equal(await put(cookie, { userId: 'usr_unknown', plan: 'PAID' }), 404);
  } finally { await srv.stop(); }
});

test('the public delete-account page (needed for Google Play) is served as plain, safe HTML with the contact address', async () => {
  const srv = await startServer();
  try {
    for (const p of ['/delete-account', '/delete-account/']) {
      const res = await fetch(srv.base + p);
      assert.equal(res.status, 200);
      assert.match(res.headers.get('content-type'), /text\/html/);
      assert.match(res.headers.get('content-security-policy'), /default-src 'none'/);
      assert.equal(res.headers.get('x-frame-options'), 'DENY');
      const html = await res.text();
      // Cloudflare rewrites any plain e-mail address into a script-decoded placeholder, which a page without scripts
      // would show as "[email protected]". So the @ and the dot are written as HTML entities, which browsers show as the
      // address and Cloudflare does not touch.
      assert.ok(!html.includes('@'), 'no plain @ in the page (Cloudflare would obfuscate it)');
      const decoded = html.replace(/&#([0-9]+);/g, (_, n) => String.fromCharCode(Number(n)));
      assert.ok(decoded.includes('mojrucek@gmail.com'), 'the contact address is on the page');
      // No mailto: link either: Cloudflare turns every one into a /cdn-cgi/ link and adds a script our page does not allow.
      assert.ok(!/mailto:/i.test(html), 'no mailto link');
      assert.ok(html.includes('Избриши сметка'), 'it names the button in the app');
      assert.ok(html.includes('Delete your account'), 'it has an English part');
      assert.ok(!/<script/i.test(html), 'no scripts');
    }
    assert.equal((await fetch(srv.base + '/delete-account', { method: 'POST' })).status, 404);
    assert.equal((await fetch(srv.base + '/delete-account', { method: 'HEAD' })).status, 200);
    // the page needs no sign-in and does not unlock anything else
    assert.equal((await fetch(srv.base + '/admin/api/recipes')).status, 401);
  } finally { await srv.stop(); }
});

test('the public privacy policy (Macedonian) is served as plain, safe HTML, with the contact address and without Cloudflare-triggering parts', async () => {
  const srv = await startServer();
  try {
    for (const p of ['/privacy', '/privacy/']) {
      const res = await fetch(srv.base + p);
      assert.equal(res.status, 200);
      assert.match(res.headers.get('content-type'), /text\/html/);
      assert.match(res.headers.get('content-security-policy'), /default-src 'none'/);
      assert.equal(res.headers.get('x-frame-options'), 'DENY');
      const html = await res.text();
      assert.match(html, /<html lang="mk">/);
      assert.ok(!html.includes('@'), 'no plain @ (Cloudflare would obfuscate it)');
      assert.ok(!/mailto:/i.test(html), 'no mailto link');
      assert.ok(!/<script/i.test(html), 'no scripts');
      const decoded = html.replace(/&#([0-9]+);/g, (_, n) => String.fromCharCode(Number(n)));
      assert.ok(decoded.includes('mojrucek@gmail.com'), 'the contact address is on the page');
      for (const heading of ['Кои податоци се користат', 'Со кого се споделуваат', 'Колку долго се чуваат', 'Твои права', 'Деца']) {
        assert.ok(html.includes(heading), heading);
      }
      assert.ok(html.includes('href="/delete-account"'), 'it points to the deletion page');
    }
    assert.equal((await fetch(srv.base + '/privacy', { method: 'POST' })).status, 404);
  } finally { await srv.stop(); }
});

test('the sync endpoints need a sign-in (503 when accounts are off, 401 without a valid token), wrong methods are 404', async () => {
  const off = await startServer();
  try {
    for (const [m, p] of [['GET', '/api/sync'], ['GET', '/api/sync/data'], ['PUT', '/api/sync']]) {
      assert.equal((await call(off, m, p, { authorization: 'Bearer a.b.c' })).status, 503, `${m} ${p}`);
    }
  } finally { await off.stop(); }
  const srv = await startServer({ FIREBASE_PROJECT_ID: 'test-project' });
  try {
    for (const [m, p] of [['GET', '/api/sync'], ['GET', '/api/sync/data'], ['PUT', '/api/sync']]) {
      assert.equal((await call(srv, m, p)).status, 401, `${m} ${p} without token`);
      assert.equal((await call(srv, m, p, { authorization: 'Bearer not-a-jwt' })).status, 401, `${m} ${p} bad token`);
    }
    assert.equal((await call(srv, 'POST', '/api/sync')).status, 404);
    assert.equal((await call(srv, 'DELETE', '/api/sync')).status, 404);
    assert.equal((await call(srv, 'PUT', '/api/sync/data')).status, 404);
  } finally { await srv.stop(); }
});

test('the public pages tell the truth about sync: a copy of the data is kept on the server and is deleted with the account', async () => {
  const srv = await startServer();
  try {
    const privacy = await (await fetch(srv.base + '/privacy')).text();
    const del = await (await fetch(srv.base + '/delete-account')).text();
    for (const [name, html] of [['privacy', privacy], ['delete-account', del]]) {
      assert.ok(html.includes('копија'), `${name}: mentions the copy on the server`);
      assert.ok(!html.includes('остануваат на твојот телефон, а лозинките'), `${name}: the old "stays only on the phone" sentence is gone`);
      assert.ok(!html.includes('Не ги чуваме твоите намирници'), `${name}: no claim that pantry and recipes are not stored`);
      assert.ok(!html.includes('We do not store your pantry'), `${name}: no English claim either`);
    }
    assert.ok(privacy.includes('копијата на твоите податоци') && privacy.includes('копијата на податоците на серверот'), 'retention and deletion cover the copy');
    assert.ok(privacy.includes('Поставки на телефонот'), 'settings are said to stay on the phone');
    assert.ok(del.includes('pantry, own recipes, plans, shopping list, favourites'), 'the English part lists what the copy contains');
  } finally { await srv.stop(); }
});

// ---------- recipe pictures ----------

// Tiny but real files (just their first bytes matter to the server).
const JPEG = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0, 16]), Buffer.from('JFIF\0pretend-photo-data-of-a-jpeg'), Buffer.from([0xff, 0xd9])]);
const PNG = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.from('pretend-png-data-0000')]);
const WEBP = Buffer.concat([Buffer.from('RIFF'), Buffer.from([0x20, 0, 0, 0]), Buffer.from('WEBPVP8 pretend-webp-data')]);

async function newRecipe(srv, cookie, name = 'Тест рецепт') {
  const res = await fetch(srv.base + '/admin/api/recipes', { method: 'POST', headers: { 'content-type': 'application/json', cookie }, body: JSON.stringify({ ...RECIPE, name }) });
  assert.equal(res.status, 201);
  return res.json();
}
const putImage = (srv, cookie, id, body) => fetch(`${srv.base}/admin/api/recipes/${id}/image`, { method: 'PUT', headers: { cookie, 'content-type': 'application/octet-stream' }, body });

test('an admin can add a picture to a recipe; it appears in the catalog and is served publicly with a year of caching', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    assert.equal(r.imageUrl, null, 'no picture yet');

    const put = await putImage(srv, cookie, r.id, JPEG);
    assert.equal(put.status, 200);
    const { imageUrl } = await put.json();
    assert.match(imageUrl, new RegExp(`^/img/${r.id}-[0-9a-f]{16}\\.jpg$`));

    const catalog = (await call(srv, 'GET', '/api/catalog?since=0')).body.recipes.find((x) => x.id === r.id);
    assert.equal(catalog.imageUrl, imageUrl);

    const pic = await fetch(srv.base + imageUrl);                      // public: no login
    assert.equal(pic.status, 200);
    assert.equal(pic.headers.get('content-type'), 'image/jpeg');
    assert.match(pic.headers.get('cache-control'), /immutable/);
    assert.match(pic.headers.get('cache-control'), /max-age=31536000/);
    assert.equal(pic.headers.get('x-content-type-options'), 'nosniff');
    assert.match(pic.headers.get('content-security-policy'), /default-src 'none'/);
    assert.ok(pic.headers.get('etag'));
    assert.ok(Buffer.from(await pic.arrayBuffer()).equals(JPEG), 'the exact bytes come back');
    assert.equal((await fetch(srv.base + imageUrl, { method: 'HEAD' })).status, 200);
  } finally { await srv.stop(); }
});

test('replacing a picture gives a new address (so phones fetch it again), and the old address stops working', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    const first = (await (await putImage(srv, cookie, r.id, JPEG)).json()).imageUrl;
    const before = (await call(srv, 'GET', '/api/catalog?since=0')).body.recipes[0].updatedAt;
    await new Promise((x) => setTimeout(x, 5));
    const second = (await (await putImage(srv, cookie, r.id, PNG)).json()).imageUrl;
    assert.notEqual(first, second);
    assert.match(second, /\.png$/);
    assert.equal((await fetch(srv.base + first)).status, 404, 'the old picture is gone');
    assert.equal((await fetch(srv.base + second)).status, 200);
    assert.ok((await call(srv, 'GET', '/api/catalog?since=0')).body.recipes[0].updatedAt > before, 'the recipe counts as changed, so apps sync it');
    // the same bytes again: same address, nothing odd
    assert.equal((await (await putImage(srv, cookie, r.id, PNG)).json()).imageUrl, second);
  } finally { await srv.stop(); }
});

test('removing a picture empties imageUrl, marks the recipe as changed, and the picture is no longer served', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    const url = (await (await putImage(srv, cookie, r.id, WEBP)).json()).imageUrl;
    const t0 = (await call(srv, 'GET', '/api/catalog?since=0')).body.serverTime;
    await new Promise((x) => setTimeout(x, 5));
    const del = await fetch(`${srv.base}/admin/api/recipes/${r.id}/image`, { method: 'DELETE', headers: { cookie } });
    assert.equal(del.status, 200);
    assert.equal((await del.json()).imageUrl, null);
    assert.equal((await fetch(srv.base + url)).status, 404);
    const changed = (await call(srv, 'GET', `/api/catalog?since=${t0}`)).body.recipes;
    assert.equal(changed.length, 1, 'only the changed recipe comes in the next sync');
    assert.equal(changed[0].imageUrl, null);
    assert.equal((await fetch(`${srv.base}/admin/api/recipes/${r.id}/image`, { method: 'DELETE', headers: { cookie } })).status, 200, 'removing twice is harmless');
  } finally { await srv.stop(); }
});

test('only real JPEG, PNG and WebP files up to 2 MB are accepted', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    const status = async (body) => (await putImage(srv, cookie, r.id, body)).status;
    assert.equal(await status(Buffer.from('<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>')), 400);   // SVG can carry script
    assert.equal(await status(Buffer.from('GIF89a......pretend-gif')), 400);
    assert.equal(await status(Buffer.from('just some text, not a picture')), 400);
    assert.equal(await status(Buffer.from([0xff, 0xd8])), 400);                                     // too short to be a picture
    assert.equal(await status(Buffer.alloc(0)), 400);
    assert.equal(await status(Buffer.concat([JPEG, Buffer.alloc(2 * 1024 * 1024)])), 413);          // over 2 MB
    assert.equal((await call(srv, 'GET', '/api/catalog?since=0')).body.recipes[0].imageUrl, null, 'nothing was stored');
    const big = Buffer.concat([JPEG, Buffer.alloc(2 * 1024 * 1024 - JPEG.length)]);                 // exactly at the limit
    assert.equal(big.length, 2 * 1024 * 1024);
    assert.equal(await status(big), 200);
  } finally { await srv.stop(); }
});

test('the picture address cannot be guessed or reused: wrong hash, wrong recipe, wrong type and odd paths are all 404', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    const other = await newRecipe(srv, cookie, 'Друг рецепт');
    const url = (await (await putImage(srv, cookie, r.id, JPEG)).json()).imageUrl;
    const [, id, sha] = /^\/img\/(\d+)-([0-9a-f]{16})\.jpg$/.exec(url);
    const bad = [`/img/${id}-${'0'.repeat(16)}.jpg`, `/img/${other.id}-${sha}.jpg`, `/img/${id}-${sha}.png`, `/img/${id}-${sha}.svg`, `/img/${id}-${sha}.jpg/x`,
      `/img/${id}.jpg`, `/img/%2e%2e%2fadmin`, `/img/${id}-${sha.toUpperCase()}.jpg`, `/img/999999-${sha}.jpg`, '/img/'];
    for (const p of bad) assert.equal((await fetch(srv.base + p)).status, 404, p);
    assert.equal((await fetch(srv.base + url, { method: 'POST' })).status, 404);
  } finally { await srv.stop(); }
});

test('only a logged-in admin can set or remove a picture; a missing recipe is 404; deleting the recipe deletes its picture', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    assert.equal((await fetch(`${srv.base}/admin/api/recipes/${r.id}/image`, { method: 'PUT', body: JPEG })).status, 401);
    assert.equal((await fetch(`${srv.base}/admin/api/recipes/${r.id}/image`, { method: 'DELETE' })).status, 401);
    assert.equal((await putImage(srv, cookie, 99999, JPEG)).status, 404);
    const url = (await (await putImage(srv, cookie, r.id, JPEG)).json()).imageUrl;
    assert.equal((await fetch(`${srv.base}/admin/api/recipes/${r.id}`, { method: 'DELETE', headers: { cookie } })).status, 200);
    assert.equal((await fetch(srv.base + url)).status, 404);
    assert.equal((await putImage(srv, cookie, r.id, JPEG)).status, 404, 'a deleted recipe takes no new picture');
    const gone = (await call(srv, 'GET', '/api/catalog?since=0')).body.recipes.find((x) => x.id === r.id);
    assert.equal(gone.deleted, true);
    assert.ok(!gone.imageUrl, 'the note carries no picture address (the app reads a missing one as none)');
  } finally { await srv.stop(); }
});

test('with CATALOG_LOCKED=1 the picture is still public (it is part of what a Free user may see)', async () => {
  const srv = await startServer({ CATALOG_LOCKED: '1' });
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    const url = (await (await putImage(srv, cookie, r.id, JPEG)).json()).imageUrl;
    const c = (await call(srv, 'GET', '/api/catalog?since=0')).body.recipes[0];
    assert.equal(c.locked, true);
    assert.equal(c.imageUrl, url);
    assert.deepEqual(c.instructionSteps, []);
  } finally { await srv.stop(); }
});

test('the admin page may show recipe pictures and a preview of the chosen file, but still no outside content', async () => {
  const srv = await startServer();
  try {
    const res = await fetch(srv.base + '/admin');
    const csp = res.headers.get('content-security-policy');
    assert.match(csp, /img-src 'self' blob:/);
    assert.match(csp, /default-src 'self'/);
    assert.ok(!/http/.test(csp), 'no outside address is allowed');
  } finally { await srv.stop(); }
});

// ---------- where the picture is framed (the point that stays in view when the app crops it to a circle) ----------

const putFocus = (srv, cookie, id, body) => fetch(`${srv.base}/admin/api/recipes/${id}/image/focus`, { method: 'PUT', headers: { cookie, 'content-type': 'application/json' }, body: JSON.stringify(body) });
const catalogRecipe = async (srv, id) => (await call(srv, 'GET', '/api/catalog?since=0')).body.recipes.find((x) => x.id === id);

test('a new picture is framed in the middle unless the admin chose another point; without a picture there is no framing', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    assert.equal(r.imageFocusX, null);
    assert.equal(r.imageFocusY, null);

    const first = await (await putImage(srv, cookie, r.id, JPEG)).json();
    assert.equal(first.imageFocusX, 0.5);
    assert.equal(first.imageFocusY, 0.5);
    let c = await catalogRecipe(srv, r.id);
    assert.equal(c.imageFocusX, 0.5);
    assert.equal(c.imageFocusY, 0.5);

    const chosen = await fetch(`${srv.base}/admin/api/recipes/${r.id}/image?fx=0.25&fy=0.8`, { method: 'PUT', headers: { cookie }, body: PNG });
    assert.equal(chosen.status, 200);
    c = await catalogRecipe(srv, r.id);
    assert.equal(c.imageFocusX, 0.25);
    assert.equal(c.imageFocusY, 0.8);

    // a replacement picture without a point starts in the middle again (a different photo needs a different framing)
    await putImage(srv, cookie, r.id, JPEG);
    c = await catalogRecipe(srv, r.id);
    assert.equal(c.imageFocusX, 0.5);

    await fetch(`${srv.base}/admin/api/recipes/${r.id}/image`, { method: 'DELETE', headers: { cookie } });
    c = await catalogRecipe(srv, r.id);
    assert.equal(c.imageFocusX, null);
    assert.equal(c.imageFocusY, null);
  } finally { await srv.stop(); }
});

test('the framing can be moved without sending the picture again: the address stays and the recipe counts as changed', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    const { imageUrl } = await (await putImage(srv, cookie, r.id, JPEG)).json();
    const t0 = (await call(srv, 'GET', '/api/catalog?since=0')).body.serverTime;
    await new Promise((x) => setTimeout(x, 5));

    const res = await putFocus(srv, cookie, r.id, { x: 0.123456, y: 1 });
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.imageUrl, imageUrl, 'the picture itself (and so its cached copy on phones) is unchanged');
    assert.equal(body.imageFocusX, 0.123, 'rounded to three decimals');
    assert.equal(body.imageFocusY, 1);

    const changed = (await call(srv, 'GET', `/api/catalog?since=${t0}`)).body.recipes;
    assert.equal(changed.length, 1, 'phones pick up the new framing at their next sync');
    assert.equal(changed[0].imageFocusX, 0.123);
    assert.equal((await fetch(srv.base + imageUrl)).status, 200);

    assert.equal((await (await putFocus(srv, cookie, r.id, { x: 0, y: 0 })).json()).imageFocusX, 0, 'the edges are allowed');
    const middle = await (await putFocus(srv, cookie, r.id, {})).json();
    assert.equal(middle.imageFocusX, 0.5, 'nothing given means the middle');
  } finally { await srv.stop(); }
});

test('a framing point outside the picture, or not a number, is refused and changes nothing', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    await fetch(`${srv.base}/admin/api/recipes/${r.id}/image?fx=0.3&fy=0.4`, { method: 'PUT', headers: { cookie }, body: JPEG });
    for (const bad of [{ x: -0.1, y: 0.5 }, { x: 0.5, y: 1.0001 }, { x: 2, y: 0.5 }, { x: 'abc', y: 0.5 }, { x: [0.2], y: 0.5 }, { x: true, y: 0.5 }, { x: {}, y: 0.5 }, { x: 0.5, y: 'NaN' }, { x: 0.5, y: 1e9 }]) {
      assert.equal((await putFocus(srv, cookie, r.id, bad)).status, 400, JSON.stringify(bad));
    }
    for (const q of ['fx=-1', 'fx=1.5', 'fy=abc', 'fx=0.5&fy=7']) {
      assert.equal((await fetch(`${srv.base}/admin/api/recipes/${r.id}/image?${q}`, { method: 'PUT', headers: { cookie }, body: PNG })).status, 400, q);
    }
    const c = await catalogRecipe(srv, r.id);
    assert.equal(c.imageFocusX, 0.3);
    assert.equal(c.imageFocusY, 0.4);
    assert.match(c.imageUrl, /\.jpg$/, 'the picture was not replaced by a refused request either');
  } finally { await srv.stop(); }
});

test('moving the framing needs the admin login, a recipe, and a picture', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    const noLogin = await fetch(`${srv.base}/admin/api/recipes/${r.id}/image/focus`, { method: 'PUT', headers: { 'content-type': 'application/json' }, body: '{"x":0.1,"y":0.1}' });
    assert.equal(noLogin.status, 401);
    assert.equal((await putFocus(srv, cookie, r.id, { x: 0.1, y: 0.1 })).status, 404, 'a recipe without a picture has nothing to frame');
    assert.equal((await putFocus(srv, cookie, 99999, { x: 0.1, y: 0.1 })).status, 404);
    await putImage(srv, cookie, r.id, JPEG);
    assert.equal((await fetch(`${srv.base}/admin/api/recipes/${r.id}/image/focus`, { method: 'POST', headers: { cookie } })).status, 404, 'only PUT');
    assert.equal((await fetch(`${srv.base}/admin/api/recipes/${r.id}/image/other`, { method: 'PUT', headers: { cookie }, body: JPEG })).status, 404);
  } finally { await srv.stop(); }
});

test('a server that already holds pictures from before the framing existed is upgraded when it starts', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'rucek-upgrade-'));
  const dbFile = path.join(dir, 'old.db');
  const { DatabaseSync } = require('node:sqlite');
  const old = new DatabaseSync(dbFile);
  // exactly the table as the previous version created it: no framing columns
  old.exec(`CREATE TABLE recipe_images (recipe_id INTEGER PRIMARY KEY, mime TEXT NOT NULL, sha TEXT NOT NULL, size INTEGER NOT NULL, bytes BLOB NOT NULL, updated_at INTEGER NOT NULL);`);
  old.close();
  const srv = await startServer({ DB_PATH: dbFile });
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie);
    const put = await fetch(`${srv.base}/admin/api/recipes/${r.id}/image?fx=0.2&fy=0.9`, { method: 'PUT', headers: { cookie }, body: JPEG });
    assert.equal(put.status, 200);
    const c = await catalogRecipe(srv, r.id);
    assert.equal(c.imageFocusX, 0.2);
    assert.equal(c.imageFocusY, 0.9);
  } finally { await srv.stop(); fs.rmSync(dir, { recursive: true, force: true }); }
});

// ---------- admin: ingredient categories, ingredient review, recipe review ----------

async function adm(srv, cookie, method, p, body) {
  const res = await fetch(srv.base + '/admin/api/' + p, {
    method, headers: { cookie, ...(body !== undefined ? { 'content-type': 'application/json' } : {}) }, body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  return { status: res.status, body: await res.json().catch(() => null) };
}
const addIngredient = (srv, cookie, name, category = 'ZACINI', defaultUnit = 'GRAM') => adm(srv, cookie, 'POST', 'ingredients', { name, category, defaultUnit });
const catalogOf = async (srv, since = 0) => (await call(srv, 'GET', '/api/catalog?since=' + since)).body;
const findIngredient = async (srv, cookie, name) => (await adm(srv, cookie, 'GET', 'ingredients')).body.find((i) => i.name === name);

test('the category list holds the 13 built-in categories with their ingredient counts, and only an admin may see or change it', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const list = (await adm(srv, cookie, 'GET', 'ingredient-categories')).body;
    assert.equal(list.length, 13);
    assert.ok(list.every((c) => c.builtin && c.key === c.appGroup));
    assert.equal(list.find((c) => c.key === 'DRUGO').label, 'Друго');
    assert.ok(list.find((c) => c.key === 'ZACINI').count > 0, 'the built-in ingredient list is seeded, so spices are counted');
    assert.equal((await call(srv, 'GET', '/admin/api/ingredient-categories')).status, 401);
    assert.equal((await fetch(srv.base + '/admin/api/ingredient-categories', { method: 'POST', headers: { 'content-type': 'application/json' }, body: '{"label":"X","appGroup":"DRUGO"}' })).status, 401);
    const meta = (await adm(srv, cookie, 'GET', 'meta')).body;
    assert.equal(meta.ingredientCategories.ZACINI, 'Зачини');
    assert.equal(meta.ingredientCategoryList.length, 13);
  } finally { await srv.stop(); }
});

test('an own category needs a name and one of the built-in categories to appear under in the app; names must be new', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const ok = await adm(srv, cookie, 'POST', 'ingredient-categories', { label: '  сирења ', appGroup: 'MLECNI_PROIZVODI' });
    assert.equal(ok.status, 201);
    assert.deepEqual([ok.body.label, ok.body.appGroup, ok.body.builtin, ok.body.count], ['Сирења', 'MLECNI_PROIZVODI', false, 0]);
    assert.match(ok.body.key, /^C\d+$/);
    const keys = (await adm(srv, cookie, 'GET', 'ingredient-categories')).body.map((c) => c.key);
    assert.equal(keys.length, 14);
    assert.equal(keys[keys.length - 1], ok.body.key, 'own categories come after the built-in ones');

    for (const bad of [
      { label: '', appGroup: 'DRUGO' }, { label: '   ', appGroup: 'DRUGO' }, { label: 'а'.repeat(41), appGroup: 'DRUGO' }, { appGroup: 'DRUGO' },
      { label: 'Нова', appGroup: 'NE_POSTOI' }, { label: 'Нова', appGroup: ok.body.key }, { label: 'Нова' },
    ]) assert.equal((await adm(srv, cookie, 'POST', 'ingredient-categories', bad)).status, 400, JSON.stringify(bad));
    for (const dup of ['Сирења', 'СИРЕЊА', ' сирења ', 'Зачини', 'друго']) {
      assert.equal((await adm(srv, cookie, 'POST', 'ingredient-categories', { label: dup, appGroup: 'DRUGO' })).status, 409, dup);
    }
    assert.equal((await adm(srv, cookie, 'GET', 'ingredient-categories')).body.length, 14, 'nothing was added by the refused ones');
  } finally { await srv.stop(); }
});

test('an ingredient can be put in an own category; phones are told the built-in group it appears under, never the own key', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const cat = (await adm(srv, cookie, 'POST', 'ingredient-categories', { label: 'Сирења', appGroup: 'MLECNI_PROIZVODI' })).body;
    assert.equal((await addIngredient(srv, cookie, 'Бело сирење', cat.key, 'GRAM')).status, 201);
    assert.equal((await addIngredient(srv, cookie, 'Нешто', 'NE_POSTOI')).status, 400);

    const admin = await findIngredient(srv, cookie, 'Бело сирење');
    assert.equal(admin.category, cat.key, 'the admin sees the real category');
    assert.equal(admin.appCategory, 'MLECNI_PROIZVODI');
    const phone = (await catalogOf(srv)).ingredients.find((i) => i.name === 'Бело сирење');
    assert.equal(phone.category, 'MLECNI_PROIZVODI', 'the app only knows its built-in categories');
    assert.ok(!JSON.stringify(await catalogOf(srv)).includes(cat.key + '"'), 'the own key never reaches the app');
    assert.equal((await adm(srv, cookie, 'GET', 'ingredient-categories')).body.find((c) => c.key === cat.key).count, 1);
  } finally { await srv.stop(); }
});

test('an own category can be renamed or moved to another app group (phones re-fetch its ingredients); built-in ones cannot be changed', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const cat = (await adm(srv, cookie, 'POST', 'ingredient-categories', { label: 'Сирења', appGroup: 'MLECNI_PROIZVODI' })).body;
    await addIngredient(srv, cookie, 'Бело сирење', cat.key);
    const t0 = (await catalogOf(srv)).serverTime;
    await new Promise((r) => setTimeout(r, 5));

    const renamed = await adm(srv, cookie, 'PUT', 'ingredient-categories/' + cat.key, { label: 'Сирења и кашкавал', appGroup: 'MLECNI_PROIZVODI' });
    assert.equal(renamed.body.label, 'Сирења и кашкавал');
    assert.equal((await catalogOf(srv, t0)).ingredients.length, 0, 'only a new name: phones have nothing new to fetch');

    const moved = await adm(srv, cookie, 'PUT', 'ingredient-categories/' + cat.key, { label: 'Сирења и кашкавал', appGroup: 'DRUGO' });
    assert.equal(moved.body.appGroup, 'DRUGO');
    assert.equal(moved.body.count, 1);
    const fetched = (await catalogOf(srv, t0)).ingredients;
    assert.deepEqual(fetched.map((i) => [i.name, i.category]), [['Бело сирење', 'DRUGO']]);

    assert.equal((await adm(srv, cookie, 'PUT', 'ingredient-categories/ZACINI', { label: 'Нешто', appGroup: 'DRUGO' })).status, 400);
    assert.equal((await adm(srv, cookie, 'PUT', 'ingredient-categories/C99', { label: 'Нешто', appGroup: 'DRUGO' })).status, 404);
    assert.equal((await adm(srv, cookie, 'PUT', 'ingredient-categories/' + cat.key, { label: 'Зачини', appGroup: 'DRUGO' })).status, 409);
    assert.equal((await adm(srv, cookie, 'PUT', 'ingredient-categories/' + cat.key, { label: '', appGroup: 'DRUGO' })).status, 400);
    assert.equal((await adm(srv, cookie, 'PUT', 'ingredient-categories/' + cat.key, { label: 'Ок', appGroup: cat.key })).status, 400);
    assert.equal((await adm(srv, cookie, 'GET', 'ingredient-categories')).body.find((c) => c.key === cat.key).label, 'Сирења и кашкавал', 'refused changes left it as it was');
  } finally { await srv.stop(); }
});

test('deleting an own category: built-in ones are protected, ingredients in it must be moved, an empty one just goes', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    assert.equal((await adm(srv, cookie, 'DELETE', 'ingredient-categories/ZACINI')).status, 400);
    assert.equal((await adm(srv, cookie, 'DELETE', 'ingredient-categories/C99')).status, 404);

    const empty = (await adm(srv, cookie, 'POST', 'ingredient-categories', { label: 'Празна', appGroup: 'DRUGO' })).body;
    assert.equal((await adm(srv, cookie, 'DELETE', 'ingredient-categories/' + empty.key)).status, 200);
    assert.ok(!(await adm(srv, cookie, 'GET', 'ingredient-categories')).body.some((c) => c.key === empty.key));

    const cat = (await adm(srv, cookie, 'POST', 'ingredient-categories', { label: 'Сирења', appGroup: 'MLECNI_PROIZVODI' })).body;
    await addIngredient(srv, cookie, 'Бело сирење', cat.key);
    await addIngredient(srv, cookie, 'Тестен кашкавал', cat.key);
    const refused = await adm(srv, cookie, 'DELETE', 'ingredient-categories/' + cat.key);
    assert.equal(refused.status, 409);
    assert.equal(refused.body.count, 2);
    assert.equal((await adm(srv, cookie, 'DELETE', `ingredient-categories/${cat.key}?moveTo=${cat.key}`)).status, 400);
    assert.equal((await adm(srv, cookie, 'DELETE', `ingredient-categories/${cat.key}?moveTo=NE_POSTOI`)).status, 400);
    assert.ok((await adm(srv, cookie, 'GET', 'ingredient-categories')).body.some((c) => c.key === cat.key), 'still there after the refused ones');

    const t0 = (await catalogOf(srv)).serverTime;
    await new Promise((r) => setTimeout(r, 5));
    const done = await adm(srv, cookie, 'DELETE', `ingredient-categories/${cat.key}?moveTo=MLECNI_PROIZVODI`);
    assert.deepEqual(done.body, { ok: true, moved: 2 });
    assert.equal((await findIngredient(srv, cookie, 'Тестен кашкавал')).category, 'MLECNI_PROIZVODI');
    assert.equal((await catalogOf(srv, t0)).ingredients.length, 2, 'phones fetch the moved ingredients');
    assert.ok(!(await adm(srv, cookie, 'GET', 'ingredient-categories')).body.some((c) => c.key === cat.key));
  } finally { await srv.stop(); }
});

test('a deleted ingredient never blocks deleting its category, and the category key never dangles', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const cat = (await adm(srv, cookie, 'POST', 'ingredient-categories', { label: 'Времена', appGroup: 'ZACINI' })).body;
    const made = (await addIngredient(srv, cookie, 'Само за бришење', cat.key)).body;
    await adm(srv, cookie, 'DELETE', 'ingredients/' + made.id);
    assert.equal((await adm(srv, cookie, 'DELETE', 'ingredient-categories/' + cat.key)).status, 200, 'no live ingredient uses it');
    // adding the same name again revives it, and it must be given a category that exists
    assert.equal((await addIngredient(srv, cookie, 'Само за бришење', cat.key)).status, 400);
    assert.equal((await addIngredient(srv, cookie, 'Само за бришење', 'ZACINI')).status, 201);
  } finally { await srv.stop(); }
});

test('many ingredients can be moved to a category at once: only the ones that change are touched, and bad requests change nothing', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const a = (await addIngredient(srv, cookie, 'Првa', 'DRUGO')).body;
    const b = (await addIngredient(srv, cookie, 'Втора', 'ZACINI')).body;
    const c = (await addIngredient(srv, cookie, 'Трета', 'DRUGO')).body;
    await adm(srv, cookie, 'DELETE', 'ingredients/' + c.id);
    const t0 = (await catalogOf(srv)).serverTime;
    await new Promise((r) => setTimeout(r, 5));

    const res = await adm(srv, cookie, 'PUT', 'ingredients/bulk-category', { ids: [a.id, b.id, c.id], category: 'ZACINI' });
    assert.deepEqual(res.body, { moved: 1 }, 'b already was a spice and c is deleted');
    assert.equal((await findIngredient(srv, cookie, 'Првa')).category, 'ZACINI');
    assert.deepEqual((await catalogOf(srv, t0)).ingredients.filter((i) => !i.deleted).map((i) => i.name), ['Првa']);

    // two that really change, then the same again: exactly 2, then exactly 0
    const d = (await addIngredient(srv, cookie, 'Четврта', 'DRUGO')).body;
    const e = (await addIngredient(srv, cookie, 'Петта', 'DRUGO')).body;
    assert.deepEqual((await adm(srv, cookie, 'PUT', 'ingredients/bulk-category', { ids: [d.id, e.id, b.id], category: 'OVOSJE' })).body, { moved: 3 });
    assert.deepEqual((await adm(srv, cookie, 'PUT', 'ingredients/bulk-category', { ids: [d.id, e.id], category: 'OVOSJE' })).body, { moved: 0 }, 'already there: nothing moves');

    for (const bad of [{ ids: [], category: 'ZACINI' }, { ids: 'x', category: 'ZACINI' }, { ids: [1.5], category: 'ZACINI' }, { ids: ['1'], category: 'ZACINI' },
      { ids: [a.id], category: 'NE_POSTOI' }, { ids: [a.id] }, { ids: Array.from({ length: 501 }, (_, i) => i + 1), category: 'ZACINI' }]) {
      assert.equal((await adm(srv, cookie, 'PUT', 'ingredients/bulk-category', bad)).status, 400, JSON.stringify(bad).slice(0, 60));
    }
    assert.equal((await fetch(srv.base + '/admin/api/ingredients/bulk-category', { method: 'PUT', headers: { 'content-type': 'application/json' }, body: '{}' })).status, 401);
    assert.equal((await adm(srv, cookie, 'GET', 'ingredients/bulk-category')).status, 404, 'only PUT');
  } finally { await srv.stop(); }
});

test('the admin ingredient list says how many recipes use each one (names compared ignoring letter case) and marks the ones with no category', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    await addIngredient(srv, cookie, 'Тестна паста', 'ZITARICI_I_TESTENINI');
    await addIngredient(srv, cookie, 'Без категорија', 'DRUGO');
    for (const [name, lines] of [['Р1', [{ name: 'тестна ПАСТА', quantity: 1, unit: 'GRAM' }]], ['Р2', [{ name: 'Тестна паста', quantity: 2, unit: 'GRAM' }, { name: 'Тестна паста', quantity: 3, unit: 'GRAM' }]]]) {
      await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name, ingredients: lines });
    }
    const gone = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name: 'Р3 избришан', ingredients: [{ name: 'Тестна паста', quantity: 1, unit: 'GRAM' }] })).body;
    await adm(srv, cookie, 'DELETE', 'recipes/' + gone.id);

    const paste = await findIngredient(srv, cookie, 'Тестна паста');
    assert.equal(paste.recipeCount, 2, 'two recipes (a recipe using it twice counts once, a deleted recipe not at all)');
    assert.equal(paste.noCategory, false);
    assert.equal(paste.appCategory, 'ZITARICI_I_TESTENINI');
    const bare = await findIngredient(srv, cookie, 'Без категорија');
    assert.equal(bare.noCategory, true);
    assert.equal(bare.recipeCount, 0);
    assert.equal((await adm(srv, cookie, 'GET', 'ingredients')).body.every((i) => typeof i.recipeCount === 'number' && typeof i.noCategory === 'boolean'), true);
  } finally { await srv.stop(); }
});

test('what the recipes use but the ingredient list lacks is listed, most used first, with a sensible unit; adding names takes them off the list', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    await addIngredient(srv, cookie, 'Има ја', 'DRUGO');
    const line = (name, unit, quantity = 1) => ({ name, quantity, unit });
    await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name: 'Супа од зеленчук', ingredients: [line('има ја', 'GRAM'), line('Тестен магдонос', 'PIECE'), line('Тестен црвен пипер', 'TEASPOON'), line('Тестен кромид', 'HEAD', 2)] });
    await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name: 'Салата', ingredients: [line('тестен магдонос', 'PIECE'), line('Тестен кромид', 'HEAD'), line('Тестен лук', 'CLOVE'), line('Тестна вода', 'LITER')] });
    const gone = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name: 'Избришан', ingredients: [line('Само во избришан', 'GRAM')] })).body;
    await adm(srv, cookie, 'DELETE', 'recipes/' + gone.id);

    const missing = (await adm(srv, cookie, 'GET', 'ingredients/missing')).body;
    assert.deepEqual(missing.map((m) => m.name), ['Тестен кромид', 'Тестен магдонос', 'Тестен лук', 'Тестен црвен пипер', 'Тестна вода'],
      'most used first, then by name; known names and names only in a deleted recipe are left out');
    const by = Object.fromEntries(missing.map((m) => [m.name, m]));
    assert.equal(by['Тестен кромид'].recipeCount, 2);
    assert.equal(by['Тестен кромид'].suggestedUnit, 'PIECE', 'a head of onion is counted in pieces in the pantry');
    assert.equal(by['Тестен црвен пипер'].suggestedUnit, 'GRAM', 'a spoonful is not a pantry unit');
    assert.equal(by['Тестен лук'].suggestedUnit, 'PIECE');
    assert.equal(by['Тестна вода'].suggestedUnit, 'LITER');
    assert.deepEqual(by['Тестен кромид'].examples.sort(), ['Салата', 'Супа од зеленчук']);

    const added = await adm(srv, cookie, 'POST', 'ingredients/bulk-add', {
      category: 'ZELENCUK', items: [{ name: 'тестен кромид', defaultUnit: 'PIECE' }, { name: 'Тестен магдонос', defaultUnit: 'PIECE' }, { name: 'Има ја', defaultUnit: 'GRAM' }, { name: '', defaultUnit: 'GRAM' }, { name: 'Лош', defaultUnit: 'NE_POSTOI' }],
    });
    assert.deepEqual(added.body, { added: 2, skipped: 3 }, 'the existing name, the empty name and the bad unit are skipped');
    assert.equal((await findIngredient(srv, cookie, 'Тестен кромид')).category, 'ZELENCUK');
    assert.deepEqual((await adm(srv, cookie, 'GET', 'ingredients/missing')).body.map((m) => m.name), ['Тестен лук', 'Тестен црвен пипер', 'Тестна вода']);

    for (const bad of [{ items: [], category: 'ZELENCUK' }, { items: 'x', category: 'ZELENCUK' }, { items: [{ name: 'А', defaultUnit: 'GRAM' }], category: 'NE_POSTOI' }, { items: Array.from({ length: 501 }, () => ({ name: 'А', defaultUnit: 'GRAM' })), category: 'ZELENCUK' }]) {
      assert.equal((await adm(srv, cookie, 'POST', 'ingredients/bulk-add', bad)).status, 400);
    }
    assert.equal((await call(srv, 'GET', '/admin/api/ingredients/missing')).status, 401);
  } finally { await srv.stop(); }
});

test('recipes in the admin list carry a checked mark and the problems found; marking a recipe checked is admin-only and invisible to phones', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = await newRecipe(srv, cookie, 'За проверка');
    const bare = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name: 'Без ништо', category: null, prepTimeMinutes: 0, cookTimeMinutes: 0, instructionSteps: [] })).body;
    const list = (await adm(srv, cookie, 'GET', 'recipes')).body;
    const mine = list.find((x) => x.id === r.id);
    assert.equal(mine.reviewed, false);
    assert.deepEqual(mine.problems.map((p) => p.code).sort(), ['NO_PICTURE', 'UNKNOWN_INGREDIENT'], 'the test recipe uses "Паста", which is not in the ingredient list');
    assert.deepEqual(list.find((x) => x.id === bare.id).problems.map((p) => p.code).sort(), ['NO_CATEGORY', 'NO_PICTURE', 'NO_STEPS', 'NO_TIME', 'UNKNOWN_INGREDIENT']);

    await addIngredient(srv, cookie, 'Паста', 'ZITARICI_I_TESTENINI');
    await putImage(srv, cookie, r.id, JPEG);
    assert.deepEqual((await adm(srv, cookie, 'GET', 'recipes')).body.find((x) => x.id === r.id).problems, [], 'adding the ingredient and a picture clears them');

    const t0 = (await catalogOf(srv)).serverTime;
    const stampBefore = (await adm(srv, cookie, 'GET', 'recipes')).body.find((x) => x.id === r.id).updatedAt;
    await new Promise((x) => setTimeout(x, 5));
    assert.deepEqual((await adm(srv, cookie, 'PUT', `recipes/${r.id}/reviewed`, { reviewed: true })).body, { id: r.id, reviewed: true });
    assert.equal((await adm(srv, cookie, 'GET', 'recipes')).body.find((x) => x.id === r.id).updatedAt, stampBefore, 'the recipe itself is unchanged: its change stamp stays');
    assert.equal((await adm(srv, cookie, 'GET', 'recipes')).body.find((x) => x.id === r.id).reviewed, true);
    assert.equal((await catalogOf(srv, t0)).recipes.length, 0, 'a checked mark gives phones nothing to fetch');
    const phone = (await catalogOf(srv)).recipes.find((x) => x.id === r.id);
    assert.ok(!('reviewed' in phone) && !('problems' in phone), 'and the public catalog does not carry it');
    assert.equal((await adm(srv, cookie, 'PUT', `recipes/${r.id}/reviewed`, { reviewed: false })).body.reviewed, false);

    assert.equal((await adm(srv, cookie, 'PUT', `recipes/${r.id}/reviewed`, { reviewed: 'yes' })).status, 400);
    assert.equal((await adm(srv, cookie, 'PUT', `recipes/${r.id}/reviewed`, {})).status, 400);
    assert.equal((await adm(srv, cookie, 'PUT', 'recipes/99999/reviewed', { reviewed: true })).status, 404);
    assert.equal((await adm(srv, cookie, 'GET', `recipes/${r.id}/reviewed`)).status, 404, 'only PUT');
    const noLogin = await fetch(`${srv.base}/admin/api/recipes/${r.id}/reviewed`, { method: 'PUT', headers: { 'content-type': 'application/json' }, body: '{"reviewed":true}' });
    assert.equal(noLogin.status, 401);
    await adm(srv, cookie, 'DELETE', 'recipes/' + bare.id);
    assert.equal((await adm(srv, cookie, 'PUT', `recipes/${bare.id}/reviewed`, { reviewed: true })).status, 404, 'a deleted recipe cannot be marked');
  } finally { await srv.stop(); }
});

test('a database from before categories and the checked mark is upgraded when the server starts, with its ingredients kept', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'rucek-upgrade2-'));
  const dbFile = path.join(dir, 'old.db');
  const { DatabaseSync } = require('node:sqlite');
  const old = new DatabaseSync(dbFile);
  old.exec(`
    CREATE TABLE ingredients (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, name_key TEXT NOT NULL UNIQUE, category TEXT NOT NULL, default_unit TEXT NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL);
    CREATE TABLE recipes (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, description TEXT, servings INTEGER NOT NULL DEFAULT 3, prep_minutes INTEGER NOT NULL DEFAULT 0, cook_minutes INTEGER NOT NULL DEFAULT 0, category TEXT, tags TEXT NOT NULL DEFAULT '[]', steps TEXT NOT NULL DEFAULT '[]', notes TEXT, deleted INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL);
    INSERT INTO ingredients (name, name_key, category, default_unit, updated_at) VALUES ('Старо', 'старо', 'ZACINI', 'GRAM', 1);
    INSERT INTO recipes (name, category, updated_at) VALUES ('Стар рецепт', 'PASTA', 1);
  `);
  old.close();
  const srv = await startServer({ DB_PATH: dbFile });
  try {
    const cookie = await adminCookie(srv);
    assert.equal((await adm(srv, cookie, 'GET', 'ingredient-categories')).body.length, 13);
    assert.equal((await findIngredient(srv, cookie, 'Старо')).category, 'ZACINI');
    const rec = (await adm(srv, cookie, 'GET', 'recipes')).body.find((x) => x.name === 'Стар рецепт');
    assert.equal(rec.reviewed, false);
    assert.equal((await adm(srv, cookie, 'PUT', `recipes/${rec.id}/reviewed`, { reviewed: true })).status, 200);
  } finally { await srv.stop(); fs.rmSync(dir, { recursive: true, force: true }); }
});

// ---------- publishing: which recipes phones may see ----------

const liveIds = async (srv) => (await catalogOf(srv)).recipes.filter((r) => !r.deleted).map((r) => r.id);
const withName = (name, extra = {}) => ({ ...RECIPE, name, ...extra });

test('a new recipe starts hidden unless it is published on purpose; the admin list says which is which', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const draft = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name: 'Нацрт', visible: undefined })).body;
    const published = (await adm(srv, cookie, 'POST', 'recipes', withName('Објавен', { visible: true }))).body;
    const list = (await adm(srv, cookie, 'GET', 'recipes')).body;
    assert.equal(list.find((r) => r.id === draft.id).visible, false);
    assert.equal(list.find((r) => r.id === published.id).visible, true);
    assert.deepEqual(await liveIds(srv), [published.id], 'phones see only the published one');
    assert.equal((await adm(srv, cookie, 'POST', 'recipes', withName('Лош', { visible: 'yes' }))).status, 400);
    assert.equal((await adm(srv, cookie, 'POST', 'recipes', withName('Лош', { visible: 1 }))).status, 400);
  } finally { await srv.stop(); }
});

test('a recipe the admin deletes also reaches phones only as a bare "deleted" note, so its text does not stay public', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = (await adm(srv, cookie, 'POST', 'recipes', withName('Избришан тајен рецепт', { visible: true, description: 'тајно описание' }))).body;
    assert.equal((await catalogOf(srv)).recipes.find((x) => x.id === r.id).name, 'Избришан тајен рецепт', 'while it exists, phones get it in full');
    await adm(srv, cookie, 'DELETE', 'recipes/' + r.id);
    const note = (await catalogOf(srv)).recipes.find((x) => x.id === r.id);
    assert.deepEqual(Object.keys(note).sort(), ['deleted', 'id', 'locked', 'updatedAt']);
    assert.equal(note.deleted, true);
    const text = JSON.stringify(await catalogOf(srv));
    for (const secret of ['Избришан тајен рецепт', 'тајно описание', 'сецкај', 'Паста']) assert.ok(!text.includes(secret), `"${secret}" must not stay in the catalog`);
  } finally { await srv.stop(); }
});

test('a hidden recipe reaches phones only as a bare "deleted" note that reveals nothing about it', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = (await adm(srv, cookie, 'POST', 'recipes', withName('Тајниот рецепт на баба', { visible: false, description: 'многу тајни', notes: 'тајна белешка' }))).body;
    const note = (await catalogOf(srv)).recipes.find((x) => x.id === r.id);
    assert.deepEqual(Object.keys(note).sort(), ['deleted', 'id', 'locked', 'updatedAt']);
    assert.equal(note.deleted, true);
    const text = JSON.stringify(await catalogOf(srv));
    for (const secret of ['Тајниот рецепт на баба', 'многу тајни', 'тајна белешка', 'сецкај', 'Паста']) assert.ok(!text.includes(secret), `"${secret}" must not be in the catalog`);
    // the same with the locked view
  } finally { await srv.stop(); }
  const locked = await startServer({ CATALOG_LOCKED: '1' });
  try {
    const cookie = await adminCookie(locked);
    const r = (await adm(locked, cookie, 'POST', 'recipes', withName('Скриен во заклучен', { visible: false }))).body;
    const note = (await catalogOf(locked)).recipes.find((x) => x.id === r.id);
    assert.deepEqual(Object.keys(note).sort(), ['deleted', 'id', 'locked', 'updatedAt']);
  } finally { await locked.stop(); }
});

test('publishing a recipe sends it to phones, withdrawing it sends the "deleted" note, and doing nothing changes nothing', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = (await adm(srv, cookie, 'POST', 'recipes', withName('Ќе го објавам', { visible: false }))).body;
    const t0 = (await catalogOf(srv)).serverTime;
    await new Promise((x) => setTimeout(x, 5));

    assert.deepEqual((await adm(srv, cookie, 'PUT', `recipes/${r.id}/visible`, { visible: true })).body, { id: r.id, visible: true });
    const full = (await catalogOf(srv, t0)).recipes;
    assert.deepEqual(full.map((x) => [x.id, x.deleted, x.name]), [[r.id, false, 'Ќе го објавам']], 'phones fetch the whole recipe now');
    assert.equal(full[0].ingredients.length, 1);

    const t1 = (await catalogOf(srv)).serverTime;
    await new Promise((x) => setTimeout(x, 5));
    await adm(srv, cookie, 'PUT', `recipes/${r.id}/visible`, { visible: true });
    assert.equal((await catalogOf(srv, t1)).recipes.length, 0, 'publishing something already published gives phones nothing new');

    assert.equal((await adm(srv, cookie, 'PUT', `recipes/${r.id}/visible`, { visible: false })).body.visible, false);
    const gone = (await catalogOf(srv, t1)).recipes;
    assert.deepEqual(gone.map((x) => [x.id, x.deleted]), [[r.id, true]], 'withdrawn: phones are told to drop it');

    assert.equal((await adm(srv, cookie, 'PUT', `recipes/${r.id}/visible`, { visible: 'да' })).status, 400);
    assert.equal((await adm(srv, cookie, 'PUT', `recipes/${r.id}/visible`, {})).status, 400);
    assert.equal((await adm(srv, cookie, 'PUT', 'recipes/99999/visible', { visible: true })).status, 404);
    assert.equal((await adm(srv, cookie, 'GET', `recipes/${r.id}/visible`)).status, 404, 'only PUT');
    const noLogin = await fetch(`${srv.base}/admin/api/recipes/${r.id}/visible`, { method: 'PUT', headers: { 'content-type': 'application/json' }, body: '{"visible":true}' });
    assert.equal(noLogin.status, 401);
    await adm(srv, cookie, 'DELETE', 'recipes/' + r.id);
    assert.equal((await adm(srv, cookie, 'PUT', `recipes/${r.id}/visible`, { visible: true })).status, 404, 'a deleted recipe cannot be published');
  } finally { await srv.stop(); }
});

test('editing a recipe keeps whether it is published unless the edit says otherwise', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = (await adm(srv, cookie, 'POST', 'recipes', withName('Мое', { visible: true }))).body;
    const edit = (extra) => adm(srv, cookie, 'PUT', 'recipes/' + r.id, { ...RECIPE, name: 'Мое сменето', visible: undefined, ...extra });
    assert.equal((await edit({})).status, 200);
    assert.equal((await adm(srv, cookie, 'GET', 'recipes')).body.find((x) => x.id === r.id).visible, true, 'an edit that does not mention it keeps it published');
    assert.deepEqual(await liveIds(srv), [r.id]);
    await edit({ visible: false });
    assert.equal((await adm(srv, cookie, 'GET', 'recipes')).body.find((x) => x.id === r.id).visible, false);
    assert.deepEqual(await liveIds(srv), []);
    await edit({ visible: true });
    assert.deepEqual(await liveIds(srv), [r.id]);
    assert.equal((await edit({ visible: 'x' })).status, 400);
  } finally { await srv.stop(); }
});

test('many recipes can be published or withdrawn at once; only real changes count, and bad requests change nothing', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const a = (await adm(srv, cookie, 'POST', 'recipes', withName('А', { visible: false }))).body;
    const b = (await adm(srv, cookie, 'POST', 'recipes', withName('Б', { visible: true }))).body;
    const c = (await adm(srv, cookie, 'POST', 'recipes', withName('В', { visible: false }))).body;
    const gone = (await adm(srv, cookie, 'POST', 'recipes', withName('Г', { visible: false }))).body;
    await adm(srv, cookie, 'DELETE', 'recipes/' + gone.id);

    assert.deepEqual((await adm(srv, cookie, 'PUT', 'recipes/bulk-visible', { ids: [a.id, b.id, c.id, gone.id], visible: true })).body, { changed: 2 }, 'Б was already published and Г is deleted');
    assert.deepEqual((await liveIds(srv)).sort(), [a.id, b.id, c.id]);
    assert.deepEqual((await adm(srv, cookie, 'PUT', 'recipes/bulk-visible', { ids: [a.id, b.id, c.id], visible: true })).body, { changed: 0 });
    assert.deepEqual((await adm(srv, cookie, 'PUT', 'recipes/bulk-visible', { ids: [a.id, c.id], visible: false })).body, { changed: 2 });
    assert.deepEqual(await liveIds(srv), [b.id]);

    for (const bad of [{ ids: [], visible: true }, { ids: 'x', visible: true }, { ids: [1.5], visible: true }, { ids: ['1'], visible: true }, { ids: [a.id] },
      { ids: [a.id], visible: 'true' }, { ids: Array.from({ length: 501 }, (_, i) => i + 1), visible: true }]) {
      assert.equal((await adm(srv, cookie, 'PUT', 'recipes/bulk-visible', bad)).status, 400, JSON.stringify(bad).slice(0, 60));
    }
    assert.deepEqual(await liveIds(srv), [b.id], 'the refused requests changed nothing');
    assert.equal((await fetch(srv.base + '/admin/api/recipes/bulk-visible', { method: 'PUT', headers: { 'content-type': 'application/json' }, body: '{}' })).status, 401);
    assert.equal((await adm(srv, cookie, 'GET', 'recipes/bulk-visible')).status, 404, 'only PUT');
  } finally { await srv.stop(); }
});

test('the picture of a hidden recipe is not served to the public, but the admin can still set it; it appears when the recipe is published', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const r = (await adm(srv, cookie, 'POST', 'recipes', withName('Скриен со слика', { visible: false }))).body;
    const put = await putImage(srv, cookie, r.id, JPEG);
    assert.equal(put.status, 200, 'the admin can add a picture before publishing');
    const url = (await put.json()).imageUrl;
    assert.equal((await fetch(srv.base + url)).status, 404, 'but the public cannot fetch it while the recipe is hidden');
    assert.equal((await adm(srv, cookie, 'GET', 'recipes')).body.find((x) => x.id === r.id).imageUrl, url, 'the admin list still shows it');
    await adm(srv, cookie, 'PUT', `recipes/${r.id}/visible`, { visible: true });
    assert.equal((await fetch(srv.base + url)).status, 200);
    await adm(srv, cookie, 'PUT', `recipes/${r.id}/visible`, { visible: false });
    assert.equal((await fetch(srv.base + url)).status, 404, 'withdrawn again: gone again');
  } finally { await srv.stop(); }
});

test('a database from before publishing starts with every existing recipe hidden, and phones are told to drop them', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'rucek-upgrade3-'));
  const dbFile = path.join(dir, 'old.db');
  const { DatabaseSync } = require('node:sqlite');
  const old = new DatabaseSync(dbFile);
  old.exec(`
    CREATE TABLE recipes (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, description TEXT, servings INTEGER NOT NULL DEFAULT 3, prep_minutes INTEGER NOT NULL DEFAULT 0, cook_minutes INTEGER NOT NULL DEFAULT 0, category TEXT, tags TEXT NOT NULL DEFAULT '[]', steps TEXT NOT NULL DEFAULT '[]', notes TEXT, deleted INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL, reviewed INTEGER NOT NULL DEFAULT 0);
    CREATE TABLE recipe_ingredients (id INTEGER PRIMARY KEY AUTOINCREMENT, recipe_id INTEGER NOT NULL REFERENCES recipes(id) ON DELETE CASCADE, name TEXT NOT NULL, quantity REAL NOT NULL, unit TEXT NOT NULL, notes TEXT, sort_order INTEGER NOT NULL DEFAULT 0);
    INSERT INTO recipes (name, category, updated_at) VALUES ('Стар еден', 'PASTA', 5), ('Стар два', 'PASTA', 5);
    INSERT INTO recipes (name, category, updated_at, deleted) VALUES ('Избришан', 'PASTA', 5, 1);
  `);
  old.close();
  const srv = await startServer({ DB_PATH: dbFile });
  try {
    const cookie = await adminCookie(srv);
    const list = (await adm(srv, cookie, 'GET', 'recipes')).body;
    assert.deepEqual(list.map((r) => [r.name, r.visible]), [['Стар два', false], ['Стар еден', false]]);
    const since = await catalogOf(srv, 6);
    assert.deepEqual(since.recipes.map((r) => [r.deleted, Object.keys(r).length]).sort(), [[true, 4], [true, 4]], 'a phone that has them is told to drop both (and nothing else about them)');
    assert.equal((await adm(srv, cookie, 'PUT', 'recipes/bulk-visible', { ids: list.map((r) => r.id), visible: true })).body.changed, 2);
    assert.equal((await liveIds(srv)).length, 2);
  } finally { await srv.stop(); fs.rmSync(dir, { recursive: true, force: true }); }
});

// ---------- suggested recipes: the admin inbox ----------

test('the app endpoint for suggestions needs a sign-in token (401), or answers 503 while accounts are off', async () => {
  const on = await startServer({ FIREBASE_PROJECT_ID: 'test-project' });
  try {
    assert.equal((await call(on, 'POST', '/api/suggestions')).status, 401);
    assert.equal((await call(on, 'POST', '/api/suggestions', { authorization: 'Bearer not-a-jwt' })).status, 401);
    assert.equal((await call(on, 'GET', '/api/suggestions')).status, 404, 'only POST');
  } finally { await on.stop(); }
  const off = await startServer();
  try { assert.equal((await call(off, 'POST', '/api/suggestions', { authorization: 'Bearer a.b.c' })).status, 503); } finally { await off.stop(); }
});

test('an admin sees the suggestions, opens their pictures, and turns one into a hidden draft recipe with its picture', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'rucek-inbox-'));
  const dbFile = path.join(dir, 'inbox.db');
  const srv = await startServer({ DB_PATH: dbFile });
  const { DatabaseSync } = require('node:sqlite');
  const { createUserStore } = require('../users');
  const { createSuggestions } = require('../suggestions');
  const { validateRecipe } = require('../lib/recipe-input');
  const second = new DatabaseSync(dbFile);   // stands in for the app's endpoint: the same database the server uses
  try {
    const users = createUserStore(second);
    const sg = createSuggestions(second, users, {});
    const person = users.upsertSession({ uid: 'friend', provider: 'google.com' });
    const withPicture = sg.add(person.id, validateRecipe({ ...RECIPE, name: 'Пита од пријател', visible: undefined, description: 'бабина' }), { consent: true, senderName: 'Марија', image: JPEG }).id;
    const plain = sg.add(person.id, validateRecipe({ ...RECIPE, name: 'Без слика', visible: undefined }), { consent: true }).id;

    const cookie = await adminCookie(srv);
    assert.deepEqual((await adm(srv, cookie, 'GET', 'suggestions/count')).body, { count: 2 });
    const list = (await adm(srv, cookie, 'GET', 'suggestions')).body;
    assert.deepEqual(list.map((s) => [s.recipe.name, s.hasImage, s.senderName]), [['Без слика', false, null], ['Пита од пријател', true, 'Марија']]);

    const img = await fetch(`${srv.base}/admin/api/suggestions/${withPicture}/image`, { headers: { cookie } });
    assert.equal(img.status, 200);
    assert.equal(img.headers.get('content-type'), 'image/jpeg');
    assert.equal(img.headers.get('x-content-type-options'), 'nosniff');
    assert.deepEqual(Buffer.from(await img.arrayBuffer()), JPEG);
    assert.equal((await fetch(`${srv.base}/admin/api/suggestions/${plain}/image`, { headers: { cookie } })).status, 404);

    const accepted = await adm(srv, cookie, 'POST', `suggestions/${withPicture}/accept`);
    assert.equal(accepted.status, 200);
    const draft = (await adm(srv, cookie, 'GET', 'recipes')).body.find((r) => r.id === accepted.body.recipeId);
    assert.equal(draft.name, 'Пита од пријател');
    assert.equal(draft.visible, false, 'a draft: hidden until the admin publishes it');
    assert.equal(draft.reviewed, false);
    assert.equal(draft.description, 'бабина');
    assert.equal(draft.ingredients.length, 1);
    assert.ok(draft.imageUrl, 'the picture came along');
    assert.deepEqual(await liveIds(srv), [], 'nobody else sees it');
    assert.equal((await fetch(srv.base + draft.imageUrl)).status, 404, 'and its picture is not public either, while it is hidden');
    assert.deepEqual((await adm(srv, cookie, 'GET', 'suggestions/count')).body, { count: 1 });
    assert.equal((await adm(srv, cookie, 'POST', `suggestions/${withPicture}/accept`)).status, 409);
    assert.deepEqual((await adm(srv, cookie, 'GET', 'suggestions?status=accepted')).body.map((s) => s.recipeId), [draft.id]);

    assert.equal((await adm(srv, cookie, 'POST', `suggestions/${plain}/reject`)).status, 200);
    assert.deepEqual((await adm(srv, cookie, 'GET', 'suggestions/count')).body, { count: 0 });
    assert.equal((await adm(srv, cookie, 'GET', 'suggestions?status=rejected')).body.length, 1);
    assert.equal((await adm(srv, cookie, 'GET', 'suggestions?status=nonsense')).status, 400);
    assert.equal((await adm(srv, cookie, 'DELETE', `suggestions/${plain}`)).status, 200);
    assert.equal((await adm(srv, cookie, 'GET', 'suggestions?status=all')).body.length, 1);
    assert.equal((await adm(srv, cookie, 'POST', 'suggestions/9999/accept')).status, 404);
    assert.equal((await adm(srv, cookie, 'DELETE', 'suggestions/9999')).status, 404);
    assert.equal((await adm(srv, cookie, 'GET', 'suggestions/abc/image')).status, 404);
  } finally { second.close(); await srv.stop(); fs.rmSync(dir, { recursive: true, force: true }); }
});

test('the suggestion inbox is for the admin only', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    for (const [m, p] of [['GET', 'suggestions'], ['GET', 'suggestions/count'], ['GET', 'suggestions/1/image'], ['POST', 'suggestions/1/accept'], ['POST', 'suggestions/1/reject'], ['DELETE', 'suggestions/1']]) {
      const res = await fetch(`${srv.base}/admin/api/${p}`, { method: m });
      assert.equal(res.status, 401, `${m} ${p} without login`);
    }
    assert.equal((await adm(srv, cookie, 'GET', 'suggestions')).status, 200);
    assert.equal((await adm(srv, cookie, 'PUT', 'suggestions/1/accept')).status, 404, 'wrong method');
  } finally { await srv.stop(); }
});


// ---------- recipe collections (Месо, Посно, ...) ----------

const PNG_TINY = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64');
const collectionsOf = async (srv, id) => (await catalogOf(srv)).recipes.find((r) => r.id === id).collections;

test('the five collections are there from the start, in order, and recipes start in none', async () => {
  const srv = await startServer();
  try {
    const cat = await catalogOf(srv);
    assert.deepEqual(cat.collections.map((c) => c.key), ['meso', 'posno', 'riba', 'testenini', 'tradicionalni', 'all'], 'the "all recipes" tile comes last');
    assert.deepEqual(cat.collections.map((c) => c.name), ['Месо', 'Посно', 'Риба', 'Тестенини', 'Традиционални јадења', 'Сите рецепти']);
    assert.ok(cat.collections.every((c) => c.subtitle && c.imageUrl === null));
    const cookie = await adminCookie(srv);
    const made = (await adm(srv, cookie, 'POST', 'recipes', RECIPE)).body;
    assert.deepEqual(made.collections, []);
    assert.deepEqual((await adm(srv, cookie, 'GET', 'meta')).body.collections.map((c) => c.key), ['meso', 'posno', 'riba', 'testenini', 'tradicionalni'], 'the recipe form offers only real groups');
  } finally { await srv.stop(); }
});

test('a recipe can be in several collections; an edit without the field keeps them, an empty list clears them', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const made = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, collections: ['tradicionalni', 'meso', 'meso'] })).body;
    assert.deepEqual(made.collections, ['meso', 'tradicionalni'], 'in the order of the screen, each once');
    assert.deepEqual(await collectionsOf(srv, made.id), ['meso', 'tradicionalni'], 'phones get the same');

    const { collections, ...withoutField } = { ...RECIPE, name: 'Преименуван' };
    const kept = (await adm(srv, cookie, 'PUT', `recipes/${made.id}`, withoutField)).body;
    assert.deepEqual(kept.collections, ['meso', 'tradicionalni'], 'an edit that says nothing about them leaves them alone');

    const changed = (await adm(srv, cookie, 'PUT', `recipes/${made.id}`, { ...RECIPE, collections: ['posno'] })).body;
    assert.deepEqual(changed.collections, ['posno']);
    const cleared = (await adm(srv, cookie, 'PUT', `recipes/${made.id}`, { ...RECIPE, collections: [] })).body;
    assert.deepEqual(cleared.collections, []);
  } finally { await srv.stop(); }
});

test('an unknown or badly shaped collection choice is refused and changes nothing', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const made = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, collections: ['riba'] })).body;
    for (const bad of [['nema-takva'], 'meso', [1], [null], new Array(11).fill('meso'), { 0: 'meso' }]) {
      const res = await adm(srv, cookie, 'PUT', `recipes/${made.id}`, { ...RECIPE, name: 'Не', collections: bad });
      assert.equal(res.status, 400, JSON.stringify(bad));
    }
    const after = (await adm(srv, cookie, 'GET', `recipes/${made.id}`)).body;
    assert.deepEqual(after.collections, ['riba']);
    assert.equal(after.name, RECIPE.name, 'the whole save was refused, not half of it');
    assert.equal((await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, collections: ['nema-takva'] })).status, 400);
    assert.equal((await adm(srv, cookie, 'GET', 'recipes')).body.length, 1, 'no recipe was created by the refused save');
  } finally { await srv.stop(); }
});

test('moving a recipe into a collection makes phones fetch it again', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const made = (await adm(srv, cookie, 'POST', 'recipes', RECIPE)).body;
    const since = (await catalogOf(srv)).serverTime;
    const bulk = await adm(srv, cookie, 'PUT', 'recipes/bulk-collection', { ids: [made.id], key: 'posno', add: true });
    assert.deepEqual(bulk.body, { changed: 1 });
    const res = await call(srv, 'GET', `/api/catalog?since=${since}`);
    assert.deepEqual(res.body.recipes.map((r) => [r.id, r.collections]), [[made.id, ['posno']]]);
  } finally { await srv.stop(); }
});

test('bulk add and remove: counts changes honestly, skips deleted recipes, and the admin list shows how many are in each', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const a = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name: 'А' })).body;
    const b = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name: 'Б', collections: ['riba'] })).body;
    const gone = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, name: 'В' })).body;
    await adm(srv, cookie, 'DELETE', `recipes/${gone.id}`);

    assert.deepEqual((await adm(srv, cookie, 'PUT', 'recipes/bulk-collection', { ids: [a.id, b.id, gone.id, 99999], key: 'riba', add: true })).body, { changed: 1 }, 'only A really changed');
    assert.deepEqual((await adm(srv, cookie, 'PUT', 'recipes/bulk-collection', { ids: [a.id, b.id], key: 'riba', add: true })).body, { changed: 0 }, 'again: nothing to do');
    const counts = Object.fromEntries((await adm(srv, cookie, 'GET', 'collections')).body.map((c) => [c.key, c.recipeCount]));
    assert.equal(counts.riba, 2);
    assert.equal(counts.meso, 0);
    assert.deepEqual((await adm(srv, cookie, 'PUT', 'recipes/bulk-collection', { ids: [a.id, b.id], key: 'riba', add: false })).body, { changed: 2 });
    assert.equal((await adm(srv, cookie, 'GET', 'collections')).body.find((c) => c.key === 'riba').recipeCount, 0);

    for (const bad of [{ ids: [], key: 'riba', add: true }, { ids: 'x', key: 'riba', add: true }, { ids: [1.5], key: 'riba', add: true }, { ids: [a.id], key: 'riba', add: 'da' }]) {
      assert.equal((await adm(srv, cookie, 'PUT', 'recipes/bulk-collection', bad)).status, 400, JSON.stringify(bad));
    }
    assert.equal((await adm(srv, cookie, 'PUT', 'recipes/bulk-collection', { ids: [a.id], key: 'nema', add: true })).status, 404);
    assert.equal((await adm(srv, cookie, 'GET', 'recipes/bulk-collection')).status, 404);
  } finally { await srv.stop(); }
});

test('a collection can be renamed and given a picture; the picture is public, cached, and replaced by a new address', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const renamed = await adm(srv, cookie, 'PUT', 'collections/meso', { name: '  Со месо ', subtitle: 'Пилешко и свинско' });
    assert.equal(renamed.status, 200);
    assert.deepEqual([renamed.body.name, renamed.body.subtitle], ['Со месо', 'Пилешко и свинско']);
    assert.equal((await adm(srv, cookie, 'PUT', 'collections/meso', { name: '   ', subtitle: 'x' })).status, 400);
    assert.equal((await adm(srv, cookie, 'PUT', 'collections/nema', { name: 'x' })).status, 404);

    const put = (buf) => fetch(`${srv.base}/admin/api/collections/meso/image`, { method: 'PUT', headers: { cookie }, body: buf });
    const first = await (await put(PNG_TINY)).json();
    assert.match(first.imageUrl, /^\/cimg\/meso-[0-9a-f]{16}\.png$/);
    assert.equal((await catalogOf(srv)).collections.find((c) => c.key === 'meso').imageUrl, first.imageUrl, 'phones are told the address');
    const img = await fetch(srv.base + first.imageUrl);
    assert.equal(img.status, 200);
    assert.equal(img.headers.get('content-type'), 'image/png');
    assert.match(img.headers.get('cache-control'), /immutable/);
    assert.equal(img.headers.get('x-content-type-options'), 'nosniff');
    assert.deepEqual(Buffer.from(await img.arrayBuffer()), PNG_TINY);

    const second = await (await put(JPEG)).json();
    assert.notEqual(second.imageUrl, first.imageUrl);
    assert.equal((await fetch(srv.base + first.imageUrl)).status, 404, 'the old address stops working');
    assert.equal((await fetch(srv.base + second.imageUrl)).status, 200);
    assert.equal((await fetch(srv.base + second.imageUrl.replace('meso', 'riba'))).status, 404, 'another collection cannot be reached with this address');

    assert.equal((await put(Buffer.from('это не слика'))).status, 400);
    assert.equal((await put(Buffer.alloc(2 * 1024 * 1024 + 1, 1))).status, 413);
    assert.equal((await adm(srv, cookie, 'DELETE', 'collections/meso/image')).body.imageUrl, null);
    assert.equal((await fetch(srv.base + second.imageUrl)).status, 404);
  } finally { await srv.stop(); }
});

test('the collection admin routes need the login; collections cannot be added or removed', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    for (const [m, p] of [['GET', 'collections'], ['PUT', 'collections/meso'], ['PUT', 'collections/meso/image'], ['DELETE', 'collections/meso/image'], ['PUT', 'recipes/bulk-collection']]) {
      assert.equal((await fetch(`${srv.base}/admin/api/${p}`, { method: m })).status, 401, `${m} ${p} without login`);
    }
    assert.equal((await adm(srv, cookie, 'POST', 'collections', { name: 'Нова' })).status, 404);
    assert.equal((await adm(srv, cookie, 'DELETE', 'collections/meso')).status, 404);
    assert.equal((await call(srv, 'GET', '/cimg/meso-0123456789abcdef.jpg')).status, 404, 'public picture route: nothing there');
  } finally { await srv.stop(); }
});

test('a hidden recipe still reveals nothing through its collections, and a locked catalog keeps them (they are only names of groups)', async () => {
  const srv = await startServer({ CATALOG_LOCKED: '1' });
  try {
    const cookie = await adminCookie(srv);
    const made = (await adm(srv, cookie, 'POST', 'recipes', { ...RECIPE, collections: ['meso'] })).body;
    assert.deepEqual(await collectionsOf(srv, made.id), ['meso']);
    await adm(srv, cookie, 'PUT', `recipes/${made.id}/visible`, { visible: false });
    const hidden = (await catalogOf(srv)).recipes.find((r) => r.id === made.id);
    assert.deepEqual(Object.keys(hidden).sort(), ['deleted', 'id', 'locked', 'updatedAt']);
  } finally { await srv.stop(); }
});

test('the "all recipes" tile can be renamed and given a picture, but no recipe can be put in it', async () => {
  const srv = await startServer();
  try {
    const cookie = await adminCookie(srv);
    const made = (await adm(srv, cookie, 'POST', 'recipes', RECIPE)).body;
    assert.equal((await adm(srv, cookie, 'PUT', 'recipes/' + made.id, { ...RECIPE, collections: ['all'] })).status, 400);
    assert.equal((await adm(srv, cookie, 'PUT', 'recipes/bulk-collection', { ids: [made.id], key: 'all', add: true })).status, 400);
    assert.equal((await adm(srv, cookie, 'PUT', 'collections/all', { name: 'Целата збирка', subtitle: 'Сè на едно место' })).status, 200);
    const tile = (await catalogOf(srv)).collections.find((c) => c.key === 'all');
    assert.equal(tile.name, 'Целата збирка');
    assert.deepEqual((await adm(srv, cookie, 'GET', 'recipes/' + made.id)).body.collections, []);
  } finally { await srv.stop(); }
});
