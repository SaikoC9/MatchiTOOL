const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const read = (f) => fs.readFileSync(path.join(__dirname, '../app/src/main/web-src', f), 'utf8');
let fails = 0; const ok = (c, m) => { console.log((c ? 'PASS ' : 'FAIL ') + m); if (!c) fails++; };
(async () => {
  const b = await chromium.launch(), page = await b.newPage(), errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.setContent('<div id="home"><div id="liv_inline"></div></div>');
  await page.evaluate(() => {
    window.sets = []; window.router = { lte_band_lock: '1,3', nr_band_lock: '78', net_select: 'WL_AND_5G' };
    window.api = async (p, o) => {
      const body = o && o.body ? JSON.parse(o.body) : {};
      if (p === '/api/root/status') return { granted: false };
      if (p === '/api/at' || p === '/api/at/batch') throw new Error('no root');
      if (p === '/api/zte') {
        if (body.op === 'set') { window.sets.push(body.params); const q = body.params; if (q.lte_band_lock) router.lte_band_lock = q.lte_band_lock; if (q.nr_band_lock) router.nr_band_lock = q.nr_band_lock; return { success: true, data: { result: 'success' } }; }
        return { success: true, data: { lte_band_lock: router.lte_band_lock, nr_band_lock: router.nr_band_lock, net_select: router.net_select, network_type: 'LTE', performance_mode: '0' } };
      }
      return {};
    };
    window.askConfirm = async () => true; window.createToast = () => {}; window.setHostStatus = () => {}; window.hostPing = () => {};
  });
  await page.addScriptTag({ content: read('radio-core.js') });
  await page.addScriptTag({ content: read('dash-radio.js') + '\nmountDashRadio();' });
  await page.waitForSelector('#dash_radio .dr-b[data-t="nr"]', { timeout: 8000 });
  await page.waitForTimeout(500);
  const nr = await page.locator('#dash_radio .dr-b[data-t="nr"]').allInnerTexts();
  ok(JSON.stringify(nr) === JSON.stringify(['n1', 'n5', 'n8', 'n28', 'n41', 'n78']), 'no root: full 5G list: ' + nr.join(' '));
  ok(await page.locator('#dash_radio #dr_nrband, #dash_radio [data-a=addnr]').count() === 0, 'no band field, no Add band button');
  ok(!/Add band|no full 5G band list|whole band/.test(await page.locator('#dash_radio').innerText()), 'no add-band text');
  await page.locator('#dash_radio .dr-b[data-t="nr"][data-b="41"]').click();
  ok(await page.locator('#dash_radio [data-a=lock]').isEnabled(), 'ticking n41 enables Lock');
  await page.locator('#dash_radio [data-a=lock]').click();
  await page.waitForFunction(() => window.sets.length >= 2, null, { timeout: 8000 });
  const s = await page.evaluate(() => window.sets);
  ok(s.some((x) => x.goformId === 'NR_BAND_LOCK' && x.nr_band_lock === '41,78'), 'lock sends n41,n78: ' + JSON.stringify(s.map((x) => x.nr_band_lock || x.lte_band_lock)));
  await page.waitForFunction(() => !window.MatchiRadio.isBusy(), null, { timeout: 30000 }).catch(() => {});
  await page.waitForTimeout(500);
  await page.evaluate(() => { window.sets.length = 0; });
  await page.locator('#dash_radio [data-a=unlock]').click();
  await page.waitForFunction(() => window.sets.length >= 2, null, { timeout: 8000 });
  const u = await page.evaluate(() => window.sets);
  ok(u.some((x) => x.goformId === 'NR_BAND_LOCK' && x.nr_band_lock === '1,5,8,28,41,78'), 'Unlock all sends all 5G bands: ' + JSON.stringify(u.map((x) => x.nr_band_lock || x.lte_band_lock)));
  ok(errors.length === 0, 'no page errors ' + errors.join(' | '));
  await b.close(); process.exit(fails ? 1 : 0);
})();
