(function () {
  'use strict';
  function make(open) {
    const mem = new Map();
    const area = () => { try { return open(); } catch (_) { return null; } };
    function get(k) {
      if (mem.has(k)) return mem.get(k);   // newer than what a failed write left in storage
      try { const a = area(); if (a) { const v = a.getItem(k); if (v !== null && v !== undefined) return v; } } catch (_) { /* use memory */ }
      return null;
    }
    function set(k, v) {
      const s = String(v);
      try { const a = area(); if (a) { a.setItem(k, s); mem.delete(k); return true; } } catch (_) { /* use memory */ }
      mem.set(k, s);
      return false;
    }
    function remove(k) {
      mem.delete(k);
      try { const a = area(); if (a) a.removeItem(k); } catch (_) { /* nothing to remove */ }
    }
    function getJson(k, fallback, check) {
      const raw = get(k);
      if (raw === null || raw === '') return fallback;
      try { const v = JSON.parse(raw); return !check || check(v) ? v : fallback; } catch (_) { return fallback; }
    }
    const setJson = (k, v) => set(k, JSON.stringify(v));
    return { get, set, remove, getJson, setJson };
  }
  const H = { make };
  if (typeof module !== 'undefined' && module.exports) { module.exports = H; return; }
  window.MatchiStore = make(() => window.localStorage);
  window.MatchiStore.make = make;
})();
