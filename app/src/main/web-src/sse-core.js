(function () {
  'use strict';
  const FRAME_MAX = 65536;
  function frameParts(frame) {
    let ev = 'message', data = '';
    for (const l of String(frame).split('\n')) {
      if (l.startsWith('event:')) ev = l.slice(6).trim();
      else if (l.startsWith('data:')) data += l.slice(5).trim();
    }
    return { ev, data };
  }
  function parseData(data) {
    if (!data) return null;
    try { const j = JSON.parse(data); return j && typeof j === 'object' ? j : null; } catch (_) { return null; }
  }
  function splitter(max) {
    const cap = max || FRAME_MAX;
    let buf = '';
    return {
      push(chunk) {
        buf += chunk;
        const out = [];
        let i;
        while ((i = buf.indexOf('\n\n')) >= 0) { out.push(buf.slice(0, i)); buf = buf.slice(i + 2); }
        if (buf.length > cap) { buf = ''; throw new Error('frame too long'); }
        return out;
      },
    };
  }
  const H = { frameParts, parseData, splitter, FRAME_MAX };
  if (typeof module !== 'undefined' && module.exports) { module.exports = H; return; }
  window.MatchiSse = H;
})();
