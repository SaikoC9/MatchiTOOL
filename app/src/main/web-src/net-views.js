function netViews(c) {
  'use strict';
  const { st, h, $, N, NOT, kv, note, allEmpty, anyAct, A } = c;
  function viewData(d) {
    const p = N.parseData(d);
    if (allEmpty(p, ['ppp', 'mode', 'roaming'])) return note(NOT + ' (mobile data status).');
    const word = p.state === 'connected' ? 'Connected' : p.state === 'disconnected' ? 'Disconnected' : p.state === 'changing' ? 'Changing' : null;
    const next = N.dataNext(p.state);
    const btn = h('button', { type: 'button', id: 'matchi_net_data_btn' }, st.act ? (st.act === 'off' ? 'Turning off…' : 'Turning on…') : next === 'off' ? 'Turn mobile data off' : next === 'on' ? 'Turn mobile data on' : 'Wait…');
    if (st.act || st.devAct || !next) btn.disabled = true;
    btn.onclick = () => A.dataSwitch(next);
    return h('div', {},
      kv([['Mobile data', word, p.ppp ? '(' + p.ppp + ')' : ''], ['Connection mode', p.modeLabel], ['Data roaming', p.roaming]]),
      h('div', { class: 'net-actions' }, btn),
      st.actMsg ? note(st.actMsg.text, st.actMsg.bad ? 'net-warn' : '') : null,
      note('Wi-Fi, cable and this console stay reachable while mobile data is off.', 'net-mut'));
  }
  function viewLight(d) {
    const p = N.parseLight(d);
    if (!p || p.raw === null) return note(NOT + ' (indicator light). Nothing is sent while the value is not reported.');
    const word = p.state === 'on' ? 'On' : p.state === 'off' ? 'Off' : null;
    const top = kv([['Indicator light', word, p.state ? '' : '(unknown value: ' + p.raw + ')']]);
    const msg = st.lightMsg ? note(st.lightMsg.text, st.lightMsg.bad ? 'net-warn' : '') : null;
    if (!p.state) return h('div', {}, top, msg, note('The router reports a value this tool does not know, so it is not changed here.', 'net-mut'));
    const busy = anyAct();
    if (!st.lightSel || st.lightSel.base !== p.state) st.lightSel = { base: p.state, value: p.state };
    const radio = (v, label) => {
      const id = 'matchi_light_' + v, r = h('input', { type: 'radio', name: 'matchi_light', id, value: v });
      r.checked = st.lightSel.value === v; if (busy) r.disabled = true;
      r.onchange = () => { st.lightSel.value = v; const a = $('matchi_light_apply'); if (a) a.disabled = busy || v === p.state; };
      return h('label', { for: id, class: 'net-radio' }, r, ' ' + label);
    };
    const apply = h('button', { type: 'button', id: 'matchi_light_apply' }, st.lightAct ? 'Applying…' : 'Apply');
    apply.disabled = busy || st.lightSel.value === p.state;
    apply.onclick = () => A.lightApply(st.lightSel.value);
    return h('div', {}, top,
      h('section', { class: 'net-sec net-form' }, h('h4', {}, 'Indicator light'),
        h('div', { class: 'net-radios', role: 'radiogroup', 'aria-label': 'Indicator light' }, radio('on', 'On'), radio('off', 'Off')),
        h('div', { class: 'net-actions' }, apply)),
      msg,
      note('Only the status lights change.', 'net-mut'));
  }
  function viewWifi(d) {
    const w = N.parseWifi(d);
    if (!w || (w.moduleOn === null && !w.entries.length)) return note(NOT + ' (Wi-Fi settings).');
    const mode = N.wifiMode(w), busy = anyAct();
    const top = kv([['Wi-Fi', w.moduleOn === null ? null : w.moduleOn ? 'On' : 'Off'], ['Band in use', N.wifiSummary(w)], ['Devices on Wi-Fi', w.clients === null ? null : String(w.clients)]]);
    const msg = st.wifiMsg ? h('div', {}, st.wifiMsg.lines.map((t) => note(t, st.wifiMsg.bad ? 'net-warn' : ''))) : null;
    const mk = (label, id, fn, danger) => { const x = h('button', { type: 'button', id, class: '' }, label); if (busy) x.disabled = true; x.onclick = fn; return x; };
    if (!st.wifiBandSel || st.wifiBandSel.base !== String(mode)) st.wifiBandSel = { base: String(mode), value: mode === '2g' || mode === '5g' || mode === 'off' ? mode : '' };
    const sel = h('select', { id: 'matchi_wifi_band' }, (st.wifiBandSel.value ? [] : [h('option', { value: '' }, '(choose)')]).concat(N.WIFI_BANDS.map(([k, t]) => h('option', { value: k }, t))));
    sel.value = st.wifiBandSel.value; if (busy) sel.disabled = true; sel.onchange = () => { st.wifiBandSel.value = sel.value; };
    const bandSec = h('section', { class: 'net-sec net-form' }, h('h4', {}, 'Wi-Fi switch'),
      h('div', { class: 'net-frow' }, h('label', { for: 'matchi_wifi_band' }, 'Band'), sel),
      h('div', { class: 'net-actions' }, mk('Apply', 'matchi_wifi_band_apply', () => A.wifiBandSubmit(sel.value), true)),
      note('One band at a time. Switching or turning Wi-Fi off disconnects all devices, including yours. If Wi-Fi is off, use a cable and pick a band.', 'net-mut'));
    const act = N.wifiActive(w), snap = N.wifiSnapOf(act);
    let form;
    if (mode === 'off') form = note('Wi-Fi is Off. Choose a band above to turn it on; the settings form appears for the band that is on.', 'net-mut');
    else if (!act || !snap) form = note('The settings are not changed here: the router must report one band on, with its name, security mode (one this tool offers), SSID broadcast and max devices.', 'net-mut');
    else form = wifiForm(snap, act, busy);
    return h('div', {}, st.wifiAct ? A.progNote() : null, top, msg, bandSec, waSection(), form);
  }
  function waSection() {
    const a = st.wa;
    const cb = h('input', { type: 'checkbox', id: 'matchi_wifi_auto' });
    cb.checked = !!(a && a.enabled);
    if (!a || a.err || st.waBusy) cb.disabled = true;
    cb.onchange = () => waToggle(cb.checked, cb);
    const stat = h('p', { class: 'net-p' + (a && a.err ? ' net-warn' : ' net-mut'), id: 'matchi_wifi_auto_status', role: 'status' },
      !a ? 'Reading…' : a.err ? 'Could not read the status (' + N.maskSecrets(a.err) + ').' : st.waBusy ? 'Saving…' : a.status);
    return h('section', { class: 'net-sec net-form' }, h('h4', {}, 'USB tethering'),
      h('div', { class: 'net-frow' }, h('label', { for: 'matchi_wifi_auto' }, 'Turn Wi-Fi off while USB tethering is on'), cb),
      stat,
      note('While a PC is connected over USB and the link is up, the router turns its own Wi-Fi off, and turns it on again (same band) when the link is gone, even if the cable is still plugged in. Wi-Fi that was already off is never turned on by this. Keep a cable connection to this console while it is on: Wi-Fi devices lose the connection when Wi-Fi goes off. Needs the router password saved in this app.', 'net-mut'));
  }
  async function waRead() {
    try {
      const r = await api('/api/wifiauto');
      st.wa = { enabled: !!(r && r.enabled), passwordSaved: !!(r && r.passwordSaved), running: !!(r && r.running), status: String((r && r.status) || ''), err: '' };
    } catch (e) { st.wa = { enabled: false, passwordSaved: false, running: false, status: '', err: (e && e.message) || 'no answer' }; }
  }
  async function waToggle(want, cb) {
    if (st.waBusy) return;
    if (want && !(await askConfirm('Turn Wi-Fi off while USB tethering is on?\n\nWhen the PC link over USB is up, the router switches its Wi-Fi off, and every device on Wi-Fi loses its connection. It switches Wi-Fi on again when the link is gone. Keep a cable connection to this console.', 'Turn on', false))) { cb.checked = false; return; }
    st.waBusy = true; A.paint('wifi');
    try {
      const r = await api('/api/wifiauto', { method: 'POST', body: JSON.stringify({ enabled: want }) });
      st.wa = { enabled: !!(r && r.enabled), passwordSaved: !!(r && r.passwordSaved), running: !!(r && r.running), status: String((r && r.status) || ''), err: '' };
      st.wifiMsg = { bad: false, lines: [want ? 'Saved: the router watches the USB link. The status line shows what it sees; Refresh reads it again.' : 'Saved: switched off. If the router had turned Wi-Fi off, it turns it on again; Refresh shows the result.'] };
    } catch (e) { st.wifiMsg = { bad: true, lines: ['Not saved: ' + N.maskSecrets((e && e.message) || 'no answer') + '.'] }; await waRead(); }
    st.waBusy = false; if (st.tab === 'wifi') A.paint('wifi');
  }
  function wifiForm(snap, act, busy) {
    const curPw = st.cache.wifi && st.cache.wifi.d ? N.wifiPlainPw(st.cache.wifi.d) : null;
    const base = [snap.ssid, snap.auth, snap.hidden, snap.max, curPw || ''].join('|');
    if (!st.wifiForm || st.wifiForm.base !== base) st.wifiForm = { base, ssid: snap.ssid, auth: snap.auth, visible: !snap.hidden, max: String(snap.max), pw: snap.auth === 'OPEN' ? '' : (curPw || '') };
    const f = st.wifiForm;
    const row = (label, el) => h('div', { class: 'net-frow' }, h('label', { for: el.id }, label), el);
    const ssid = h('input', { type: 'text', id: 'matchi_wifi_ssid', maxlength: '32', autocomplete: 'off', spellcheck: 'false' }); ssid.value = f.ssid; ssid.oninput = () => { f.ssid = ssid.value; };
    const auth = h('select', { id: 'matchi_wifi_auth' }, N.WIFI_AUTH.map(([k, t]) => h('option', { value: k }, t))); auth.value = f.auth;
    const pass = h('input', { type: 'password', id: 'matchi_wifi_pass', maxlength: '63', autocomplete: 'new-password', spellcheck: 'false' }); pass.value = f.pw || ''; pass.oninput = () => { f.pw = pass.value; };
    const show = h('input', { type: 'checkbox', id: 'matchi_wifi_show' }); show.onchange = () => { pass.type = show.checked ? 'text' : 'password'; };
    const vis = h('input', { type: 'checkbox', id: 'matchi_wifi_visible' }); vis.checked = f.visible; vis.onchange = () => { f.visible = vis.checked; };
    const max = h('select', { id: 'matchi_wifi_max' }, Array.from({ length: N.WIFI_MAX_STATIONS }, (_, i) => h('option', { value: String(i + 1) }, String(i + 1)))); max.value = f.max; max.onchange = () => { f.max = max.value; };
    const syncPass = () => { pass.disabled = busy || auth.value === 'OPEN'; };
    auth.onchange = () => { f.auth = auth.value; syncPass(); };
    for (const e of [ssid, auth, pass, show, vis, max]) if (busy) e.disabled = true;
    syncPass();
    const err = h('p', { class: 'net-p net-warn', id: 'matchi_wifi_err' }, '');
    const mk = (label, id, fn, danger) => { const x = h('button', { type: 'button', id, class: '' }, label); if (busy) x.disabled = true; x.onclick = fn; return x; };
    return h('section', { class: 'net-sec net-form' }, h('h4', {}, 'Change Wi-Fi settings (' + act.band + ')'),
      row('Network name (SSID)', ssid), row('Broadcast SSID (visible)', vis), row('Security mode', auth),
      row('Wi-Fi password', pass), row('Display password', show), row('Max devices', max), err,
      h('div', { class: 'net-actions' }, mk('Apply', 'matchi_wifi_apply', () => A.wifiSubmit(ssid.value, auth.value, vis.checked, max.value, pass, err), true)),
      note('Password shows as dots. Tick Display password to read it. Edit to change, or leave empty to keep it. Open = no password. Old values are saved for Restore. On Wi-Fi? You disconnect. Reconnect, then tap Refresh.', 'net-mut'),
      h('div', { class: 'net-actions' }, mk('Restore', 'matchi_wifi_restore', A.wifiRestore, false), mk('Forget backup', 'matchi_wifi_forget', A.wifiForget, false)));
  }
  function viewDevices(d) {
    const p = N.parseDevices(d);
    if (!p) return note(NOT + ' (device lists).');
    const acl = N.parseAcl(d);
    const head = note(p.rows.length + (p.rows.length === 1 ? ' device' : ' devices') + ' \u00b7 ' + p.wifi + ' on Wi-Fi \u00b7 ' + p.cable + ' on cable', 'net-sum');
    const extra = [];
    if (!p.cableReported) extra.push(note('The cable list is ' + NOT.toLowerCase() + '.', 'net-mut'));
    if (!p.wifiReported) extra.push(note('The Wi-Fi list is ' + NOT.toLowerCase() + '.', 'net-mut'));
    if (p.routerCount !== null && p.wifiReported && p.routerCount !== p.wifi) extra.push(note('The router counts ' + p.routerCount + ' on Wi-Fi; the list shows ' + p.wifi + '.', 'net-mut'));
    const msg = st.devMsg ? note(st.devMsg.text, st.devMsg.bad ? 'net-warn' : '') : null;
    const refusal = N.aclRefusal(acl);
    const blockedMacs = new Set(acl ? acl.black.map((b) => b.mac) : []);
    const act = (label, fn, danger) => { const b = h('button', { type: 'button', class: 'net-act' }, label); if (st.devAct || st.limAct) b.disabled = true; b.onclick = fn; return b; };
    const limMsg = st.limMsg ? h('p', { class: 'net-p' + (st.limMsg.bad ? ' net-warn' : ''), id: 'matchi_lim_msg', role: 'status' }, st.limMsg.text) : null;
    let noLimit = 0;
    let table = null;
    if (p.rows.length) {
      table = h('div', { class: 'net-scroll' }, h('table', { class: 'net-tbl' },
        h('thead', {}, h('tr', {}, [['Device', ''], ['Limit', ''], ['Actions', 'net-end']].map(([t, c]) => h('th', { scope: 'col', class: c }, t)))),
        h('tbody', {}, p.rows.map((r) => {
          const self = N.isSelf(r.ip, st.me), canAct = N.isMac(r.mac);
          const cell = h('td', { class: 'net-rowact' });
          if (canAct) cell.append(act('Rename', () => A.devRename(r)));
          const limitable = !st.user && canAct && !!N.limitMac(r.mac) && !!N.limitIp(r.ip);
          if (limitable) cell.append(act('Limit', () => A.limOpen(r)));
          else if (canAct && st.user) { const nr = h('button', { type: 'button', class: 'net-act net-nr', title: 'Needs root' }, 'Limit'); nr.disabled = true; cell.append(nr); }
          else if (canAct) noLimit++;
          if (self) cell.append(h('span', { class: 'net-mut net-me' }, 'this device'));
          else if (canAct && !refusal && !blockedMacs.has(r.mac)) cell.append(act('Block', () => A.devBlock(r, acl), true));
          const lim = A.limCell(r.mac);
          return h('tr', {},
            h('td', { class: 'net-dev' }, h('span', { class: 'net-nm' }, r.name || '(no name)'), h('span', { class: 'net-sub' }, r.ip || '-')),
            h('td', { class: 'net-lim' }, h('span', { class: 'net-limv' + (lim.on ? ' on' : '') }, lim.text), h('span', { class: 'net-sub' }, (r.mac || '-') + ' \u00b7 ' + r.type + (lim.saved ? ' \u00b7 ' + lim.saved : ''))),
            cell);
        }))));
    }
    const blocked = [];
    if (acl && acl.black.length) {
      blocked.push(h('h4', {}, 'Blocked devices'));
      blocked.push(h('ul', { class: 'net-ul' }, acl.black.map((b) => h('li', {}, (b.name || '(no name)') + ' · ' + b.mac + ' ',
        refusal ? null : act('Unblock', () => A.devUnblock(b, acl))))));
    }
    const offline = !st.user && st.lim ? st.lim.rows.filter((x) => !x.online && (x.down !== null || x.up !== null)) : [];
    if (offline.length) {
      blocked.push(h('h4', {}, 'Limits on offline devices'));
      blocked.push(h('ul', { class: 'net-ul' }, offline.map((x) => h('li', {}, x.mac + ' · ' + N.limitShort(x.down, x.up) + ' ', act('Remove', () => A.limRemove(x))))));
    }
    if (refusal) extra.push(note(refusal, 'net-mut'));
    if (!st.me) extra.push(note('Your device wasn\'t identified. Don\'t block your own device.', 'net-mut'));
    if (noLimit) extra.push(note('Limit speed needs a private device address ending in .2 to .254 and a normal MAC address. ' + noLimit + (noLimit === 1 ? ' device has' : ' devices have') + ' none, so it has no Limit button.', 'net-mut'));
    if (!st.user && st.limErr) extra.push(note('Speed limits not read: ' + N.maskSecrets(st.limErr) + '. Press Refresh to try again.', 'net-mut'));
    else if (!st.user && st.lim && st.lim.note) extra.push(note('Speed limits: ' + st.lim.note + '.', st.lim.rootBusy ? 'net-warn' : 'net-mut'));
    return h('div', {}, head, msg, limMsg, table, st.limForm ? A.limitFormView(st.limForm) : null, blocked, extra);
  }
  function viewApn(d) {
    const a = N.parseApn(d);
    if (!a || (!a.mode && !a.hasSlots && !a.inUse && !a.auto)) return note(NOT + ' (APN).');
    const refusal = N.apnRefusal(a), busy = st.apnAct || st.act || st.devAct || st.wifiAct;
    const act = (label, fn, danger, id) => { const b = h('button', { type: 'button', class: 'net-act' }, label); if (id) b.id = id; if (busy) b.disabled = true; b.onclick = fn; return b; };
    const line = (p) => (p ? (p.name || '(no name)') + (p.apn ? ' · ' + p.apn : '') : null);
    const modeWord = a.mode === 'auto' ? 'Auto' : a.mode === 'manual' ? 'Manual' : a.mode;
    const top = kv([['APN mode', modeWord], ['In use', line(a.inUse)], ['Automatic profile', a.auto ? line(a.auto) : null]]);
    const autoBtn = act('Switch to Auto', A.apnToAuto, false, 'matchi_net_apn_auto');
    if (a.mode !== 'manual') autoBtn.disabled = true;
    const bar = h('div', { class: 'net-actions' }, autoBtn);
    if (N.apnCanAdd(a)) bar.append(act('Add profile', () => A.apnOpenForm({ mode: 'add', slot: a.freeSlots[0], init: { name: '', apn: '', pdp: 'IPv4v6', auth: 'none', user: '', pass: '' } }), false, 'matchi_net_apn_add'));
    if (!refusal && a.mode === 'auto' && a.auto && a.auto.apn && a.freeSlots.length) bar.append(act('Copy the automatic profile', () => A.apnOpenForm({ mode: 'copy', slot: a.freeSlots[0], init: N.autoAsForm(a) }), false, 'matchi_net_apn_copy'));
    let table = null;
    if (a.profiles.length) {
      table = h('div', { class: 'net-scroll' }, h('table', { class: 'net-tbl' },
        h('thead', {}, h('tr', {}, ['Name', 'APN', 'Type', 'Login', ''].map((t) => h('th', { scope: 'col' }, t)))),
        h('tbody', {}, a.profiles.map((p) => {
          const cell = h('td', { class: 'net-rowact' });
          if (N.apnCanUse(a, p)) cell.append(act('Use', () => A.apnUse(a, p), false));
          if (N.isInUse(a, p)) cell.append(h('span', { class: 'net-mut' }, ' in use '));
          if (N.apnCanEdit(a, p)) cell.append(act('Edit', () => A.apnOpenForm({ mode: 'edit', slot: p.slot, init: { name: p.name, apn: p.apn, pdp: N.PDP_TYPES.includes(p.pdp) ? p.pdp : 'IPv4v6', auth: N.APN_AUTH.includes(p.auth) ? p.auth : 'none', user: '', pass: '' } }), false));
          if (a.mode === 'manual' && !N.apnDeleteRefusal(a, p)) cell.append(act('Delete', () => A.apnDelete(a, p), true));
          return h('tr', {}, h('td', {}, p.name || '(no name)'), h('td', {}, p.apn || '-'), h('td', {}, N.pdpLabel(p.pdp)), h('td', {}, N.authLabelApn(p.auth)), cell);
        }))));
    }
    const msg = st.apnMsg ? note(st.apnMsg.text, st.apnMsg.bad ? 'net-warn' : '') : null;
    const notes = [];
    if (refusal) notes.push(note(refusal, 'net-mut'));
    else if (a.mode === 'auto') notes.push(note('Add, Edit and Delete work only in Manual mode. "Use" switches the router to Manual mode with that profile; "Switch to Auto" brings the automatic profile back.', 'net-mut'));
    notes.push(note('Logins are never shown. Re-enter both when editing. Wrong APN = no data. Fix: Switch to Auto.', 'net-mut'));
    return h('div', {}, st.apnAct ? A.progNote() : null, top, bar, msg, st.apnForm ? apnFormView(a) : null, table || (a.hasSlots ? note('No manual profiles are stored.', 'net-mut') : note('Profile list: ' + NOT.toLowerCase() + '.', 'net-mut')), notes);
  }
  function apnFormView(a) {
    const f = st.apnForm, i = f.init;
    const inp = (id, v, type) => { const e = h('input', { type: type || 'text', id, maxlength: '63', autocomplete: 'off', spellcheck: 'false' }); e.value = v || ''; return e; };
    const sel = (id, opts, v) => { const e = h('select', { id }, opts.map(([k, t]) => h('option', { value: k }, t))); e.value = v; return e; };
    const row = (label, el) => h('div', { class: 'net-frow' }, h('label', { for: el.id }, label), el);
    const err = h('p', { class: 'net-p net-warn', id: 'matchi_apn_err' }, '');
    const save = h('button', { type: 'button', id: 'matchi_apn_save' }, f.mode === 'edit' ? 'Save changes' : f.mode === 'copy' ? 'Save and use' : 'Save profile');
    const cancel = h('button', { type: 'button', id: 'matchi_apn_cancel' }, 'Cancel');
    if (st.apnAct) { save.disabled = true; }
    save.onclick = () => A.apnSubmit(a, err);
    cancel.onclick = () => A.apnCloseForm();
    return h('section', { class: 'net-sec net-form' },
      h('h4', {}, f.mode === 'edit' ? 'Edit profile (slot ' + f.slot + ')' : f.mode === 'copy' ? 'Copy the automatic profile (slot ' + f.slot + ')' : 'New profile (slot ' + f.slot + ')'),
      row('Profile name', inp('matchi_apn_name', i.name)), row('APN', inp('matchi_apn_apn', i.apn)),
      row('Type', sel('matchi_apn_pdp', [['IPv4v6', 'IPv4 + IPv6'], ['IP', 'IPv4 only'], ['IPv6', 'IPv6 only']], i.pdp)),
      row('Authentication', sel('matchi_apn_auth', [['none', 'None'], ['pap', 'PAP'], ['chap', 'CHAP']], i.auth)),
      row('User name', inp('matchi_apn_user', '', 'text')), row('Login password', inp('matchi_apn_pass', '', 'password')),
      note('User name and password are used only with PAP or CHAP.', 'net-mut'), err, h('div', { class: 'net-actions' }, save, cancel));
  }
  function viewLan(d) {
    const p = N.parseLan(d);
    if (allEmpty(p, ['ip', 'mask', 'dhcp', 'start', 'end', 'leaseRaw', 'mac'])) return note(NOT + ' (LAN / DHCP).');
    const pool = p.start && p.end ? p.start + ' - ' + p.end : null;
    const info = kv([['Router IP address', p.ip], ['Subnet mask', p.mask], ['DHCP server', p.dhcp], ['DHCP pool', pool],
      ['Lease time', p.leaseHours !== null ? N.leaseText(p.leaseHours) : p.leaseRaw], ['Router MAC address', p.mac]]);
    const msg = st.lanMsg ? h('div', {}, st.lanMsg.lines.map((t) => note(t, st.lanMsg.bad ? 'net-warn' : ''))) : null;
    const known = p.ip && p.mask && p.dhcp === 'On' && p.start && p.end && p.leaseHours !== null;
    const off = !known && p.ip && p.mask && p.dhcp === 'Off';
    return h('div', {}, st.lanAct ? A.progNote() : null, info, msg,
      known ? lanForm(p) : off ? lanDhcpOff(p) : note('Pool and lease unchanged. Router must report IP, mask, pool and lease with DHCP On.', 'net-mut'),
      known ? lanIpForm(p) : null,
      note('Mask unchanged. DHCP can only be switched back On here.', 'net-mut'));
  }
  const lanBusy = () => st.lanAct || st.act || st.devAct || st.apnAct || st.mtuAct || st.wifiAct;
  function lanIpForm(p) {
    const busy = lanBusy();
    const e = h('input', { type: 'text', id: 'matchi_lan_ip', maxlength: '15', autocomplete: 'off', placeholder: 'for example 192.168.1.1' }); e.value = st.lanIp || ''; e.oninput = () => { st.lanIp = e.value; }; if (busy) e.disabled = true;
    const err = h('p', { class: 'net-p net-warn', id: 'matchi_lan_ip_err' }, '');
    const x = h('button', { type: 'button', id: 'matchi_lan_ip_apply' }, 'Change router IP'); if (busy) x.disabled = true; x.onclick = () => A.lanIpSubmit(e.value, err);
    return h('section', { class: 'net-sec net-form' }, h('h4', {}, 'Change router IP address'),
      h('div', { class: 'net-frow' }, h('label', { for: 'matchi_lan_ip' }, 'New router IP'), e), err, h('div', { class: 'net-actions' }, x),
      note('Highest risk. DHCP pool moves to the new subnet. Mask unchanged (' + p.mask + '). The router restarts, then the OLD address ' + p.ip + ' answers nothing and this console is at the new address: your PC or phone must get an address in the new subnet (reconnect; a fixed address must be changed). The old values are saved first, and after the restart MatchiTOOL checks the router and puts them back if it came up with something else. Do this from a cable device you can reach again. \"Restore\" also works from the new address.', 'net-mut'));
  }
  function lanDhcpOff(p) {
    const busy = lanBusy();
    const x = h('button', { type: 'button', id: 'matchi_lan_dhcpon' }, 'Restore DHCP'); if (busy) x.disabled = true; x.onclick = A.lanDhcpOn;
    return h('section', { class: 'net-sec net-form' }, h('h4', {}, 'DHCP server is Off'),
      note('Devices get no address while the DHCP server is Off. Restore DHCP sends the stock call with the pool the router reports (or .2 - .253 on a /24) and the lease; the router IP and the mask stay the same. The router restarts.', 'net-warn'),
      h('div', { class: 'net-actions' }, x));
  }
  function lanForm(p) {
    const base = [p.start, p.end, p.leaseHours].join('/');
    if (!st.lanForm || st.lanForm.base !== base) st.lanForm = { base, start: p.start, end: p.end, lease: String(p.leaseHours) };
    const busy = st.lanAct || st.act || st.devAct || st.apnAct || st.mtuAct || st.wifiAct;
    const inp = (id, v, key, max) => { const e = h('input', { type: 'text', id, maxlength: String(max), autocomplete: 'off' }); e.value = v; e.oninput = () => { st.lanForm[key] = e.value; }; if (busy) e.disabled = true; return e; };
    const row = (label, el) => h('div', { class: 'net-frow' }, h('label', { for: el.id }, label), el);
    const err = h('p', { class: 'net-p net-warn', id: 'matchi_lan_err' }, '');
    const a = inp('matchi_lan_start', st.lanForm.start, 'start', 15), b = inp('matchi_lan_end', st.lanForm.end, 'end', 15), c = inp('matchi_lan_lease', st.lanForm.lease, 'lease', 3);
    const mk = (label, id, fn, danger) => { const x = h('button', { type: 'button', id, class: '' }, label); if (busy) x.disabled = true; x.onclick = fn; return x; };
    return h('section', { class: 'net-sec net-form' }, h('h4', {}, 'Change DHCP pool / lease'),
      row('Pool start', a), row('Pool end', b), row('Lease (hours)', c), err,
      h('div', { class: 'net-actions' }, mk('Apply', 'matchi_lan_apply', () => A.lanSubmit(a.value, b.value, c.value, err), true)),
      note('Every apply restarts the router: internet, Wi-Fi and this console are away for about 1 to 2 minutes. Devices keep their address until they renew it; one that holds an address outside the new pool gets a new one. The old values are saved first, so \"Restore\" can put them back. Lease: ' + N.LEASE_MIN + ' to ' + N.LEASE_MAX + ' hours (this tool\'s own limit).', 'net-mut'),
      h('div', { class: 'net-actions' }, mk('Restore', 'matchi_lan_restore', A.lanRestore, false), mk('Forget backup', 'matchi_lan_forget', A.lanForget, false)));
  }
  function viewMtu(d) {
    const p = N.parseMtu(d);
    const known = !!p && p.mtu !== null && p.mss !== null;
    const router = !p || (p.mtu === null && p.mss === null) ? note(NOT + ' (MTU / MSS).')
      : h('div', {}, kv([['MTU (router setting)', p.mtu === null ? null : String(p.mtu)], ['MSS (router setting)', p.mss === null ? null : String(p.mss)]]), p.warn ? note(p.warn, 'net-warn') : null);
    const msg = st.mtuMsg ? h('div', {}, st.mtuMsg.lines.map((t) => note(t, st.mtuMsg.bad ? 'net-warn' : ''))) : null;
    return h('div', {}, st.mtuAct ? A.progNote() : null, router, msg, known ? mtuForm(p) : note('MTU and MSS are not changed here: the router did not report both values.', 'net-mut'),
      note('On the F50, the MSS rule affects the router only. Values below come from a read-only root check.', 'net-mut'),
      rootBlock());
  }
  function mtuForm(p) {
    const base = p.mtu + '/' + p.mss;
    if (!st.mtuForm || st.mtuForm.base !== base) st.mtuForm = { base, mtu: String(p.mtu), mss: String(p.mss) };
    const busy = st.mtuAct || st.act || st.devAct || st.apnAct || st.lanAct || st.wifiAct;
    const inp = (id, v, key) => { const e = h('input', { type: 'text', id, maxlength: '4', inputmode: 'numeric', autocomplete: 'off' }); e.value = v; e.oninput = () => { st.mtuForm[key] = e.value; }; if (busy) e.disabled = true; return e; };
    const row = (label, el) => h('div', { class: 'net-frow' }, h('label', { for: el.id }, label), el);
    const err = h('p', { class: 'net-p net-warn', id: 'matchi_mtu_err' }, '');
    const mtuIn = inp('matchi_mtu_mtu', st.mtuForm.mtu, 'mtu'), mssIn = inp('matchi_mtu_mss', st.mtuForm.mss, 'mss');
    const mk = (label, id, fn, danger) => { const b = h('button', { type: 'button', id, class: '' }, label); if (busy) b.disabled = true; b.onclick = fn; return b; };
    const useDefault = mk('MSS = MTU − 40', 'matchi_mtu_default', () => {
      const m = String(mtuIn.value).trim();
      if (!/^\d{1,4}$/.test(m)) { err.textContent = 'Type a whole-number MTU first, then press this button.'; return; }
      const mtu = parseInt(m, 10);
      if (mtu < N.MTU_MIN || mtu > N.MTU_MAX) { err.textContent = 'Fix the MTU first: it must be between ' + N.MTU_MIN + ' and ' + N.MTU_MAX + '. Then press this button.'; return; }
      mssIn.value = String(N.mtuDefaultMss(mtu)); st.mtuForm.mss = mssIn.value; err.textContent = '';
    });
    const apply = mk('Apply', 'matchi_mtu_apply', () => A.mtuSubmit(mtuIn.value, mssIn.value, err), true);
    return h('section', { class: 'net-sec net-form' }, h('h4', {}, 'Change MTU / MSS'),
      row('MTU', mtuIn), row('MSS', mssIn), err, h('div', { class: 'net-actions' }, apply, useDefault),
      note('Each apply restarts the router (1–2 min). Bad values can break sites. Old values are saved for Restore.', 'net-mut'),
      h('div', { class: 'net-actions' }, mk('Restore', 'matchi_mtu_restore', A.mtuRestore, false), mk('Forget backup', 'matchi_mtu_forget', A.mtuForget, false)));
  }
  function rootBlock() {
    const btn = h('button', { type: 'button', id: 'matchi_net_root' }, st.rootBusy ? 'Reading…' : st.root || st.rootErr ? 'Read again' : 'Read real values');
    if (st.rootBusy) btn.disabled = true;
    btn.onclick = A.rootRead;
    const out = [h('h4', {}, 'Real values on the phone'), h('div', { class: 'net-actions' }, btn)];
    if (st.rootErr) out.push(note('Not available: ' + N.maskSecrets(st.rootErr), 'net-warn'));
    const r = st.root;
    if (r) {
      out.push(kv([
        ['Internet interface', r.noRoute ? null : r.wanDev, r.noRoute ? '(no route to the internet found: is mobile data on?)' : ''],
        ['Interface MTU', r.wanMtu === null ? null : String(r.wanMtu), r.wanState ? '(' + r.wanState + ')' : ''],
      ]));
      if (r.rules.length) {
        out.push(h('h4', {}, 'TCPMSS rules found'));
        out.push(h('pre', { class: 'net-pre' }, r.rules.map((x) => x.family + ' ' + x.table + ': ' + x.text).join('\n')));
        const texts = r.rules.map((x) => x.family + x.table + x.text);
        if (new Set(texts).size < texts.length) out.push(note('Some rules appear twice. The stock firmware builds them that way; it is not an error.', 'net-mut'));
      } else out.push(note('No TCPMSS rule found.', 'net-mut'));
    }
    return h('section', { class: 'net-sec' }, out);
  }
  const VIEWS = { data: viewData, wifi: viewWifi, devices: viewDevices, apn: viewApn, lan: viewLan, mtu: viewMtu, light: viewLight };
  return { VIEWS, waRead };
}
