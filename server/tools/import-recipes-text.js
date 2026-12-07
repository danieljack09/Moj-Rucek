'use strict';

// Imports a recipe collection whose ingredients are free text ("500 г мелено месо", "2-3 чешниња лук") into the server
// through the admin API. The file is an object of groups ({"главно јадење": [...], "десерти": [...]}) or a plain array;
// each recipe has title, category, author, source_url, servings, prep_time, cook_time (free text), ingredients[] (text),
// instructions[] and tags[].
//
//   node server/tools/import-recipes-text.js dry-run <recipes.json> [--only id1,id2] [--limit N]
//       Shows how each recipe would be stored, line by line. Touches nothing, needs no password.
//
//   node server/tools/import-recipes-text.js import <recipes.json> <password-file> [--only id1,id2] [--limit N]
//       Adds the recipes as hidden drafts (the server's default for a new recipe). A recipe whose name already exists
//       is skipped, so the command can be repeated. Nothing is published.
//
//   node server/tools/import-recipes-text.js rematch <recipes.json> <password-file> [--only id1,id2]
//       After names were added to the ingredient list: matches the ingredient lines of the imported drafts again.
//       Only hidden drafts without a picture that are not marked reviewed are changed, and only their ingredient lines and kitchen items.
//
// Ingredient names are matched to the live ingredient list where possible, so shopping lists merge them.

const fs = require('node:fs');

const BASE = process.env.RUCEK_URL || 'https://rucek.display.mk';

// ---------- numbers ----------

const FRACTIONS = { '½': 0.5, '¼': 0.25, '¾': 0.75, '⅓': 1 / 3, '⅔': 2 / 3, '⅛': 0.125 };
const NUM = '(?:\\d+(?:[.,]\\d+)?(?:\\s*\\/\\s*\\d+)?(?:\\s*[½¼¾⅓⅔⅛])?|[½¼¾⅓⅔⅛])';
const QTY_RE = new RegExp(`^(${NUM})(?:\\s*(?:-|–|до|или)\\s*(${NUM}))?\\s*`);

function num(s) {
  s = s.replace(',', '.').trim();
  let total = 0;
  for (const [ch, v] of Object.entries(FRACTIONS)) if (s.includes(ch)) { total += v; s = s.replace(ch, '').trim(); }
  if (!s) return total;
  if (s.includes('/')) { const [a, b] = s.split('/').map(Number); return total + a / b; }
  return total + Number(s);
}

const round = (n) => Math.round(n * 100) / 100;

// ---------- units (longest phrases first) ----------

// [words, unit, factor, keep the word as a note]
const UNIT_WORDS = [
  [['мала лажичка', 'мали лажички', 'мала лажица', 'мали лажици', 'ч.л.', 'ч. л.'], 'TEASPOON', 1],
  [['кафена лажичка', 'кафени лажички', 'кафено лажиче', 'кафени лажичиња', 'чајна лажичка', 'чајни лажички', 'чајно лажиче', 'чајни лажичиња'], 'TEASPOON', 1],
  [['кафена шолја', 'кафени шолји', 'кафена шолјичка', 'кафени шолјички', 'кафен филџан', 'кафени филџани'], 'MILLILITER', 100, true],
  [['с.л.', 'с. л.'], 'TABLESPOON', 1],
  [['рамна лажица', 'рамни лажици', 'полна лажица', 'полни лажици'], 'TABLESPOON', 1, true],
  [['рамна лажичка', 'рамни лажички', 'полна лажичка', 'полни лажички', 'рамно лажиче', 'полно лажиче'], 'TEASPOON', 1, true],
  [['лажичка', 'лажички', 'лажиче', 'лажичиња'], 'TEASPOON', 1],
  [['лажица', 'лажици'], 'TABLESPOON', 1],
  [['кг', 'kg', 'килограм', 'килограми'], 'KILOGRAM', 1],
  [['грама', 'грам', 'гр.', 'гр', 'г.', 'г', 'g'], 'GRAM', 1],
  [['мл', 'ml', 'милилитри'], 'MILLILITER', 1],
  [['литар', 'литри', 'литра', 'л.', 'л', 'l'], 'LITER', 1],
  [['чаша', 'чаши'], 'MILLILITER', 200, true],
  [['шолја', 'шолји', 'филџан', 'филџани'], 'MILLILITER', 250, true],
  [['кесичка', 'кесички', 'ќесичка', 'ќесички', 'пакување', 'пакувања', 'паковање', 'пакет', 'пакети'], 'PACKAGE', 1],
  [['конзерва', 'конзерви', 'тегла', 'тегли'], 'CAN', 1],
  [['чешне', 'чешниња', 'запка', 'запки', 'скилидка', 'скилидки'], 'CLOVE', 1],
  [['главица', 'главици', 'глава'], 'HEAD', 1],
];

