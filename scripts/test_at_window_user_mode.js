const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const read = (f) => fs.readFileSync(path.join(__dirname, '../app/src/main/web-src', f), 'utf8');
let fails = 0; const ok = (c, m) => { console.log((c ? 'PASS ' : 'FAIL ') + m); if (!c) fails++; };
(async () => {
  const b = await chromium.launch(), page = await b.newPage(), errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.setContent('<div class="actions-buttons"></div><div id="modal-root"></div>');
  await page.evaluate(() => {
    window.api = async (p, o) => {
      if (p === '/api/root/status') return { granted: false };
      if (p === '/api/zte') return { success: true, data: { imei: '351372774268781', imsi: '515661042329504', msisdn: '+639240366152', sim_iccid: '' } };
      if (p === '/api/matchi_at') {
        if (window.__sim) {
          const c = JSON.parse(o.body).command;
          const r = { 'AT+CGSN': '864567890123456\nOK', 'AT+CIMI': '515661042329504\nOK', 'AT+CCID': '+CCID: 8963660000113200000\nOK', 'AT+CNUM': '+CNUM: "","+639240366152",145\nOK' }[c];
          if (r) return { success: true, matchiUserMode: false, result: r };
        }
        return { success: true, matchiUserMode: false, result: '+CSQ: 99,99\nOK' };
      }
      if (p === '/api/at' || p === '/api/at/batch' || p === '/api/shell') throw new Error('no root');
      return {};
    };
    window.createToast = () => {}; window.askConfirm = async () => false;
    window.createModal = (o) => { const d = document.createElement('div'); d.id = o.name; d.innerHTML = '<h3>' + o.title + '</h3>' + o.content; document.body.appendChild(d); };
    window.showModal = () => {};
  });
  await page.addScriptTag({ content: read('radio-core.js') });
  await page.addScriptTag({ content: read('at-console.js') });
  await page.addScriptTag({ content: read('at-radio-ui.js') });
  await page.click('#matchi_at_btn');
  await page.waitForSelector('#matchi_at_modal [data-run]', { timeout: 8000 });
  await page.waitForTimeout(800);
  const m = '#matchi_at_modal';
  ok(await page.locator(m + ' .at-ro').count() === 0, 'no SIM card on top');
  ok(!/351372774268781|515661042329504/.test(await page.locator(m).innerText()), 'no SIM numbers shown before a button is pressed');
  for (const [cmd, want] of [['AT+CGSN', '351372774268781'], ['AT+CIMI', '515661042329504'], ['AT+CNUM', '+639240366152'], ['AT+CCID', 'Not reported']]) {
    const btn = page.locator(m + ` [data-run="${cmd}"]`);
    ok(await btn.isEnabled(), cmd + ' button enabled');
    await btn.click(); await page.waitForTimeout(300);
    ok((await page.locator('#at_out').innerText()).includes(want), cmd + ' shows ' + want);
  }
  ok(/> AT\+CGSN/.test(await page.locator('#at_out').innerText()), 'the read shows the AT command like the root path');
  await page.evaluate(() => { window.__sim = true; });
  await page.click('#at_clear');
  for (const [cmd, want] of [['AT+CGSN', '864567890123456'], ['AT+CIMI', '515661042329504'], ['AT+CCID', '8963660000113200000'], ['AT+CNUM', '+639240366152']]) {
    await page.locator(m + ` [data-run="${cmd}"]`).click(); await page.waitForTimeout(300);
  }
  const o2 = await page.locator('#at_out').innerText();
  ok(/864567890123456/.test(o2) && /515661042329504/.test(o2) && /8963660000113200000/.test(o2) && /\+639240366152/.test(o2), 'when the modem answers, the four reads show the modem values');
  for (const sel of ['[data-run="AT+CGMI|AT+CGMM|AT+CGMR"]', '[data-run="@signal"]', '#at_send', '#at_in'])
    ok(await page.locator(m + ' ' + sel).first().isEnabled(), sel + ' enabled');
  for (const sel of ['#at_imei', '[data-slot="1"]'])
    ok(await page.locator(m + ' ' + sel).first().isDisabled(), sel + ' greyed');
  await page.fill('#at_in', 'AT+CSQ'); await page.click('#at_send'); await page.waitForTimeout(400);
  ok(/\+CSQ: 99,99/.test(await page.locator('#at_out').innerText()), 'typed AT+CSQ answered through the no-root path');
  ok(!/Needs root: AT console/.test(await page.locator(m).innerText()), 'note no longer says the AT console needs root');
  ok(errors.length === 0, 'no page errors ' + errors.join(' | '));
  await b.close(); process.exit(fails ? 1 : 0);
})();
