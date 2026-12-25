(() => {
  'use strict';

  function ipOf(text) {
    for (const raw of String(text == null ? '' : text).split(/\r?\n/)) {
      const t = raw.trim();
      const m = t.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
      if (m && m.slice(1).every((p) => Number(p) <= 255)) return t;
    }
    return '';
  }

  const LOCAL_LINE = "ip -4 route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i==\"src\"){print $(i+1);exit}}'";
  const localScript = () => LOCAL_LINE;

  const findCurl = (userOnly) => [
    'C=""',
    'for c in ' + (userOnly ? '' : '/data/local/matchitool/bin/curl ') + '/data/data/com.matchi.tool/files/curl /data/user/0/com.matchi.tool/files/curl; do [ -x "$c" ] && C=$c && break; done',
    '[ -n "$C" ] || C=$(command -v curl)',
  ];
  const SERVICES = ['https://checkip.amazonaws.com/', 'https://api.ipify.org/'];

  function publicScript(quick, userOnly) {
    const to = quick ? 5 : 8;
    const lines = ['ok() { case "$1" in ""|*[!0-9.]*) return 1;; *.*.*.*) return 0;; esac; return 1; }', ...findCurl(userOnly)];
    for (const u of SERVICES) {
      lines.push(`if [ -n "$C" ]; then r=$($C -s --connect-timeout ${to} --max-time ${to + 2} ${u} 2>/dev/null); ok "$r" && echo "$r" && exit 0; fi`);
      if (!quick) lines.push(`if [ -n "$C" ]; then r=$($C -s --connect-timeout ${to} --max-time ${to + 2} --doh-url https://dns.google/dns-query ${u} 2>/dev/null); ok "$r" && echo "$r" && exit 0; fi`);
      lines.push(`for W in "wget -qO- -T ${to}" "busybox wget -qO- -T ${to}" "toybox wget -qO-"; do r=$($W ${u} 2>/dev/null); ok "$r" && echo "$r" && exit 0; done`);
      if (quick) break;
    }
    lines.push('exit 1');
    return lines.join('\n');
  }

  function cycleScript() {
    return [
      'svc data disable',
      'i=0',
      `while [ $i -lt 8 ]; do`,
      `  a=$(${LOCAL_LINE})`,
      '  [ -n "$a" ] || break',
      '  sleep 1; i=$((i+1))',
      'done',
      'sleep 1',
      'ok=0',
      'for t in 1 2 3; do svc data enable && ok=1 && break; sleep 2; done',
      'echo "ENABLED|$ok"',
    ].join('\n');
  }

  const cycleOk = (text) => /^ENABLED\|1\s*$/m.test(String(text || ''));

  async function cycleRouter(io, opt) {
    const o = Object.assign({ downChecks: 8, upChecks: 10, tries: 3, downEvery: 1000, upEvery: 2000 }, opt);
    const state = async () => { try { return await io.state(); } catch (_) { return null; } };
    const waitFor = async (want, checks, every) => {
      for (let i = 0; i < checks; i++) {
        if ((await state()) === want) return true;
        await io.sleep(every);
      }
      return (await state()) === want;
    };
    let error = '';
    try { await io.send('off'); } catch (e) { error = e && e.message ? e.message : String(e); }
    if (!error) await waitFor('disconnected', o.downChecks, o.downEvery);
    await io.sleep(o.downEvery);
    const sent = !error;
    for (let t = 0; t < o.tries; t++) {
      try { await io.send('on'); } catch (_) { /* try again below */ }
      if (await waitFor('connected', o.upChecks, o.upEvery)) return { enabled: true, sent, error };
      await io.sleep(o.upEvery);
    }
    return { enabled: false, sent, error };
  }

  function verdict(before, after) {
    if (!after) return { kind: 'unknown', text: 'The new public address could not be read (no curl or wget with internet on the device).' };
    if (!before) return { kind: 'new', text: 'Public IP: ' + after };
    if (before === after) return { kind: 'same', text: 'Public IP: ' + after + ' (the same as before, try again)' };
    return { kind: 'changed', text: 'Public IP: ' + before + ' → ' + after };
  }

  window.MatchiChangeIp = { ipOf, localScript, publicScript, cycleScript, cycleOk, cycleRouter, verdict };
})();
