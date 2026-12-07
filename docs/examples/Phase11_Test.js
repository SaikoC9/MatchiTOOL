// @matchi-name Phase 11 Test
// @matchi-version 1.0
// @matchi-description Plugin sweep as app user. Install as Phase11_Test.js. Switches itself off at the end.
(async () => {
  const NAME = 'Phase11_Test.js', JOB = 'sleep 611';
  const out = [];
  const add = (s, ok, d) => out.push((ok === true ? 'PASS ' : ok === false ? 'FAIL ' : 'INFO ') + s + (d ? ': ' + d : ''));
  const post = (u, b) => api(u, { method: 'POST', body: JSON.stringify(b) });
  const state = async () => ((await post('/api/plugins/state', { name: NAME })).sweep) || {};
  const run = async () => {
    const s0 = await state();
    add('scan runs', s0.rootOk === true, 'rootOk=' + s0.rootOk + ' asUser=' + s0.asUser);
    if (s0.asUser !== true) add('mode', null, 'root works; this test is for app user');
    await matchi.user('nohup ' + JOB + ' >/dev/null 2>&1 &');
    await matchi.wait(700);
    const s1 = await state();
    const c = (s1.candidates || []).filter(x => (x.args || '').includes(JOB));
    add('job found by tag', c.length === 1 && c[0].how === 'tag', JSON.stringify(c.map(x => [x.pid, x.how])));
    add('scan complete', s1.complete === true);
    const alive = async () => (await matchi.user("ps -A -o ARGS | grep -c '[s]leep 611'")).content.trim();
    add('job runs before stop', (await alive()) === '1', 'count=' + (await alive()));
    const r = await post('/api/plugins/delete', { name: NAME, stop: true, keep: true, planHash: '', sweepHash: s1.sweepHash || '', undoHash: '' });
    add('stop ok', r.ok === true && r.disabled === true, JSON.stringify(r.stop || r).slice(0, 300));
    add('job gone after stop', (await alive()) === '0', 'count=' + (await alive()));
    const s2 = await state();
    add('rescan clean', (s2.candidates || []).length === 0 && s2.complete === true);
  };
  const go = async () => {
    out.length = 0;
    try { await run(); } catch (e) { add('error', false, String(e && e.message || e)); }
    await matchi.user('pkill -f "' + JOB + '" 2>/dev/null; true');
    const text = out.join('\n');
    matchi.copy(text);
    createModal({ name: 'p11res', title: 'Phase 11 test', content: '<pre style="white-space:pre-wrap">' + matchi.escapeHtml(text) + '</pre>', showConfirm: false, closeBtnText: 'Close', onClose: () => true });
    showModal('#p11res');
  };
  const b = document.createElement('button');
  b.textContent = 'Test phase 11';
  b.onclick = async () => { b.disabled = true; await go(); b.disabled = false; };
  matchi.menu().appendChild(b);
})();
