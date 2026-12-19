(function () {
  'use strict';
  const REFRESH_MS = 30000;
  const WARN = 'Visible to the hotspot';
  const SHARE = 'MatchiTOOL';
  const { str } = typeof module !== 'undefined' && module.exports ? require('./data-check.js') : window.MatchiCheck;

  function norm(j) {
    const list = Array.isArray(j && j.mounts) ? j.mounts : [];
    return {
      on: !!(j && j.on), want: !!(j && j.want), ro: !(j && j.ro === false), hook: !!(j && j.hook),
      reason: j && typeof j.reason === 'string' && j.reason ? str(j.reason, 40) : null,
      warn: str(j && j.warn, 60) || WARN,
      mounts: list.filter((m) => m && typeof m.name === 'string').slice(0, 3).map((m) => ({ name: str(m.name, 24), source: !!m.source, mounted: !!m.mounted })),
    };
  }
  function statusParts(s) {
    if (s.reason) return { word: s.on ? 'On' : 'Off', tone: 'bad', note: s.reason };
    if (s.on) return { word: 'On', tone: 'ok', note: s.ro ? 'Read-only' : 'Read and write' };
    if (s.want) return { word: 'Restoring', tone: 'wait', note: '' };
    return { word: 'Off', tone: 'off', note: '' };
  }
  const LABELS = { 'Internal': 'Internal storage', 'External': 'External storage', 'SDCard': 'SD card' };
  function mountRows(s) {
    return s.mounts.map((m) => ({ name: LABELS[m.name] || m.name, text: !m.source ? 'Missing' : m.mounted ? 'Mounted' : 'Not mounted' }));
  }
  function act(s, kind, value) {
    const v = !!value;
    if (kind === 'hook') return { call: true, path: 'hook', body: { on: v } };
    if (kind === 'on') return { call: true, body: { on: v, ro: s.ro } };
    return { call: true, body: { on: s.on || s.want, ro: v } };
  }
  function doneText(kind, value) {
    if (kind === 'on') return 'Shares ' + (value ? 'on' : 'off');
    if (kind === 'hook') return 'Hook ' + (value ? 'on' : 'off');
    return value ? 'Read-only' : 'Read and write';
  }
  function advWord(a) { return a && a.wait ? 'Starting' : a && a.on ? 'On' : 'Off'; }
  function addr(host) {
    const h = /^[0-9]{1,3}([.][0-9]{1,3}){3}$/.test(host || '') ? host : '192.168.0.1', bs = String.fromCharCode(92);
    return { win: bs + bs + h, smb: 'smb://' + h };
  }
  const H = { norm, statusParts, mountRows, act, doneText, advWord, addr, WARN, SHARE, REFRESH_MS };
  if (typeof module !== 'undefined' && module.exports) { module.exports = H; return; }
  if (typeof document === 'undefined') return;

  const el = (tag, cls, text) => { const e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; };
  const MODAL = 'accessModal';
  const css = document.createElement('style');
  css.textContent = '.ac-line{display:flex;align-items:center;flex-wrap:wrap;gap:4px 6px;margin-top:6px;font-size:12px;font-weight:700;color:var(--mut)}' +
    '.ac-line .ac-k{color:var(--fg)}.ac-line .ac-n{font-weight:500;font-size:11px}' +
    '.ac-dot{width:7px;height:7px;border-radius:50%;background:var(--mut);box-shadow:0 0 0 2px rgba(145,165,194,.2)}' +
    '.ac-line.ok{color:var(--good)}.ac-line.ok .ac-dot{background:var(--good);box-shadow:0 0 0 2px rgba(40,217,154,.22)}' +
    '.ac-line.bad{color:var(--danger)}.ac-line.bad .ac-dot{background:var(--danger);box-shadow:0 0 0 2px rgba(255,100,124,.22)}' +
    '.ac-line.wait .ac-dot{background:var(--acc2);box-shadow:0 0 0 2px rgba(85,182,255,.22)}' +
    '#accessModal h3.title{font-size:20px!important;margin:0 0 12px!important}' +
    '#accessModal .ac-h{font-weight:800;font-size:12.5px;margin:9px 0 1px;color:var(--fg)}#accessModal .ac-h:first-of-type{margin-top:0}' +
    '#accessModal .ac-p{color:var(--mut);font-size:10.5px;line-height:1.4}' +
    '#accessModal .ac-addr{display:grid;grid-template-columns:auto 1fr;gap:2px 14px;margin:6px 0 2px;padding:7px 10px;font-size:10.5px;background:#102039;border:1px solid var(--bd);border-radius:10px;overflow-x:auto}' +
    '#accessModal .ac-addr span{white-space:nowrap}#accessModal .ac-addr .l{color:var(--mut)}' +
    '#accessModal .ac-addr .v{color:var(--acc2);font-family:ui-monospace,Menlo,Consolas,monospace}' +
    '#accessModal .ac-pills{display:flex;flex-wrap:wrap;gap:8px;margin-top:14px}' +
    '#accessModal .ac-pill.ac-pill.ac-pill{min-height:34px!important;padding:5px 15px!important;font-size:13px!important;font-weight:700!important;border-radius:11px!important;background:#0f1d33!important;border:1px solid var(--bd)!important;color:var(--fg)!important;box-shadow:none!important}' +
    '#accessModal .ac-pill.ac-pill.ac-pill[aria-pressed=true]{background:rgba(40,217,154,.14)!important;border-color:var(--good)!important;color:#3be0a8!important}' +
    '#accessModal .ac-pill.ac-pill.ac-pill.wait{background:rgba(85,182,255,.12)!important;border-color:var(--acc2)!important;color:var(--acc2)!important}' +
    '#accessModal .ac-pill.ac-pill.ac-pill:disabled{opacity:.6}' +
    '@media (max-width:520px){#accessModal .ac-pills{flex-wrap:nowrap;gap:6px}#accessModal .ac-pill.ac-pill.ac-pill.ac-pill{flex:1 1 auto;min-width:0;padding:5px 6px!important;font-size:12.5px!important;white-space:nowrap;text-align:center}}' +
    '#accessModal .ac-rows{margin-top:8px;font-size:11px;color:var(--mut)}#accessModal .ac-rows div{display:flex;justify-content:space-between;gap:8px;padding:3px 0;border-top:1px solid var(--bd)}' +
    '#accessModal .ac-risk{margin-top:12px;border:1px solid var(--bd);border-radius:11px;overflow:hidden}' +
    '#accessModal .ac-risk .rh,#accessModal .ac-risk .rr{display:flex;gap:10px;align-items:flex-start;padding:8px 12px}' +
    '#accessModal .ac-risk .rh{justify-content:space-between;background:#12294a;color:var(--mut);font-size:10.5px;font-weight:700}' +
    '#accessModal .ac-risk .rr{border-top:1px solid var(--bd)}#accessModal .ac-risk .rr.hi{background:rgba(255,100,124,.06)}' +
    '#accessModal .ac-risk .rt{flex:1}#accessModal .ac-risk .rn{font-weight:800;font-size:12.5px;color:var(--fg)}#accessModal .ac-risk .rr.hi .rn{color:#ff8a9b}' +
    '#accessModal .ac-risk .rd{color:var(--mut);font-size:10.5px;line-height:1.4}' +
    '#accessModal .ac-risk .rb{flex:none;padding:1px 9px;border-radius:20px;font-size:10.5px;font-weight:700}' +
    '#accessModal .ac-risk .rb.lo{background:rgba(85,182,255,.14);color:var(--acc2)}#accessModal .ac-risk .rb.md{background:rgba(245,165,36,.14);color:#f5a524}#accessModal .ac-risk .rb.hi{background:rgba(255,100,124,.16);color:var(--danger)}';
  document.head.appendChild(css);

  let timer = 0, busy = false, cur = norm(null);
  let ui = null; // modal parts while it is open
  const RISKS = [
    ['Shares', 'No password. Anyone on the hotspot can see your files. Needs root.', 'md', 'Medium'],
    ['Read-only', 'On: view and copy only. Off: anyone on the hotspot can also edit and delete.', 'md', 'Medium'],
    ['Hook', 'Re-mounts folders when Samba starts. Runs a root script at boot and every 30 s. Turn off to remove it.', 'lo', 'Low'],
    ['Advanced', 'Root without Magisk, some firmware only. Any device that can reach the router gets full control, and you can\'t revoke it. Blocks ZTE firmware updates (FOTA) until you turn it off.', 'hi', 'High'],
  ];
  const adv = () => (window.MatchiAdvanced ? window.MatchiAdvanced.get() : { on: false, wait: false });

  function line(host, tone, key, word, note) {
    host.textContent = ''; host.className = 'ac-line ' + tone;
    host.appendChild(el('span', 'ac-k', key)); host.appendChild(el('span', '', word));
    if (note) host.appendChild(el('span', 'ac-n', note));
  }
  function paint() {
    const s = cur, p = statusParts(s), a = adv();
    if (!ui) return;
    ui.pills.on.setAttribute('aria-pressed', String(s.on));
    ui.pills.ro.setAttribute('aria-pressed', String(s.ro));
    ui.pills.hook.setAttribute('aria-pressed', String(s.hook));
    ui.pills.adv.setAttribute('aria-pressed', String(!!(a.on || a.wait)));
    ui.pills.adv.classList.toggle('wait', !!a.wait && !a.on);
    ui.stat.style.display = (!s.on && !s.want && (!s.reason || s.reason === 'Needs root')) ? 'none' : '';
    line(ui.stat, p.tone, 'Shares', p.word, p.note);
    ui.rows.textContent = '';
    if (s.on) for (const r of mountRows(s)) { const d = el('div'); d.appendChild(el('span', '', r.name)); d.appendChild(el('span', '', r.text)); ui.rows.appendChild(d); }
    ui.err.style.display = a.err ? '' : 'none';
    if (a.err) line(ui.err, 'bad', 'Advanced error', a.err, a.errAt ? new Date(a.errAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : '');
    if (a.on) { const d = el('div'); d.appendChild(el('span', '', 'FOTA')); d.appendChild(el('span', '', a.fota ? 'Disabled' : 'Still enabled')); ui.rows.appendChild(d); }
  }
  function draw(s) {
    cur = s; paint();
  }
  async function load(quiet) {
    try { draw(norm(await api('/api/samba/status', { quiet: true }))); } catch (e) { if (!quiet) createToast('Shares: ' + String((e && e.message) || e).slice(0, 100), 'red'); }
    if (window.MatchiAdvanced) window.MatchiAdvanced.load(true);
  }
  async function send(kind, value) {
    if (busy) { draw(cur); return; }
    busy = true;
    const a = act(cur, kind, value);
    try {
      draw(norm(await api(a.path === 'hook' ? '/api/samba/hook' : '/api/samba/set', { method: 'POST', body: JSON.stringify(a.body) })));
      createToast(doneText(kind, value), value ? 'green' : 'blue');
    } catch (e) { createToast(String((e && e.message) || e).slice(0, 120), 'red'); load(true); }
    finally { busy = false; }
  }
  // Refresh only while open.
  function arm() { clearTimeout(timer); timer = setTimeout(() => { if (!ui) return; if (!document.hidden) load(true); arm(); }, REFRESH_MS); }

  function pill(label, onClick) {
    const b = el('button', 'ac-pill', label); b.type = 'button'; b.setAttribute('aria-pressed', 'false');
    b.onclick = () => onClick(b.getAttribute('aria-pressed') !== 'true');
    return b;
  }
  function openModal() {
    createModal({ name: MODAL, title: 'Access', maxWidth: '460px', showConfirm: false, onClose: () => { ui = null; clearTimeout(timer); return true; }, content: '' });
    const body = document.querySelector('#' + MODAL + ' .content'); if (!body) return;
    const a = addr(location.hostname);
    body.appendChild(el('div', 'ac-p', 'Open this device\'s storage from a device on the hotspot. Go to:'));
    const ad = el('div', 'ac-addr');
    for (const [l, v] of [['Windows', a.win], ['Android, Mac, Linux', a.smb]]) { ad.appendChild(el('span', 'l', l)); ad.appendChild(el('span', 'v', v)); }
    body.appendChild(ad);
    const advToggle = async (v) => {
      if (!window.MatchiAdvanced) return;
      if (!v) { window.MatchiAdvanced.send(v); return; }
      const ok = await askConfirm(
        'Advanced gives full control of the router to any device that can reach it. There is no consent screen, ' +
        'and you can\'t revoke it from Magisk or KernelSU. It also turns off ZTE firmware updates (FOTA) while it is on. ' +
        'Turn Advanced off to restore updates.',
        'Turn on', true);
      if (ok) window.MatchiAdvanced.send(v);
    };
    const pills = { on: pill('Shares', (v) => send('on', v)), ro: pill('Read-only', (v) => send('ro', v)), hook: pill('Hook', (v) => send('hook', v)), adv: pill('Advanced', advToggle) };
    const row = el('div', 'ac-pills'); for (const k of ['on', 'ro', 'hook', 'adv']) row.appendChild(pills[k]);
    body.appendChild(row);
    const stat = el('div', 'ac-line off'), rows = el('div', 'ac-rows'), err = el('div', 'ac-line bad');
    err.style.display = 'none';
    body.appendChild(stat); body.appendChild(rows); body.appendChild(err);
    const risk = el('div', 'ac-risk'), rh = el('div', 'rh'); rh.appendChild(el('span', '', 'Toggle')); rh.appendChild(el('span', '', 'Risk')); risk.appendChild(rh);
    for (const [n, d, lv, t] of RISKS) {
      const r = el('div', 'rr' + (lv === 'hi' ? ' hi' : '')), c = el('div', 'rt');
      c.appendChild(el('div', 'rn', n)); c.appendChild(el('div', 'rd', d)); r.appendChild(c); r.appendChild(el('span', 'rb ' + lv, t)); risk.appendChild(r);
    }
    body.appendChild(risk);
    ui = { pills, stat, rows, err };
    showModal('#' + MODAL); paint(); load(true); arm();
  }

  function mount() {
    const host = document.querySelector('.actions-buttons'); if (!host || document.getElementById('accessBtn')) return;
    const b = el('button', '', 'Access'); b.id = 'accessBtn'; b.type = 'button'; b.onclick = openModal;
    host.appendChild(b);
    // Keep Access last.
    try { new MutationObserver(() => { if (host.lastElementChild !== b) host.appendChild(b); }).observe(host, { childList: true }); } catch (e) { /* stays where it landed */ }
    if (window.MatchiAdvanced) window.MatchiAdvanced.subscribe(paint);
  }
  const boot = () => { if (typeof api === 'function') mount(); };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot); else boot();
  window.addEventListener('load', boot); // safety net: mount() ignores a second call
})();