function takeUnit(rest) {
  const low = rest.toLowerCase();
  for (const [words, unit, factor, keep] of UNIT_WORDS) {
    for (const w of words) {
      if (low === w || low.startsWith(w + ' ') || (w.endsWith('.') && low.startsWith(w))) {
        return { unit, factor, note: keep ? w : null, rest: rest.slice(w.length).trim() };
      }
    }
  }
  return null;
}

// ---------- names: matching the live ingredient list ----------

const SIZE_WORDS = new Set(['мал', 'мала', 'мало', 'мали', 'помал', 'помала', 'помало', 'помали', 'голем', 'голема', 'големо',
  'големи', 'поголем', 'поголема', 'поголемо', 'поголеми', 'среден', 'средна', 'средно', 'средни', 'цел', 'цела', 'цели']);
/** Foods that are never "to taste": a line with no amount gets this [quantity, unit] instead of 0. */
const DEFAULT_AMOUNTS = { 'Доматно пире': [2, 'TABLESPOON'] };

const QUALIFIERS = ['по ваш вкус', 'по вкус', 'по потреба', 'по желба', 'по избор', 'опционално', 'за сервирање', 'за украс', 'за посипување'];

// A few common wordings that the list knows under another name.
// Tried in order, on the line as written and on the line without words like "свежа", "сечкан", "парчиња" in front.
const ALIASES = [
  [/^крем\s+(\S+\s+)?супа/, 'Крем супа'],
  [/^соја кристал/, 'Соја трошки'],
  [/таратур/, 'Таратур микс'],
  // "сок од лимон" at the start of the line, not "доматно пире или домашен сок од домати"
  [/^(\S+\s+){0,2}сок\s+од\s+(.*\s)?лимет/, 'Лимета'],
  [/^(\S+\s+){0,2}сок\s+од\s+(.*\s)?лимон/, 'Лимон'],
  [/^(\S+\s+){0,2}сок\s+од\s+(.*\s)?портокал/, 'Портокали'],
  [/^(\S+\s+){0,2}сок\s+од\s+(.*\s)?домат/, 'Домати'],
  [/кафеав\S*\s+шеќер/, 'Шеќер'],
  [/леблеби/, 'Наут'],
  [/^кимион/, 'Кумин'],
  [/^чајн\S*\s+салам/, 'Салама'],
  [/кафеав\S*\s+(печурк|шампињон)/, 'Печурки'],
  [/^ча(ен|јна|јни)\s+колбас/, 'Колбаси'],
  [/^чајна$/, 'Салама'],
  [/^(лебни\s+)?трошки|^презла/, 'Презла'],   // breadcrumbs, not bread
  [/^(\S+\s+){0,2}сок\s+и\s+кора\s+од\s+(.*\s)?лимон/, 'Лимон'],
  [/^сок$/, 'Лимон', 'as written'],   // "лимонова кора и сок": in these recipes plain "сок" is lemon juice
  [/^зелен лиснат зачин/, 'Босилек'],
  [/маринара|арабиата/, 'Домати (сос)'],
  [/^(зазики|ѕаѕики)/, 'Зазики'],
  [/обланд/, 'Обланди'],
  [/(алги\s+)?нори(\s|$)/, 'Нори алги'],
  [/^трупк/, 'Целер'],
  [/^кифл/, 'Леб'],
  [/^овошен намаз|^џем/, 'Џем'],
  [/^вотка|жесток пијалак/, 'Жесток пијалак'],
  [/^мраз(\s|$)/, 'Вода'],
  [/^месо$/, 'Мелено месо', 'as written'],     // only a line that says just "месо", never "чадено месо"
  [/^овесн\S*\s+брашно/, 'Брашно'],
  [/^риби$/, 'Риба (филети)'],
  [/^ќофт/, 'Мелено месо'],
  [/^салата(\s|$)/, 'Зелена салата'],
  [/fantasia/i, 'Fantasia мешавина'],
  [/^vegeta fant|^вегета фант/i, 'Вегета Фант'],
  [/^vegeta|^вегета/i, 'Вегета'],
  [/^(други\s+|ароматични\s+)?зачин[и]?$|^(зачин\s+)?еленка/, 'Мешан зачин'],
  [/зденк|^топено сирење/, 'Топено сирење'],
  [/^мешан зеленчук за супа/, 'Сушен зеленчук'],
  [/^мешан зеленчук$/, 'Замрзнат зеленчук'],
  [/^пипер(\s+или\s+чили)?$|^црн\s+или\s+бел\s+бибер/, 'Црн пипер'],
  [/^(био\s+)?коцк[аи]?(\s+(за|од|говедска|пилешка)\s+супа|\s+за\s+супа|$)|супа од коцка/, 'Коцка за супа'],
  [/^(зеленчуков\s+)?бујон|^супа од зеленчук|^(црпка\s+)?зеленчукова супа/, 'Зеленчуков бујон'],
  [/^(замрзната\s+)?златна мешавина|^зеленчукова мешавина/, 'Замрзнат зеленчук'],
  [/^тимијан|^мајчина душичк/, 'Мајчина душица'],
  [/^(црвен\s+)?буков/, 'Буковец'],
  [/^чили(\s+(во прав|зачин))?$/, 'Чили во прав'],
  [/^кус[\s-]?кус/, 'Кускус'],
  [/^тортилј/, 'Тортиљи'],
  [/^пене(\s|$)/, 'Пенне'],
  [/^резанц/, 'Резанки'],
  [/^лазањ/, 'Лазања кори'],
  [/^(лав|лов)ор/, 'Ловоров лист'],
  [/^(\S+\s+)?лозов/, 'Лозови листови'],
  [/^(жолчк|белк)/, 'Јајца'],
  [/^(карабатак|батак|батаци)/, 'Пилешки батаци'],
  [/^бело месо/, 'Пилешки гради'],
  [/^јунешк/, 'Телешко месо'],
  [/^едамер/, 'Кашкавал'],
  [/^(феферон|пиперчиња)/, 'Љути пиперки'],
  [/^бабур/, 'Пиперки'],
  [/^црн[иа]? патлиџан/, 'Модри патлиџани'],
  [/^(вустершир|ворчестер)/, 'Вустершир сос'],
  [/^(табаско|срирача|лут сос)/, 'Лут сос'],
  [/bbq|барбекју|сос за скара/i, 'Барбекју сос'],
  [/^(каперс|капари)/, 'Капари'],
  [/^корнишон/, 'Кисели краставички'],
  [/^(лепчиња|хамбургер земички|земички)/, 'Лепчиња'],
  [/^пит[аи] за гиро/, 'Пита за гиро'],
  [/^марулк/, 'Марула'],
  [/^(семки од сончоглед|сончоглед|семки)/, 'Семки од сончоглед'],
  [/^(црвена\s+)?(слатка\s+)?паприка/, 'Црвен пипер (зачин)'],
  [/^црвен пипер/, 'Црвен пипер (зачин)'],
  [/^бибер|^црн бибер/, 'Црн пипер'],
  [/шампињон|^печурки/, 'Печурки'],
  [/^босилок/, 'Босилек'],
  [/^скроб/, 'Нишесте'],
  [/зачин за тако|тако зачин/, 'Тако зачин'],
  [/^прашок за печ/, 'Прашок за пециво'],
  [/^ванил/, 'Ванилин шеќер'],
  [/^изварка/, 'Урда'],
  [/^модар патлиџан|^модри патлиџани/, 'Модри патлиџани'],
  [/^сос од соја/, 'Соја сос'],
  [/^пиле(\s|$)/, 'Пилешко месо'],
  [/^(свеж\s+)?магдонос/, 'Магдонос'],
  [/^мелено/, 'Мелено месо'],
  [/^пилешк[иао]\s+(гради|стек|филе)/, 'Пилешки гради'],
  [/^пилешк[иао]\s+батак/, 'Пилешки батаци'],
  [/^пилешк[иао]\s+крилц/, 'Пилешки крилца'],
  [/^пилешк/, 'Пилешко месо'],
  [/^свинск/, 'Свинско месо'],
  [/^телешк|^говедск/, 'Телешко месо'],
  [/^јагнешк/, 'Јагнешко месо'],
  [/^кисела павлака/, 'Павлака'],
  [/^кори/, 'Кори за пита'],
  [/^маслиново/, 'Маслиново масло'],
  [/^масло/, 'Масло'],
  [/^вода/, 'Вода'],
];

