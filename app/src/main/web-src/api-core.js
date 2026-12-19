(function () {
  'use strict';
  const TEXT_MAX = 200;
  const plain = (raw) => {
    const t = String(raw == null ? '' : raw).trim();
    return !t || t[0] === '<' ? '' : t.replace(/\s+/g, ' ').slice(0, TEXT_MAX);
  };
  function parseBody(raw, ok) {
    if (!raw) return {};
    let j;
    try { j = JSON.parse(raw); } catch (_) { const p = plain(raw); return p ? { error: p } : ok ? { error: 'Invalid server response' } : {}; }
    if (j === null) return {};
    if (ok || typeof j === 'object') return j;
    return { error: plain(j) || 'Invalid server response' };
  }
  function statusText(status) {
    if (status === 502 || status === 503 || status === 504) return 'MatchiTOOL host is not answering (' + status + ')';
    if (status === 413) return 'The request was too large';
    if (status >= 500) return 'Host error (' + status + ')';
    return 'Request failed (' + status + ')';
  }
  function errorText(status, data) {
    const d = data && typeof data === 'object' ? data : {};
    const own = typeof d.error === 'string' && d.error ? d.error : typeof d.message === 'string' && d.message ? d.message : '';
    if (status === 401) return own || 'Invalid password';
    if (status === 429) return own || 'Too many attempts. Wait a minute and retry.';
    return own || statusText(status);
  }
  function netError(e, timedOut) {
    if (e && e.name === 'AbortError') return timedOut ? 'The host did not answer in time. Try again.' : 'Request cancelled';
    return 'Cannot reach MatchiTOOL host. Check that the host service is running and try again.';
  }
  const H = { parseBody, errorText, netError, statusText };
  if (typeof module !== 'undefined' && module.exports) { module.exports = H; return; }
  window.MatchiApiCore = H;
})();
