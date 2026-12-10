const fs = require('fs'), assert = require('assert');
const html = fs.readFileSync(__dirname + '/../app/src/main/assets/web/index.html', 'utf8');
const src = /data-name="Screen_Control.js">\n([\s\S]*?)<\/script>/.exec(html)[1];
new Function(src);
const grab = (name) => {
  const i = src.indexOf('  function ' + name);
  assert(i >= 0, name + ' missing');
  let d = 0, k = src.indexOf('{', i);
  for (; k < src.length; k++) { if (src[k] === '{') d++; else if (src[k] === '}' && --d === 0) break; }
  return src.slice(i, k + 1);
};
const make = (win) => new Function('window', grab('whyNoVideo') + grab('avcCodec') + grab('makeParser') + 'return { whyNoVideo, avcCodec, makeParser };')(win);

const ok = make({ isSecureContext: true, VideoDecoder: function () {}, EncodedVideoChunk: function () {} });
assert.strictEqual(ok.whyNoVideo(), '');
assert.strictEqual(make({ isSecureContext: false, VideoDecoder: function () {}, EncodedVideoChunk: function () {} }).whyNoVideo(), 'Video needs HTTPS');
assert.strictEqual(make({ isSecureContext: true }).whyNoVideo(), 'This browser has no WebCodecs');
assert.strictEqual(make({ isSecureContext: false }).whyNoVideo(), 'Video needs HTTPS');

assert.strictEqual(ok.avcCodec(new Uint8Array([0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0xac, 0xd9, 0, 0, 0, 1, 0x68, 0xee])), 'avc1.640028');
assert.strictEqual(ok.avcCodec(new Uint8Array([0, 0, 1, 0x67, 0x42, 0xc0, 0x1f, 1, 2])), 'avc1.42c01f');
assert.strictEqual(ok.avcCodec(new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8])), '');

const msg = (t, pts, pl) => {
  const b = new Uint8Array(13 + pl.length), dv = new DataView(b.buffer);
  b[0] = t; dv.setUint32(5, pts); dv.setUint32(9, pl.length); b.set(pl, 13);
  return b;
};
const got = [];
const feed = ok.makeParser((t, p, d) => got.push([t, p, Array.from(d)]));
const all = new Uint8Array([...msg(3, 1000, [1, 2, 3]), ...msg(0, 0, []), ...msg(4, 2000, [9])]);
for (let i = 0; i < all.length; i += 5) feed(all.subarray(i, i + 5));
assert.deepStrictEqual(got, [[3, 1000, [1, 2, 3]], [0, 0, []], [4, 2000, [9]]]);
const big = new Uint8Array(13); new DataView(big.buffer).setUint32(9, 9000000);
assert.throws(() => ok.makeParser(() => {})(big));
console.log('screen video page test passed');