// Words in front of a name that say how it is prepared or cut: "свежа сечкана мајчина душица" -> "мајчина душица".
const DESCRIPTOR = /^(свеж[аио]?|сув[аио]?|сушен[аи]?|мелен[аи]?|измелен[аи]?|пресно|сечкан[аио]?|сецкан[аио]?|ситно|покрупно|крупно|грубо|рендан[аио]?|исечкан[аио]?|исечен[аио]?|варен[аио]?|сварен[аио]?|неварен[аио]?|сурова|очистени|исчистени|чисти|одмрзнати|зрна|капки|парче|парчиња|гранче|гранчиња|листови|листа|млади|непечени|печени|лупени|несолени|маринирани|замрзнат[аио]?|тенки|чиста|чаден[аио]?|приготвен[аио]?|претходно|испржен[аио]?|или|и|од)(?:,?\s+|$)/;
function stripDescriptors(low) {
  let prev;
  do { prev = low; low = low.replace(DESCRIPTOR, ''); } while (low && low !== prev);
  return low;
}

const stem = (w) => (w.length <= 4 ? w : w.slice(0, w.length - 1));

function makeMatcher(catalogNames) {
  const entries = catalogNames.map((name) => ({
    name,
    stems: name.toLowerCase().replace(/\(.*?\)/g, '').trim().split(/\s+/).map(stem),
  }));
  return function match(text) {
    const low = text.toLowerCase().trim();
    const bare = stripDescriptors(low);
    for (const [re, name, asWritten] of ALIASES) {
      if ((re.test(low) || (!asWritten && re.test(bare))) && catalogNames.includes(name)) return name;
    }
    const words = low.split(/[\s,]+/).filter(Boolean);
    let best = null;
    for (const e of entries) {
      // every word of the list's name must start a word of the line, in order
      let at = -1, ok = true, first = -1;
      for (const s of e.stems) {
        // a short name only takes a short ending: "рен"/"ренот" is horseradish, "рендан" is not
        const i = words.findIndex((w, k) => k > at && w.startsWith(s) && (s.length > 3 || w.length <= s.length + 2));
        if (i < 0) { ok = false; break; }
        if (first < 0) first = i;
        at = i;
      }
      if (!ok) continue;
      const score = e.stems.length * 10 - first;            // more words wins, then the earlier one (the head noun)
      if (!best || score > best.score) best = { name: e.name, score };
    }
    return best ? best.name : null;
  };
}

