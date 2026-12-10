(function () {
  'use strict';
  // Advanced (root bootstrap) logic only. The Access card in samba-ui.js draws it.
  // State: on = socket is up; wait = staged, socket not up yet (shown as "Starting").
  let st = { on: false, wait: false, granted: false, manager: '' }, subs = [], busy = false, pollTimer = 0;
  const emit = () => { for (const f of subs) { try { f(st); } catch (e) { /* a bad listener must not stop the rest */ } } };
  function put(s, wait) {
    st = { on: !!(s && s.sambaBootstrapActive), wait: !!wait, granted: !!(s && s.granted), manager: String((s && s.manager) || '').slice(0, 24) };
    emit();
  }
  async function load(quiet) {
    try { put(await api('/api/root/status', { quiet: true })); }
    catch (e) { if (!quiet) createToast('Advanced: ' + String((e && e.message) || e).slice(0, 100), 'red'); }
  }

  function pollUntilActive() {
    clearTimeout(pollTimer);
    let tries = 0, warned = false;
    const tick = async () => {
      tries++;
      try {
        const s = await api('/api/root/status', { quiet: true });
        if (s && s.sambaBootstrapActive) { put(s); createToast('Root bootstrap is now active.', 'green'); return; }
      } catch (e) { /* quiet: keep polling */ }
      if (!st.wait) return;
      if (tries === 30 && !warned) {
        warned = true;
        createToast('Still starting. This can take longer right after a reboot. It will flip on by itself once ready.', 'orange');
      }
      pollTimer = setTimeout(tick, tries < 30 ? 3000 : 15000);
    };
    pollTimer = setTimeout(tick, 3000);
  }

  async function send(value) {
    if (busy) { emit(); return; }
    busy = true;
    try {
      const r = await api('/api/root/samba-bootstrap', { method: 'POST', body: JSON.stringify({ enable: value }) });
      // staged ok but the root socket isn't up yet: keep it on as "Starting"
      if (value && r.ok && !r.active) { put({ sambaBootstrapActive: false }, true); pollUntilActive(); }
      else { put({ sambaBootstrapActive: r.active }); clearTimeout(pollTimer); }
      createToast(String(r.message || '').slice(0, 160), r.ok ? 'green' : 'red');
    } catch (e) { createToast(String((e && e.message) || e).slice(0, 120), 'red'); load(true); }
    finally { busy = false; }
  }

  window.MatchiAdvanced = { get: () => st, load, send, subscribe: (f) => { if (typeof f === 'function') subs.push(f); } };
})();
