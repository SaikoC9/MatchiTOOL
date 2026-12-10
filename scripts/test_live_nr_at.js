const fs = require('fs'), path = require('path'), vm = require('vm');
const html = fs.readFileSync(path.join(__dirname, '..', 'app/src/main/assets/web/index.html'), 'utf8');
const a = html.indexOf('  const nrQGap = '), b = html.indexOf('  const readNrAt = ');
if (a < 0 || b < a) { console.error('FAIL 5G AT block not found'); process.exit(1); }
let bad = 0; const ok = (c, n) => { if (!c) { bad++; console.error('FAIL', n); } };
const F = vm.runInNewContext('(function(){ let zteData = {}; const has = (v) => v !== undefined && v !== null && String(v).trim() !== \'\';' + html.slice(a, b) + ' return { nrQGap, cesqNr, set: (z) => { zteData = z; } }; })')();
const r = F.cesqNr('+CESQ: 99,99,255,255,255,255,73,54,67');
ok(r.rsrq === -7 && r.sinr === 10, 'F50 answer: RSRQ -7 dB, SINR 10 dB');
ok(F.cesqNr('+CESQ: 99,99,255,255,255,255,255,255,255').rsrq === undefined, '255 is no value');
ok(F.cesqNr('+CESQ: 99,99,255,255,255,255,0,0,127').sinr === undefined, '0 and 127 are no value');
ok(F.cesqNr('+CESQ: 99,99,255,255,20,50').sinr === undefined, 'LTE-only answer gives no 5G values');
ok(F.cesqNr('').rsrq === undefined, 'empty answer');
F.set({ network_type: '5G', Z5g_rsrp: '-101' }); ok(F.nrQGap() === true, 'gap: 5G without RSRQ / SINR');
F.set({ network_type: '5G', Z5g_rsrp: '-101', Z5g_rsrq: '-9', Z5g_SINR: '12' }); ok(F.nrQGap() === false, 'no gap when the router has both');
F.set({ network_type: 'LTE', lte_rsrp: '-95' }); ok(F.nrQGap() === false, 'no gap on LTE');
if (bad) process.exit(1); console.log('live nr at tests passed');