/** The words of the line that are not the list's name: "рендан кашкавал" -> "рендан". */
function leftover(text, listed) {
  const stems = listed.toLowerCase().replace(/\(.*?\)/g, '').trim().split(/\s+/).map(stem);
  const rest = text.split(/\s+/).filter((w) => !stems.some((s) => w.toLowerCase().startsWith(s)));
  return rest.join(' ').replace(/^[,\s]+|[,\s]+$/g, '') || null;
}

const capitalize = (s) => (s ? s.charAt(0).toUpperCase() + s.slice(1) : s);

// ---------- one text line -> lines for the server (or a section header) ----------

function parseLine(raw, match) {
  let text = String(raw).replace(/\s+/g, ' ').trim();
  if (!text) return [];
  if (/:\s*$/.test(text)) return [{ header: text.replace(/:\s*$/, '') }];
  // "Кора: 6 јајца" -> a section header, then the line
  const inline = text.match(/^([^:\d]{2,40}):\s*(.+)$/);
  if (inline && !/^опционално$/i.test(inline[1].trim())) {
    return [{ header: inline[1].replace(/\s*\(.*?\)\s*/g, ' ').trim() }, ...parseLine(inline[2], match)];
  }
  const notes = [];
  text = text.replace(/^опционално:\s*/i, () => { notes.push('по желба'); return ''; });
  text = text.replace(/\(([^)]*)\)/g, (_, inner) => { if (inner.trim()) notes.push(inner.trim()); return ' '; }).replace(/\s+/g, ' ').trim();

  // "околу 1 кг", "пола лажичка", "на врв од лажичка", "ч.л." -> a plain amount that the code below reads
  text = text.replace(/^(?:околу|приближно|до)\s+(?=\d)/i, '');
  text = text.replace(/^(?:пола|половина)\s+/i, '0.5 ');
  text = text.replace(/^неполна\s+(?=\D)/i, () => { notes.push('неполна'); return '1 '; });
  text = text.replace(/^(?:на\s+)?врв\s+(?:од|на)\s+(?:мала\s+)?лажичк[аеи]\s+/i, () => { notes.push('на врв од лажичка'); return ''; });
  text = text.replace(/^(\d\S*\s+)?ч\.\s*л\.\s*/i, (_, n) => (n || '1 ') + 'лажичка ');
  text = text.replace(/^(?:една|еден|едно)\s+/i, '1 ');
  // "2 × 1½ лажичка" -> "3 лажичка"
  text = text.replace(new RegExp(`^(${NUM})\\s*[×x]\\s*(${NUM})\\s+`), (_, a, b) => { notes.push(`${a.trim()} × ${b.trim()}`); return `${round(num(a) * num(b))} `; });
  // a spoon or a package with no number in front is one: "мала лажичка буковец", "пакување лазања"
  if (!QTY_RE.test(text) && takeUnit(text)) text = '1 ' + text;

  let quantity = null, unit = 'PIECE';
  const q = text.match(QTY_RE);
  if (q) {
    quantity = q[2] ? Math.max(num(q[1]), num(q[2])) : num(q[1]); // a range takes its larger end, so the shopping list is enough
    if (q[2]) notes.push(`${q[1].trim()}–${q[2].trim()}`);
    text = text.slice(q[0].length).trim();
    const u = takeUnit(text);
    if (u) {
      unit = u.unit;
      if (u.factor !== 1) notes.push(`${round(quantity)} ${u.note}`);
      else if (u.note) notes.push(u.note);
      quantity *= u.factor;
      text = u.rest;
    } else {
      // "2 прстофати пиперче": a pinch has no unit, so it stays as a note and the line counts as "to taste"
      const pinch = text.match(/^прстофат[и]?\s+/i);
      if (pinch) { notes.push(`${round(quantity)} прстофат`); quantity = 0; text = text.slice(pinch[0].length); }
    }
  } else {
    const u = text.match(/^(прстофат|малку|неколку)\s+/i);
    if (u) { notes.push(u[1].toLowerCase()); text = text.slice(u[0].length); }
  }

  // "рендан/ренде/ренден" is how it is cut, never the food: a note, so "ренде кашкавал" is not horseradish ("рен")
  text = text.replace(/(^|\s)(ренд[а-ш]*|ренан[аио]?)(?=\s|,|$)/gi, (_, sp, w) => { notes.push(w.toLowerCase()); return sp; }).replace(/\s+/g, ' ').trim();

  // "по вкус", "по потреба" ... become notes (the word must stand alone: "чили по желба" is not "ч" + "или по желба")
  for (const w of QUALIFIERS) {
    const re = new RegExp(`(?:^|[,\\s]+)(?:или\\s+)?${w}(?:[,\\s]+|$)`, 'i');
    if (re.test(text)) { notes.push(w); text = text.replace(re, ' ').trim(); }
  }
  // size words become notes ("1 помал кромид")
  const words = text.split(' ');
  while (words.length > 1 && SIZE_WORDS.has(words[0].toLowerCase())) notes.push(words.shift().toLowerCase());
  text = words.join(' ').replace(/^[,\s]+|[,\s]+$/g, '');

  if (!text) return [];                                       // a line that is only a remark: "(чашата е 250 мл)"
  if (quantity == null) quantity = 0;                         // no amount: never blocks a recipe

  // "сол и црн пипер", "сол, бибер" -> one line each when every part is on the list
  const parts = text.split(/\s*(?:,| и )\s*/).filter(Boolean);
  if (parts.length > 1 && quantity === 0) {
    const names = parts.map(match);
    if (names.every(Boolean)) {
      return names.map((name) => ({ name, quantity: 0, unit: 'PIECE', notes: notes.join(', ') || null, listed: true, raw }));
    }
  }

  const listed = match(text);
  const extra = listed ? leftover(text, listed) : null;      // keeps "рендан", "за пржење", "во прав" ...
  // Some foods are never "to taste": with no amount they get a usual spoon measure (the user's call for доматно пире).
  const usual = quantity === 0 && DEFAULT_AMOUNTS[listed];
  if (usual) [quantity, unit] = usual;
  const kept = usual ? notes.filter((n) => !['по вкус', 'по ваш вкус', 'по потреба'].includes(n)) : notes;
  const note = [extra, ...kept].filter(Boolean).join(', ').slice(0, 200) || null;
  return [{ name: listed || capitalize(text).slice(0, 100), quantity: round(quantity), unit, notes: note, listed: !!listed, raw }];
}

