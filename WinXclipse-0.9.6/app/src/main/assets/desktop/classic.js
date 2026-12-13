'use strict';
// Classic variants are local subthemes of the meadow Web host. Never request the Aero bar for them.
window.winClassic=(()=>{
 const options=['2000','98','95'].map(y=>['win'+y,'Windows '+y,'xp/'+y+'/preview.png']);
 options.push(['mac','macOS Tahoe','wallpapers/thumb-tahoe.webp'],['mac-golden','macOS Golden Gate','wallpapers/thumb-bridge.webp'],
   ['mac-sequoia','macOS Sequoia','wallpapers/thumb-sequoia.webp'],['mac-leopard','Mac OS X Leopard','wallpapers/thumb-aurora.webp']);
 const valid=id=>options.some(([k])=>id===k);
 // Android owns the appearance. DOM storage remains disabled on this origin.
 const current=()=>state.skin==='meadow'&&valid(state.classic)?state.classic:'';
 function choose(id){if(valid(id)||id==='aero'||id==='meadow')call('theme',id)}
 const root=node('div','classic-menu'),stripe=node('div','classic-stripe'),main=node('div','classic-list');
 root.append(stripe,main);
 let panes=[],timer;
 function collapse(from=0){
   clearTimeout(timer);
   for(const {button,el} of panes.splice(from)){button.setAttribute('aria-expanded','false');el.remove()}
 }
 function sync(mode){
   collapse();
   const retro=mode==='win95'||mode==='win98'||mode==='win2000';
   document.body.classList.toggle('classic',retro);
   for(const n of document.querySelectorAll('.fx')){n.classList.remove('fx-show-side','xp-tree','classic-tree');if(mode==='win2000')n.classList.add('classic-tree')}
   if(!retro){root.remove();return}
   menu.append(root)
 }
 const img=k=>{const i=node('img');i.src='xp/'+current().slice(3)+'/'+k+'.png';i.alt='';return i};
 function entry(parent,text,icon,fn){
   const b=button('',fn,'classic-item',text);
   if(icon)b.append(img(icon));b.append(node('span','',text));parent.append(b);return b
 }
 function catalog(parent,ids){
   for(const id of new Set(ids))if(records.has(id)){
     const a=item(id,true);a.classList.add('classic-item');parent.append(a)
   }
 }
 function cascade(parent,name,icon,fill,depth=0){
   const b=entry(parent,name,icon,expand);
   b.classList.add('classic-more');b.setAttribute('aria-haspopup','menu');b.setAttribute('aria-expanded','false');
   function expand(){
     clearTimeout(timer);
     if(panes[depth]?.button===b)return;
     collapse(depth);
     const pane=node('div','classic-fly');
     pane.setAttribute('role','menu');b.setAttribute('aria-expanded','true');
     pane.onpointerenter=()=>clearTimeout(timer);
     menu.append(pane);panes.push({button:b,el:pane});
     const r=b.getBoundingClientRect(),narrow=innerWidth-r.right<205;
     if(narrow)entry(pane,'Back',null,()=>{collapse(depth);b.focus()}).classList.add('classic-back');
     fill(pane);
     const edge=menu.getBoundingClientRect();
     const x=narrow?Math.min(innerWidth-pane.offsetWidth-3,Math.max(3,r.left+22)):r.right-2;
     pane.style.left=clamp(x,1,innerWidth-pane.offsetWidth-2)-edge.left+'px';
     pane.style.top=clamp(r.top-3,2,bounds()[1]-pane.offsetHeight-3)-edge.top+'px';
     if(pane.querySelector('input'))pane.querySelector('input').focus({preventScroll:true})
   }
   b.onpointerenter=e=>{
     if(e.pointerType!=='mouse')return;
     clearTimeout(timer);
     if(name!=='Run…'&&name!=='Search'&&name!=='Find')timer=setTimeout(()=>{if(!menu.hidden&&b.isConnected)expand()},190)
   };
   b.onpointerleave=()=>clearTimeout(timer);
   b.onkeydown=e=>{if(e.key==='ArrowRight'){e.preventDefault();expand();panes[depth]?.el.querySelector('button,input')?.focus()}};
 }
 const line=parent=>parent.append(node('hr'));
 function allApps(){return [...apps.map(a=>a.id),...workspace.androidKeys(),...workspace.fileKeys(),...Object.keys(cfg.items).filter(k=>k!=='engine'||state.old),'lab','drivers','configure']}
 function search(p,run){
   p.classList.add('classic-search');
   const q=node('input'),list=node('div','classic-matches'),title=run?'Run':'Find programs and settings';
   q.placeholder=run?'Program name':'Search';q.setAttribute('aria-label',title);q.autocomplete='off';
   const shortcuts={notepad:'notepad',explorer:'computer',control:'panel',iexplore:'browser',linux:'linux',taskmgr:'taskmgr',winefile:'winefile'};
   const filter=()=>{
     const term=q.value.trim().toLowerCase().replace(/\.exe$/,'');
     const ids=term?allApps().filter(k=>records.has(k)&&(look(k).name+' '+look(k).detail).toLowerCase().includes(term)):['computer','browser','notepad','panel','downloads','library','linux'];
     if(Object.hasOwn(shortcuts,term))ids.unshift(shortcuts[term]);
     list.replaceChildren();catalog(list,ids);
     if(!list.children.length)list.append(node('p','','No matching programs'))
   };
   const go=()=>list.querySelector('button')?.click();
   q.oninput=filter;q.onkeydown=e=>{if(e.key==='Enter'&&!e.isComposing)go()};
   p.append(node('b','',title),box('div','classic-input',q,button(run?'Run':'Open',go)),list);
   filter()
 }
 function programs(p){
   cascade(p,'Accessories','folder',a=>catalog(a,['notepad','winefile','taskmgr','linux','linuxapps','linuxlite','linuxxl','calendar']),1);
   cascade(p,'Games','folder',a=>catalog(a,['games','mines','fifteen']),1);
   cascade(p,'System Tools','folder',a=>catalog(a,['panel','personal','configure','tests','profile','drivers','help']),1);
   line(p);catalog(p,['browser','desktop','notepad','library','store','android','linuxapps','linuxlite','linuxxl','lab',...apps.map(a=>a.id)]);
   line(p);cascade(p,'All Programs','library',a=>catalog(a,allApps()),1)
 }
 function results(){
   collapse();main.replaceChildren();main.scrollTop=0;
   const is95=current()==='win95',is2k=current()==='win2000';
   if(!is95){
     entry(main,'Get apps','store',()=>open('store'));line(main)
   }
   cascade(main,'Programs','library',programs);
   if(!is95)cascade(main,'Favorites','favorites',p=>catalog(p,['browser','downloads','games','library','android']));
   cascade(main,'Documents','docmenu',p=>catalog(p,['documents','homefolder','downloads','deviceDownloads','computer','recycle']));
   cascade(main,'Settings','settings',p=>catalog(p,['panel','personal','wallpaper','display','wifi','volume','profile','tests']));
   cascade(main,is2k?'Search':'Find','search',p=>search(p,false));
   entry(main,'Help','help',()=>open('help'));
   cascade(main,'Run…','run',p=>search(p,true));
   line(main);entry(main,'Shut Down…','power',()=>open('power'));
   main.onpointerover=e=>{
     if(e.pointerType==='mouse'&&e.target.closest('button:not(.classic-more)')){
       clearTimeout(timer);timer=setTimeout(()=>collapse(),190)
     }
   };
   return true
 }
 menu.addEventListener('keydown',e=>{
   if(!current()||current().startsWith('mac')||menu.hidden)return;
   if(['ArrowLeft','Escape'].includes(e.key)&&panes.length&&!(e.key==='ArrowLeft'&&e.target.matches('input'))){
     const prev=panes.at(-1).button;collapse(panes.length-1);prev.focus();e.preventDefault();e.stopPropagation()
   }
   if(['ArrowDown','ArrowUp'].includes(e.key)){
     const scope=e.target.closest('.classic-list,.classic-fly')||main;
     const buttons=[...scope.querySelectorAll('button')];
     if(buttons.length){buttons[(buttons.indexOf(e.target)+(e.key==='ArrowDown'?1:-1)+buttons.length)%buttons.length].focus();e.preventDefault()}
   }
 });
 window.addEventListener('resize',()=>collapse());
 function explorer(panel,e,s){
   if(!current()||current().startsWith('mac'))return;
   if(panel.dataset.classicMode!==current()){
     panel.dataset.classicMode=current();
     panel.classList.toggle('classic-tree',current()==='win2000')
   }
   const tree=panel.querySelector('.fx-side');
   const bar=panel.querySelector('.xp-tools');
   if(!bar.querySelector('.classic-tool')){
     for(const [id,caption,fn] of [
       ['cut','Cut',()=>e.copy(true)],['copy','Copy',()=>e.copy(false)],['paste','Paste',()=>e.paste()],
       ['delete','Delete',()=>e.remove()],['properties','Properties',()=>{const x=e.state().selected;if(x)e.properties(x)}]
     ]){
       const b=button('',fn,'xp-tool classic-tool xp-'+id,caption);
       b.append(img(id),node('span','',caption));bar.insertBefore(b,bar.querySelector('.xp-views'))
     }
   }
   for(const [id,enabled] of Object.entries({cut:s.canWrite,copy:s.selected&&!s.trash&&!!s.path&&!s.selected.root,paste:s.canAdd&&workspace.clip,delete:s.canWrite,properties:s.selected}))
     bar.querySelector('.xp-'+id).disabled=!enabled;
   let top=tree.querySelector('.classic-tree-title');
   if(!top){top=node('div','classic-tree-title','Folders');tree.prepend(top)}
   panel.classList.toggle('classic-no-path',!s.path);
 }
 return {options,current,choose,sync,results,explorer}
})();
