#!/usr/bin/env node
'use strict';
const fs = require('fs'), path = require('path'), assert = require('assert');
const ui = require('../app/src/main/web-src/samba-ui.js');
const page = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/web/index.html'), 'utf8');
const src = fs.readFileSync(path.join(__dirname, '../app/src/main/web-src/samba-ui.js'), 'utf8');
let n = 0; const t = (name, f) => { f(); n++; };
const ans = (x) => Object.assign({ on: false, want: false, ro: true, hook: false, reason: null, warn: 'Visible to the hotspot', mounts: [{ name: 'a', source: true, mounted: false }] }, x);

t('norm: garbage gives off, read-only, default warning', () => {
  for (const j of [null, undefined, {}, { mounts: 5 }, { on: 'yes' }]) {
    const s = ui.norm(j); assert.strictEqual(s.on, s.on === true); assert.strictEqual(s.ro, true); assert.strictEqual(s.warn, ui.WARN); assert.deepStrictEqual(s.mounts, []);
  }
  assert.strictEqual(ui.norm({ ro: false }).ro, false);
});
t('norm: mounts capped at 3, bad entries dropped', () => {
  const many = [null, { name: 7 }, ...Array.from({ length: 6 }, (_, i) => ({ name: 'm' + i, source: true, mounted: true }))];
  assert.strictEqual(ui.norm({ mounts: many }).mounts.length, 3);
});
t('norm: reason only when it is text', () => {
  assert.strictEqual(ui.norm({ reason: 'Needs root' }).reason, 'Needs root');
  for (const r of [null, '', 5, {}]) assert.strictEqual(ui.norm({ reason: r }).reason, null);
});
t('status parts: every state in short words', () => {
  const sp = (x) => ui.statusParts(ui.norm(ans(x)));
  assert.deepStrictEqual(sp({}), { word: 'Off', tone: 'off', note: '' });
  assert.deepStrictEqual(sp({ on: true }), { word: 'On', tone: 'ok', note: 'Read-only' });
  assert.deepStrictEqual(sp({ on: true, ro: false }), { word: 'On', tone: 'ok', note: 'Read and write' });
  assert.deepStrictEqual(sp({ want: true }), { word: 'Restoring', tone: 'wait', note: '' });
  assert.deepStrictEqual(sp({ reason: 'Needs root' }), { word: 'Off', tone: 'bad', note: 'Needs root' });
  assert.deepStrictEqual(sp({ reason: 'No smbd', on: true }), { word: 'On', tone: 'bad', note: 'No smbd' });
});
t('mount rows: missing, mounted, not mounted', () => {
  const s = ui.norm(ans({ mounts: [{ name: 'a', source: false, mounted: false }, { name: 'b', source: true, mounted: true }, { name: 'c', source: true, mounted: false }] }));
  assert.deepStrictEqual(ui.mountRows(s), [{ name: 'a', text: 'Missing' }, { name: 'b', text: 'Mounted' }, { name: 'c', text: 'Not mounted' }]);
});
t('act: on sends the current read-only choice', () => {
  assert.deepStrictEqual(ui.act(ui.norm(ans({})), 'on', true), { call: true, body: { on: true, ro: true } });
  assert.deepStrictEqual(ui.act(ui.norm(ans({ ro: false })), 'on', true), { call: true, body: { on: true, ro: false } });
  assert.deepStrictEqual(ui.act(ui.norm(ans({ on: true })), 'on', false), { call: true, body: { on: false, ro: true } });
});
t('act: hook goes to its own route, on or off', () => {
  assert.deepStrictEqual(ui.act(ui.norm(ans({})), 'hook', true), { call: true, path: 'hook', body: { on: true } });
  assert.deepStrictEqual(ui.act(ui.norm(ans({ hook: true })), 'hook', false), { call: true, path: 'hook', body: { on: false } });
});
t('act: read-only while on is sent, while off it only waits', () => {
  assert.deepStrictEqual(ui.act(ui.norm(ans({ on: true })), 'ro', false), { call: true, body: { on: true, ro: false } });
  assert.deepStrictEqual(ui.act(ui.norm(ans({})), 'ro', false), { call: false, ro: false });
});
t('done text', () => {
  assert.strictEqual(ui.doneText('on', true), 'Shares on'); assert.strictEqual(ui.doneText('on', false), 'Shares off');
  assert.strictEqual(ui.doneText('hook', true), 'Hook on'); assert.strictEqual(ui.doneText('hook', false), 'Hook off');
  assert.strictEqual(ui.doneText('ro', true), 'Read-only'); assert.strictEqual(ui.doneText('ro', false), 'Read and write');
});
t('page: included once, in sync with the source file', () => {
  const a = page.indexOf('/* @include web-src/samba-ui.js */\n'), b = page.indexOf('\n/* @end-include web-src/samba-ui.js */');
  assert.ok(a > 0 && b > a); assert.strictEqual(page.split('@include web-src/samba-ui.js').length, 2);
  assert.strictEqual(page.slice(a + '/* @include web-src/samba-ui.js */\n'.length, b), src);
});
t('source: no innerHTML, no storage, only the three samba routes', () => {
  assert.ok(!/innerHTML|localStorage|sessionStorage|eval\(/.test(src));
  assert.deepStrictEqual([...new Set(src.match(/\/api\/[a-z/_]+/g))].sort(), ['/api/samba/hook', '/api/samba/set', '/api/samba/status']);
});
console.log('samba ui: ' + n + ' tests passed');