// ---------- times, servings, category ----------

function minutes(text) {
  if (!text) return 0;
  const t = String(text).toLowerCase();
  let total = 0;
  const h = t.match(/(\d+(?:[.,]\d+)?)\s*(?:-|–|до)?\s*(?:\d+(?:[.,]\d+)?)?\s*(час|саат)/);
  if (h) total += num(h[1]) * 60;
  const m = t.match(/(\d+)\s*(?:-|–|до)?\s*(\d+)?\s*мин/);
  if (m) total += Number(m[2] || m[1]);
  return Math.min(10000, Math.round(total));
}

function servingsOf(text) {
  const m = String(text ?? '').match(/\d+/g);
  if (!m) return null;
  const n = Number(m[m.length > 1 && /[-–]/.test(text) ? 1 : 0]);
  return n >= 1 && n <= 100 ? n : null;
}

const has = (text, words) => words.some((w) => text.includes(w));

function categoryOf(r, lines) {
  const text = (r.title + ' | ' + lines.map((l) => l.name + ' ' + (l.notes || '')).join(' | ')).toLowerCase();
  const group = r.category;
  if (group === 'тестенини') return 'PASTA';
  const sweetOrDrink = group === 'десерти' || group === 'пијалаци' || group === 'печива';
  if (!sweetOrDrink) {
    if (has(text, ['пилешк', 'кокошк', 'мисирк'])) return 'PILESKO';
    if (has(text, ['мелено'])) return 'MELENO_MESO';
    if (has(text, ['свинск', 'бекон', 'сланина', 'шунка', 'кременадл', 'вратот', 'врат'])) return 'SVINSKO';
    if (has(text, ['телешк', 'говед', 'јагнеш', 'јагне'])) return 'TELESKO';
    if (has(text, ['риба', 'пастрм', 'скуша', 'ослич', 'туна', 'лосос', 'ципура', 'бранцин'])) return 'RIBA';
    if (has(text, ['грав', 'леќа', 'наут'])) return 'GRAV_I_LEKJA';
    if (has(text, ['шпагети', 'макарони', 'тестенин', 'паста', 'пенне', 'лазањ', 'фиде', 'резанки'])) return 'PASTA';
    if (has(text, ['ориз', 'рижото'])) return 'ORIZ';
    if (has(text, ['компир'])) return 'KOMPIR';
    if (group === 'салати' || has(text, ['посн'])) return 'BEZ_MESO';
  }
  return 'DRUGI_JADENJA';
}

