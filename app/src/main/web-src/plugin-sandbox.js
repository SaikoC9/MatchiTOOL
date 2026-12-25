const SBX_MAX_MSG=65536,SBX_MAX_TEXT=300,SBX_MAX_FIELDS=20,SBX_STORE_ITEM=32768,SBX_STORE_TOTAL=262144,SBX_STORE_KEYS=100;
const SBX_HOST_RX=/^[a-z0-9](?:[a-z0-9.-]{0,98}[a-z0-9])?$/;
function sbxGrants(grant){
  const g={at:false,router:new Set(),shell:new Set(),net:[]};
  for(const c of (Array.isArray(grant)?grant:[])){
    const s=String(c);
    if(s==='sbx:at.read')g.at=true;
    else if(s.startsWith('sbx:router:')){const f=s.slice(11);if(/^[A-Za-z0-9_]{1,60}$/.test(f))g.router.add(f)}
    else if(s.startsWith('sbx:shell:')){const x=s.slice(10);if(x&&x.length<=300)g.shell.add(x)}
    else if(s.startsWith('sbx:net:')){const h=s.slice(8);if(SBX_HOST_RX.test(h)&&!h.includes('..')&&g.net.indexOf(h)<0)g.net.push(h)}
  }
  return g;
}
function sbxDescribe(cap){
  const s=String(cap);
  if(s==='sbx:at.read')return 'reads the modem with read-only AT commands, including IMEI, IMSI, ICCID and SIM number';
  if(s.startsWith('sbx:router:'))return 'reads router field '+s.slice(11);
  if(s.startsWith('sbx:shell:'))return 'runs this root command: '+s.slice(10);
  if(s.startsWith('sbx:net:'))return 'contacts '+s.slice(8);
  return s;
}
/* SHA-256 as base64, for the script hashes in the frame policy. Synchronous, and crypto.subtle is missing over plain HTTP. */
function sbxHash(text){
  const K=[],H=[];
  for(let n=2;K.length<64;n++){
    let prime=true;for(let d=2;d*d<=n;d++)if(n%d===0){prime=false;break}
    if(!prime)continue;
    if(H.length<8)H.push((Math.sqrt(n)%1*4294967296)|0);
    K.push((Math.cbrt(n)%1*4294967296)|0);
  }
  const d=new TextEncoder().encode(text),len=((d.length+72)>>6)<<6,v=new DataView(new ArrayBuffer(len));
  new Uint8Array(v.buffer).set(d);v.setUint8(d.length,128);
  v.setUint32(len-8,Math.floor(d.length/536870912));v.setUint32(len-4,(d.length*8)>>>0);
  const w=new Int32Array(64),ror=(x,n)=>(x>>>n)|(x<<(32-n));
  for(let at=0;at<len;at+=64){
    for(let i=0;i<16;i++)w[i]=v.getInt32(at+i*4);
    for(let i=16;i<64;i++){const x=w[i-15],y=w[i-2];w[i]=(w[i-16]+(ror(x,7)^ror(x,18)^(x>>>3))+w[i-7]+(ror(y,17)^ror(y,19)^(y>>>10)))|0}
    let [a,b,c,e0,e,f,g,h]=H;
    for(let i=0;i<64;i++){
      const t1=(h+(ror(e,6)^ror(e,11)^ror(e,25))+((e&f)^(~e&g))+K[i]+w[i])|0;
      const t2=((ror(a,2)^ror(a,13)^ror(a,22))+((a&b)^(a&c)^(b&c)))|0;
      h=g;g=f;f=e;e=(e0+t1)|0;e0=c;c=b;b=a;a=(t1+t2)|0;
    }
    [a,b,c,e0,e,f,g,h].forEach((x,i)=>{H[i]=(H[i]+x)|0});
  }
  return btoa(H.map((x)=>String.fromCharCode(x>>>24,(x>>>16)&255,(x>>>8)&255,x&255)).join(''));
}
function sbxCsp(g,scripts){
  const hosts=g.net.map(h=>'https://'+h).join(' ');
  const run=(scripts||[]).map(t=>"'sha256-"+sbxHash(t)+"'").join(' ')||"'none'";
  return "default-src 'none'; script-src "+run+"; style-src 'unsafe-inline'; img-src data: blob:"+(hosts?' '+hosts:'')+"; media-src data: blob:; font-src data:; connect-src "+(hosts||"'none'")+"; frame-src 'none'; worker-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'";
}
function sbxPreludeMain(){
  'use strict';
  var port=null,queue=[],seq=0,pending=new Map(),parentWin=window.parent,hookFn=null;
  function post(m){if(port)port.postMessage(m);else queue.push(m)}
  function call(op,args){return new Promise(function(resolve,reject){var id=++seq;pending.set(id,{resolve:resolve,reject:reject});post({id:id,op:op,args:args})})}
  window.addEventListener('message',function(ev){
    if(port||ev.source!==parentWin||!ev.data||ev.data.matchi!=='init'||!ev.ports||!ev.ports[0])return;
    port=ev.ports[0];
    port.onmessage=function(e){
      var d=e.data;
      if(d&&d.run==='uninstall'&&typeof d.token==='string'){runHook(d.token);return}   /* the page asks the stop hook to run */
      if(!d||typeof d.id!=='number')return;
      var p=pending.get(d.id);if(!p)return;pending.delete(d.id);
      if(d.ok)p.resolve(d.value);else p.reject(new Error(String(d.error||'failed')));
    };
    var q=queue;queue=[];for(var i=0;i<q.length;i++)port.postMessage(q[i]);
  });
  function runHook(token){
    var ok=true,err='';
    Promise.resolve().then(function(){return hookFn?hookFn():undefined}).then(function(){},function(e){ok=false;err=String((e&&e.message)||e)}).then(function(){post({id:0,op:'hook.done',args:[token,ok,err.slice(0,200)]})});
  }
  var blocked=false;
  document.addEventListener('securitypolicyviolation',function(e){
    if(blocked||String(e.effectiveDirective).indexOf('script-src')!==0)return;
    blocked=true;post({id:0,op:'error',args:['Blocked by the sandbox: inline handlers and added scripts do not run. Use addEventListener.']});
  });
  window.addEventListener('error',function(e){post({id:0,op:'error',args:[String((e&&e.message)||'error')]})});
  window.addEventListener('unhandledrejection',function(e){post({id:0,op:'error',args:[String((e&&e.reason&&e.reason.message)||(e&&e.reason)||'rejected')]})});
  var api={
    toast:function(text,color){return call('toast',[String(text),color===undefined?'':String(color)])},
    info:function(){return call('info',[])},
    close:function(){return call('close',[])},
    onUninstall:function(fn){if(typeof fn!=='function')return Promise.reject(new Error('onUninstall needs a function'));hookFn=fn;return call('hook.register',[])},
    at:function(command){return call('at',[String(command)])},
    router:{get:function(fields){return call('router.get',[Array.isArray(fields)?fields.map(String):String(fields).split(',')])}},
    shell:function(command){return call('shell',[String(command)])},
    storage:{
      get:function(k){return call('storage.get',[String(k)])},
      set:function(k,v){return call('storage.set',[String(k),String(v)])},
      remove:function(k){return call('storage.remove',[String(k)])},
      keys:function(){return call('storage.keys',[])}
    }
  };
  Object.defineProperty(window,'matchi',{value:Object.freeze(api),enumerable:true});
}
/* WebRTC ignores connect-src, so its constructors are removed. Every script the policy allows starts with this, so a child frame cannot bring them back. */
const SBX_NO_RTC="for(const k of ['RTCPeerConnection','webkitRTCPeerConnection'])Object.defineProperty(window,k,{value:void 0,writable:false,configurable:false});";
const SBX_PRELUDE=SBX_NO_RTC+'('+sbxPreludeMain.toString()+')();';
function sbxEscCode(code){return String(code).replace(/<\/(script)/gi,'<\\/$1').replace(new RegExp('<'+'!--','g'),'<\\!'+'--')}
function sbxSafeName(n){return String(n).replace(/[^A-Za-z0-9._-]/g,'_').slice(0,80)||'plugin'}
function sbxScript(code,name){
  const text=String(code).replace(/\r\n?/g,'\n').replace(/\0/g,'\uFFFD');   /* as the HTML parser reads it, or the hash differs */
  const strict=/^(?:\s|\/\/.*\n|\/\*[\s\S]*?\*\/)*(['"])use strict\1/.test(text)?"'use strict';":'';
  return strict+SBX_NO_RTC+sbxEscCode(text)+'\n//# sourceURL=matchi-sandbox/'+sbxSafeName(name);
}
function sbxDoc(code,name,g,theme){
  const script=sbxScript(code,name);
  const col=(v)=>/^[#a-zA-Z0-9(),.% -]{1,40}$/.test(String(v||''))?String(v):'';
  const fg=col(theme&&theme.fg)||'#e8eefc';
  return '<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="'+sbxCsp(g,[SBX_PRELUDE,script])+'">'
    +'<meta name="viewport" content="width=device-width,initial-scale=1"><style>html{color-scheme:dark light}body{margin:8px;font:13px/1.45 system-ui,sans-serif;color:'+fg+';background:transparent}button,input,select,textarea{font:inherit}</style></head><body>'
    +'<scr'+'ipt>'+SBX_PRELUDE+'</scr'+'ipt><scr'+'ipt>'+script+'</scr'+'ipt></body></html>';
}
function sbxAuthorize(g,op,args,atIsRead){
  args=Array.isArray(args)?args:[];
  const str=(v,max)=>typeof v==='string'&&v.length<=max;
  switch(op){
    case 'toast':{
      if(typeof args[0]!=='string')return {ok:false,error:'toast needs text'};
      const color=args[1]==='red'||args[1]==='orange'?args[1]:'';
      return {ok:true,op,args:[args[0].slice(0,SBX_MAX_TEXT),color]};
    }
    case 'info':case 'close':case 'storage.keys':return {ok:true,op,args:[]};
    case 'error':return {ok:true,op,args:[String(args[0]==null?'':args[0]).slice(0,SBX_MAX_TEXT)]};
    case 'hook.register':return {ok:true,op,args:[]};
    case 'hook.done':return str(args[0],40)?{ok:true,op,args:[args[0],args[1]===true,String(args[2]==null?'':args[2]).slice(0,200)]}:{ok:false,error:'bad hook answer'};
    case 'storage.get':case 'storage.remove':return str(args[0],64)?{ok:true,op,args:[args[0]]}:{ok:false,error:'bad storage key'};
    case 'storage.set':return str(args[0],64)&&typeof args[1]==='string'?{ok:true,op,args:[args[0],args[1]]}:{ok:false,error:'bad storage key or value'};
    case 'at':{
      if(!g.at)return {ok:false,error:'Denied: "at.read" not declared.'};
      if(typeof args[0]!=='string'||typeof atIsRead!=='function'||!atIsRead(args[0]))return {ok:false,error:'Read-only AT commands only.'};
      return {ok:true,op,args:[args[0].trim()]};
    }
    case 'router.get':{
      if(!g.router.size)return {ok:false,error:'not approved: this plugin did not declare any router field'};
      const f=args[0];
      if(!Array.isArray(f)||!f.length||f.length>SBX_MAX_FIELDS)return {ok:false,error:'ask for 1 to '+SBX_MAX_FIELDS+' router fields'};
      for(const x of f)if(typeof x!=='string'||!g.router.has(x.trim()))return {ok:false,error:'router field "'+String(x).slice(0,40)+'" was not approved'};
      return {ok:true,op,args:[f.map(x=>x.trim())]};
    }
    case 'shell':
      if(typeof args[0]!=='string'||!g.shell.has(args[0]))return {ok:false,error:'Denied: only declared "shell:" commands may run.'};
      return {ok:true,op,args:[args[0]]};
    default:return {ok:false,error:'unknown operation'};
  }
}
function sbxMemStorage(){const m=new Map();return {get length(){return m.size},key:(i)=>[...m.keys()][i]??null,getItem:(k)=>m.has(k)?m.get(k):null,setItem:(k,v)=>{m.set(k,String(v))},removeItem:(k)=>{m.delete(k)}}}
function sbxStore(storage,name){
  const pre='matchi_sbx:'+name+'/';
  const okKey=(k)=>typeof k==='string'&&/^[A-Za-z0-9._-]{1,64}$/.test(k);
  const need=(k)=>{if(!okKey(k))throw new Error('Storage keys: letters, digits, . _ - (max 64).')};
  const keys=()=>{const out=[];for(let i=0;i<storage.length;i++){const k=storage.key(i);if(k&&k.startsWith(pre))out.push(k.slice(pre.length))}return out.sort()};
  const total=()=>keys().reduce((n,k)=>n+k.length+String(storage.getItem(pre+k)||'').length,0);
  return {
    keys,
    get(k){need(k);const v=storage.getItem(pre+k);return v===null?null:v},
    set(k,v){
      need(k);v=String(v);
      if(v.length>SBX_STORE_ITEM)throw new Error('Value too large (max 32 KB).');
      const ks=keys(),old=ks.includes(k)?String(storage.getItem(pre+k)||'').length+k.length:0;
      if(!ks.includes(k)&&ks.length>=SBX_STORE_KEYS)throw new Error('too many keys ('+SBX_STORE_KEYS+' at most)');
      if(total()-old+k.length+v.length>SBX_STORE_TOTAL)throw new Error('Plugin storage full (256 KB).');
      storage.setItem(pre+k,v);return true;
    },
    remove(k){need(k);storage.removeItem(pre+k);return true},
    purge(){for(const k of keys())storage.removeItem(pre+k)}
  };
}
function sbxStorage(){try{const s=window.localStorage;s.getItem('matchi_sbx:probe');return s}catch(_){return sbxMemStorage()}}
function sbxRateOk(entry,now){
  now=now||Date.now();
  if(now-entry.rate.t>=1000){entry.rate.t=now;entry.rate.n=0}
  return ++entry.rate.n<=40;
}
const sbxEntries=new Map();
function sbxHide(entry){try{closeModal('#'+entry.modalId,300)}catch(_){}}
async function sbxRun(entry,a){
  const hostCall=(op,args)=>api('/api/plugins/call',{method:'POST',body:JSON.stringify({name:entry.name,op,args})});
  switch(a.op){
    case 'toast':createToast('['+entry.title+'] '+a.args[0],a.args[1]||undefined);return true;
    case 'info':return {name:entry.name,title:entry.title,granted:entry.grant.slice()};
    case 'close':sbxHide(entry);return true;
    case 'error':{const now=Date.now();console.warn('[sandbox '+entry.name+']',a.args[0]);if(now-(entry.errAt||0)>10000){entry.errAt=now;createToast('['+entry.title+'] error: '+a.args[0],'red')}return null}
    case 'hook.register':entry.hook=true;return true;
    case 'hook.done':{
      const w=entry.hookWait;
      if(w&&w.token===a.args[0])w.done(a.args[1]?{status:'ok',ran:true}:{status:'failed',ran:true,error:a.args[2]||'the stop code threw an error'});
      return true;
    }
    case 'storage.keys':return entry.store.keys();
    case 'storage.get':return entry.store.get(a.args[0]);
    case 'storage.set':return entry.store.set(a.args[0],a.args[1]);
    case 'storage.remove':return entry.store.remove(a.args[0]);
    case 'at':
    case 'router.get':
    case 'shell':{
      if(entry.busy>=4)throw new Error('too many device calls at once');
      entry.busy++;
      try{
        if(a.op==='at')return await hostCall('at',[a.args[0]]);
        if(a.op==='router.get')return await hostCall('router.get',a.args[0]);
        const r=await hostCall('shell',[a.args[0]]);
        return {success:!!(r&&r.success),content:String((r&&r.content)??'')};
      }finally{entry.busy--}
    }
  }
  throw new Error('unknown operation');
}
function sbxOnMessage(entry,m){
  if(entry.dead||!m||typeof m!=='object'||!Number.isInteger(m.id)||typeof m.op!=='string')return;
  const reply=(ok,v)=>{if(m.id===0||entry.dead)return;try{entry.port.postMessage(ok?{id:m.id,ok:true,value:v===undefined?null:v}:{id:m.id,ok:false,error:String(v)})}catch(_){}};
  let size=0;try{size=JSON.stringify(m).length}catch(_){return}
  if(size>SBX_MAX_MSG)return reply(false,'message too large');
  if(!sbxRateOk(entry))return reply(false,'Too many calls. Slow down.');
  const a=sbxAuthorize(entry.g,m.op,m.args,window.__matchiAtIsRead);
  if(!a.ok)return reply(false,a.error);
  sbxRun(entry,a).then((v)=>reply(true,v),(e)=>reply(false,(e&&e.message)||'failed'));
}
const SBX_HOOK_MS=15000;
function sbxHookRun(entry,ms,timers){
  const T=timers||{set:(f,n)=>setTimeout(f,n),clear:(t)=>clearTimeout(t)};
  return new Promise((resolve)=>{
    if(!entry||!entry.hook)return resolve({status:'none',ran:false});
    if(entry.dead||!entry.port)return resolve({status:'dead',ran:false,error:'its window was closed'});
    if(entry.hookWait)return resolve({status:'failed',ran:false,error:'its stop code is already running'});
    const token='h'+Date.now().toString(36)+Math.random().toString(36).slice(2,10);
    let tm=null;
    const done=(r)=>{if(!entry.hookWait||entry.hookWait.token!==token)return;T.clear(tm);entry.hookWait=null;resolve(r)};
    entry.hookWait={token,done};
    tm=T.set(()=>done({status:'timeout',ran:false,error:'no answer in '+Math.round(ms/1000)+' s'}),ms);
    try{entry.port.postMessage({run:'uninstall',token})}catch(e){done({status:'dead',ran:false,error:'the message could not be sent'})}
  });
}
function sbxTheme(){try{return {fg:getComputedStyle(document.documentElement).getPropertyValue('--fg').trim()}}catch(_){return {}}}
function sbxMount(p){
  const name=p.name,title=p.title||String(name).replace(/\.js$/i,'');
  const grant=Array.isArray(p.grant)?p.grant.filter((x)=>typeof x==='string'):[];
  const g=sbxGrants(grant);
  const modalId='sbx_'+String(name).replace(/[^A-Za-z0-9_]/g,'_');
  const entry={name,title,grant,g,modalId,port:null,dead:false,loaded:false,busy:0,hook:false,hookWait:null,rate:{t:0,n:0},store:sbxStore(sbxStorage(),name)};
  const frame=document.createElement('iframe');
  frame.setAttribute('sandbox','allow-scripts');
  frame.setAttribute('referrerpolicy','no-referrer');
  frame.setAttribute('allow','');
  frame.title=title+' (sandboxed plugin)';
  frame.style.cssText='width:100%;height:min(60vh,520px);border:1px solid var(--bd);border-radius:10px;background:transparent';
  frame.addEventListener('load',()=>{
    if(entry.loaded){
      entry.dead=true;try{entry.port&&entry.port.close()}catch(_){}
      createToast('['+title+'] Left its sandbox. Bridge closed. Reload the page.','orange',8000);return;
    }
    entry.loaded=true;
    const ch=new MessageChannel();entry.port=ch.port1;
    ch.port1.onmessage=(ev)=>sbxOnMessage(entry,ev.data);
    try{frame.contentWindow.postMessage({matchi:'init'},'*',[ch.port2])}catch(_){entry.dead=true}
  });
  frame.srcdoc=sbxDoc(p.code||'',name,g,sbxTheme());
  const m=createModal({name:modalId,title:title,maxWidth:'680px',showConfirm:false,content:'',onClose:async()=>{sbxHide(entry);return false}});
  const body=m.el.querySelector('.content');
  const note=document.createElement('p');note.className='mut';note.style.margin='0 0 8px';
  note.textContent='Sandboxed. '+(grant.length?'It may: '+grant.map(sbxDescribe).join('; ')+'.':'No device access.')+' Window empty? The plugin draws in the console page. Tap Trust on its row.';
  body.append(note,frame);
  sbxEntries.set(name,entry);
  const box=document.querySelector('.matchi-menu-box');
  if(box){const b=document.createElement('button');b.type='button';b.textContent=title;b.dataset.sbx=name;b.onclick=()=>showModal('#'+modalId);box.appendChild(b)}
  return entry;
}
function sbxPurge(name){try{sbxStore(sbxStorage(),name).purge()}catch(_){}}
function sbxSandboxMsg(p){
  const d=Array.isArray(p.declared)?p.declared:[],bad=Array.isArray(p.sbxProblems)?p.sbxProblems:[];
  let m='Run '+p.name+' in the sandbox?\n\nRuns isolated. No access to this page, your session or the API.';
  m+=d.length?'\n\nIt asked for, and will get:\n'+d.map((c)=>'\u2022 '+sbxDescribe(c)).join('\n'):'\n\nRequests only notifications, its own data and its own window.';
  if(bad.length)m+='\n\nThese header lines are ignored:\n'+bad.map((x)=>'\u2022 '+x).join('\n');
  m+='\n\nA plugin that needs the page itself (matchi.root, matchi.modal, document ...) will not work here; give it the trusted mode instead. The file is approved as it is now. The sign-in password is asked next.';
  return m;
}
function sbxTrustMsg(p){
  return 'Make '+p.name+' trusted?\n\nRuns with full access: root commands and all routes. Trust only known sources. The current file is approved. Password required next.';
}
