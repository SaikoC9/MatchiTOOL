const fs = require('fs'), assert = require('assert'), os = require('os'), path = require('path'), cp = require('child_process');
const src = fs.readFileSync(__dirname + '/../app/src/main/web-src/changeip-core.js', 'utf8');
const win = {}; new Function('window', src)(win);
const C = win.MatchiChangeIp; assert(C, 'window.MatchiChangeIp is not defined');

assert.strictEqual(C.ipOf('203.0.113.7\n'), '203.0.113.7');
assert.strictEqual(C.ipOf('x\n  10.20.30.40  \ny'), '10.20.30.40');
for (const bad of ['', null, undefined, '<html>502 Bad Gateway</html>', '256.1.1.1', '1.2.3', '1.2.3.4.5', '1.2.3.4 extra', 'curl: (6) Could not resolve host']) assert.strictEqual(C.ipOf(bad), '', String(bad));
assert(C.cycleOk('x\nENABLED|1\n') && !C.cycleOk('ENABLED|0') && !C.cycleOk('') && !C.cycleOk('svc: not found'));
assert.strictEqual(C.verdict('1.1.1.1', '2.2.2.2').kind, 'changed');
assert.strictEqual(C.verdict('1.1.1.1', '1.1.1.1').kind, 'same');
assert.strictEqual(C.verdict('', '2.2.2.2').kind, 'new');
assert.strictEqual(C.verdict('1.1.1.1', '').kind, 'unknown');

// Run the scripts in a real sh with fake commands.
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'chip-'));
const write = (n, body) => { fs.writeFileSync(path.join(dir, n), '#!/bin/sh\n' + body + '\n', { mode: 0o755 }); };
const state = path.join(dir, 'state');
function run(script, env) {
  return cp.spawnSync('sh', ['-c', script], { env: Object.assign({ PATH: dir + ':' + process.env.PATH, STATE: state }, env), encoding: 'utf8', timeout: 30000 });
}
// fake `ip`: prints a route line only while data is "on"
write('ip', 'if [ "$(cat $STATE 2>/dev/null)" = off ]; then exit 0; fi; echo "1.1.1.1 via 10.64.1.1 dev rmnet0 src 10.64.1.2 uid 0"');
write('sleep', 'exit 0');    // keep the test fast
// 1. normal: data off -> link down at once -> enabled
write('svc', 'echo "$2" >> $STATE.log; [ "$2" = disable ] && echo off > $STATE; [ "$2" = enable ] && echo on > $STATE; exit 0');
fs.writeFileSync(state, 'on');
let r = run(C.cycleScript());
assert(C.cycleOk(r.stdout), r.stdout + r.stderr);
assert.deepStrictEqual(fs.readFileSync(state + '.log', 'utf8').trim().split('\n'), ['disable', 'enable']);
fs.unlinkSync(state + '.log');
write('svc', 'echo "$2" >> $STATE.log; if [ "$2" = disable ]; then echo off > $STATE; exit 0; fi; n=$(grep -c enable $STATE.log); [ "$n" -ge 3 ] && echo on > $STATE && exit 0; exit 1');
r = run(C.cycleScript());
assert(C.cycleOk(r.stdout), r.stdout);
assert.strictEqual(fs.readFileSync(state + '.log', 'utf8').trim().split('\n').filter((x) => x === 'enable').length, 3);
fs.unlinkSync(state + '.log');
write('svc', 'echo "$2" >> $STATE.log; [ "$2" = disable ] && echo off > $STATE; [ "$2" = enable ] && exit 1; exit 0');
r = run(C.cycleScript());
assert(!C.cycleOk(r.stdout) && /ENABLED\|0/.test(r.stdout), r.stdout);
fs.unlinkSync(state + '.log');
write('ip', 'echo "1.1.1.1 via 10.64.1.1 dev rmnet0 src 10.64.1.2 uid 0"');
write('svc', 'echo "$2" >> $STATE.log; exit 0');
r = run(C.cycleScript()); assert(C.cycleOk(r.stdout));
write('ip', 'echo "1.1.1.1 via 10.64.1.1 dev rmnet0 src 10.64.1.2 uid 0"');
assert.strictEqual(C.ipOf(run(C.localScript()).stdout), '10.64.1.2');
const noCurl = { PATH: dir + ':/usr/bin:/bin' };
for (const w of ['wget', 'busybox', 'toybox']) write(w, 'exit 1');
write('curl', 'for a; do case "$a" in https://checkip*) echo "<html>blocked</html>";; https://api.ipify*) echo 198.51.100.9;; esac; done');
r = run(C.publicScript(false), noCurl); assert.strictEqual(C.ipOf(r.stdout), '198.51.100.9', r.stdout + r.stderr);
write('curl', 'exit 7');
r = run(C.publicScript(false), noCurl); assert.strictEqual(r.status, 1);
write('curl', 'for a; do case "$a" in https://checkip*) echo 203.0.113.5;; esac; done');
r = run(C.publicScript(true), noCurl); assert.strictEqual(C.ipOf(r.stdout), '203.0.113.5');
fs.rmSync(dir, { recursive: true, force: true });
console.log('changeip-core tests passed');

(async () => {
  const mk = (opts) => {
    const log = []; let st = 'connected', ons = 0;
    return { log, io: {
      sleep: async () => {},
      state: async () => { if (opts.stateThrows) throw new Error('read failed'); return st; },
      send: async (a) => {
        log.push(a);
        if (a === 'off') { if (opts.offThrows) throw new Error('refused'); st = opts.neverDown ? 'connected' : 'disconnected'; }
        else { ons++; if (opts.onThrows || ons < (opts.onAfter || 1)) { if (opts.onThrows) throw new Error('refused'); return; } st = 'connected'; }
      } } };
  };
  const opt = { downChecks: 3, upChecks: 2, tries: 3 };
  let m = mk({}); let r = await C.cycleRouter(m.io, opt);
  assert.deepStrictEqual(m.log, ['off', 'on']); assert(r.enabled && r.sent);
  m = mk({ onAfter: 3 }); r = await C.cycleRouter(m.io, opt);                      assert.deepStrictEqual(m.log, ['off', 'on', 'on', 'on']); assert(r.enabled);
  m = mk({ onThrows: true }); r = await C.cycleRouter(m.io, opt);                  assert.strictEqual(m.log.filter((x) => x === 'on').length, 3); assert(!r.enabled && r.sent);
  m = mk({ offThrows: true }); r = await C.cycleRouter(m.io, opt);                 assert.deepStrictEqual(m.log, ['off']); assert(!r.sent && !r.enabled && /refused/.test(r.error));
  m = mk({ neverDown: true }); r = await C.cycleRouter(m.io, opt);                 assert.deepStrictEqual(m.log, ['off', 'on']); assert(r.enabled);
  m = mk({ stateThrows: true }); r = await C.cycleRouter(m.io, opt);               assert.strictEqual(m.log.filter((x) => x === 'on').length, 3); assert(!r.enabled);
  assert(!/data\/local\/matchitool/.test(C.publicScript(false, true)) && /files\/curl/.test(C.publicScript(false, true)));
  assert(/data\/local\/matchitool/.test(C.publicScript(false)));
  console.log('changeip root-denied tests passed');
})().catch((e) => { console.error(e); process.exit(1); });
