(function () {
  const MAP = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  const esc = (v) => String(v == null ? '' : v).replace(/[&<>"']/g, (c) => MAP[c]);
  function SafeHtml(s) { this.s = s; }
  SafeHtml.prototype.toString = function () { return this.s; };
  const raw = (s) => new SafeHtml(String(s == null ? '' : s));
  const part = (v) => {
    if (v instanceof SafeHtml) return v.s;
    if (Array.isArray(v)) return v.map(part).join('');
    if (v === false || v == null) return '';
    return esc(v);
  };
  function html(strings) {
    let out = '';
    for (let i = 0; i < strings.length; i++) { out += strings[i]; if (i + 1 < strings.length) out += part(arguments[i + 1]); }
    return new SafeHtml(out);
  }
  const setHtml = (el, v) => { if (el) el.innerHTML = v instanceof SafeHtml ? v.s : esc(v); return el; };
  window.MT_html = Object.freeze({ esc, raw, html, setHtml, isSafe: (v) => v instanceof SafeHtml });
})();
