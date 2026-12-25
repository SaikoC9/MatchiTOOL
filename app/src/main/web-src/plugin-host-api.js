const wait=(ms)=>new Promise((r)=>setTimeout(r,ms));
const debounce=(func,delay)=>{let timer;return function(...args){if(timer)clearTimeout(timer);timer=setTimeout(()=>{func.apply(this,args)},delay)}};
function escapeHtml(input){if(input==null)return '';return String(input).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;').replace(/'/g,'&#39;')}
function formatBytes(bytes,needTrim=false){
  const units=['B','KB','MB','GB','TB','PB','EB','ZB','YB'];
  const n=Number(bytes);
  if(!n)return ' 0.00 B';
  let step=0,v=n;
  while(Math.abs(v)>=1024&&step<units.length-1){v/=1024;step++}
  const num=v.toFixed(2);
  const pad=needTrim?'&nbsp;'.repeat(Math.max(0,7-num.length)):'';
  return pad+num+' '+units[step];
}
async function runShellWithRoot(cmd,timeout=20000){
  return api('/api/shell',{method:'POST',body:JSON.stringify({cmd,timeout})});
}
async function runShellWithUser(cmd,timeout){
  try{
    const d=await api('/api/user_shell',{method:'POST',body:JSON.stringify(timeout===undefined?{command:cmd}:{command:cmd,timeout})});
    return d&&d.error?{success:false,content:d.error}:{success:!!(d&&d.success),content:String((d&&d.content)??'')};
  }catch(e){return {success:false,content:String(e&&e.message||e)}}
}
async function runShellViaAdb(cmd,timeout){
  try{
    const d=await api('/api/adb_shell',{method:'POST',body:JSON.stringify(timeout===undefined?{cmd}:{cmd,timeout})});
    if(d&&d.error)return {success:false,content:d.error,adb:true};
    return {success:!!(d&&d.success),content:String((d&&d.content)??''),adb:true,ready:!(d&&d.ready===false)};
  }catch(e){return {success:false,content:String(e&&e.message||e),adb:true,ready:true}}
}
let adbDownUntil=0;
async function runShellAuto(cmd,timeout=20000){
  const r=await runShellWithRoot(cmd,timeout);
  if(!(r&&r.matchiUserMode))return r;
  if(timeout<=30000&&Date.now()>=adbDownUntil){
    const a=await runShellViaAdb(cmd,timeout);
    if(a.ready)return a;
    adbDownUntil=Date.now()+20000;
  }
  return runShellWithUser(cmd,timeout);
}
async function runShellRootOrAdb(cmd,timeout=20000){
  const r=await runShellWithRoot(cmd,timeout);
  if(!(r&&r.matchiUserMode))return r;
  return runShellViaAdb(cmd,Math.min(timeout,30000));
}
function createModal({name,noBlur,isMask,title,titleI18nKey='',maxWidth,content,contentStyle,showConfirm=true,confirmBtnText='Submit',closeBtnText='Close',onClose,onConfirm}){
  document.getElementById(name)?.remove();
  const bg=document.createElement('div');bg.className='modal-bg';bg.id=name;
  const box=document.createElement('div');box.className='modal modal-flex';box.style.maxWidth=maxWidth||'600px';
  box.innerHTML=`<h3 class="title"><span data-i18n="${titleI18nKey}"></span></h3><div class="content mbody" style="${contentStyle||''}"></div><div class="btn mfoot">${showConfirm?`<button id="${name}_confirm" type="button"></button>`:''}<button id="${name}_close" class="mclose" type="button"></button></div>`;
  box.querySelector('.title span').textContent=title==null?'':String(title);
  box.querySelector('.content').innerHTML=content||'';
  const cf=box.querySelector(`#${name}_confirm`),cl=box.querySelector(`#${name}_close`);
  if(cf)cf.textContent=confirmBtnText;
  cl.textContent=closeBtnText;
  const done=()=>closeModal('#'+name,300,()=>bg.remove());
  const settle=async(fn)=>{if(!fn)return;const r=await fn();if(r)done()};
  if(cf)cf.onclick=(e)=>{e.preventDefault();return settle(onConfirm)};
  cl.onclick=(e)=>{e.preventDefault();return settle(onClose)};
  bg.addEventListener('mousedown',(e)=>{if(e.target===bg&&!noBlur&&onClose)settle(onClose)});
  bg.appendChild(box);document.body.appendChild(bg);
  return {el:isMask?bg:box,id:'#'+name};
}
function modalEl(x){
  if(x&&x.nodeType===1)return x;
  const s=String(x||'');if(!s)return null;
  try{return document.querySelector(/^[#.\[]/.test(s)?s:'#'+CSS.escape(s))}catch(_){return null}
}
function showModal(id,time,opacity){
  const el=modalEl(id);if(!el)return;
  if(el.classList.contains('modal-bg')){el.classList.add('show');return}
  el.style.opacity=0;el.style.display='';setTimeout(()=>{el.style.opacity=(typeof opacity==='string'||typeof opacity==='number')?opacity:'1'},10);
}
let modalTimer=null;
function closeModal(id,time,cb){
  if(typeof time==='function'){cb=time;time=300}
  const el=modalEl(id);if(!el)return;
  const fin=()=>{setTimeout(()=>{if(cb)cb()},30)};
  if(el.classList.contains('modal-bg')){el.classList.remove('show');fin();return}
  el.style.opacity=0;
  if(modalTimer)clearTimeout(modalTimer);
  modalTimer=setTimeout(()=>{el.style.display='none';fin()},typeof time==='number'?time:300);
}
function requestInterval(fn,ms){const h=setInterval(fn,ms);return()=>clearInterval(h)} // lint-ok: timer helper for plugins
function createFixedToast(id,html,st={}){
  document.getElementById(id)?.remove();
  const el=document.createElement('div');el.id=id;el.className='mt-layer';
  el.style.cssText='position:fixed;inset:0;display:flex;align-items:center;justify-content:center;background:#02060eea;z-index:100001;padding:12px';
  const box=document.createElement('div');
  box.style.cssText='background:var(--panel);color:var(--fg);border:1px solid var(--bd);border-radius:14px;padding:14px;max-width:96vw;max-height:92vh;overflow:auto';
  box.innerHTML=html;Object.assign(box.style,st,{zIndex:''});el.appendChild(box);document.body.appendChild(el);
  return {el:box,close:()=>el.remove()};
}
function createSwitch({text,value,className='',onChange,fontSize=14}){
  const container=document.createElement('div');container.className='Switch';container.style.fontSize=fontSize+'px';
  const label=document.createElement('label');label.style.display='flex';label.style.alignItems='center';label.style.gap='8px';label.className=`outer ${className}`;
  const span=document.createElement('span');span.className='text';span.textContent=text;
  const sw=document.createElement('div');sw.className='switch text-center p-2';if(value)sw.classList.add('active');
  const dot=document.createElement('div');dot.className='dot';sw.appendChild(dot);
  const input=document.createElement('input');input.type='checkbox';input.checked=!!value;input.className='inline-block w-5 h-5 align-sub';
  const visual=(c)=>{input.checked=c;sw.classList.toggle('active',!!c)};
  input.addEventListener('click',(e)=>{const c=e.target.checked;visual(c);if(onChange)onChange(c)});
  label.appendChild(span);label.appendChild(sw);label.appendChild(input);container.appendChild(label);
  container.update=visual;return container;
}
function setBtnLoading(ele,isLoading=false){
  if(!ele)return;
  const old=ele.querySelector('.matchi-btn-loading');if(old)ele.removeChild(old);
  if(isLoading){const sp=document.createElement('span');sp.className='matchi-btn-loading spin';ele.appendChild(sp);ele.disabled=true}
  else ele.disabled=false;
}
const createFormToast=({title,id,fields},cb=async()=>{})=>{
  if(!fields||!Array.isArray(fields)){console.error('Invalid fields provided for createFormToast');return null}
  if(!id){console.error('ID is required for createFormToast');return null}
  const lab=(f)=>`<div style="margin-bottom:5px;">${f.label}:</div>`;
  const fieldHtml=fields.map((f,i)=>{
    if(f.type==='select'&&Array.isArray(f.options))return `<div>${lab(f)}<select class="select" style="width:100%;padding:5px;margin:0 !important;" id="${id}_input_${i}">${f.options.map((o)=>`<option value="${o.value}">${o.label}</option>`).join('')}</select></div>`;
    if(f.type==='textarea')return `<div>${lab(f)}<textarea style="width:100%;padding:5px;" id="${id}_input_${i}" placeholder="${f.placeholder||''}"></textarea></div>`;
    if(f.type==='checkbox')return `<div style="display:flex;align-items:center;"><input type="checkbox" id="${id}_input_${i}"/><label style="padding-left:5px;" for="${id}_input_${i}">${f.label}</label></div>`;
    if(f.type==='checkbox-group'){
      if(!Array.isArray(f.options)){console.error('Invalid options for checkbox-group field: '+f.name);return ''}
      return `<div>${lab(f)}<div style="display:flex;gap:5px;flex-wrap:wrap;" id="${id}_input_group_${i}">${f.options.map((o)=>`<div style="display:flex;align-items:center;"><input type="checkbox" id="${id}_input_group_item_${i}_${f.name}_${o.value}" value="${o.value}"/><label style="padding-left:5px;" for="${id}_input_group_item_${i}_${f.name}_${o.value}">${o.label}</label></div>`).join('')}</div></div>`;
    }
    return `<div>${lab(f)}<input style="width:100%;padding:5px;" type="text" id="${id}_input_${i}" placeholder="${f.placeholder||''}"/></div>`;
  }).join('');
  const {el,close}=createFixedToast(id,`<div style="pointer-events:all;width:80vw;max-width:300px;"><div class="title" style="margin:0">${title==null?'':escapeHtml(title)}</div><div class="form-group" style="display:flex;flex-direction:column;gap:6px;margin:10px 0;">${fieldHtml}</div><div style="display:flex;gap:10px"><button id="close_${id}_toast_btn" style="width:100%;margin-top:5px">Confirm</button><button id="close_${id}_toast_btn1" style="width:100%;margin-top:5px">Cancel</button></div></div>`);
  const btn=el.querySelector(`#close_${id}_toast_btn`),btn2=el.querySelector(`#close_${id}_toast_btn1`);
  const values=()=>{const out={};fields.forEach((f,i)=>{
    const inp=el.querySelector(`#${id}_input_${i}`),grp=el.querySelector(`#${id}_input_group_${i}`);
    if(inp)out[f.name]=f.type==='checkbox'?inp.checked:inp.value;
    else if(grp&&f.type==='checkbox-group')out[f.name]=Array.from(grp.querySelectorAll('input[type="checkbox"]')).filter((c)=>c.checked).map((c)=>c.value);
  });return out};
  if(!btn&&!btn2){close();return}
  btn2.onclick=()=>close();
  btn.onclick=async()=>{try{await cb(values(),close)}catch(e){console.error('Error occurred while submitting form:',e)}};
};
(function(){
  const nativeFetch=window.fetch.bind(window);
  const ROOTY=/^\/api\/(?:user_shell|shell|adb_shell|agh\/door)$/;
  const AT_READS=['AT','ATI','AT+CSQ','AT+CESQ','AT+CGSN','AT+CIMI','AT+CCID','AT+CNUM','AT+CGMR','AT+CGMM','AT+CGMI'];
  const AT_QUERY=/^AT(\+[A-Z0-9_]+)?(\?|=\?)$/i;
  const atIsRead=c=>{c=String(c||'').trim();return !!c&&c.length<=64&&(AT_READS.indexOf(c.toUpperCase())>=0||AT_QUERY.test(c))};
  window.__matchiAtIsRead=atIsRead;
  const atBodyIsRead=b=>{try{return atIsRead(JSON.parse(String(b)).command)}catch(_){return false}};
  let lastInput=Date.now();
  const markInput=()=>{lastInput=Date.now()};
  if(typeof window.addEventListener==='function')['pointerdown','keydown','touchstart','wheel'].forEach(ev=>window.addEventListener(ev,markInput,{capture:true,passive:true}));
  window.fetch=async function(input,init){
    let u=null;
    try{u=new URL(typeof input==='string'?input:(input&&input.url)||'',location.href)}catch(_){}
    if(u&&u.origin===location.origin&&u.pathname.startsWith('/api/')){
      const h=new Headers((init&&init.headers)||(input&&input.headers)||undefined);
      if(!h.has('x-token')&&TOKEN)h.set('x-token',TOKEN);
      if(Date.now()-lastInput<60000)h.set('x-active','1');
      if((ROOTY.test(u.pathname)||(u.pathname==='/api/at'&&!atBodyIsRead(init&&init.body)))&&insecurePage()){
        if(!(await insecureOk()))throw new Error('Root commands cancelled: the connection is not encrypted (HTTP). Reload the page to be asked again.');
        h.set('x-insecure-ok','1');
      }
      init={...(init||{}),headers:h};
    }
    return nativeFetch(input,init);
  };
})();
const matchiSh=(()=>{
  const P={base:'/data/local/matchitool'};
  P.boot=`${P.base}/boot.sh`;P.uploads=`${P.base}/uploads`;P.curl=`${P.base}/bin/curl`;
  P.jobs='/data/local/matchitool/tmp/jobs';
  const q=(s)=>`'${String(s).replace(/'/g,`'\\''`)}'`;
  const sleep=(ms)=>new Promise((r)=>setTimeout(r,ms));
  const MB=1048576;
  const hr=async(cmd,t=20000)=>{
    try{const r=await runShellWithRoot(cmd,t);return {success:!!(r&&r.success),content:String((r&&r.content)??'')}}
    catch(e){return {success:false,content:String(e&&e.message||e)}}
  };
  const SETUP=String.raw`mkdir -p ${P.base}/bin ${P.uploads} ${P.jobs} 2>/dev/null
chmod 700 /data/local/matchitool/tmp ${P.jobs} 2>/dev/null
[ -f ${P.boot} ] || printf '#!/system/bin/sh\n' > ${P.boot}
cat > ${P.curl} <<'MATCHI_CURL_EOF'
#!/system/bin/sh
for c in /data/local/matchitool/bin/curl.real /data/data/com.matchi.tool/files/curl /data/local/tmp/curl /system/bin/curl /system/xbin/curl /vendor/bin/curl; do
  if [ -x "$c" ]; then
    exec "$c" "$@"
  fi
done
c=$(command -v curl 2>/dev/null)
case "$c" in ""|/data/local/matchitool/bin/curl) ;; *) exec "$c" "$@" ;; esac
echo "curl: no curl binary found on this device. MatchiTOOL normally bundles curl; if this appears, reinstall or update the app, or copy an arm64 curl to /data/local/matchitool/bin/curl.real and chmod 755 it." >&2
exit 127
MATCHI_CURL_EOF
chmod 755 ${P.curl}; chmod 700 ${P.uploads}
echo ready`;
  let prep=null;
  const prepare=()=>prep||(prep=hr(SETUP,15000).then((r)=>{if(!r.success)prep=null;return r}));
  const runJob=async(cmd,total)=>{
    const id=Date.now().toString(36)+Math.random().toString(36).slice(2,7);
    const f=`${P.jobs}/${id}`;
    const st=await hr(`mkdir -p ${P.jobs}
for d in /data/local/matchitool/tmp ${P.jobs}; do
  [ -L "$d" ] && exit 1
  [ "$(stat -c %u "$d" 2>/dev/null)" = 0 ] || exit 1
done
chmod 700 /data/local/matchitool/tmp ${P.jobs} 2>/dev/null
cat > ${f}.sh <<'MATCHI_JOB_EOF'
${cmd}
MATCHI_JOB_EOF
(sh ${f}.sh > ${f}.out 2>&1; echo $? > ${f}.rc) >/dev/null 2>&1 &
echo started`,15000);
    if(!st.success||!st.content.includes('started'))return {success:false,content:st.content||'Could not start background job'};
    const t0=Date.now();
    while(Date.now()-t0<total){
      await sleep(2000);
      const r=await hr(`if [ -f ${f}.rc ]; then echo "@@DONE:$(cat ${f}.rc)"; else echo "@@RUN"; fi; tail -c 400000 ${f}.out 2>/dev/null`,20000);
      const m=r.content.match(/^@@(?:DONE:(\d+)|RUN)\n?/);
      if(!m)continue;
      if(m[1]!==undefined){
        await hr(`rm -f ${f}.sh ${f}.out ${f}.rc`,5000);
        return {success:m[1]==='0',content:r.content.slice(m[0].length).trim()};
      }
    }
    return {success:false,content:`[no result after ${Math.round(total/1000)}s; the job may still be running: ${f}.sh]`};
  };
  const run=async(cmd,timeout=20000)=>{await prepare();return timeout>110000?runJob(cmd,timeout):hr(cmd,timeout)};
  const b64=(buf)=>{const u=new Uint8Array(buf);let s='';for(let i=0;i<u.length;i+=8192)s+=String.fromCharCode.apply(null,u.subarray(i,i+8192));return btoa(s)};
  const sizeOf=async(path)=>{
    const r=await hr(`stat -c %s ${q(path)} 2>/dev/null || wc -c < ${q(path)} 2>/dev/null`,8000);
    const n=parseInt(r.content.trim(),10);
    return r.success&&Number.isFinite(n)?n:-1;
  };
  // Own SHA-256: crypto.subtle is missing over plain HTTP.
  const sha256=async(file)=>{
    const K=[],H=[];
    for(let n=2;K.length<64;n++){
      let prime=true;for(let d=2;d*d<=n;d++)if(n%d===0){prime=false;break}
      if(!prime)continue;
      if(H.length<8)H.push((Math.sqrt(n)%1*4294967296)|0);
      K.push((Math.cbrt(n)%1*4294967296)|0);
    }
    const w=new Int32Array(64),ror=(x,n)=>(x>>>n)|(x<<(32-n));
    const block=(v,at)=>{
      for(let i=0;i<16;i++)w[i]=v.getInt32(at+i*4);
      for(let i=16;i<64;i++){const x=w[i-15],y=w[i-2];w[i]=(w[i-16]+(ror(x,7)^ror(x,18)^(x>>>3))+w[i-7]+(ror(y,17)^ror(y,19)^(y>>>10)))|0}
      let [a,b,c,d,e,f,g,h]=H;
      for(let i=0;i<64;i++){
        const t1=(h+(ror(e,6)^ror(e,11)^ror(e,25))+((e&f)^(~e&g))+K[i]+w[i])|0;
        const t2=((ror(a,2)^ror(a,13)^ror(a,22))+((a&b)^(a&c)^(b&c)))|0;
        h=g;g=f;f=e;e=(d+t1)|0;d=c;c=b;b=a;a=(t1+t2)|0;
      }
      [a,b,c,d,e,f,g,h].forEach((x,i)=>{H[i]=(H[i]+x)|0});
    };
    const STEP=4*MB,full=file.size-file.size%64;
    for(let off=0;off<full;off+=STEP){
      const v=new DataView(await file.slice(off,Math.min(off+STEP,full)).arrayBuffer());
      for(let at=0;at<v.byteLength;at+=64)block(v,at);
    }
    const rest=new Uint8Array(await file.slice(full).arrayBuffer());
    const end=new Uint8Array(rest.length<56?64:128),v=new DataView(end.buffer);
    end.set(rest);end[rest.length]=128;
    v.setUint32(end.length-8,Math.floor(file.size/536870912));v.setUint32(end.length-4,(file.size*8)>>>0);
    for(let at=0;at<end.length;at+=64)block(v,at);
    return H.map((x)=>(x>>>0).toString(16).padStart(8,'0')).join('');
  };
  const sameContent=async(path,file)=>{
    if(await sizeOf(path)!==file.size)return false;
    const r=await hr(`sha256sum ${q(path)} 2>/dev/null`,120000);
    return r.success&&r.content.trim().split(/\s+/)[0]===await sha256(file);
  };
  const upload=async(file,o={})=>{
    const maxMB=o.maxMB||64,onProgress=o.onProgress||(()=>{});
    const name=String(o.name||file.name).replace(/[^A-Za-z0-9._-]/g,'_');
    await prepare();
    const dest=`${P.uploads}/${name}`;
    if(await sameContent(dest,file)){onProgress(100);return name}
    if(file.size>maxMB*MB)throw new Error(`This file is larger than ${maxMB} MB, which is too slow to push through the browser. Copy it to ${dest} yourself (adb push, then su -c cp), then select the same file again; it is detected and the upload is skipped.`);
    const chk=await hr('command -v base64 >/dev/null 2>&1 && echo yes || echo no',8000);
    if(!chk.content.includes('yes'))throw new Error('This device has no base64 tool, so the browser cannot upload files. Copy the file to '+dest+' by hand.');
    const part=`${dest}.part`,CH=48*1024;
    await hr(`rm -f ${q(part)}; : > ${q(part)}`,8000);
    for(let off=0;off<file.size;off+=CH){
      const data=b64(await file.slice(off,off+CH).arrayBuffer());
      let ok=false;
      for(let a=0;a<2&&!ok;a++){
        const r=await hr(`printf %s '${data}' | base64 -d >> ${q(part)} && echo MATCHI_OK`,30000);
        ok=r.content.includes('MATCHI_OK');
        if(!ok&&a===1){
          await hr(`rm -f ${q(part)}`,5000);
          throw new Error(`Upload stopped at ${(off/MB).toFixed(1)} MB: ${r.content.trim().slice(0,160)||'write failed'}. If this is near 1 MB, the MatchiTOOL root shell file-size limit (ulimit -f) is blocking large writes.`);
        }
      }
      onProgress(Math.min(99,Math.round(((off+CH)/file.size)*100)));
    }
    const got=await sizeOf(part);
    if(got!==file.size){await hr(`rm -f ${q(part)}`,5000);throw new Error(`Upload size mismatch (${got} of ${file.size} bytes)`)}
    const mv=await hr(`mv -f ${q(part)} ${q(dest)} && chmod 600 ${q(dest)} && echo MATCHI_OK`,15000);
    if(!mv.content.includes('MATCHI_OK'))throw new Error('Could not finalize the uploaded file');
    onProgress(100);return name;
  };
  const download=async(path,saveAs,o={})=>{
    const maxMB=o.maxMB||64,onProgress=o.onProgress||(()=>{});
    const total=await sizeOf(path);
    if(total<0)throw new Error(`Cannot read ${path}`);
    if(total>maxMB*MB)throw new Error(`The file is ${(total/MB).toFixed(0)} MB, too large for a browser download. It stays on the device at ${path}; copy it with adb pull.`);
    const CH=48*1024,parts=[];
    for(let off=0,i=0;off<total;off+=CH,i++){
      const r=await hr(`dd if=${q(path)} bs=${CH} skip=${i} count=1 2>/dev/null | base64 | tr -d '\\n'`,30000);
      if(!r.success)throw new Error('Read failed at '+(off/MB).toFixed(1)+' MB');
      const bin=atob(r.content.trim()),u=new Uint8Array(bin.length);
      for(let k=0;k<bin.length;k++)u[k]=bin.charCodeAt(k);
      parts.push(u);onProgress(Math.min(99,Math.round(((off+CH)/total)*100)));
    }
    const got=parts.reduce((n,u)=>n+u.length,0);
    if(got!==total)throw new Error(`Download size mismatch (${got} of ${total} bytes)`);
    const url=URL.createObjectURL(new Blob(parts));
    const a=document.createElement('a');a.href=url;a.download=saveAs;document.body.appendChild(a);a.click();a.remove();
    setTimeout(()=>URL.revokeObjectURL(url),4000);onProgress(100);return total;
  };
  const validIp=(v)=>/^(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)$/.test(String(v||''));
  let lanCache='';
  const lanIp=async()=>{
    if(lanCache)return lanCache;
    try{
      const r=await api('/api/zte',{method:'POST',body:JSON.stringify({op:'get',params:{cmd:'lan_ipaddr'}})});
      const v=r&&r.data&&r.data.lan_ipaddr;
      if(validIp(v))return (lanCache=v);
    }catch(_){}
    const r=await hr(String.raw`for i in br0 bridge0 wlan0; do ip -4 addr show $i 2>/dev/null | awk '/inet /{sub(/\/.*/,"",$2);print $2;exit}'; done | head -n1`,8000);
    const v=r.content.trim().split('\n')[0];
    return validIp(v)?(lanCache=v):'';
  };
  return {P,q,sleep,hr,prepare,run,runJob,showModal,closeModal,createModal,createFixedToast,requestInterval,upload,download,lanIp,validIp};
})();
async function checkRoot(){
  try{const r=await runShellWithRoot('whoami',8000);return !!(r&&r.success&&/\broot\b/.test(String(r.content||'')))}catch(_){return false}
}
function encodeBase64(v){const b=new TextEncoder().encode(String(v==null?'':v));let s='';for(let i=0;i<b.length;i+=8192)s+=String.fromCharCode.apply(null,b.subarray(i,i+8192));return btoa(s)}
function matchiStatus(el,on){
  if(!el||typeof el.setAttribute!=='function')return false;
  if(on===true){el.setAttribute('data-status','on');el.setAttribute('data-status-src','plugin');el.setAttribute('title','Running')}
  else if(on===false){el.setAttribute('data-status','off');el.setAttribute('data-status-src','plugin');el.setAttribute('title','Not running')}
  else{el.removeAttribute('data-status');el.removeAttribute('data-status-src');el.removeAttribute('title')}
  return true;
}
function matchiRunState(info){
  const w=info&&info.sweep;if(!w||w.rootOk===false)return null;
  const n=Array.isArray(w.candidates)?w.candidates.length:0;
  if(n>0||Number(w.found)>0)return true;
  return w.complete===false?null:false;
}
(()=>{
  const btn=document.getElementById('matchi_menu_btn'),wrap=btn&&btn.nextElementSibling,box=wrap&&wrap.querySelector('.matchi-menu-box');
  if(!btn||!box)return;
  const cnt=document.getElementById('matchi_menu_n');let seen=false,busy=false;
  const tag=(args)=>{let n=null;try{n=pluginFromStack(new Error().stack)}catch(_){}
    if(!n)return;for(const a of args)if(a&&a.nodeType===1&&a.dataset&&!a.dataset.plugin)a.dataset.plugin=n};
  for(const m of ['appendChild','append','prepend','insertBefore']){const o=box[m];if(typeof o!=='function')continue;box[m]=function(...a){tag(a);return o.apply(this,a)}}
  const paint=(b,st)=>{
    if(b.getAttribute('data-status-src')==='plugin')return;
    if(st===true||st===false){b.setAttribute('data-status',st?'on':'off');b.setAttribute('data-status-src','auto');b.setAttribute('title',st?'Running':'Not running')}
    else if(b.getAttribute('data-status-src')==='auto'){b.removeAttribute('data-status');b.removeAttribute('data-status-src');b.removeAttribute('title')}
  };
  const autoRefresh=async()=>{
    if(busy||document.hidden||wrap.hidden||btn.style.display==='none')return;busy=true;
    try{
      const by=new Map();
      for(const b of box.children){const n=b.dataset&&(b.dataset.plugin||b.dataset.sbx);if(!n)continue;if(!by.has(n))by.set(n,[]);by.get(n).push(b)}
      for(const [n,list] of by){
        let st=null;try{st=matchiRunState(await api('/api/plugins/state',{method:'POST',body:JSON.stringify({name:n})}))}catch(_){}
        for(const b of list)paint(b,st);
      }
    }catch(_){}finally{busy=false}
  };
  const open=(v)=>{wrap.hidden=!v;btn.setAttribute('aria-expanded',v?'true':'false');if(v)setTimeout(autoRefresh,300)};
  const sync=()=>{const n=box.children.length;btn.style.display=n?'':'none';if(cnt)cnt.textContent=String(n);if(!n){open(false);seen=false}else if(!seen){seen=true;open(true)}else if(!wrap.hidden)setTimeout(autoRefresh,300)};
  btn.onclick=()=>open(wrap.hidden);
  new MutationObserver(sync).observe(box,{childList:true});sync();
  setInterval(autoRefresh,120000); // lint-ok: 2 min, skips hidden tab
})();
const matchiRouter={
  async get(cmd){
    const r=await api('/api/zte',{method:'POST',body:JSON.stringify({op:'get',params:{cmd:String(cmd)}})});
    return r&&r.data;
  },
  async set(params){
    const o=params||{};
    if(String(o.goformId||'').toUpperCase()==='ENABLE_PIN'&&!matchiRouter._pinOk){
      if(!(await askConfirm('A plugin wants to send a SIM PIN command.\n\nA wrong value can lock the SIM.\n\nSend anyway?','Send it anyway',true)))throw new Error('Cancelled: SIM PIN command not sent');
      matchiRouter._pinOk=true;
    }
    const r=await api('/api/zte',{method:'POST',body:JSON.stringify({op:'set',params:o})});
    return r&&r.data;
  }
};
const matchiGate=Object.freeze({
  open:async(name)=>{
    let w=null;
    try{w=window.open('','_blank');if(w)w.opener=null}catch(_){w=null}
    const fail=(msg)=>{try{if(w)w.close()}catch(_){}return msg};
    name=String(name==null?'':name);
    if(!/^[a-z0-9-]{1,32}$/.test(name))return fail('The web page name must use a-z, 0-9 and - (1 to 32 characters).');
    if(!w)return 'Pop-up blocked. Allow pop-ups, then tap Open.';
    try{
      const r=await api('/api/gate/open',{method:'POST',body:JSON.stringify({name})});
      if(!r||!r.ticket||!(r.port>0))return fail('No entry link returned.');
      w.location.replace('http://'+location.hostname+':'+r.port+'/__matchi/enter?t='+encodeURIComponent(r.ticket));
      return '';
    }catch(e){return fail(String((e&&e.message)||e||'Could not open the page'))}
  }
});
window.matchi=Object.freeze({
  toast:(msg,color,ms,fn)=>createToast(msg,color,ms,fn),
  modal:Object.freeze({create:(o)=>createModal(o),show:(id,t,o)=>showModal(id,t,o),close:(id,t,cb)=>closeModal(id,t,cb)}),
  root:(cmd,timeout)=>runShellWithRoot(cmd,timeout),
  user:(cmd,timeout)=>runShellWithUser(cmd,timeout),
  adb:(cmd,timeout)=>runShellViaAdb(cmd,timeout),
  hasRoot:()=>checkRoot(),
  copy:(text)=>copyText(text),
  menu:()=>document.querySelector('.matchi-menu-box'),
  status:(el,on)=>matchiStatus(el,on),
  router:matchiRouter,
  sh:matchiSh,
  gate:matchiGate,
  escapeHtml,formatBytes,wait,debounce,
  interval:requestInterval,base64:encodeBase64,
  panel:createFixedToast,switch:createSwitch,loading:setBtnLoading,form:createFormToast
});
