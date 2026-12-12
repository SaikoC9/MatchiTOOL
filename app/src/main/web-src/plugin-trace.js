function pluginFromStack(stack){const m=/matchi-plugin\/([A-Za-z0-9._-]{1,80}\.(?:js|html))/.exec(String(stack||''));return m?m[1]:null}
function pluginTraceInit(url,init,stack){
  const path=String(url||'').replace(/^https?:\/\/[^/]+/,'');
  if(!/^\/api\/(shell|user_shell|adb_shell)(\?|$)/.test(path))return init;
  const name=pluginFromStack(stack);if(!name)return init;
  const out=Object.assign({},init||{});const h=new Headers(out.headers||{});
  if(!h.has('x-matchi-plugin'))h.set('x-matchi-plugin',name);
  out.headers=h;return out;
}
(function(){
  if(typeof window==='undefined'||typeof window.fetch!=='function'||window.__matchiTraceFetch)return;
  const orig=window.fetch;window.__matchiTraceFetch=true;
  window.fetch=function(input,init){
    try{
      const url=typeof input==='string'?input:(input&&input.url)||'';
      if(typeof input==='string'){const next=pluginTraceInit(url,init,new Error().stack);if(next!==init&&next!==undefined)init=next}
    }catch(_){}
    return orig.call(this,input,init);
  };
})();
