function sweepNorm(info){
  const s=(info&&info.sweep)||{};
  return{
    checked:s.rootOk===true,
    user:s.asUser===true,
    cands:Array.isArray(s.candidates)?s.candidates.filter(c=>c&&Number.isFinite(Number(c.pid))):[],
    notStopped:Array.isArray(s.notStopped)?s.notStopped.map(String):[],
    notes:Array.isArray(s.notes)?s.notes.map(String):[],
    found:Number(s.found)||0,
    overCap:s.overCap===true,
    complete:s.complete!==false,
    hash:typeof s.sweepHash==='string'?s.sweepHash:''
  };
}
function sweepHowText(how){return how==='tag'?'found by tag':how==='pidfile'?'found by its pid file':how==='cmdline'?'found by command line, weakest match':'found'}
function sweepProcLine(c){return 'PID '+c.pid+(c.args?' '+c.args:'')+' ('+sweepHowText(c.how)+')'}
function pluginDeleteMode(sp,sw,hasHook,un){
  const cmds=(sp&&sp.commands)||[],refused=(sp&&sp.refused)||[],shared=(sp&&sp.shared)||[];
  if(refused.length)return 'cannot';
  if(sw&&sw.overCap)return 'toomany';
  if(!cmds.length)return (sw&&sw.cands.length)||(un&&un.items&&un.items.length)?'sweep':hasHook?'hook':'plain';
  return shared.length?'shared':'stop';
}
function sweepDialogText(sw,mode,matchiUserMode){
  const bullets=a=>a.map(x=>'\n\u2022 '+x).join('');
  let m='';
  if(!sw.checked){
    if(!matchiUserMode){
      const why=(sw.notes[0]||'').replace(/^cannot be checked:\s*/,'');
      m+='\n\nCan\'t verify whether its processes are still running'+(why?' ('+why+')':'')+'. Nothing will be listed or ended by a scan.';
    }
    return m;
  }
  const lines=sw.cands.map(sweepProcLine);
  if(mode==='toomany'){
    m+='\n\n50+ matching processes ('+sw.found+' found). Too many to stop automatically. Nothing stopped. The first ones:'+bullets(lines)+'\n\nStop them manually, or delete without stopping.';
  }else if(lines.length){
    if(mode==='sweep')m+='\n\nThese processes are running now and match what this plugin started:'+bullets(lines)+'\n\nDelete and stop ends them and their child processes'+(sw.user?'':' as root')+'. Forced if needed.';
    else if(mode==='cannot')m+='\n\nThese processes are running now and will keep running:'+bullets(lines);
    else if(mode==='shared')m+='\n\nThese processes are running now. If the stop runs, it also ends them and everything they started:'+bullets(lines);
    else m+='\n\nThen it ends these processes, which are running now, and everything they started:'+bullets(lines);
  }else if(mode==='plain'||mode==='hook'){
    m+=sw.notStopped.length?'\n\nNothing ended. Another plugin shares these processes.':'\n\nNo running processes found.';
  }else if(mode==='stop'||mode==='shared'){
    m+='\n\nAfter stopping, it scans for leftover processes.';
  }
  if(sw.notStopped.length)m+='\n\nLeft running on purpose, because another plugin also uses their files:'+bullets(sw.notStopped);
  if(!sw.complete)m+='\n\nThe process list was cut short, so it may be incomplete.';
  if(sw.user)m+='\n\nChecked as app user: root leftovers not covered.';
  if(sw.cands.length&&!sw.notStopped.length&&mode!=='cannot'&&mode!=='toomany')m+='\n\nProcesses sharing files with another plugin are never ended.';
  return m;
}
function sweepRetryText(sw){
  if(!sw.checked||!sw.cands.length)return '';
  return '\n\nRunning now, and ended if you try again (with everything they started):'+sw.cands.map(c=>'\n\u2022 '+sweepProcLine(c)).join('');
}
function hookDialogText(granted,mode){
  if(mode!=='stop'&&mode!=='sweep'&&mode!=='hook'&&mode!=='shared')return '';
  const g=(Array.isArray(granted)?granted:[]).map(String);
  let m=mode==='shared'?'\n\nIf the stop runs, it runs its own stop code first':'\n\nRuns its own stop code first';
  m+=', in the sandbox (max 15 s). That code can only do what you approved for this plugin'+(g.length?':'+g.map(x=>'\n\u2022 '+x).join(''):' (nothing beyond toasts and its own saved data)')+'.';
  m+='\nIts report isn\'t trusted. A scan decides. If its code fails or stalls, the plugin is kept.';
  return m;
}
function sweepSubset(before,after){
  const key=c=>c.pid+'|'+c.start+'|'+c.args;
  const seen=new Set((before||[]).map(key));
  return (after||[]).every(c=>seen.has(key(c)));
}
function hookAfterScan(before,after){
  if(!after.checked||!after.complete||after.overCap){
    const why=(after.notes[0]||'').replace(/^cannot be checked:\s*/,'');
    return{kind:'blind',message:'Its stop code ran, but the scan afterwards '+(!after.checked?'could not run'+(why?' ('+why+')':''):after.overCap?'found more than 50 processes':'was cut short')+', so nothing shows that it worked.'};
  }
  if(!sweepSubset(before.cands,after.cands))return{kind:'changed'};
  return{kind:'ok',sw:after};
}
function hookFailureReport(h){
  const what=h.status==='timeout'?'did not finish in time ('+(h.error||'')+')':h.status==='dead'?'could not run ('+(h.error||'')+')':'failed'+(h.error?': '+h.error:'');
  return{log:'Its own stop code '+what+'.',leftovers:[],notChecked:['its declared stop commands and the process sweep were not run, because the plugin is kept']};
}
function hookBlindReport(message){return{log:message,leftovers:[],notChecked:['the host did not run its stop commands or end any process, because the plugin is kept']}}
function sweepRequestFields(sw,stop){return stop?{sweepHash:(sw&&sw.hash)||''}:{}}
function hookRequestFields(h){return h&&h.status&&h.status!=='none'?{hookRan:h.ran===true,hookStatus:String(h.status)}:{}}
if(typeof module!=='undefined'&&module.exports)module.exports={sweepNorm,sweepHowText,sweepProcLine,pluginDeleteMode,sweepDialogText,sweepRetryText,sweepRequestFields,hookDialogText,sweepSubset,hookAfterScan,hookFailureReport,hookBlindReport,hookRequestFields};
