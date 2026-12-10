#!/usr/bin/env node
'use strict';
const fs = require('fs'), path = require('path'), assert = require('assert');
const page = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/web/index.html'), 'utf8');
const src = fs.readFileSync(path.join(__dirname, '../app/src/main/web-src/root-advanced.js'), 'utf8');
let n = 0; const t = (name, f) => { f(); n++; };

t('page: included once, in sync with the source file', () => {
  const a = page.indexOf('/* @include web-src/root-advanced.js */\n'), b = page.indexOf('\n/* @end-include web-src/root-advanced.js */');
  assert.ok(a > 0 && b > a);
  assert.strictEqual(page.split('@include web-src/root-advanced.js').length, 2);
  assert.strictEqual(page.slice(a + '/* @include web-src/root-advanced.js */\n'.length, b), src);
});
t('source: no innerHTML, no storage, only the one route', () => {
  assert.ok(!/innerHTML|localStorage|sessionStorage|eval\(/.test(src));
  assert.deepStrictEqual([...new Set(src.match(/\/api\/[a-z/_-]+/g))].sort(), ['/api/root/samba-bootstrap', '/api/root/status']);
});
console.log('root advanced ui: ' + n + ' tests passed');
