function undoNorm(info){
  const u=(info&&info.undo)||{};
  return{
    items:Array.isArray(u.items)?u.items.filter(i=>i&&typeof i.label==='string'&&i.label).map(i=>({kind:String(i.kind||''),label:i.label})):[],
    notUndone:Array.isArray(u.notUndone)?u.notUndone.map(String):[],
    hash:typeof u.hash==='string'?u.hash:''
  };
}
function undoModeRuns(mode){return mode==='stop'||mode==='sweep'||mode==='hook'}
function undoDialogText(un,mode,matchiUserMode){
  const bullets=a=>a.map(x=>'\n\u2022 '+x).join('');
  let m='';
  if(un.items.length){
    const lines=un.items.map(i=>i.label);
    if(mode==='stop'||mode==='sweep'||mode==='hook')m+='\n\nThen it also removes what this plugin left in the system, if it is still there (run as root):'+bullets(lines);
    else if(mode==='shared')m+='\n\nIf the stop runs, it also removes what this plugin left in the system, if it is still there:'+bullets(lines);
    else m+='\n\nThe stop does not run, so these stay in the system:'+bullets(lines);
    if(undoModeRuns(mode)||mode==='shared'){
      m+='\n\nOnly firewall chains and boot scripts that this plugin\'s own commands created are listed. Each is checked again afterwards; if one is still there, the plugin is kept.';
      if(matchiUserMode)m+='\n\nNo root. Nothing can run. Plugin is kept.';
    }
  }
  if(un.notUndone.length)m+='\n\nNot undone:'+bullets(un.notUndone);
  return m;
}
function undoRetryText(un){
  if(!un.items.length)return '';
  return '\n\nTry again would also remove, if still there:'+un.items.map(i=>'\n\u2022 '+i.label).join('');
}
function undoEffectsText(fx,undoRuns){
  const f=(Array.isArray(fx)?fx:[]).map(String);
  if(!f.length)return '';
  if(undoRuns)return '\n\nIt also changed: '+f.join(', ')+'. Only the items listed above are undone; the rest stays until a reboot or until you clean it by hand.';
  return '\n\nIt also changed things that deleting cannot undo: '+f.join(', ')+'. A reboot clears firewall rules, properties and background processes; check boot-script lines by hand.';
}
function leftHasBoot(left){
  return (Array.isArray(left)?left:[]).some(x=>{const s=String(x);return s.indexOf('boot file still there')===0||/^(still there|not undone): boot script /.test(s)});
}
function undoRequestFields(un,stop){return stop?{undoHash:(un&&un.hash)||''}:{}}
function undoToastText(un,stopped){return stopped&&un&&un.items.length?' ('+un.items.length+' item'+(un.items.length>1?'s':'')+' no longer in the system)':''}
if(typeof module!=='undefined'&&module.exports)module.exports={undoNorm,undoModeRuns,undoDialogText,undoRetryText,undoEffectsText,leftHasBoot,undoRequestFields,undoToastText};
