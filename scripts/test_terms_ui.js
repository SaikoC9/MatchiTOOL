'use strict';
const assert = require('assert'), fs = require('fs'), path = require('path');

class El {
  constructor(tag) { this.tag = tag; this.kids = []; this.attrs = {}; this.style = {}; this.listeners = {}; this.textContent = ''; this.className = ''; this.checked = false; this.removed = false; this.cls = new Set(); this.classList = { toggle: (c, on) => { on ? this.cls.add(c) : this.cls.delete(c); } }; }
  appendChild(k) { this.kids.push(k); return k; }
  setAttribute(k, v) { this.attrs[k] = v; }
  addEventListener(e, f) { this.listeners[e] = f; }
  remove() { this.removed = true; }
  focus() {}
  async fire(e) { await this.listeners[e](); }
  find(cls) { const r = []; const walk = n => { if ((n.className || '').split(' ').includes(cls)) r.push(n); n.kids.forEach(walk); }; walk(this); return r; }
}
const body = new El('body');
global.document = { head: new El('head'), body, getElementById: () => null, createElement: t => new El(t), createElementNS: (n, t) => new El(t) };
const ui = require('../app/src/main/web-src/terms-ui.js');
const t = async (n, f) => { await f(); };

const popup = () => body.kids.filter(k => !k.removed).pop();
const reset = () => { body.kids.length = 0; };

(async () => {
  await t('already accepted: no popup, resolves true', async () => {
    reset(); const calls = [];
    const ok = await ui.gate(async p => { calls.push(p); return { accepted: true }; }, null, 'v1');
    assert.strictEqual(ok, true); assert.deepStrictEqual(calls, ['/api/terms']); assert.strictEqual(body.kids.length, 0);
  });

  await t('root notice only when the host says root is not granted', async () => {
    for (const [r, want] of [[false, 1], [true, 0], [undefined, 0]]) {
      reset();
      const p = ui.gate(async () => ({ accepted: false, root: r }), null, 'v1');
      await new Promise(x => setTimeout(x, 5));
      const root = popup(); assert.strictEqual(root.find('wn').length, want, 'root=' + r);
      root.find('no')[0].fire('click'); await p;
    }
  });

  await t('not accepted: popup shows the four rules; Accept without the tick saves nothing', async () => {
    reset(); const calls = [];
    const p = ui.gate(async (path, o) => { calls.push([path, o && o.method]); return { accepted: false }; }, null, 'v1');
    await new Promise(r => setTimeout(r, 5));
    const root = popup(); assert.ok(root, 'popup is shown');
    assert.strictEqual(root.find('rw').length, 4);
    const yes = root.find('yes')[0], msg = root.find('tm')[0];
    await yes.fire('click');
    assert.strictEqual(msg.textContent, 'Tick the box to continue');
    assert.deepStrictEqual(calls, [['/api/terms', undefined]]);
    const box = root.find('ck')[0].kids[0]; box.checked = true; box.listeners.change();
    assert.ok(root.find('yes')[0].cls.has('on')); assert.strictEqual(msg.textContent, '');
    await yes.fire('click');
    assert.strictEqual(await p, true); assert.ok(root.removed);
    assert.deepStrictEqual(calls[1], ['/api/terms', 'POST']);
  });

  await t('a second call while the popup is open shares it', async () => {
    reset(); let n = 0;
    const call = async () => { n++; return { accepted: false }; };
    const a = ui.gate(call, null, ''), b = ui.gate(call, null, '');
    assert.strictEqual(a, b);
    await new Promise(r => setTimeout(r, 5));
    popup().find('no')[0].fire('click'); assert.strictEqual(await a, false);
  });

  await t('Decline signs out and resolves false', async () => {
    reset(); let out = 0;
    const p = ui.gate(async () => ({ accepted: false }), async () => { out++; }, '');
    await new Promise(r => setTimeout(r, 5));
    const root = popup(); await root.find('no')[0].fire('click');
    assert.strictEqual(await p, false); assert.strictEqual(out, 1); assert.ok(root.removed);
  });

  await t('state unreadable (host down): no popup, resolves true so the page shows the host state', async () => {
    reset();
    assert.strictEqual(await ui.gate(async () => { throw new Error('boom'); }, null, ''), true);
    assert.strictEqual(body.kids.length, 0);
  });

  await t('Decline leaves a locked card; Review again asks again and calls onAccept', async () => {
    reset(); let accepted = false, n = 0, acc = 0;
    const call = async (path, o) => { if (o && o.method === 'POST') { accepted = true; return { ok: true }; } n++; return { accepted }; };
    const p = ui.gate(call, null, '', () => { acc++; });
    await new Promise(r => setTimeout(r, 5));
    await popup().find('no')[0].fire('click');
    assert.strictEqual(await p, false);
    const lock = popup(); assert.ok(lock && !lock.removed, 'locked card stays');
    assert.strictEqual(lock.find('rw').length, 0);
    await lock.find('yes')[0].fire('click');
    await new Promise(r => setTimeout(r, 5));
    const again = popup(); assert.strictEqual(again.find('rw').length, 4);
    again.find('ck')[0].kids[0].checked = true; again.find('ck')[0].kids[0].listeners.change();
    await again.find('yes')[0].fire('click');
    await new Promise(r => setTimeout(r, 5));
    assert.strictEqual(acc, 1); assert.ok(again.removed);
  });

  await t('save fails: message, popup stays, Accept can be tried again', async () => {
    reset(); let fail = true;
    const p = ui.gate(async (path, o) => { if (o && o.method === 'POST') { if (fail) throw new Error('x'); return { ok: true }; } return { accepted: false }; }, null, '');
    await new Promise(r => setTimeout(r, 5));
    const root = popup(); const box = root.find('ck')[0].kids[0]; box.checked = true; box.listeners.change();
    await root.find('yes')[0].fire('click');
    assert.strictEqual(root.find('tm')[0].textContent, 'Could not save. Try again.'); assert.ok(!root.removed);
    fail = false; await root.find('yes')[0].fire('click');
    assert.strictEqual(await p, true);
  });

  await t('only a literal true counts as accepted', async () => {
    reset();
    const p = ui.gate(async () => ({ accepted: 'yes' }), null, '');
    await new Promise(r => setTimeout(r, 5));
    assert.ok(popup()); await popup().find('no')[0].fire('click'); await p;
  });

  await t('page wiring: included before start(), gate runs before home, no innerHTML', async () => {
    const page = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/web/index.html'), 'utf8');
    const src = fs.readFileSync(path.join(__dirname, '../app/src/main/web-src/terms-ui.js'), 'utf8');
    const inc = page.indexOf('/* @include web-src/terms-ui.js */'), gate = page.indexOf('MatchiTerms.gate(api'), home = page.indexOf("for(const id of ['home'])");
    const ping = page.indexOf("await api('/api/ping');termsOk=true");
    assert.ok(inc > 0 && gate > inc && ping > gate && home > ping, 'agreement runs before ping and sign-in');
    assert.ok(!/innerHTML|outerHTML|insertAdjacentHTML/.test(src));
    assert.ok(/'\/api\/terms'/.test(src));
  });
  console.log('terms ui test passed');
})().catch(e => { console.error(e); process.exit(1); });
