function mountPerfMode() {
  'use strict';
  const R = window.MatchiRadio, host = document.querySelector('.actions-buttons');
  if (!R || !host || document.getElementById('matchi_perf_btn')) return;
  let busy = false;
  const toast = (t, c) => { try { createToast(t, c); } catch (_) { /* not fatal */ } };
  const word = (v) => (v === '1' ? 'ON' : 'OFF');
  async function applyLive(on) {
    const v = on ? 1 : 0, list = on ? '4 5 6 7' : '7 6 5 4', all = '4 5 6 7';
    const cmd = 'ok=0; for pass in 1 2 3 4; do for n in ' + list + '; do f=/sys/devices/system/cpu/cpu$n/online; [ -w $f ] && echo ' + v + ' > $f 2>/dev/null; done; sleep 0.4; ok=0; for n in ' + all + '; do read -r x < /sys/devices/system/cpu/cpu$n/online 2>/dev/null; [ "$x" = "' + v + '" ] && ok=$((ok+1)); done; [ $ok -eq 4 ] && break; done; echo "MATCHI_CORES=$ok"';
    try {
      const r = await runShellWithRoot(cmd, 20000);
      const t = typeof r === 'string' ? r : (r && (r.content || r.text)) || '';
      const m = /MATCHI_CORES=(\d+)/.exec(t);
      return m ? Number(m[1]) : 0;
    } catch (_) { return 0; }
  }
  async function toggle() {
    if (busy || R.isBusy()) return;
    busy = true; b.disabled = true;
    try {
      const cur = (await R.readRadio()).perf;
      if (cur !== '0' && cur !== '1') { toast('Not supported', 'red'); return; }
      const next = cur === '1' ? '0' : '1';
      await R.setRouter({ goformId: 'PERFORMANCE_MODE_SETTING', performance_mode: next }, true);
      let r = null; try { r = await R.readRadio(); } catch (_) { /* shown below */ }
      if (r && r.perf === next) {
        const denied = await R.matchiUserMode().catch(() => false);
        const n = denied ? 0 : await applyLive(next === '1');
        if (n === 4) toast('Performance ' + word(next), 'green');
        else if (denied) toast('Performance ' + word(next) + ' saved. Needs root to apply now.', 'green');
        else toast('Performance ' + word(next) + ': ' + n + ' of 4 cores switched', 'orange');
      }
      else toast('Router rejected the change', 'red');
    } catch (e) { toast('Failed: ' + e.message, 'red'); }
    finally { busy = false; b.disabled = false; }
  }
  const b = document.createElement('button');
  b.id = 'matchi_perf_btn'; b.type = 'button'; b.textContent = 'Performance mode'; b.onclick = toggle;
  const ref = document.getElementById('matchi_changeip_btn');
  if (ref && ref.parentNode === host) ref.after(b); else host.appendChild(b);
}
