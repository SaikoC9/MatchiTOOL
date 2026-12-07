function disableDialog(name,sp,sw,un,mode,matchiUserMode){
  const cmds=(sp&&sp.commands)||[],refused=(sp&&sp.refused)||[],shared=(sp&&sp.shared)||[];
  const swT=sweepDialogText(sw,mode,matchiUserMode),unT=undoDialogText(un,mode,matchiUserMode);
  const mayRun=cmds.length>0&&mode!=='sweep'&&mode!=='toomany'&&mode!=='cannot';
  let msg='Turn off '+name+'? '+(mayRun?'File stays. Data stays unless the stop commands remove it.':'Its file and its data stay.'),okText='Turn off and stop',extra=[{text:'Turn off only',value:'skip'}];
  if(mode==='sweep')msg+='\n\nNo stop commands declared.'+swT+unT;
  else if(mode==='toomany'){msg+=swT+unT;okText='Turn off without stopping';extra=[]}
  else if(mode==='cannot'){
    msg+='\n\nStop can\'t run. Its processes keep running:\n'+refused.map(r=>'\u2022 '+r.command+' ('+r.reason+')').join('\n')+swT+unT;
    okText='Turn off without stopping';extra=[];
  }else{
    msg+='\n\nTurning off also stops its processes via uninstall commands, run as root:\n'+cmds.map(c=>'\u2022 '+c).join('\n')+swT+unT;
    if(sp&&sp.check)msg+='\n\nThen it checks with:\n\u2022 '+sp.check;
    if(mode==='shared'){msg+='\n\nWarning: '+shared.join(', ')+' shares a stop command or boot file with another plugin. Stop skipped to avoid breaking '+(shared.length>1?'them':'it')+'.';okText='Turn off, skip the stop';extra=[{text:'Turn off and stop anyway',value:'stop'}]}
  }
  return{title:'Turn off',message:msg,okText,extra};
}
function disableWantsStop(mode,choice,failure){
  if(failure)return choice===true;
  return choice==='stop'||(choice===true&&(mode==='stop'||mode==='sweep'||mode==='hook'));
}
function disableFailureDialog(name,failure,sw,un){
  let msg='Not turned off: '+name+'. Its processes could not be fully stopped.';
  if(failure.log)msg+='\n\n'+failure.log;
  const left=failure.leftovers||[],nc=failure.notChecked||[];
  if(left.length)msg+='\n\nStill there:\n'+left.map(x=>'\u2022 '+x).join('\n');
  if(nc.length)msg+='\n\nNot checked:\n'+nc.map(x=>'\u2022 '+x).join('\n');
  msg+=sweepRetryText(sw)+undoRetryText(un);
  const extra=[{text:'Turn off without stopping',value:'skip',danger:true}];
  if(left.length&&!leftHasBoot(left)){msg+='\n\nRestarting the device clears processes and firewall rules.';extra.unshift({text:'Restart device',value:'reboot'})}
  return{title:'Stop did not finish',message:msg,okText:'Try again',extra};
}
function disableRequestBody(name,sp,sw,un){
  return Object.assign({name,stop:true,keep:true,planHash:(sp&&sp.planHash)||''},sweepRequestFields(sw,true),undoRequestFields(un,true));
}
function disableToast(name,r,un){
  const stopped=!!(r&&r.stop&&r.stop.success===true);
  return 'Turned off '+name+(stopped?', and stopped what it started'+undoToastText(un,true):'');
}
if(typeof module!=='undefined'&&module.exports)module.exports={disableDialog,disableWantsStop,disableFailureDialog,disableRequestBody,disableToast};