// ---------- one recipe -> the admin API's shape ----------

function hostOf(url) {
  try { return decodeURI(new URL(url).host).replace(/^www\./, ''); } catch { return null; }
}

// ---------- kitchen items ("Исто така ќе ти треба:") ----------

// [name shown in the app, how the steps or an ingredient line say it]. Order = the order in the app.
const EQUIPMENT = [
  ['Хартија за печење', /хартиј\S*\s+за\s+печење|пек[ао]рск\S*\s+хартиј/i],
  ['Фолија за храна', /прозирн\S*\s+фолиј|фолиј\S*\s+за\s+храна|стреч\s*фолиј/i],
  // "фолија" alone means aluminium foil in these recipes; food wrap is the line above
  ['Алуминиумска фолија', /алуминиумск\S*\s+фолиј|(?<!\p{L})фолиј(?!\S*\s+за\s+храна)/iu],
  ['Стапчиња за раженчиња', /стапч\S*\s+за\s+раженч|дрвени\s+стапч|(?<!\p{L})раженч/iu],
  ['Чепкалки', /(?<!\p{L})чепкал/iu],
  ['Кујнски конец', /(?<!\p{L})(конец|канап)/iu],
  ['Црева за полнење', /(?<!\p{L})црев/iu],
];
// An ingredient line that is only a kitchen item ("алуминиумска фолија по потреба", "10 стапчиња за раженчиња"): not food.
const EQUIPMENT_LINE = /^[\d\s½¼¾⅓⅔.,/-]*(алуминиумска\s+фолија|хартија\s+за\s+печење|стапчиња\s+за\s+раженчиња|црева\s+за\s+полнење)/i;

function equipmentOf(r) {
  const lines = (r.ingredients || []).filter((l) => EQUIPMENT_LINE.test(String(l).trim()));
  const text = [...lines, ...(r.instructions || [])].join(' | ');
  return EQUIPMENT.filter(([, re]) => re.test(text)).map(([name]) => name);
}

/**
 * "сол по вкус" in the marinade and again in the sauce: when every line of one ingredient is "to taste" (no amount), they
 * become one line, the first, with the notes of all of them. A line with an amount is never merged. Changes [lines] in place.
 */
function mergeToTaste(lines) {
  const groups = new Map();
  for (const l of lines) {
    const k = l.name.toLowerCase();
    if (!groups.has(k)) groups.set(k, []);
    groups.get(k).push(l);
  }
  for (const group of groups.values()) {
    if (group.length < 2 || group.some((l) => l.quantity > 0)) continue;
    const parts = [];
    for (const l of group) for (const p of String(l.notes || '').split(/,\s*/)) if (p.trim() && !parts.includes(p.trim())) parts.push(p.trim());
    group[0].notes = parts.join(', ').slice(0, 200) || null;
    for (const l of group.slice(1)) lines.splice(lines.indexOf(l), 1);
  }
}

