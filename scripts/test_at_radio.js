const fs = require('fs'), assert = require('assert');
const src = fs.readFileSync(__dirname + '/../app/src/main/web-src/radio-core.js', 'utf8');
const calls = [];                       // every api() call, in order
let reply = () => ({});
const api = async (path, opt) => { const body = opt && opt.body ? JSON.parse(opt.body) : {}; calls.push({ path, body }); return reply(path, body); };
const win = {};
new Function('window', 'api', src)(win, api);
const R = win.MatchiRadio;
assert(R, 'window.MatchiRadio is not defined');
R.setSettle(0);   // no waiting for the router in tests
const { parseBands, toList, ratLabel, guessRat, cellOk, bandsCheck, parseNrSupported, fields } = R;
(async () => {
  assert.deepStrictEqual(parseBands('41,n78,3,3'), [3, 41, 78]);
  assert.deepStrictEqual(parseBands(''), []);
  assert.deepStrictEqual(parseBands('all'), []);
  assert.strictEqual(parseBands(undefined), null);   // key missing = hide, never "no bands"
  assert.deepStrictEqual(parseBands('1,2,3,4,5,7,8,12,13,17,18,19,20,25,26,28,34,38,39,40,41,42,43'), R.LTE_BANDS);
  assert.deepStrictEqual(parseBands('78'), [78]);
  assert.deepStrictEqual(toList([{ pci: '1' }]), [{ pci: '1' }]);
  assert.deepStrictEqual(toList('[{"pci":"2"}]'), [{ pci: '2' }]);
  assert.deepStrictEqual(toList(''), []);
  assert.deepStrictEqual(toList('garbage'), []);
  assert.strictEqual(ratLabel('12'), '4G'); assert.strictEqual(ratLabel('16'), '5G');
  assert.strictEqual(guessRat('n78'), '16'); assert.strictEqual(guessRat('B3'), '12'); assert.strictEqual(guessRat('78'), '');
  assert(cellOk('912', '504990', '16')); assert(cellOk('0', '1850', '12'));
  assert(!cellOk('1008', '1850', '12')); assert(!cellOk('9', '', '12')); assert(!cellOk('9', '1850', '')); assert(!cellOk('a', '1', '12'));
  assert.deepStrictEqual(bandsCheck([41], [41]), { ok: true, dropped: [] });
  assert.deepStrictEqual(bandsCheck([1, 5, 8, 28, 41, 78], [1, 5, 6, 8, 28, 41, 78]), { ok: true, dropped: [6] });
  assert(!bandsCheck([78], [41]).ok); assert(!bandsCheck([], [41]).ok); assert(!bandsCheck(null, [41]).ok);

  assert.deepStrictEqual(parseNrSupported('5+SP5GCMDS: get nr support_band,6,41,78,1,8,28,5\nOK'), [41, 78, 1, 8, 28, 5]);
  assert.deepStrictEqual(parseNrSupported('+SP5GCMDS: get nr support_band,3,78,41,1OK'), [78, 41, 1]);
  assert.deepStrictEqual(parseNrSupported('+SP5GCMDS: get nr support_band\nOK'), []);
  assert.deepStrictEqual(parseNrSupported('ERROR'), []);
  assert.deepStrictEqual(R.NR_BANDS, [1, 5, 8, 28, 41, 78]);
  assert.deepStrictEqual(fields('(+CEREG: 2,1,"304000","0009B002",11\nOK'), ['2', '1', '304000', '0009B002', '11']);
  assert.deepStrictEqual(fields('6+C5GREG: 2,1,"304000","30024C001",11,9,01.010101\nOK'), ['2', '1', '304000', '30024C001', '11', '9', '01.010101']);

  const router = { lte_band_lock: '1,3', nr_band_lock: '78' };
  reply = (path, b) => path === '/api/zte' ? { data: b.op === 'set' ? { result: 'success' } : router } : {};
  let r = await R.setBands([['LTE_BAND_LOCK', 'lte_band_lock', '1,3'], ['NR_BAND_LOCK', 'nr_band_lock', '78']], { lte: [1, 3], nr: [78] });
  assert.deepStrictEqual(r.sent, ['LTE_BAND_LOCK', 'NR_BAND_LOCK']); assert(r.ok); assert.deepStrictEqual(r.bad, []);
  r = await R.setBands([['LTE_BAND_LOCK', 'lte_band_lock', '8']], { lte: [8] });
  assert(!r.ok && r.bad.length === 1, 'router still reports 1,3 -> bad');
  calls.length = 0;
  reply = () => ({ data: { result: 'failure' } });
  await assert.rejects(R.setBands([['LTE_BAND_LOCK', 'lte_band_lock', '1'], ['NR_BAND_LOCK', 'nr_band_lock', '78']], {}), /refused/);
  assert.strictEqual(calls.length, 1, 'first refusal stops the rest');

  const sh = R.CYCLE_SH;
  const at = (re) => sh.search(re);
  assert(at(/tx 0 AT\+SFUN=5/) < at(/tx 1 AT\+SFUN=5/) && at(/tx 1 AT\+SFUN=5/) < at(/tx \$s AT\+SFUN=4/), 'off slot 0, off slot 1, then on');
  const logs = [];
  reply = (path) => path === '/api/shell' ? { content: 'OFF0:+OK\nOFF1:+OK\nON0:1:OK\nON1:1:OK\n' } : {};
  assert.strictEqual(await R.radioCycle({ log: (l) => logs.push(l), toast: () => {} }), true);
  reply = (path) => path === '/api/shell' ? { content: 'NOSENDAT\n' } : {};
  assert.strictEqual(await R.radioCycle({ log: () => {}, toast: () => {} }), false);
  assert.strictEqual(await R.radioCycle(), false);   // no callbacks given: still works
  for (const [d, re] of [['ok', /internet works \(ping answered\)/], ['toggled', /switched off and on/], ['none', /no internet \(ping failed\)/], ['off', /switched off in Android/]]) {
    const lg = [];
    reply = (path) => path === '/api/shell' ? { content: 'OFF0:+OK\nOFF1:+OK\nON0:1:OK\nON1:1:OK\nDATA:' + d + '\n' } : {};
    assert.strictEqual(await R.radioCycle({ log: (l) => lg.push(l), toast: () => {} }), true);
    assert(lg.some((l) => re.test(l)), 'DATA:' + d + ' is logged');
  }
  assert(!logs.some((l) => /Mobile data/.test(l)), 'an answer without a DATA line logs nothing about mobile data');
  {
    const cp = require('child_process'), os = require('os'), path = require('path');
    const run = (o) => {
      const d = fs.mkdtempSync(path.join(os.tmpdir(), 'cyc-')), w = (n, t) => { fs.writeFileSync(path.join(d, n), '#!/bin/sh\n' + t + '\n', { mode: 0o755 }); };
      const st = path.join(d, 'state');
      fs.writeFileSync(st, o.route0 || 'no');
      w('sendat', o.sendat || 'echo OK');
      w('sleep', 'exit 0');
      w('settings', 'echo "' + (o.mobileData === undefined ? '1' : o.mobileData) + '"');
      w('svc', 'echo "$*" >> ' + d + '/svc.log; [ "$*" = "data enable" ] && echo ' + (o.routeAfterToggle || 'no') + ' > ' + st);   // the route appears only after the toggle
            w('ip', 'exit 0');   // only the NET: diagnostic line uses it
      w('ping', '[ "$(cat ' + st + ')" = yes ]');
      const script = (o.quick ? R.CYCLE_QUICK_SH : R.CYCLE_SH).replace('/data/data/com.matchi.tool/files/sendat', path.join(d, 'sendat'));
      const out = cp.execFileSync('sh', ['-c', script], { env: { PATH: d + ':' + process.env.PATH }, encoding: 'utf8' });
      let svc = ''; try { svc = fs.readFileSync(path.join(d, 'svc.log'), 'utf8'); } catch (_) { /* no toggle */ }
      let s1 = ''; try { s1 = fs.readFileSync(path.join(d, 's1.log'), 'utf8'); } catch (_) { /* none */ }
      return { out, svc, s1 };
    };
    assert(!/route show default/.test(R.CYCLE_SH), 'the F50 has no default route in the main table even when online: never test for one');
    let r = run({ route0: 'yes' });
    assert(/DATA:ok/.test(r.out) && r.svc === '', 'internet works: no toggle');
    r = run({ route0: 'no', routeAfterToggle: 'yes' });
    assert(/DATA:toggled/.test(r.out) && r.svc === 'data disable\ndata enable\n', 'no internet: disable then enable, works again');
    r = run({ route0: 'no', routeAfterToggle: 'no' });
    assert(/DATA:none/.test(r.out) && r.svc === 'data disable\ndata enable\n', 'toggled once, still no internet');
    r = run({ route0: 'no', mobileData: 0 });
    assert(/DATA:off/.test(r.out) && r.svc === '', 'mobile data switched off by the owner: never touched');
    r = run({ route0: 'no', sendat: 'case "$*" in *SFUN=4*) echo ERROR;; *) echo OK;; esac' });
    assert(/DATA:skip/.test(r.out) && r.svc === '', 'radio did not come back: no data toggle');
    r = run({ route0: 'yes', sendat: 'case "$*" in *"-n 1"*) echo "no modem AT device found for slot 1"; echo "$*" >> "$(dirname "$0")/s1.log";; *) echo OK;; esac' });
    assert(/OFF1:NOSLOT/.test(r.out) && /ON1:0:NOSLOT/.test(r.out) && /ON0:1:OK/.test(r.out) && /DATA:ok/.test(r.out), 'no slot 1: skipped, slot 0 restarted, data ok');
    assert(!/SFUN/.test(r.s1 || ''), 'no SFUN is sent to a slot that does not exist');
    const reg = (stat) => 'case "$*" in *REG?*) echo "+CEREG: 2,' + stat + ',\\"304000\\",11";; *) echo OK;; esac';
    r = run({ quick: true, route0: 'no', sendat: reg(0) });
    assert(/REG:none/.test(r.out) && /DATA:skip/.test(r.out) && r.svc === '', 'quick: not registered, no toggle: ' + r.out);
    r = run({ quick: true, route0: 'no', routeAfterToggle: 'yes', sendat: reg(1) });
    assert(/DATA:toggled/.test(r.out) && r.svc === 'data disable\ndata enable\n', 'quick: registered gets the full recovery: ' + r.out);
    r = run({ quick: true, route0: 'yes', sendat: reg(5) });
    assert(/DATA:ok/.test(r.out) && r.svc === '', 'quick: roaming registration counts');
    assert(/DATA:none|DATA:toggled|DATA:off/.test(R.CYCLE_QUICK_SH) && R.CYCLE_QUICK_SH.length > R.CYCLE_SH.length, 'quick script is the normal one plus the registration gate');
    r = run({ route0: 'no', sendat: 'echo ERROR' });
    assert(/NOAT:/.test(r.out) && !/DATA:/.test(r.out) && r.svc === '', 'modem silent: script stops before anything');
  }
  assert.strictEqual(await R.isRegistered(0), false);
  // busy state: nested periods, listeners, release only once
  const seen = []; const off = R.onBusy((b, why) => seen.push([b, why]));
  assert(!R.isBusy());
  const d1 = R.beginBusy('Radio restarting, ~30 s'), d2 = R.beginBusy('Network mode changing');
  assert(R.isBusy() && R.busyReason() === 'Network mode changing');
  d2(); d2();   // a second call does nothing
  assert(R.isBusy() && R.busyReason() === 'Radio restarting, ~30 s');
  d1(); assert(!R.isBusy() && R.busyReason() === '');
  assert.deepStrictEqual(seen.map((x) => x[0]), [true, true, true, false]);
  off(); R.beginBusy('x')(); assert.strictEqual(seen.length, 4, 'unsubscribed listener hears nothing');
  R.onBusy(() => { throw new Error('bad listener'); }); R.beginBusy('y')();
  let n = 0; reply = (path, b) => path === '/api/at' ? { result: ++n < 3 ? '+CEREG: 2,2\nOK' : '+CEREG: 2,1,"1","2",7\nOK' } : {};
  assert.strictEqual(await R.waitRegistered(0, { everyMs: 5, timeoutMs: 1000 }), true); assert(n >= 3);
  reply = () => ({ result: '+CEREG: 2,0\nOK' });
  assert.strictEqual(await R.waitRegistered(0, { everyMs: 5, timeoutMs: 30 }), false);

  const sv = async (d) => { reply = (path) => path === '/api/zte' ? { data: d } : {}; return R.servingCells(); };
  const nrKeys = { nr5g_pci: '120', nr5g_action_channel: '636666', nr5g_action_band: 'n78', lte_pci: '301', wan_active_channel: '1850', wan_active_band: 'B3' };
  let sc = await sv({ network_type: '5G', ...nrKeys });
  assert.deepStrictEqual(sc.cells, [{ rat: '16', pci: '120', earfcn: '636666', band: 'n78' }], '5G (SA): only the NR cell');
  sc = await sv({ network_type: '4G LTE', ...nrKeys });
  assert.deepStrictEqual(sc.cells, [{ rat: '12', pci: '301', earfcn: '1850', band: 'B3' }], '4G: only the LTE cell, stale NR values ignored');
  sc = await sv({ network_type: 'ENDC', ...nrKeys });
  assert.deepStrictEqual(sc.cells.map((c) => c.rat), ['16', '12'], 'NSA offers both, the person picks');
  sc = await sv({ network_type: '5G', nr5g_pci: '', nr5g_action_channel: '636666' });
  assert.deepStrictEqual(sc.cells, [], 'missing PCI: nothing offered');
  sc = await sv({ network_type: '5G', nr5g_pci: '2000', nr5g_action_channel: '636666' });
  assert.deepStrictEqual(sc.cells, [], 'PCI out of range: nothing offered');
  sc = await sv({ ...nrKeys });
  assert.deepStrictEqual(sc.cells, [], 'network type not reported: nothing offered');
  reply = (path, b) => path === '/api/zte' ? { data: b.params.cmd === 'network_information' ? { Nr_pci: '20', Nr_fcn: '620640', Nr_bands: '78', network_type: '20' } : { network_type: '5G' } } : {};
  sc = await R.servingCells();
  assert.deepStrictEqual(sc.cells, [{ rat: '16', pci: '20', earfcn: '620640', band: 'n78' }], '5G: empty serving keys, network_information fills the cell');
  reply = (path, b) => path === '/api/zte' ? { data: b.params.cmd === 'network_information' ? { Nr_pci: '20', Nr_fcn: '620640' } : { network_type: '4G LTE' } } : {};
  sc = await R.servingCells();
  assert.deepStrictEqual(sc.cells, [], '4G: network_information 5G values not used');
  reply = (path, b) => path === '/api/zte' ? { data: b.params.cmd === 'network_information' ? { Lte_pci: '101', Lte_fcn: '1300', Lte_bands: '3' } : { network_type: '4G LTE' } } : {};
  sc = await R.servingCells();
  assert.deepStrictEqual(sc.cells, [{ rat: '12', pci: '101', earfcn: '1300', band: 'B3' }], '4G: empty serving keys, network_information fills the LTE cell');
  reply = (path, b) => path === '/api/zte' ? { data: b.params.cmd === 'network_information' ? { Lte_pci: '9', Lte_fcn: '1' } : { network_type: '4G LTE', lte_pci: '55', wan_active_channel: '1650', wan_active_band: 'B3' } } : {};
  sc = await R.servingCells();
  assert.deepStrictEqual(sc.cells, [{ rat: '12', pci: '55', earfcn: '1650', band: 'B3' }], '4G: router serving keys win over network_information');
  // cellListed
  const cells = { nb: [], locked: [{ pci: 120, earfcn: 636666, rat: '16' }] };
  assert(R.cellListed(cells, '120', '636666', '16')); assert(!R.cellListed(cells, '120', '636666', '12')); assert(!R.cellListed(null, '1', '1', '12'));
  // cellLock / cellUnlock answer from the read-back
  calls.length = 0; let locked = [];
  reply = (path, b) => path !== '/api/zte' ? {} : b.op === 'set'
    ? (b.params.goformId === 'CELL_LOCK' ? (locked = [{ pci: b.params.pci, earfcn: b.params.earfcn, rat: b.params.rat }], { data: { result: 'success' } }) : (locked = [], { data: { result: 'success' } }))
    : { data: { neighbor_cell_info: [], locked_cell_info: locked } };
  let cl = await R.cellLock('120', '636666', '16');
  assert(cl.hit); assert.deepStrictEqual(calls[0].body.params, { goformId: 'CELL_LOCK', pci: '120', earfcn: '636666', rat: '16' });
  const cu = await R.cellUnlock(); assert(cu.none);
  assert(calls.some((c) => c.body.params && c.body.params.goformId === 'UNLOCK_ALL_CELL'));
  assert(!calls.some((c) => /SFUN/.test(JSON.stringify(c.body))), 'cell lock / unlock never restarts the radio');
  locked = []; reply = (path, b) => path !== '/api/zte' ? {} : b.op === 'set'
    ? (b.params.goformId === 'CELL_LOCK' ? (locked = [{ pci: b.params.pci, earfcn: b.params.earfcn, rat: b.params.rat }], { data: '' }) : (locked = [], { data: '' }))
    : { data: { neighbor_cell_info: [], locked_cell_info: locked } };
  cl = await R.cellLock('100', '620640', '16'); assert(cl.hit && cl.reply === 'empty', 'empty reply accepted, lock confirmed by the read-back');
  assert((await R.cellUnlock()).none, 'empty reply on unlock accepted');
  reply = (path, b) => path === '/api/zte' ? (b.op === 'set' ? { data: '' } : { data: { neighbor_cell_info: [], locked_cell_info: [] } }) : {};
  cl = await R.cellLock('100', '620640', '16'); assert(!cl.hit, 'empty reply but the router lists nothing: not a hit (the card says so)');
  reply = (path, b) => path === '/api/zte' ? { data: b.op === 'set' ? { result: 'failure' } : {} } : {};
  await assert.rejects(R.cellLock('100', '620640', '16'), /refused/);
  await assert.rejects(R.cellUnlock(), /refused/);
  {
    let lk = [], seen = [], applyAt = 99;
    const mk = () => (path, b) => {
      if (path === '/api/zte/config') return { passwordSet: true };
      if (path !== '/api/zte') return {};
      if (b.op === 'set') { seen.push(b.retry); if (b.retry >= applyAt) lk = b.params.goformId === 'CELL_LOCK' ? [{ pci: b.params.pci, earfcn: b.params.earfcn, rat: b.params.rat }] : []; return { data: '' }; }
      return { data: { neighbor_cell_info: [], locked_cell_info: lk } };
    };
    lk = [{ pci: '100', earfcn: '620640', rat: '16' }]; seen = []; applyAt = 1; reply = mk();
    let u = await R.cellUnlock(); assert(u.none && u.attempts === 2, 'ignored at retry 0, applied after the fresh sign-in'); assert.deepStrictEqual(seen, [0, 1]);
    lk = []; seen = []; applyAt = 99; reply = mk();
    cl = await R.cellLock('100', '620640', '16'); assert(!cl.hit && cl.reply === 'empty' && cl.attempts === 3, 'never applied: 3 tries, reported as ignored'); assert.deepStrictEqual(seen, [0, 1, 2]);
    assert(/Reboot|password/.test(await R.emptyHint()));
    seen = []; lk = []; applyAt = 0; reply = mk();
    cl = await R.cellLock('100', '620640', '16'); assert(cl.hit && cl.attempts === 1 && seen.length === 1, 'applied on the first send (the F50 case): never repeated');
    seen = []; reply = (path, b) => path === '/api/zte' ? (b.op === 'set' ? (seen.push(b.retry), { data: { result: 'success' } }) : { data: { neighbor_cell_info: [], locked_cell_info: [] } }) : {};
    cl = await R.cellLock('100', '620640', '16'); assert(!cl.hit && cl.reply === 'success' && seen.length === 1);
    // password not saved: the hint says so
    reply = (path) => path === '/api/zte/config' ? { passwordSet: false } : {};
    assert(/No router password saved/.test(await R.emptyHint()));
    let mode = 'WL_AND_5G'; seen = [];
    reply = (path, b) => path !== '/api/zte' ? {} : b.op === 'set' ? (seen.push(b.retry), b.retry >= 1 && (mode = b.params.BearerPreference), { data: '' }) : { data: { net_select: mode } };
    let nm = await R.setNetMode('LTE_AND_5G'); assert(nm.ok && nm.attempts === 2 && nm.read.net === 'LTE_AND_5G');
    mode = 'WL_AND_5G'; reply = (path, b) => path !== '/api/zte' ? {} : b.op === 'set' ? { data: '' } : { data: { net_select: mode } };
    nm = await R.setNetMode('LTE_AND_5G'); assert(!nm.ok && nm.reply === 'empty' && nm.attempts === 3);
    reply = (path, b) => path !== '/api/zte' ? {} : b.op === 'set' ? { data: { result: 'failure' } } : { data: { net_select: mode } };
    await assert.rejects(R.setNetMode('LTE_AND_5G'), /refused/);
    let bl = '1,3'; reply = (path, b) => path === '/api/zte/config' ? { passwordSet: true } : path !== '/api/zte' ? {} : b.op === 'set' ? { data: '' } : { data: { lte_band_lock: bl, nr_band_lock: '78' } };
    await assert.rejects(R.setBands([['LTE_BAND_LOCK', 'lte_band_lock', '8']], { lte: [8] }), /empty reply 3 times/);
    reply = (path, b) => path !== '/api/zte' ? {} : b.op === 'set' ? (b.retry >= 1 && (bl = b.params.lte_band_lock), { data: '' }) : { data: { lte_band_lock: bl, nr_band_lock: '78' } };
    r = await R.setBands([['LTE_BAND_LOCK', 'lte_band_lock', '8']], { lte: [8] }); assert(r.ok, 'band lock applied after a fresh sign-in');
  }
  const store = {}; global.localStorage = { getItem: (k) => (k in store ? store[k] : null), setItem: (k, v) => { store[k] = String(v); } };
  assert.strictEqual(R.cellAutoOn(), true, 'auto-unlock is ON by default');
  reply = (path) => path === '/api/at' ? { result: '+CEREG: 2,1,"1","2",7\nOK' } : {};
  assert.strictEqual(await R.watchCell({ waitMs: 20, stepMs: 5 }), 'registered');
  reply = () => ({ result: '+CEREG: 2,0\nOK' });
  assert.strictEqual(await R.watchCell({ waitMs: 20, stepMs: 5 }), 'unregistered');
  assert.strictEqual(await R.watchCell({ waitMs: 0 }), 'unregistered', 'waitMs 0 checks at once (used after a page reload)');
  let w = R.watchCell({ waitMs: 60, stepMs: 5 }); await R.sleep(15); reply = (path, b) => path === '/api/zte' ? { data: b.op === 'set' ? { result: 'success' } : { locked_cell_info: [], neighbor_cell_info: [] } } : {};
  await R.cellUnlock(); assert.strictEqual(await w, 'cancelled', 'an unlock cancels the pending check');
  reply = () => ({ result: '+CEREG: 2,0\nOK' });
  w = R.watchCell({ waitMs: 60, stepMs: 5 }); await R.sleep(15); const w2 = R.watchCell({ waitMs: 20, stepMs: 5 });
  assert.strictEqual(await w, 'cancelled', 'a newer watch replaces the older one'); assert.strictEqual(await w2, 'unregistered');
  R.setCellAuto(false); assert.strictEqual(R.cellAutoOn(), false);
  assert.strictEqual(await R.watchCell({ waitMs: 10, stepMs: 5 }), 'off', 'switched off: the lock stays');
  R.setCellAuto(true); assert.strictEqual(R.cellAutoOn(), true);

  for (const t of ['5G', 'NR', 'SA', 'NSA', 'ENDC', 'LTE', '4G', '3G', 'LTE+NR', 'WCDMA']) assert(R.liveNetType(t), t + ' is a live type');
  for (const t of ['', '  ', 'No Service', 'no_service', 'Limited Service', 'Unknown', 'Searching', '0', 'abc', null, undefined]) assert(!R.liveNetType(t), String(t) + ' is not a live type');

  const zr = (nt) => (path, b) => (path === '/api/zte' ? { data: { network_type: nt } } : {});
  reply = zr('LTE'); assert.strictEqual(await R.isRegistered(0), true, 'no AT answer, router says LTE');
  reply = zr('5G'); assert.strictEqual(await R.isRegistered(0), true);
  for (const nt of ['', 'No Service', 'Unknown']) { reply = zr(nt); assert.strictEqual(await R.isRegistered(0), false, 'router says "' + nt + '"'); }
  reply = (path) => (path === '/api/at' ? { result: '+CEREG: 2,0\nOK' } : { data: { network_type: 'LTE' } });
  calls.length = 0; assert.strictEqual(await R.isRegistered(0), false, 'AT answered "not registered": final, the router is not asked');
  assert(!calls.some((c) => c.path === '/api/zte'));
  reply = (path) => (path === '/api/at' ? { result: '+CEREG: 2,1\nOK' } : {});
  calls.length = 0; assert.strictEqual(await R.isRegistered(0), true); assert(!calls.some((c) => c.path === '/api/zte'), 'AT registered: no router read');
  reply = zr('NR'); assert.strictEqual(await R.waitRegistered(0, { everyMs: 5, timeoutMs: 1000 }), true, 'waits end at once on a live router type');
  reply = zr('No Service'); assert.strictEqual(await R.waitRegistered(0, { everyMs: 5, timeoutMs: 30 }), false);
  store.matchi_cell_auto = '1';
  reply = zr('LTE'); assert.strictEqual(await R.watchCell({ waitMs: 20, stepMs: 5 }), 'registered');
  reply = zr('No Service'); assert.strictEqual(await R.watchCell({ waitMs: 20, stepMs: 5 }), 'unregistered');

  const nrReply = (net, nt, setReply) => (path, b) => {
    if (path === '/api/root/status') return { granted: false };
    if (path === '/api/zte') return { data: b.op === 'set' ? { result: setReply === undefined ? 'success' : setReply } : { net_select: net, network_type: nt } };
    return {};
  };
  R.recheckRoot(); reply = nrReply('WL_AND_5G', 'LTE'); assert.strictEqual(await R.matchiUserMode(), true);
  R.recheckRoot(); reply = (path) => (path === '/api/root/status' ? { granted: true } : {}); assert.strictEqual(await R.matchiUserMode(), false);
  R.recheckRoot(); reply = () => ({}); assert.strictEqual(await R.matchiUserMode(), false, 'unknown answer keeps the AT path');
  R.recheckRoot(); reply = () => { throw new Error('host down'); }; assert.strictEqual(await R.matchiUserMode(), false, 'host error keeps the AT path');

  R.recheckRoot(); reply = nrReply('WL_AND_5G', 'LTE'); calls.length = 0;
  let lg = [], tt = [];
  assert.strictEqual(await R.radioCycle({ log: (l) => lg.push(l), toast: (t) => tt.push(t) }), true);
  assert(!calls.some((c) => c.path === '/api/shell' || c.path === '/api/at'), 'no root: no shell and no AT');
  const sent = calls.filter((c) => c.path === '/api/zte' && c.body.op === 'set');
  assert(sent.length >= 1 && sent[0].body.params.goformId === 'SET_BEARER_PREFERENCE' && sent[0].body.params.BearerPreference === 'WL_AND_5G', 'the current mode is sent again');
  assert(lg.some((l) => /not restarted/.test(l)), 'says the radio itself was not restarted');
  R.recheckRoot(); reply = nrReply('WL_AND_5G', 'No Service'); lg = [];
  assert.strictEqual(await R.radioCycle({ log: (l) => lg.push(l), toast: () => {} }), false, 'no live network: cannot confirm');
  assert(lg.some((l) => /Could not confirm/.test(l)));
  R.recheckRoot(); reply = nrReply('', 'LTE'); calls.length = 0; lg = [];
  assert.strictEqual(await R.radioCycle({ log: (l) => lg.push(l), toast: () => {} }), false, 'mode unreadable: nothing is sent');
  assert(!calls.some((c) => c.path === '/api/zte' && c.body.op === 'set'));
  R.recheckRoot(); reply = nrReply('WL_AND_5G', 'LTE', 'failure'); lg = [];
  assert.strictEqual(await R.radioCycle({ log: (l) => lg.push(l), toast: () => {} }), false, 'router refused');
  assert(lg.some((l) => /refused/.test(l)));
  R.recheckRoot();

  const atReply = (map) => (path, b) => {
    if (path === '/api/root/status') return { granted: false };
    if (path === '/api/matchi_at') { const r = map(b.command); return r === null ? { success: false, matchiUserMode: true } : { success: true, matchiUserMode: false, result: r }; }
    return {};
  };
  R.recheckRoot(); reply = atReply(() => 'OK'); calls.length = 0; lg = [];
  assert.strictEqual(await R.radioCycle({ log: (l) => lg.push(l), toast: () => {} }), true, 'AT restart ok');
  const cmds = calls.filter((c) => c.path === '/api/matchi_at').map((c) => c.body.command);
  assert.deepStrictEqual(cmds, ['AT', 'AT+SFUN=5', 'AT+SFUN=4'], 'probe, off, on');
  assert(!calls.some((c) => c.path === '/api/shell' || c.path === '/api/at' || (c.path === '/api/zte' && c.body.op === 'set')), 'no shell, no root AT, no router set');
  R.recheckRoot(); let n4 = 0; reply = atReply((c) => (c === 'AT+SFUN=4' ? (++n4 < 3 ? '+CME ERROR: 3' : 'OK') : 'OK')); calls.length = 0;
  assert.strictEqual(await R.radioCycle({ log: () => {}, toast: () => {} }), true, 'the on step is retried until OK'); assert.strictEqual(n4, 3);
  R.recheckRoot(); reply = atReply((c) => (c === 'AT+SFUN=5' ? '+CME ERROR: 3' : 'OK')); calls.length = 0;
  assert.strictEqual(await R.radioCycle({ log: () => {}, toast: () => {} }), false, 'off refused: nothing more is sent');
  assert(!calls.some((c) => c.body.command === 'AT+SFUN=4'));
  R.recheckRoot(); n4 = 0; reply = atReply((c) => (c === 'AT+SFUN=4' ? (n4++, '+CME ERROR: 3') : 'OK')); lg = [];
  assert.strictEqual(await R.radioCycle({ log: (l) => lg.push(l), toast: () => {} }), false, 'on never confirmed'); assert.strictEqual(n4, 20);
  assert(lg.some((l) => /may still be OFF/.test(l)));
  R.recheckRoot();

  // read-only SIM info from the router
  reply = (path, b) => (path === '/api/zte' ? { data: { imei: '123456789012345', imsi: '000000000000000', sim_iccid: '00000000000000000000', msisdn: '+0000000000' } } : {});
  calls.length = 0;
  assert.deepStrictEqual(await R.readSimInfo(), { imei: '123456789012345', imsi: '000000000000000', iccid: '00000000000000000000', number: '+0000000000' });
  assert.strictEqual(calls[0].body.op, 'get'); assert.strictEqual(calls[0].body.params.cmd, 'imei,imsi,sim_iccid,msisdn'); assert(calls.every((c) => c.body.op !== 'set'), 'read only');
  reply = (path) => (path === '/api/zte' ? { data: { imei: '', imsi: null } } : {});
  assert.deepStrictEqual(await R.readSimInfo(), { imei: null, imsi: null, iccid: null, number: null }, 'empty or missing = null, shown as Not reported');
  reply = (path) => (path === '/api/zte' ? { error: 'router down' } : {});
  await assert.rejects(R.readSimInfo(), /router down/);

  console.log('at radio tests passed');
})().catch((e) => { console.error(e); process.exit(1); });
