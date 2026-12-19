(function () {
  'use strict';
  const num = (v) => (typeof v === 'number' && isFinite(v) ? v : 0);
  const str = (v, n) => (typeof v === 'string' ? v : '').slice(0, n || 80);
  const list = (v) => (Array.isArray(v) ? v : []);
  const fin = (v) => typeof v === 'number' && isFinite(v);
  const inRange = (v, lo, hi) => fin(v) && v >= lo && v <= hi;
  const band = (v) => Number.isInteger(v) && v > 0 && v < 1000;
  const el = (tag, cls, text) => { const e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; };
  const H = { num, str, list, fin, inRange, band, el };
  if (typeof module !== 'undefined' && module.exports) { module.exports = H; return; }
  window.MatchiCheck = H;
})();