function mapRecipe(r, match) {
  const parsed = (r.ingredients || []).filter((l) => !EQUIPMENT_LINE.test(String(l).trim())).flatMap((l) => parseLine(l, match));
  const ingredients = [];
  let section = null;
  for (const p of parsed) {
    if (p.header) { section = /^состојки$/i.test(p.header) ? null : p.header; continue; }
    if (section) p.notes = [p.notes, section.toLowerCase()].filter(Boolean).join(', ').slice(0, 200);
    ingredients.push(p);
  }
  mergeToTaste(ingredients);
  const servings = servingsOf(r.servings);
  const info = [];
  const source = r.source_url ? hostOf(r.source_url) : null;
  if (source) info.push('Извор: ' + source + (r.author ? ' (' + r.author + ')' : ''));
  if (r.servings && !(servings && String(servings) === String(r.servings).trim())) info.push('Порции: ' + r.servings);
  if (r.prep_time) info.push('Подготовка: ' + r.prep_time);
  if (r.cook_time) info.push('Готвење: ' + r.cook_time);
  return {
    name: String(r.title).trim().slice(0, 150),
    category: categoryOf(r, ingredients),
    servings: servings || 4,
    prepTimeMinutes: minutes(r.prep_time),
    cookTimeMinutes: minutes(r.cook_time),
    description: null,
    tags: (r.tags || []).filter((t) => t && t.toLowerCase() !== 'рецепт').slice(0, 20),
    notes: info.join('\n').slice(0, 1000) || null,
    instructionSteps: (r.instructions || []).map((s) => String(s).trim()).filter(Boolean).slice(0, 60),
    ingredients: ingredients.slice(0, 100),
    equipment: equipmentOf(r),
  };
}

function loadRecipes(file, { only, limit }) {
  const data = JSON.parse(fs.readFileSync(file, 'utf8'));
  let all = Array.isArray(data) ? data : Object.values(data).flat();
  if (only) all = only.map((id) => all.find((r) => r.id === id)).filter(Boolean);
  if (limit) all = all.slice(0, limit);
  const usable = all.filter((r) => r.title && r.instructions?.length && r.ingredients?.length);
  return { all, usable, skipped: all.filter((r) => !usable.includes(r)) };
}

async function catalogNames() {
  const res = await fetch(BASE + '/api/catalog?since=0');
  if (!res.ok) throw new Error('catalog: HTTP ' + res.status);
  return (await res.json()).ingredients.filter((i) => !i.deleted).map((i) => i.name);
}

// ---------- commands ----------

async function dryRun(file, opts) {
  const match = makeMatcher(await catalogNames());
  const { all, usable, skipped } = loadRecipes(file, opts);
  console.log(`Recipes: ${all.length}; usable: ${usable.length}; skipped: ${skipped.length}`);
  skipped.forEach((r) => console.log(`  skipped: ${r.id} ${r.title}`));
  let lines = 0, listed = 0;
  const unlisted = {};
  for (const src of usable) {
    const rec = mapRecipe(src, match);
    if (opts.verbose) {
      console.log(`\n=== ${rec.name}  [${rec.category}] порции ${rec.servings}, ${rec.prepTimeMinutes}+${rec.cookTimeMinutes} мин, ${rec.instructionSteps.length} чекори`);
      if (rec.notes) console.log('    ' + rec.notes.replace(/\n/g, '\n    '));
      for (const l of rec.ingredients) {
        console.log(`  ${l.listed ? ' ' : '?'} ${String(l.raw).padEnd(46)} -> ${l.name} | ${l.quantity} ${l.unit}${l.notes ? ' | ' + l.notes : ''}`);
      }
    }
    for (const l of rec.ingredients) { lines++; if (l.listed) listed++; else unlisted[l.name] = (unlisted[l.name] || 0) + 1; }
  }
  console.log(`\nIngredient lines: ${lines}, matched to the list: ${listed} (${Math.round((listed / lines) * 100)}%)`);
  if (!opts.verbose) {
    console.log('Most common names not on the list:');
    Object.entries(unlisted).sort((a, b) => b[1] - a[1]).slice(0, 60).forEach(([n, c]) => console.log(`  ${c}\t${n}`));
  }
}

/** Logs in to the admin API; returns call(method, path, body). */
async function adminSession(passwordFile) {
  const password = fs.readFileSync(passwordFile, 'utf8').trim();
  const login = await fetch(BASE + '/admin/api/login', {
    method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ password }),
  });
  if (!login.ok) { console.error('Login failed (' + login.status + '). Check the password file.'); process.exit(1); }
  const cookie = login.headers.get('set-cookie').split(';')[0];
  return (method, p, body) => fetch(BASE + '/admin/api' + p, {
    method, headers: { cookie, ...(body ? { 'content-type': 'application/json' } : {}) }, body: body ? JSON.stringify(body) : undefined,
  });
}

const lineKey = (l) => [l.name, Number(l.quantity) || 0, l.unit, l.notes || ''].join('|');

