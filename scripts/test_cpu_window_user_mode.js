const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const html = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/web/index.html'), 'utf8');
const block = html.slice(html.indexOf('/* CPU-BEGIN */'), html.indexOf('/* CPU-END */'));
let fails = 0; const ok = (c, m) => { console.log((c ? 'PASS ' : 'FAIL ') + m); if (!c) fails++; };
const TEXT = [0, 1, 2, 3, 4, 5, 6, 7].map((i) => `C|${i}|1|${i < 4 ? 936000 : 1536000}|${i < 4 ? 1846000 : 2301000}|schedutil|`).join('\n') +
  '\nAGL|userspace conservative powersave performance schedutil\nAGB|userspace conservative powersave performance schedutil\nAFL|\nAFB|\nBOOT|0\n';
(async () => {
  const b = await chromium.launch(), page = await b.newPage(), errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.setContent('<div id="modal-root"></div>');
  await page.evaluate(({ block, TEXT }) => {
    window.__toasts = []; window.__root = 0; window.__api = [];
    window.esc = (t) => String(t).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
    window.api = async (p) => { window.__api.push(p); return p === '/api/matchi_cpu' ? { text: TEXT } : {}; };
    window.MatchiRadio = { matchiUserMode: async () => true };
    window.runShellWithRoot = async () => { window.__root++; return { success: true, content: '' }; };
    window.createToast = (t) => window.__toasts.push(t); window.askConfirm = async () => true;
    window.createModal = (o) => { const bg = document.createElement('div'); bg.className = 'modal-bg'; const m = document.createElement('div'); m.className = 'modal'; m.id = o.name; m.innerHTML = o.content + '<div class="mfoot"><button class="mclose">Close</button></div>'; bg.appendChild(m); document.body.appendChild(bg); return { el: m }; };
    window.showModal = (n) => document.getElementById(n).closest('.modal-bg').classList.add('show');
    window.CPU = new Function(block + '; return CPU;')();
  }, { block, TEXT });
  await page.evaluate(() => window.CPU.open());
  const t = await page.evaluate(() => ({
    gov: ['little', 'big'].map((c) => document.getElementById('lcpu_gov_' + c).value + ':' + document.getElementById('lcpu_gov_' + c).disabled),
    save: document.getElementById('lcpu_save').disabled, remove: document.getElementById('lcpu_remove').disabled,
    note: document.getElementById('lcpu_boot').textContent, cores: document.querySelectorAll('[data-core]').length,
    api: window.__api.slice(), root: window.__root,
  }));
  ok(t.gov.join() === 'schedutil:true,schedutil:true', 'modes show schedutil and are greyed ' + t.gov);
  ok(t.save && t.remove, 'Save and Remove greyed');
  ok(/Read-only without root/.test(t.note), 'note says read-only without root');
  ok(t.cores === 8, '8 cores shown');
  ok(t.api.every((p) => p === '/api/matchi_cpu') && t.api.length >= 1 && t.root === 0, 'state read through /api/matchi_cpu, root shell never called');
  await page.evaluate(() => document.querySelector('[data-core="5"]').click()); await page.waitForTimeout(100);
  const u = await page.evaluate(() => ({ toasts: window.__toasts.slice(), root: window.__root }));
  ok(u.toasts.includes('Needs root') && u.root === 0, 'tapping a core says Needs root and writes nothing');
  ok(errors.length === 0, 'no page errors ' + errors.join(' | '));
  await page.evaluate(() => { window.CPU && 0; }); await b.close(); process.exit(fails ? 1 : 0);
})();
