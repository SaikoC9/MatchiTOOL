(function () {
  'use strict';
  const REFRESH_MS = 30000;
  const WARN = 'Visible to the hotspot';
  const SHARE = 'MatchiTOOL';
  const str = (v, n) => (typeof v === 'string' ? v : '').slice(0, n || 80);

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
    if (s.on) return { call: true, body: { on: true, ro: v } };
    return { call: false, ro: v };
  }
  function doneText(kind, value) {
    if (kind === 'on') return 'Shares ' + (value ? 'on' : 'off');
    if (kind === 'hook') return 'Hook ' + (value ? 'on' : 'off');
    return value ? 'Read-only' : 'Read and write';
  }
  // Advanced (root bootstrap) word; a is the MatchiAdvanced state.
  function advWord(a) { return a && a.wait ? 'Starting' : a && a.on ? 'On' : 'Off'; }
  // Share addresses for a connected device; host falls back to the usual hotspot IP.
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
    '#accessModal .ac-rows{margin-top:8px;font-size:11px;color:var(--mut)}#accessModal .ac-rows div{display:flex;justify-content:space-between;gap:8px;padding:3px 0;border-top:1px solid var(--bd)}' +
    '#accessModal .ac-warn{display:flex;gap:10px;align-items:flex-start;margin-top:12px;padding:10px 12px;border:1px solid rgba(245,165,36,.4);border-radius:11px;background:rgba(245,165,36,.07);color:#f5a524;line-height:1.5}' +
    '#accessModal .ac-warn svg{flex:none;width:16px;height:16px;margin-top:2px}';
  document.head.appendChild(css);

  const NS = 'http://www.w3.org/2000/svg';
  function warnIcon() {
    const svg = document.createElementNS(NS, 'svg');
    for (const [n, v] of [['viewBox', '0 0 24 24'], ['fill', 'none'], ['stroke', 'currentColor'], ['stroke-width', '2'], ['stroke-linecap', 'round'], ['stroke-linejoin', 'round'], ['aria-hidden', 'true']]) svg.setAttribute(n, v);
    for (const d of ['M12 4 21 19H3Z', 'M12 10v4', 'M12 16.6v.1']) { const p = document.createElementNS(NS, 'path'); p.setAttribute('d', d); svg.appendChild(p); }
    return svg;
  }

  let timer = 0, busy = false, pend = null, cur = norm(null);
  let ui = null; // modal parts while it is open
  const adv = () => (window.MatchiAdvanced ? window.MatchiAdvanced.get() : { on: false, wait: false });

  function line(host, tone, key, word, note) {
    host.textContent = ''; host.className = 'ac-line ' + tone;
    host.appendChild(el('span', 'ac-dot')); host.appendChild(el('span', 'ac-k', key)); host.appendChild(el('span', '', word));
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
    line(ui.stat, p.tone, 'Shares', p.word, p.note);
    ui.rows.textContent = '';
    if (s.on) for (const r of mountRows(s)) { const d = el('div'); d.appendChild(el('span', '', r.name)); d.appendChild(el('span', '', r.text)); ui.rows.appendChild(d); }
  }
  function draw(s) {
    if (s.on) pend = null; else if (pend !== null) s.ro = pend;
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
      if (!a.call) { pend = a.ro; draw(cur); createToast(doneText(kind, value), 'blue'); return; }
      draw(norm(await api(a.path === 'hook' ? '/api/samba/hook' : '/api/samba/set', { method: 'POST', body: JSON.stringify(a.body) })));
      createToast(doneText(kind, value), value ? 'green' : 'blue');
    } catch (e) { createToast(String((e && e.message) || e).slice(0, 120), 'red'); load(true); }
    finally { busy = false; }
  }
  // refresh only while the modal is open
  function arm() { clearTimeout(timer); timer = setTimeout(() => { if (!ui) return; if (!document.hidden) load(true); arm(); }, REFRESH_MS); }

  function section(parent, title, text) { parent.appendChild(el('div', 'ac-h', title)); parent.appendChild(el('div', 'ac-p', text)); }
  function pill(label, onClick) {
    const b = el('button', 'ac-pill', label); b.type = 'button'; b.setAttribute('aria-pressed', 'false');
    b.onclick = () => onClick(b.getAttribute('aria-pressed') !== 'true');
    return b;
  }
  function openModal() {
    createModal({ name: MODAL, title: 'Access', maxWidth: '460px', showConfirm: false, onClose: () => { ui = null; clearTimeout(timer); return true; }, content: '' });
    const body = document.querySelector('#' + MODAL + ' .content'); if (!body) return;
    const a = addr(location.hostname);
    section(body, 'Shares', "Lets devices on the hotspot open this device's storage. On a connected device, go to:");
    const ad = el('div', 'ac-addr');
    for (const [l, v] of [['Windows', a.win], ['Android, Mac, Linux', a.smb]]) { ad.appendChild(el('span', 'l', l)); ad.appendChild(el('span', 'v', v)); }
    body.appendChild(ad);
    section(body, 'Read-only', 'On: others can only view and copy files. Off: they can also edit and delete.');
    section(body, 'Hook', 'Mounts the folders again each time Samba starts.');
    section(body, 'Advanced', 'Gives MatchiTOOL root when there is no Magisk. Works only on some firmware.');
    const pills = { on: pill('Shares', (v) => send('on', v)), ro: pill('Read-only', (v) => send('ro', v)), hook: pill('Hook', (v) => send('hook', v)), adv: pill('Advanced', (v) => { if (window.MatchiAdvanced) window.MatchiAdvanced.send(v); }) };
    const row = el('div', 'ac-pills'); for (const k of ['on', 'ro', 'hook', 'adv']) row.appendChild(pills[k]);
    body.appendChild(row);
    const stat = el('div', 'ac-line off'), rows = el('div', 'ac-rows');
    body.appendChild(stat); body.appendChild(rows);
    const warn = el('div', 'ac-warn'); warn.appendChild(warnIcon());
    const wt = el('div'); wt.appendChild(el('div', '', 'Shares are visible to the hotspot. Needs root.')); wt.appendChild(el('div', '', 'Advanced opens a root channel without Magisk.'));
    warn.appendChild(wt); body.appendChild(warn);
    ui = { pills, stat, rows };
    showModal('#' + MODAL); paint(); load(true); arm();
  }

  // Access button goes in the Home button grid, after the other buttons.
  function mount() {
    const host = document.querySelector('.actions-buttons'); if (!host || document.getElementById('accessBtn')) return;
    const b = el('button', '', 'Access'); b.id = 'accessBtn'; b.type = 'button'; b.onclick = openModal;
    host.appendChild(b);
    // other scripts add their buttons later: keep Access last
    try { new MutationObserver(() => { if (host.lastElementChild !== b) host.appendChild(b); }).observe(host, { childList: true }); } catch (e) { /* stays where it landed */ }
    if (window.MatchiAdvanced) window.MatchiAdvanced.subscribe(paint);
  }
  // Mount at once so the button is there on the first paint. The old load + 1.5 s delay made it pop in late after every reload.
  // Late buttons from other scripts are handled by the observer in mount(), which keeps Access last.
  const boot = () => { if (typeof api === 'function') mount(); };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot); else boot();
  window.addEventListener('load', boot); // safety net: mount() ignores a second call
})();