async function importAll(file, passwordFile, opts) {
  const call = await adminSession(passwordFile);
  const match = makeMatcher(await catalogNames());
  const existing = await (await call('GET', '/recipes')).json();
  const byName = new Set(existing.map((r) => r.name.toLowerCase()));
  const { usable } = loadRecipes(file, opts);
  let added = 0, already = 0, failed = 0;
  for (const src of usable) {
    const rec = mapRecipe(src, match);
    if (byName.has(rec.name.toLowerCase())) { already++; continue; }
    const body = { ...rec, visible: false, ingredients: rec.ingredients.map(({ name, quantity, unit, notes }) => ({ name, quantity, unit, notes })) };
    const res = await call('POST', '/recipes', body);
    if (res.ok) { added++; byName.add(rec.name.toLowerCase()); const saved = await res.json(); console.log(`  added #${saved.id} ${rec.name}`); }
    else { failed++; console.error(`  FAILED ${src.id} ${rec.name}: ${res.status} ${(await res.text()).slice(0, 160)}`); }
  }
  console.log(`Recipes: ${added} added (hidden), ${already} already there, ${failed} failed.`);
}

/**
 * Matches the ingredient lines of recipes that are already on the server again, against today's ingredient list (after
 * names were added to it). Only a recipe that is still a hidden draft, has no picture and was not marked reviewed is
 * touched, and only its ingredient lines and kitchen items change: everything else is sent back as the server has it.
 */
async function rematch(file, passwordFile, opts) {
  const call = await adminSession(passwordFile);
  const match = makeMatcher(await catalogNames());
  const existing = await (await call('GET', '/recipes')).json();
  const byName = new Map(existing.map((r) => [r.name.toLowerCase(), r]));
  const { usable } = loadRecipes(file, opts);
  const seen = new Set();
  let changed = 0, same = 0, left = 0, failed = 0;
  for (const src of usable) {
    const rec = mapRecipe(src, match);
    const key = rec.name.toLowerCase();
    if (seen.has(key)) continue;                         // the same title twice in the file: the first one was imported
    seen.add(key);
    const cur = byName.get(key);
    if (!cur || cur.visible || cur.imageUrl || cur.reviewed) { left++; continue; }
    const lines = rec.ingredients.map(({ name, quantity, unit, notes }) => ({ name, quantity, unit, notes }));
    const sameLines = lines.map(lineKey).join('\n') === cur.ingredients.map(lineKey).join('\n');
    const sameItems = rec.equipment.join('|') === (cur.equipment || []).join('|');
    if (sameLines && sameItems) { same++; continue; }
    const body = {
      name: cur.name, description: cur.description, servings: cur.servings, prepTimeMinutes: cur.prepTimeMinutes,
      cookTimeMinutes: cur.cookTimeMinutes, category: cur.category, tags: cur.tags, notes: cur.notes,
      instructionSteps: cur.instructionSteps, ingredients: lines, equipment: rec.equipment,
    };
    const res = await call('PUT', '/recipes/' + cur.id, body);
    if (res.ok) changed++;
    else { failed++; console.error(`  FAILED #${cur.id} ${cur.name}: ${res.status} ${(await res.text()).slice(0, 160)}`); }
  }
  console.log(`Recipes: ${changed} updated, ${same} unchanged, ${left} left alone (published, with a picture, reviewed or not found), ${failed} failed.`);
}

function option(args, name) {
  const i = args.indexOf(name);
  return i >= 0 ? args[i + 1] : null;
}

async function main() {
  const [cmd, file, third] = process.argv.slice(2);
  const args = process.argv.slice(2);
  const opts = {
    only: option(args, '--only')?.split(',').map((s) => s.trim()).filter(Boolean) || null,
    limit: Number(option(args, '--limit')) || null,
    verbose: args.includes('--verbose') || !!option(args, '--only'),
  };
  if (cmd === 'dry-run' && file) return dryRun(file, opts);
  if (cmd === 'import' && file && third && !third.startsWith('--')) return importAll(file, third, opts);
  if (cmd === 'rematch' && file && third && !third.startsWith('--')) return rematch(file, third, opts);
  console.log('Usage:\n  node server/tools/import-recipes-text.js dry-run <recipes.json> [--only id1,id2] [--limit N] [--verbose]\n' +
    '  node server/tools/import-recipes-text.js import <recipes.json> <password-file> [--only id1,id2] [--limit N]\n' +
    '  node server/tools/import-recipes-text.js rematch <recipes.json> <password-file> [--only id1,id2]');
  process.exit(1);
}

if (require.main === module) main().catch((e) => { console.error(e.message); process.exit(1); });

module.exports = { parseLine, makeMatcher, mapRecipe, minutes, servingsOf };
