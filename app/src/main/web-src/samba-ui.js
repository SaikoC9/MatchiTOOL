(function () {
  'use strict';
  const REFRESH_MS = 30000;
  const WARN = 'Visible to the hotspot';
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
  function mountRows(s) {
    return s.mounts.map((m) => ({ name: m.name, text: !m.source ? 'Missing' : m.mounted ? 'Mounted' : 'Not mounted' }));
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
  const H = { norm, statusParts, mountRows, act, doneText, WARN, REFRESH_MS };
  if (typeof module !== 'undefined' && module.exports) { module.exports = H; return; }
  if (typeof document === 'undefined') return;

  const el = (tag, cls, text) => { const e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; };
  const css = document.createElement('style');
  css.textContent = '#sambaCard{margin-top:12px;background:#0a1626;border:1px solid var(--bd);border-radius:12px;padding:10px 12px;font-size:12px}' +
    '#sambaCard .sb-top{display:flex;align-items:center;justify-content:space-between;gap:8px}' +
    '#sambaCard .sb-title{font-weight:800;font-size:13px}' +
    '#sambaCard button{min-height:28px;padding:3px 10px;font-size:12px;border-radius:7px}' +
    '#sambaCard .sb-stat{display:flex;align-items:center;flex-wrap:wrap;gap:4px 6px;margin-top:6px}' +
    '#sambaCard .sb-state{display:flex;align-items:center;gap:6px;font-weight:700;font-size:12px;color:var(--mut)}' +
    '#sambaCard .sb-dot{width:7px;height:7px;border-radius:50%;background:var(--mut);box-shadow:0 0 0 2px rgba(145,165,194,.2)}' +
    '#sambaCard .sb-state.ok{color:var(--good)}#sambaCard .sb-state.ok .sb-dot{background:var(--good);box-shadow:0 0 0 2px rgba(40,217,154,.22)}' +
    '#sambaCard .sb-state.bad{color:var(--danger)}#sambaCard .sb-state.bad .sb-dot{background:var(--danger);box-shadow:0 0 0 2px rgba(255,100,124,.22)}' +
    '#sambaCard .sb-state.wait .sb-dot{background:var(--acc2);box-shadow:0 0 0 2px rgba(85,182,255,.22)}' +
    '#sambaCard .sb-note1{font-weight:500;font-size:11px;color:var(--mut)}' +
    '#sambaCard .sb-sw{display:flex;gap:16px;flex-wrap:wrap;margin-top:8px}' +
    '#sambaCard .sb-rows{margin-top:6px;font-size:11px;color:var(--mut)}#sambaCard .sb-rows div{display:flex;justify-content:space-between;gap:8px;padding:3px 0;border-top:1px solid var(--bd)}' +
    '#sambaCard .sb-warn{font-size:10.5px;color:#f5a524;margin-top:6px;line-height:1.4}';
  document.head.appendChild(css);

  let box = null, stBox = null, swBox = null, rows = null, warn = null, swOn = null, swRo = null, swHook = null, timer = 0, busy = false, loaded = false, pend = null, cur = norm(null);
  function draw(s) {
    if (s.on) pend = null; else if (pend !== null) s.ro = pend;
    cur = s;
    const p = statusParts(s);
    stBox.textContent = '';
    const line = el('div', 'sb-state ' + p.tone); line.appendChild(el('span', 'sb-dot')); line.appendChild(el('span', '', p.word));
    stBox.appendChild(line);
    if (p.note) stBox.appendChild(el('span', 'sb-note1', p.note));
    swOn.update(s.on); swRo.update(s.ro); swHook.update(s.hook);
    rows.textContent = '';
    for (const r of mountRows(s)) { const d = el('div'); d.appendChild(el('span', '', r.name)); d.appendChild(el('span', '', r.text)); rows.appendChild(d); }
    warn.textContent = s.warn;
  }
  async function load(quiet) {
    try { draw(norm(await api('/api/samba/status', { quiet: true }))); loaded = true; } catch (e) { if (!quiet) createToast('Shares: ' + String((e && e.message) || e).slice(0, 100), 'red'); }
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
  function arm() { clearTimeout(timer); timer = setTimeout(() => { if (!document.hidden && box.offsetParent !== null) load(true); arm(); }, REFRESH_MS); }
  function mount() {
    const home = document.getElementById('home'); if (!home || document.getElementById('sambaCard')) return;
    box = el('div'); box.id = 'sambaCard';
    const top = el('div', 'sb-top'); top.appendChild(el('span', 'sb-title', 'Shares'));
    const rf = el('button', '', 'Refresh'); rf.type = 'button'; top.appendChild(rf);
    stBox = el('div', 'sb-stat'); const st0 = el('div', 'sb-state wait'); st0.appendChild(el('span', 'sb-dot')); st0.appendChild(el('span', '', 'Loading')); stBox.appendChild(st0);
    swOn = createSwitch({ text: 'On', value: false, onChange: (v) => send('on', v) });
    swRo = createSwitch({ text: 'Read-only', value: true, onChange: (v) => send('ro', v) });
    swHook = createSwitch({ text: 'Hook', value: false, onChange: (v) => send('hook', v) });
    swBox = el('div', 'sb-sw'); swBox.appendChild(swOn); swBox.appendChild(swRo); swBox.appendChild(swHook);
    rows = el('div', 'sb-rows'); warn = el('div', 'sb-warn', WARN);
    box.appendChild(top); box.appendChild(stBox); box.appendChild(swBox); box.appendChild(rows); box.appendChild(warn); home.appendChild(box);
    const place = () => { const g = document.getElementById('guardCard') || document.getElementById('dash_radio'); if (g && g.parentNode === home && g.nextElementSibling !== box) g.after(box); };
    place();
    try { new MutationObserver(place).observe(home, { childList: true }); } catch (e) { setTimeout(place, 1500); setTimeout(place, 5000); }
    rf.onclick = () => load(false);
    load(true); arm();
    const first = setInterval(() => { if (loaded) clearInterval(first); else if (!document.hidden && box.offsetParent !== null) load(true); }, 3000);
  }
  window.addEventListener('load', () => { if (typeof TOKEN === 'string' && typeof api === 'function') setTimeout(mount, 900); });
})();
