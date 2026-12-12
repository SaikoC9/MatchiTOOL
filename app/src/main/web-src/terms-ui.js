(function () {
  'use strict';
  var RULES = [
    ['danger', 'Wrong changes can break the device or lose the connection. Use at your own risk.'],
    ['id', 'You are responsible for IMEI, band and carrier rules in your country.'],
    ['net', 'Never forward port 2334 to the internet.'],
    ['doc', 'Provided as is, with no warranty.']
  ];
  var ICON = {
    danger: ['M12 3l10 18H2z', 'M12 10v5', 'M12 18v.01'],
    id: ['M5 5h14a2 2 0 012 2v10a2 2 0 01-2 2H5a2 2 0 01-2-2V7a2 2 0 012-2z', 'M7 10h4', 'M7 14h6', 'M16 10h1'],
    net: ['M12 3a9 9 0 100 18 9 9 0 000-18z', 'M3 12h18', 'M12 3c3 3 3 15 0 18', 'M4 4l16 16'],
    root: ['M12 3l8 3v6c0 4.5-3.2 8-8 9-4.8-1-8-4.5-8-9V6z', 'M4 4l16 16'],
    doc: ['M14 3H7a2 2 0 00-2 2v14a2 2 0 002 2h10a2 2 0 002-2V8z', 'M14 3v5h5', 'M9 13h6', 'M9 17h6']
  };
  var TONE = { danger: ['rgba(255,113,135,.14)', '#ff7187'], id: ['rgba(85,168,255,.14)', '#55a8ff'], net: ['rgba(57,214,160,.14)', '#39d6a0'], doc: ['rgba(130,194,255,.14)', '#82c2ff'] };
  var DENIED = 'Root is not granted.';
  var DENIED_TXT = ' Most tools won\'t work until you allow it. On the phone: open MatchiTOOL, tap Root access, and allow it in your root manager.';
  var CSS = '#mtTerms{position:fixed;inset:0;z-index:2147483000;background:#05080f;display:flex;align-items:center;justify-content:center;padding:16px;overflow:auto}' +
    '#mtTerms .tc{width:100%;max-width:320px;box-sizing:border-box;background:#101a2b;border:1px solid rgba(139,170,211,.2);border-radius:14px;padding:14px 14px 14px;color:#edf4ff;font-family:inherit}' +
    '#mtTerms .th{display:flex;align-items:center;gap:10px;margin:0 0 10px}' +
    '#mtTerms .tl{flex:none;width:34px;height:34px;border-radius:10px;background:#168cff;display:flex;align-items:center;justify-content:center;font-size:17px;font-weight:500;color:#fff;line-height:1}' +
    '#mtTerms .tt{font-size:15px;font-weight:500;line-height:1.25;white-space:nowrap}' +
    '#mtTerms .ts{font-size:11px;line-height:1.3;color:#9aabc2;margin-top:2px}' +
    '#mtTerms .tr{display:flex;flex-direction:column;gap:5px;margin:0 0 10px}' +
    '#mtTerms .rw{display:flex;gap:9px;align-items:center;padding:7px 9px;background:#142238;border:1px solid rgba(139,170,211,.12);border-radius:9px}' +
    '#mtTerms .ri{flex:none;width:24px;height:24px;border-radius:7px;display:flex;align-items:center;justify-content:center}' +
    '#mtTerms .ri svg{width:14px;height:14px;fill:none;stroke:currentColor;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}' +
    '#mtTerms .rx{font-size:11.5px;line-height:1.35;min-width:0}' +
    '#mtTerms .ck{display:flex;align-items:center;gap:9px;padding:8px 10px;border:1px solid rgba(139,170,211,.2);border-radius:9px;background:#080d18;cursor:pointer;margin:0 0 10px}' +
    '#mtTerms .ck{position:relative}' +
    '#mtTerms .ck input{position:absolute;left:12px;top:50%;width:16px;height:16px;min-height:0;margin:-8px 0 0;padding:0;opacity:0;cursor:pointer}' +
    '#mtTerms .ck .bx{flex:none;width:16px;height:16px;box-sizing:border-box;border:1.5px solid #4a6585;border-radius:6px;background:#0d1626 center/12px no-repeat}' +
    '#mtTerms .ck input:checked+.bx{background-color:#55a8ff;border-color:#55a8ff;background-image:url("data:image/svg+xml,%3Csvg xmlns=\'http://www.w3.org/2000/svg\' viewBox=\'0 0 12 12\'%3E%3Cpath d=\'M2.5 6.4l2.4 2.4 4.6-5\' fill=\'none\' stroke=\'%2306101f\' stroke-width=\'1.8\' stroke-linecap=\'round\' stroke-linejoin=\'round\'/%3E%3C/svg%3E")}' +
    '#mtTerms .ck .lb{font-size:12px;line-height:1.35}' +
    '#mtTerms .tb{display:flex;gap:8px}' +
    '#mtTerms .tb button{height:34px;min-height:34px;padding:0 10px;border-radius:9px;font-size:12px;font-weight:500;cursor:pointer}' +
    '#mtTerms .no{flex:1;border:1px solid rgba(139,170,211,.2);background:#142238;color:#edf4ff}' +
    '#mtTerms .yes{flex:1.4;border:0;background:#55a8ff;color:#06101f;opacity:.35}' +
    '#mtTerms .yes.on{opacity:1}' +
    '#mtTerms .wn{display:flex;gap:9px;align-items:flex-start;padding:8px 9px;background:rgba(255,196,87,.12);border:1px solid rgba(255,196,87,.35);border-radius:9px;margin:0 0 10px}' +
    '#mtTerms .wn b{font-weight:500;color:#ffd98a}' +
    '#mtTerms .tm{font-size:12px;line-height:1.3;color:#ff7187;margin-top:10px;text-align:center;min-height:0}';
  var NS = 'http://www.w3.org/2000/svg';
  var pending = null;

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined) e.textContent = text;
    return e;
  }

  function icon(name) {
    var s = document.createElementNS(NS, 'svg');
    s.setAttribute('viewBox', '0 0 24 24');
    ICON[name].forEach(function (d) { var p = document.createElementNS(NS, 'path'); p.setAttribute('d', d); s.appendChild(p); });
    return s;
  }

  function build(version, matchiUserMode) {
    var root = el('div'); root.id = 'mtTerms';
    var card = el('div', 'tc');
    card.setAttribute('role', 'dialog'); card.setAttribute('aria-modal', 'true'); card.setAttribute('aria-labelledby', 'mtTermsTitle');
    var head = el('div', 'th');
    var titles = el('div'); titles.style.minWidth = '0';
    var title = el('div', 'tt', 'Before you continue'); title.id = 'mtTermsTitle';
    titles.appendChild(title);
    titles.appendChild(el('div', 'ts', 'MatchiTOOL \u00b7 for your F50'));
    head.appendChild(el('div', 'tl', 'M')); head.appendChild(titles);
    var rules = el('div', 'tr');
    RULES.forEach(function (r) {
      var row = el('div', 'rw'), ic = el('div', 'ri');
      ic.style.background = TONE[r[0]][0]; ic.style.color = TONE[r[0]][1];
      ic.appendChild(icon(r[0]));
      row.appendChild(ic); row.appendChild(el('div', 'rx', r[1]));
      rules.appendChild(row);
    });
    var warn = null;
    if (matchiUserMode) {
      warn = el('div', 'wn');
      var wi = el('div', 'ri'); wi.style.background = 'rgba(255,196,87,.18)'; wi.style.color = '#ffc457'; wi.appendChild(icon('root'));
      var wt = el('div', 'rx'); wt.appendChild(el('b', '', DENIED)); wt.appendChild(el('span', '', DENIED_TXT));
      warn.appendChild(wi); warn.appendChild(wt);
    }
    var label = el('label', 'ck'), box = el('input');
    box.type = 'checkbox';
    label.appendChild(box); label.appendChild(el('span', 'bx')); label.appendChild(el('span', 'lb', 'I have read and agree to the above'));
    var bar = el('div', 'tb'), no = el('button', 'no', 'Decline'), yes = el('button', 'yes', 'Accept');
    no.type = 'button'; yes.type = 'button';
    bar.appendChild(no); bar.appendChild(yes);
    var msg = el('div', 'tm');
    [head, rules, warn, label, bar, msg].forEach(function (n) { if (n) card.appendChild(n); });
    root.appendChild(card);
    box.addEventListener('change', function () {
      label.classList.toggle('on', box.checked); yes.classList.toggle('on', box.checked); msg.textContent = '';
    });
    return { root: root, box: box, yes: yes, no: no, msg: msg };
  }

  function addStyle() {
    if (document.getElementById('mtTermsCss')) return;
    var st = el('style'); st.id = 'mtTermsCss'; st.textContent = CSS;
    (document.head || document.body).appendChild(st);
  }

  function declined(again) {
    var root = el('div'); root.id = 'mtTerms';
    var card = el('div', 'tc');
    card.setAttribute('role', 'dialog'); card.setAttribute('aria-modal', 'true');
    var head = el('div', 'th'), titles = el('div');
    titles.appendChild(el('div', 'tt', 'Terms declined'));
    titles.appendChild(el('div', 'ts', 'MatchiTOOL stays locked until you accept.'));
    head.appendChild(el('div', 'tl', 'M')); head.appendChild(titles);
    var bar = el('div', 'tb'), btn = el('button', 'yes on', 'Review again');
    btn.type = 'button'; bar.appendChild(btn);
    card.appendChild(head); card.appendChild(bar); root.appendChild(card);
    btn.addEventListener('click', function () { root.remove(); again(); });
    document.body.appendChild(root);
    btn.focus();
  }

  function gate(call, decline, version, onAccept) {
    if (pending) return pending;
    pending = (async function () {
      var done = false, matchiUserMode = false;
      try { var r = await call('/api/terms'); done = !!(r && r.accepted === true); matchiUserMode = !!(r && r.root === false); } catch (e) { return true; }
      if (done) return true;
      addStyle();
      return new Promise(function (resolve) {
        var ui = build(version, matchiUserMode);
        ui.yes.addEventListener('click', async function () {
          if (!ui.box.checked) { ui.msg.textContent = 'Tick the box to continue'; return; }
          try {
            await call('/api/terms', { method: 'POST', body: JSON.stringify({ accept: true }) });
            ui.root.remove(); resolve(true);
          } catch (e) { ui.msg.textContent = 'Could not save. Try again.'; }
        });
        ui.no.addEventListener('click', async function () {
          ui.root.remove();
          try { if (decline) await decline(); } catch (e) { }
          declined(function () { gate(call, decline, version, onAccept).then(function (ok) { if (ok && onAccept) onAccept(); }); });
          resolve(false);
        });
        document.body.appendChild(ui.root);
        ui.box.focus();
      });
    })().then(function (v) { pending = null; return v; });
    return pending;
  }

  var H = { gate: gate, RULES: RULES };
  if (typeof module !== 'undefined' && module.exports) { module.exports = H; return; }
  window.MatchiTerms = H;
})();
