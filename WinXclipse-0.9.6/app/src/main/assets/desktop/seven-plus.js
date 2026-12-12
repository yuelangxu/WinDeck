'use strict';
// These controls only live inside the existing Web Start panel / Explorer.
// Nothing here requests an Android surface or changes the native taskbar state.
window.sevenPlus=(()=>{
 const board=menu.querySelector('.right'),profile=board.querySelector('.portrait .user'),user=profile.getAttribute('src');
 const power=$('power'),strip=box('div','w7-power'),more=button('',toggle,'w7-more','More options');
 const extra=box('div','w7-options',button('Show desktop',toggleDesktop),button('Task Manager',()=>open('taskmgr')),button('Close WinDeck',()=>open('power')));
 more.setAttribute('aria-haspopup','menu');extra.hidden=true;
 function toggle(){extra.hidden=!extra.hidden;more.setAttribute('aria-expanded',String(!extra.hidden))}
 function restore(){profile.src=user;profile.classList.remove('w7-preview')}
 function shut(){extra.hidden=true;more.setAttribute('aria-expanded','false');restore()}
 function sync(mode){
   shut();
   if(mode==='aero'){strip.append(power,more,extra);board.append(strip)}
   else strip.remove()
 }
 function places(area){
   shut();area.scrollTop=0;
   const add=(name,key,fn)=>{
     const b=button(name,fn,'',name);
     const preview=()=>{profile.src=pic(key).src;profile.classList.add('w7-preview')};
     b.onpointerenter=e=>{if(e.pointerType==='mouse')preview()};
     b.onpointerleave=restore;b.onfocus=preview;b.onblur=restore;
     area.append(b)
   };
   const app=id=>{const a=look(id);add(a.name,a.icon,()=>open(id))};
   app('documents');add('Pictures','pictures',()=>luna.show('shared/Pictures'));add('Music','music',()=>luna.show('shared/Music'));
   app('downloads');app('games');app('computer');area.append(node('hr'));
   app('panel');app('personal');app('profile');app('tests');area.append(node('hr'));app('help');app('native');
 }
 menu.addEventListener('pointerdown',e=>{if(!strip.contains(e.target)&&!extra.hidden)shut()});
 menu.addEventListener('keydown',e=>{if(e.key==='Escape'&&!extra.hidden){e.stopPropagation();e.preventDefault();shut();more.focus()}});
 // Group headers retain their original navigation targets. A separate chevron toggles descendants.
 function explorer(side){
   const folded=new Set();
   function arrange(){
     let off=false;
     for(const b of [...side.children]){
       if(b.classList.contains('fx-group')){
         const name=b.title;off=folded.has(name);b.hidden=false;
         if(!b.previousElementSibling?.classList.contains('w7-branch')){
           const wrap=node('div','w7-branch'),toggle=button('',()=>{
              if(folded.has(name))folded.delete(name);else folded.add(name);arrange()
           },'w7-twist','Toggle '+name);
           wrap.append(toggle);b.before(wrap)
         }
         b.previousElementSibling.firstChild.setAttribute('aria-expanded',String(!off))
       }else if(!b.classList.contains('w7-branch'))b.hidden=off
     }
   }
   return ()=>{if(!document.body.classList.contains('xp'))arrange()}
 }
 return {sync,places,explorer}
})();
