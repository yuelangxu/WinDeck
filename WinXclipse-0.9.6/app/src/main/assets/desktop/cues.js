'use strict';
// Host owns startup, shutdown, theme changes, audio output and successful disk writes.
// Observe committed desktop UI only. A launch request or a loading card is not an app window.
window.deskCues=(()=>{
 const events=[
   ['startup','Desktop startup'],['theme','Theme changed'],['logoff','Shut down'],
   ['open','Open a window'],['close','Close a window'],['minimize','Minimize'],['restore','Restore window'],
   ['menu','Menu popup'],['navigate','Open folder'],['volume','Volume changed'],
   ['question','Confirmation'],['warning','Warning'],['error','Error'],['notify','Notification'],
   ['trash','Move to Trash'],['recycle','Empty Trash'],['undo','Restore from Trash'],
   ['complete','File operation complete'],['timer','Timer finished']
 ];
 const play=key=>call('cue',key);
 const optional=key=>{if(state.soundExtras||state.soundPersonal)play(key)};
 function profile(){
   const id=document.body.dataset.wdTheme;
   return id==='xp'?'Windows XP':window.winClassic?.options.find(([k])=>k===id)?.[1]||'Windows 7'
 }
 function dialog(d){
   if(d.kind==='progress')return;
   play(d.cue||({info:'notify',question:'question',warning:'warning'})[d.kind]||'warning')
 }
 let previous=new Map(),queued=false;
 function windows(){
   if(queued)return;
   queued=true;
   queueMicrotask(()=>{
     queued=false;
     const next=new Map();
     let opened=false,closed=false,revealed=false,hidden=false;
     for(const w of wins.values()){
       if(w.dialog||w.opening||w.failed||w.waiting||!w.el.isConnected||(isWine(w.id)&&!w.xid&&!w.whole))continue;
       // Only announce a background program after it first reaches the foreground.
       if(!previous.has(w)&&w.id!==topId)continue;
       const visible=!w.el.hidden;
       next.set(w,visible);
       if(!previous.has(w))opened||=visible;
       else if(visible&&!previous.get(w))revealed=true;
       else if(!visible&&previous.get(w))hidden=true
     }
     for(const w of previous.keys())if(!next.has(w)&&!w.el.isConnected){closed=true;break}
     previous=next;
     const key=opened?'open':closed?'close':revealed?'restore':hidden?'minimize':'';
     if(key&&!window.deskDialogs?.active())optional(key)
   })
 }
 let showing=false;
 const watch=new MutationObserver(()=>{
   const visible=!menu.hidden||!ctx.hidden;
   if(visible&&!showing)optional('menu');
   showing=visible
 });
 for(const panel of [menu,ctx])watch.observe(panel,{attributes:true,attributeFilter:['hidden']});
 let volumeTarget=null;
 function volume(value){
   const n=Number(value);
   volumeTarget=n>0?{value:n,until:performance.now()+1600}:null
 }
 function controls(system){
   if(!volumeTarget)return;
   if(volumeTarget.until<performance.now()){volumeTarget=null;return}
   if(system.volume===volumeTarget.value){
     volumeTarget=null;
     play('volume')
   }
 }
 return {events,profile,dialog,windows,volume,controls}
})();
