'use strict';
// A light Windows 11 shell on the Web desktop. It uses the existing window, file,
// menu, drag, launch, control and wallpaper services. No second desktop state.
window.win11=(()=>{
 const id='win11',pref='WinDeck.win11.start.v1',root='win11/',body=document.body;
 const active=()=>body.dataset.wdTheme===id;
 winClassic.options.unshift([id,'Windows 11',root+'bloom.jpg']);
 const flowers=['bloom','bloom-dark'].map((name,i)=>({id:name,name:i?'Bloom Dark':'Bloom Light',category:'Windows',poster:root+name+'.jpg',thumb:root+name+'.jpg'}));
 window.wallpaperCatalog.splice(Math.max(0,window.wallpaperCatalog.findIndex(x=>x.id==='aero')),0,...flowers);
 const q=$('query'),list=$('results'),bar=$('bar'),tasksEl=$('tasks'),tray=$('tray'),startButton=$('start');
 const visible=()=>active()&&!menu.hidden;
 const small=matchMedia('(max-width:390px)');
 function placeholder(){
   if(active()&&panel==='start')q.placeholder=small.matches?'Search apps and settings':'Search for apps, settings, and documents'
 }
 small.addEventListener('change',placeholder);
 const glyph=key=>art('ic-'+key+'.svg');
 function art(src){
   const i=node('img','w11-art');
   i.alt='';i.draggable=false;i.src=root+src;
   return i
 }
 function iconButton(icon,label,fn,cls=''){
   const b=button('',fn,cls,label);
   b.append(glyph(icon));return b
 }
 function withIcon(label,key,fn,cls=''){
   const b=iconButton(key,label,fn,cls);
   b.append(node('span','',label));return b
 }
 const originals=new Map(['browser','panel','store','personal'].map(key=>[key,look(key).name]));
 const labels={computer:'This PC',browser:'Web browser',personal:'Personalization',panel:'Settings',store:'Get apps'};
 const startNames={computer:'File Explorer',browser:'Web browser',personal:'Personalization',panel:'Settings',homefolder:'Desktop'};
 const stock=['browser','computer','notepad','settings','store','clock','library','android','linux','games','taskmgr','downloads','documents','wallpaper','tests','profile','androidspace','personal'];
 const special={computer:'explorer.png',browser:'browser.png',android:'apps.svg',androidspace:'android.svg',panel:'settings.svg',
  linux:'terminal.png',linuxapps:'lab.svg',linuxlite:'notepad.png',linuxxl:'notepad.png',wallpaper:'photos.png',
  settings:'settings.svg',store:'store.png',notepad:'notepad.png',library:'shelf.svg',games:'gamepad.png',
  profile:'performance.svg',personal:'wallpaper.svg',taskmgr:'taskmgr.png',tests:'toolbox.svg',homefolder:'desktop.png',
  clock:'calendar.svg',calendar:'calendar.svg',help:'tips.svg',lab:'lab.svg',system:'drive-c.png',drive:'disk.png',storage:'disk.png'};
 let settings={};
 try{settings=JSON.parse(Desk.themeData(pref)||'{}')||{}}catch(_){}
 const allowed=k=>typeof k==='string'&&k.length<=200&&k!=='power'&&
   (Object.hasOwn(cfg.items,k)||['clock','lab','wallpaper','jobs'].includes(k)||/^(?:apk:|run_|program:)/.test(k));
 let pins=Array.isArray(settings.pins)?[...new Set(settings.pins.filter(allowed))].slice(0,48):stock.slice();
 let left=settings.left===true;
 function persist(){
   try{if(Desk.saveThemeData(pref,JSON.stringify({pins,left})))return}catch(_){}
   hint('Start and taskbar changes will last for this session.')
 }
 function pinOption(option,key){
   if(key==='panel')key='settings';
   if(!active()||!allowed(key)||!records.has(key))return;
   const pinned=pins.includes(key);
   if(!pinned&&pins.length>=48)return;
   option(pinned?'Unpin from Start':'Pin to Start',()=>{
     pins=pinned?pins.filter(x=>x!==key):[key,...pins];persist()
   },'start').classList.add(pinned?'w11-unpin':'w11-pin')
 }
 function tile(key,cls='w11-app',detail=''){
   const n=item(key,true),a=n.querySelector('img'),s=n.querySelector('span');
   n.classList.add(cls);n.dataset.w11Item='';n.dataset.app=key;
   if(special[key]&&a)a.replaceWith(art(special[key]));
   const title=startNames[key]||look(key).name;
   n.title=title;n.setAttribute('aria-label',title);
   if(s){s.textContent=title;if(detail)s.append(node('small','',detail))}
   return n
 }
 function closePower(){
   powerList.hidden=true;power.setAttribute('aria-expanded','false')
 }
 const account=button('',()=>open('settings'),'w11-account','WinDeck settings');
 account.append(art('user.svg'),node('span','','WinDeck'));
 const power=iconButton('power','Power',()=>{
   powerList.hidden=!powerList.hidden;power.setAttribute('aria-expanded',String(!powerList.hidden));
   if(!powerList.hidden)powerList.querySelector('button').focus({preventScroll:true})
 },'w11-power');
 power.setAttribute('aria-haspopup','menu');
 const powerList=box('div','w11-power-menu',
    withIcon('Show desktop','desktop',toggleDesktop),
    withIcon('Minimize WinDeck','subtract',()=>{closePop();call('minimize')}),
    withIcon('Shut down','power',()=>open('power')));
 powerList.setAttribute('role','menu');closePower();
 const foot=box('div','w11-footer',account,iconButton('folder','Documents',()=>open('documents')),
    iconButton('settings','Settings',()=>open('panel')),power,powerList);
 const surface=node('div','w11-surface');
 let panel='',view='home',fc=null;
 function heading(title,link='',fn=null,back=false){
   const h=box('div','w11-heading',node('strong','',title));
   if(fn){
    const b=button('',fn,'w11-more',link);
    if(back)b.append(glyph('chevron-left'));
    b.append(node('span','',link));if(!back)b.append(glyph('chevron-right'));
    h.append(b)
   }
   return h
 }
 function setView(to){
   q.value='';view=to;renderStart();list.scrollTop=0
 }
 function keys(){
   return [...new Set([...pins,...Object.keys(cfg.items),...apps.map(a=>a.id),'lab','clock','jobs','wallpaper',...workspace.androidKeys()])]
    .filter(k=>records.has(k)&&!(k==='engine'&&!state.old)&&!['power','panel','calendar'].includes(k))
    .sort((a,b)=>(startNames[a]||look(a).name).localeCompare(startNames[b]||look(b).name,'en',{sensitivity:'base',numeric:true}))
 }
 function recommended(limit){
   const group=node('div','w11-recommended');
   const entries=[['documents','Files and folders'],['downloads','Downloads folder'],['personal','Themes and wallpaper'],['homefolder','Desktop folder'],
     ['system','Windows files'],['drive','Programs and files'],['volume','Desktop sounds'],['storage','Device storage'],['profile','Performance settings'],['help','Help and support']];
   for(const [key,detail] of entries.slice(0,limit))if(records.has(key))group.append(tile(key,'w11-record',detail));
   return group
 }
 function catalogChanged(filesOnly=false){
   if(!visible()||panel!=='start')return;
   if(!q.value.trim()&&(filesOnly||view==='more'||(view==='home'&&!pins.some(k=>/^(?:apk:|run_|program:)/.test(k)))))return;
   const n=document.activeElement,focused=list.contains(n),y=list.scrollTop;
   renderStart(true);
   if(focused){
     const match=[...list.querySelectorAll('button')].find(b=>n.dataset.app?b.dataset.app===n.dataset.app:b.title===n.title);
     (match||q).focus({preventScroll:true})
   }
   list.scrollTop=y
 }
 function renderStart(refresh=false){
   if(!refresh)closePower();
   const term=q.value.toLocaleLowerCase().trim();
   list.replaceChildren();list.scrollTop=0;
   list.dataset.view=term?'search':view;
   if(term){
     const found=[...new Set([...keys(),...workspace.fileKeys()])].filter(k=>{
       if(!records.has(k))return false;
       const r=look(k);
       return [startNames[k],r.name,r.detail,k==='computer'?'this pc file explorer':'',k==='browser'?'internet browser web':''].join(' ').toLocaleLowerCase().includes(term)
     });
     list.append(heading(found.length?'Best match':'Search'));
     if(!found.length){list.append(node('p','w11-no-matches','No results for “'+q.value.slice(0,90)+'”.'));return}
     const items=node('div','w11-list');
     for(const k of found.slice(0,100))items.append(tile(k,'w11-record',look(k).detail||''));
     list.append(items);return
   }
   if(view==='all'){
     list.append(heading('All apps','Back',()=>setView('home'),true));
     const catalog=node('div','w11-list');let last='';
     for(const key of keys()){
       const first=Array.from(startNames[key]||look(key).name||'#')[0].toLocaleUpperCase();
       const letter=/^[A-Z]$/.test(first)?first:'#';
       if(letter!==last){catalog.append(node('b','w11-index',letter));last=letter}
       catalog.append(tile(key,'w11-record'))
     }
     list.append(catalog);return
   }
   if(view==='more'){
     list.append(heading('Recommended','Back',()=>setView('home'),true),recommended(10));return
   }
   const grid=node('div','w11-pins');
   for(const key of pins)if(records.has(key))grid.append(tile(key));
   if(!grid.childNodes.length)grid.append(button('Restore pinned apps',resetPins,'w11-more'));
   list.append(heading('Pinned','All apps',()=>setView('all')),grid,
    heading('Recommended','More',()=>setView('more')),recommended(4))
 }
 function resetPins(){pins=stock.slice();persist();if(visible()&&panel==='start')renderStart()}
 function results(expanded){
   if(!active())return false;
   if(panel!=='start'){
     panel='start';menu.dataset.w11=panel;placeholder();
     q.setAttribute('aria-label','Search for apps, settings, and documents');
     startButton.setAttribute('aria-expanded','true');view='home'
   }
   if(expanded)view='all';
   renderStart();return true
 }
 function dismiss(){
   hideSnap();if(!panel)return;
   panel='';closePower();delete menu.dataset.w11;
   startButton.setAttribute('aria-expanded','false');
   for(const b of [widgets,search,taskView,...tray.querySelectorAll('button')])b.classList.remove('w11-on');
   surface.replaceChildren();fc=null
 }
 function back(){
   if(!visible()||panel!=='start')return false;
   if(!powerList.hidden){closePower();power.focus({preventScroll:true});return true}
   if(q.value||view!=='home'){setView('home');q.focus({preventScroll:true});return true}
   return false
 }
 menu.addEventListener('pointerdown',e=>{
   if(panel==='start'&&!power.contains(e.target)&&!powerList.contains(e.target))closePower()
 });
 menu.addEventListener('keydown',e=>{
   if(!visible()||panel!=='start'||e.isComposing)return;
   if(e.key==='Escape'&&!e.defaultPrevented&&back()){e.preventDefault();e.stopPropagation();return}
   if(e.target===q&&['Enter','ArrowDown'].includes(e.key)){
     e.preventDefault();e.stopImmediatePropagation();
     const first=list.querySelector('[data-w11-item]');
     if(e.key==='Enter')first?.click();else first?.focus()
   }
 },true);
 function show(name,anchor,build){
   const repeat=visible()&&panel===name;closePop();if(repeat)return;
   panel=name;menu.dataset.w11=name;menu.hidden=false;anchor?.classList.add('w11-on');
   surface.replaceChildren();build(surface);frame()
 }
 function launchSearch(){
   const same=visible()&&panel==='start'&&search.classList.contains('w11-on');
   closePop();if(same)return;
   start();search.classList.add('w11-on');q.focus({preventScroll:true});q.select()
 }
 function taskList(target){
   target.append(heading('Task view','Show desktop',toggleDesktop));
   const group=node('div','w11-window-list');target.append(group);
   for(const w of [...wins.values()].sort((a,b)=>b.z-a.z)){
     const title=w.cap.querySelector('span')?.textContent||look(w.id).name;
     const b=button('',()=>{closePop();bring(w.id)},w.id===topId?'w11-current':'',title);
     b.append(w.cap.querySelector('img')?.cloneNode()||pic(look(w.id).icon),node('span','',title),
       node('small','',w.el.hidden?'Minimized':w.id===topId?'Active':'Open'));
     group.append(b)
   }
   if(!group.childElementCount)group.append(node('p','w11-no-matches','No open windows.'))
 }
 function quickSettings(target){
   const grid=node('div','w11-quick-grid');
   const tiles=[['wifi','wifi-1','Wi-Fi'],['bluetooth','bluetooth','Bluetooth'],['display','weather-sunny','Display'],
     ['volume','speaker-2','Sound'],['personal','desktop','Personalization'],['storage','info','Storage']];
   for(const [key,icon,label] of tiles){
     const btn=withIcon(label,icon,()=>open(key),'w11-setting');btn.dataset.quick=key;grid.append(btn)
   }
   target.append(grid);
   for(const [key,name,icon] of [['brightness','Brightness','brightness-high'],['volume','Volume','speaker-2']]){
     const track=node('input');track.type='range';track.dataset.value=key;track.setAttribute('aria-label',name);
     const amount=node('output');
     track.oninput=()=>amount.value=Math.round(100*(track.value-track.min)/(track.max-track.min))+'%';
     track.onchange=()=>{if(track.disabled)return;
       if(key==='volume')window.deskCues?.volume(track.value);
       call('setting',key+'='+track.value)
     };
     target.append(box('label','w11-slider',iconButton(icon,name,()=>open(key==='volume'?'volume':'display')),track,amount))
   }
   const device=box('span','w11-device',meter(),node('span','w11-charge-text'));
   target.append(box('div','w11-quick-footer',device,iconButton('settings','Settings',()=>open('panel'))));
   fc=()=>{
     const s=state.system||{};
     for(const t of target.querySelectorAll('[data-quick]')){
       const key=t.dataset.quick;
       const on=key==='wifi'?['on','connected'].includes(s.wifi):key==='bluetooth'?['on','connected'].includes(s.bluetooth):key==='volume'&&s.volume>0;
       t.classList.toggle('w11-enabled',!!on)
     }
     for(const input of target.querySelectorAll('input[data-value]')){
       const key=input.dataset.value,v=s[key],sound=key==='volume';
       input.min=sound?s.volumeMin||0:1;input.max=sound?Math.max(1,s.volumeMax||0):100;
       input.disabled=!Number.isFinite(v)||(sound?s.volumeFixed!==false||!(s.volumeMax>0):!s.brightnessScope);
       if(!input.matches(':active'))input.value=Number.isFinite(v)?v:input.min;
       const range=Number(input.max)-Number(input.min);
       input.nextElementSibling.value=Number.isFinite(v)&&range>0?Math.round(100*(input.value-input.min)/range)+'%':'—'
     }
     showPower(device,control.power(),true)
   };
   fc();call('readControls')
 }
 function board(target){
   const now=new Date();
   target.append(heading('Widgets','Calendar',()=>open('clock')));
   const card=button('',()=>open('clock'),'w11-calendar-card','Open calendar');
   card.append(node('span','',now.toLocaleDateString('en-US',{weekday:'long'})),
     node('strong','',now.toLocaleDateString('en-US',{month:'long',day:'numeric'})),art('calendar.svg'));
   target.append(card,heading('Quick access'),recommended(4))
 }
 const widgets=button('',()=>show('widgets',widgets,board),'w11-widgets','Widgets');
 widgets.append(art('calendar.svg'),node('span'));
 const search=withIcon('Search','search',launchSearch,'w11-search');
 const taskView=iconButton('window-multiple','Task view',()=>show('tasks',taskView,taskList),'w11-task-view');
 function meter(){
   const el=node('span','w11-cell');
   el.setAttribute('aria-hidden','true');return el
 }
 function showPower(el,info,detail=false){
   const {level,mode,title}=info,icon=el.firstChild;
   if(!detail)el.hidden=level===null;
   el.title=title;el.setAttribute('aria-label',title);
   // Windows 11 SystemTray supplies an outline and ten levels, plus power variants.
   const step=level?Math.max(1,Math.round(level/10)):0;
   const row=mode==='charging'?1:mode==='plugged'?2:0;
   icon.dataset.mode=mode;
   icon.style.setProperty('--charge-x',step*10+'%');
   icon.style.setProperty('--charge-y',row*50+'%');
   el.lastChild.textContent=detail?(level===null?'WinDeck':title):level===null?'':level+'%'
 }
 const battery=box('button','w11-battery',meter(),node('span','w11-charge-text'));
 battery.type='button';battery.hidden=true;battery.onclick=()=>show('quick',battery,quickSettings);
 function powerChanged(){
   if(!active())return;
   const info=control.power();
   showPower(battery,info);
   const device=panel==='quick'&&surface.querySelector('.w11-device');
   if(device)showPower(device,info,true)
 }
 for(const n of [widgets,search,taskView,battery]){
   n.classList.add('wd-fly-anchor');
   n.addEventListener('pointerdown',e=>e.stopPropagation())
 }
 for(const n of [$('net'),$('volume'),$('more')])n.addEventListener('pointerdown',e=>{if(active())e.stopPropagation()});
 const oldClicks=new Map([startButton,$('net'),$('volume'),$('more')].map(n=>[n,n.onclick]));
 function date(){
   if(!active())return;
   const s=new Date().toLocaleDateString('en-US',{weekday:'short',month:'short',day:'numeric'});
   if(widgets.lastChild.textContent!==s)widgets.lastChild.textContent=s
 }
 // Follow the desktop clock, including resume and midnight. No second timer.
 new MutationObserver(date).observe($('time'),{childList:true});
 function system(){
   if(!active())return;
   const s=state.system||{};
   showPower(battery,control.power());
   date();
   const wifi=s.network==='offline'||s.wifi==='off'?'globe':'wifi-1';
   const sound=s.volume===0?'speaker-mute':s.volume<s.volumeMax/2?'speaker-1':'speaker-2';
   bar.style.setProperty('--w11-net','url("win11/ic-'+wifi+'.svg")');
   bar.style.setProperty('--w11-audio','url("win11/ic-'+sound+'.svg")');
   if(panel==='quick')fc?.()
 }
 function personal(p,themes){
   if(!active())return false;
   p.classList.add('w11-personal');p.replaceChildren(node('h2','','Personalization'),node('p','','Choose a theme'));
   const rights=box('div','w11-preferences',
     withIcon('Desktop background','desktop',()=>open('wallpaper')),
     withIcon('Sounds','speaker-2',()=>open('volume')),
     withIcon('Arrange desktop icons','grid',arrange),
     withIcon('Restore pinned apps','apps',()=>{
       resetPins();result.textContent='Restored'
     }));
   const result=node('span','w11-pin-status');result.setAttribute('role','status');rights.lastChild.append(result);
   const selection=node('select');selection.setAttribute('aria-label','Taskbar alignment');
   selection.add(new Option('Center','center'));selection.add(new Option('Left','left'));selection.value=left?'left':'center';
   selection.onchange=()=>{left=selection.value==='left';bar.classList.toggle('w11-left',left);persist()};
   rights.append(box('label','',glyph('window'),node('span','','Taskbar alignment'),selection));
   p.append(themes,rights);
   return true
 }
 function sidebar(root,go,page){
   root.querySelector('.w11-settings-rail')?.remove();
   if(!active())return;
   const rail=node('aside','w11-settings-rail');rail.setAttribute('aria-label','Settings categories');
   const account=box('div','w11-user',art('user.svg'),
     box('div','',node('b','','WinDeck'),node('small','',state.model||'Local workspace')));
   rail.append(account);
   for(const [key,icon,name] of [
    ['panel','home','Home'],['storage','desktop','System and storage'],['display','brightness-high','Display'],
    ['volume','speaker-2','Sound'],['bluetooth','bluetooth','Bluetooth'],['wifi','wifi-1','Network'],
    ['personal','edit','Personalization'],['wallpaper','weather-sunny','Wallpaper'],['android','apps','Android Apps'],
    ['settings','settings','WinDeck settings']
   ]){
     const b=withIcon(name,icon,()=>go(key),'w11-settings-dest');
     b.dataset.setting=key;
     if(key===page)b.setAttribute('aria-current','page');
     rail.append(b)
   }
   root.prepend(rail)
 }
 function location(path){
   if(!active())return;
   return new Map([['','This PC'],['favorites','Home'],['libraries','Libraries'],['documents','Documents']]).get(path)
 }
 let currentExplorer=null;
 // A disconnected client must not retain tab snapshots across a close and a fresh launch.
 new MutationObserver(()=>{
   if(currentExplorer&&currentExplorer.w!==wins.get('computer')){
     currentExplorer.detach();currentExplorer=null
   }
 }).observe(windowsEl,{childList:true});
 function sync(mode){
   const enabled=mode===id;
   body.classList.toggle('wd11',enabled);snapListeners(enabled);
   if(!enabled){
     if(!widgets.isConnected)return;
     dismiss();
     for(const el of [widgets,search,taskView,battery,foot,surface])el.remove();
     for(const [b,click] of oldClicks)b.onclick=click;
     for(const [k,n] of originals)look(k).name=n;
     for(const k of ['--w11-net','--w11-audio'])bar.style.removeProperty(k);
     bar.classList.remove('w11-left');startButton.removeAttribute('aria-expanded');
     q.removeAttribute('aria-label');q.placeholder='Search programs and settings';
     currentExplorer?.detach();return
   }
   for(const [k,n] of Object.entries(labels))look(k).name=n;
   bar.prepend(widgets);bar.insertBefore(search,tasksEl);bar.insertBefore(taskView,tasksEl);
   tray.insertBefore(battery,$('time'));bar.classList.toggle('w11-left',left);
   menu.append(surface,foot);
   startButton.onclick=()=>{if(panel&&panel!=='start')closePop();start()};
   for(const b of [$('net'),$('volume'),$('more')])b.onclick=()=>show('quick',b,quickSettings);
   currentExplorer?.update();system()
 }
 // Use the existing context layer so native clients yield input while the flyout is open.
 // A normal click still belongs to the original maximize button. Touch hold shares the
 // desktop release guard. Never resize a dialog or a fixed-aspect guest.
 const snapOrigins=new WeakMap();
 let snapOwner=null,snapEvents=null,hoverTimer=0,leaveTimer=0,holdTimer=0,hold=null;
 function hideSnap(){
   clearTimeout(hoverTimer);clearTimeout(leaveTimer);clearTimeout(holdTimer);hold=null;
   if(!snapOwner)return;
   snapOwner=null;ctx.hidden=true;ctx.classList.remove('w11-snap');ctx.replaceChildren()
 }
 function canSnap(w){
   return active()&&w&&wins.get(w.id)===w&&w.id===topId&&w.el.isConnected&&!w.el.hidden&&
     !w.dialog&&!w.aspect&&!w.moving&&w.sheet==null&&!w.endDrag&&!w.el.matches('.prompt,.full,.dragging')&&
     !deskDialogs.active()&&!workspace.overlay()&&!w.client.querySelector('.fx-dialog')
 }
 function layouts(w,anchor,keyboard=false){
   if(!canSnap(w)||!anchor?.isConnected||!menu.hidden||!ctx.hidden)return false;
   closePop();snapOwner=anchor;ctx.classList.add('w11-snap');
   const board=node('section','w11-layouts'),items=node('div','w11-panes');
   board.setAttribute('aria-label','Snap layouts');
   const header=box('div','w11-snap-title',node('strong','','Snap layouts'));
   function set(rect){
     const enabled=canSnap(w);
     closePop();if(!enabled)return;
     if(rect){
       if(!snapOrigins.has(w))snapOrigins.set(w,{rect:w.rect.slice(),max:w.max});
       w.rect=rect;w.max=false
     }else{
       const previous=snapOrigins.get(w);if(!previous)return;
       w.rect=previous.rect.slice();w.max=previous.max;snapOrigins.delete(w)
     }
     w.touched=true;place(w);requestSize(w)
   }
   if(snapOrigins.has(w))header.append(button('Undo snap',()=>set(null),'w11-unsnap'));
   const [W,H]=bounds();
   const group=(cols,rows,regions)=>{
     if(W<cols*104||H<rows*82)return;
     const layout=node('div','w11-layout');layout.style.gridTemplateColumns='repeat('+cols+',1fr)';
     layout.style.gridTemplateRows='repeat('+rows+',1fr)';
     for(const [label,x,y,width,height] of regions){
       const a=button('',()=>{
         const [widthNow,heightNow]=bounds();
         const l=Math.round(widthNow*x/cols),t=Math.round(heightNow*y/rows);
         set([l,t,Math.round(widthNow*(x+width)/cols)-l,Math.round(heightNow*(y+height)/rows)-t])
       },'w11-zone',label);
       a.style.gridColumn=(x+1)+' / span '+width;a.style.gridRow=(y+1)+' / span '+height;layout.append(a)
     }
     items.append(layout)
   };
   group(2,1,[['Left half',0,0,1,1],['Right half',1,0,1,1]]);
   if(W>=620)group(3,1,[['Left two thirds',0,0,2,1],['Right third',2,0,1,1]]);
   else group(1,2,[['Top half',0,0,1,1],['Bottom half',0,1,1,1]]);
   group(2,2,[['Left pane',0,0,1,2],['Upper right',1,0,1,1],['Lower right',1,1,1,1]]);
   group(2,2,[['Top left quarter',0,0,1,1],['Top right quarter',1,0,1,1],
     ['Bottom left quarter',0,1,1,1],['Bottom right quarter',1,1,1,1]]);
   board.append(header,items);ctx.replaceChildren(board);ctx.hidden=false;
   const pos=anchor.getBoundingClientRect();
   ctx.style.left=clamp(pos.left+pos.width/2-ctx.offsetWidth/2,5,innerWidth-ctx.offsetWidth-5)+'px';
   ctx.style.top=clamp(pos.bottom+3,4,H-ctx.offsetHeight-4)+'px';
   if(keyboard)items.querySelector('button')?.focus({preventScroll:true});
   frame();return true
 }
 function snapListeners(enabled){
   snapEvents?.abort();hideSnap();if(!enabled)return;
   snapEvents=new AbortController();
   const listen=(event,f)=>document.addEventListener(event,f,{signal:snapEvents.signal});
   const maximize=el=>el?.closest?.('#windows>.win>.title>.controls>button:nth-child(2)');
   const handles=a=>a&&wins.get(topId)?.cap.contains(a);
   listen('pointerover',ev=>{
     if(ev.pointerType!=='mouse'||ev.buttons)return;
     const a=maximize(ev.target);
     if(a===snapOwner||ctx.contains(ev.target))clearTimeout(leaveTimer);
     if(!handles(a)||snapOwner||!ctx.hidden||!menu.hidden)return;
     clearTimeout(hoverTimer);
     hoverTimer=setTimeout(()=>{if(a.matches(':hover')&&handles(a))layouts(wins.get(topId),a)},510)
   });
   listen('pointerout',ev=>{
     if(ev.pointerType!=='mouse')return;
     if(maximize(ev.target))clearTimeout(hoverTimer);
     if(snapOwner&&!snapOwner.contains(ev.relatedTarget)&&!ctx.contains(ev.relatedTarget)){
       clearTimeout(leaveTimer);leaveTimer=setTimeout(()=>{if(snapOwner)closePop()},345)
     }
   });
   listen('pointerdown',ev=>{
     const a=maximize(ev.target);if(!handles(a)||ev.pointerType==='mouse'||ev.button!==0||!ev.isPrimary)return;
     hold=ev;holdTimer=setTimeout(()=>{
       if(hold&&handles(a)&&layouts(wins.get(topId),a))workspace.guardRelease(ev)
     },525)
   });
   const cancel=()=>{clearTimeout(holdTimer);hold=null};
   listen('pointermove',ev=>{if(hold&&Math.hypot(hold.clientX-ev.clientX,hold.clientY-ev.clientY)>9)cancel()});
   listen('pointercancel',cancel);listen('pointerup',cancel);
   listen('keydown',ev=>{
     if(!ev.metaKey||ev.ctrlKey||ev.altKey||ev.isComposing||ev.defaultPrevented||ev.key.toLowerCase()!=='z')return;
     const w=wins.get(topId),a=w?.cap.querySelector('.controls>button:nth-child(2)');
     if(layouts(w,a,true))ev.preventDefault()
   })
 }
 function explorer(e){
   const w=wins.get('computer'),cap=w.cap,controls=cap.querySelector('.controls');
   const strip=node('div','w11-tabs'),tabs=node('div','w11-tablist'),cmd=node('div','w11-command');
   tabs.setAttribute('role','tablist');tabs.setAttribute('aria-label','Folders');
   const plus=iconButton('add','New tab',()=>newTab(),'w11-newtab');
   strip.append(tabs,plus);
   const pages=[{path:'',stack:[''],index:0,tiles:false,sortKey:'name',direction:1,filter:'',top:0}];
   let current=0,mounted=false,tabStamp='',lastSide=null,path=null,prior=null;
   const ready=()=>{const s=e.state();return mounted&&s.listing&&!s.pending&&!s.overlay};
   function visit(index,drop=-1,focus=false){
     if(!ready()||(current===index&&drop<0)||!pages[index])return;
     pages[current]=e.capture();
     e.visit(pages[index],()=>{
       if(!mounted)return;
       current=index;
       if(drop>=0){pages.splice(drop,1);if(drop<current)current--}
       if(focus)queueMicrotask(()=>tabs.querySelector('[aria-selected=true]')?.focus({preventScroll:true}));
       tabStamp=''
     })
   }
   function newTab(target=''){
     if(!ready()||pages.length>=12)return;
     const blank={path:target,stack:[target],index:0,tiles:false,sortKey:'name',direction:1,filter:'',top:0};
     pages[current]=e.capture();
     e.visit(blank,()=>{if(mounted){pages.push(blank);current=pages.length-1;tabStamp=''}})
   }
   function closeTab(i){
     if(!ready())return;
     if(pages.length===1){close('computer');return}
     if(current!==i){pages.splice(i,1);if(current>i)current--;tabStamp='';drawTabs();return}
     visit(i===pages.length-1?i-1:i+1,i)
   }
   function drawTabs(){
     const s=e.state();
     if(!s.listing)return;
     pages[current]=e.capture();
     const stamp=JSON.stringify([current,pages.map(p=>p.path)]);
     if(stamp===tabStamp)return;
     tabStamp=stamp;tabs.replaceChildren();
     pages.forEach((v,i)=>{
       const title=e.title(v.path),n=button('',()=>visit(i),'w11-tab',title);
       n.setAttribute('role','tab');n.setAttribute('aria-selected',String(i===current));n.tabIndex=i===current?0:-1;
       const icon=v.path?pic(e.folderIcon(v.path)):art('explorer.png');
       n.append(icon,node('b','',title));
       const x=iconButton('dismiss','Close '+title,()=>closeTab(i),'w11-close-tab');
       const holder=box('div','w11-tabbox',n,x);
       holder.classList.toggle('selected',i===current);
       tabs.append(holder)
     });
     plus.disabled=pages.length>=12;
     const b=tabs.children[current];if(b)tabs.scrollLeft=Math.max(0,b.offsetLeft+b.offsetWidth-tabs.clientWidth);
     frame()
   }
   function key(ev){
     if(!mounted||ev.defaultPrevented||ev.isComposing||topId!=='computer'||!menu.hidden||!ctx.hidden||deskDialogs.active())return;
     if(!ev.ctrlKey&&ev.target.matches('.w11-tab')&&!ev.altKey&&!ev.metaKey&&ready()){
       const dest={ArrowLeft:(current+pages.length-1)%pages.length,ArrowRight:(current+1)%pages.length,Home:0,End:pages.length-1}[ev.key];
       if(Number.isInteger(dest)){
         ev.preventDefault();ev.stopPropagation();visit(dest,-1,true)
       }
       return
     }
     if(!ev.ctrlKey||ev.altKey||ev.metaKey||!ready())return;
     const k=ev.key.toLowerCase();
     if(k==='t')newTab();else if(k==='w')closeTab(current);
     else if(k==='tab')visit((current+(ev.shiftKey?-1:1)+pages.length)%pages.length);else return;
     ev.preventDefault();ev.stopPropagation()
   }
   function pop(anchor,choices){
     if(!ready())return;
     const list=e.popup('fx-menu');if(!list)return;
     const r=anchor.getBoundingClientRect(),host=e.panel.getBoundingClientRect(),ratio=host.width/e.panel.offsetWidth||1;
     const option=workspace.actions(list,e.closePopup);
     for(const a of choices){
       if(a===null){option.line();continue}
       const [text,fn,key,on]=a;
       const b=option(text,fn||(()=>{}));b.disabled=!fn;
       if(key)b.prepend(glyph(key));
       if(on)b.append(glyph('checkmark'))
     }
     list.classList.add('w11-file-menu');
     list.style.left=clamp((r.left-host.left)/ratio,2,Math.max(2,e.panel.clientWidth-list.offsetWidth-3))+'px';
     list.style.top=clamp((r.bottom-host.top)/ratio,2,Math.max(2,e.panel.clientHeight-list.offsetHeight-3))+'px';
     list.querySelector('button:enabled')?.focus({preventScroll:true})
   }
   function create(anchor){
     const s=e.state();
     if(!s.path)return workspace.newFolder();
     pop(anchor,[['Folder',()=>e.nameForm('mkdir'),'folder-add'],['Text document',()=>e.nameForm('create'),'document-add']])
   }
   function sorting(anchor){
     const s=e.state();
     pop(anchor,[...['name','mtime','type','size'].map((k,i)=>[['Name','Date modified','Type','Size'][i],()=>e.sort(k,s.direction),'',s.sortKey===k]),
      null,['Ascending',()=>e.sort(s.sortKey,1),'',s.direction===1],['Descending',()=>e.sort(s.sortKey,-1),'',s.direction===-1]])
   }
   function viewMenu(anchor){
     const s=e.state();
     pop(anchor,[['Details',()=>{if(s.tiles)e.view()},'list',!s.tiles],['Tiles',()=>{if(!s.tiles)e.view()},'grid',s.tiles]])
   }
   const tools={};
   function append(key,icon,title,fn,text=false,arrow=false){
     const b=iconButton(icon,title,()=>{if(ready())fn(b)},'w11-cmd w11-'+key);
     if(text)b.append(node('span','',title));
     if(arrow)b.append(glyph('chevron-down'));
     tools[key]=b;cmd.append(b);return b
   }
   const divider=()=>cmd.append(node('i'));
   append('nav','navigation','Navigation pane',()=>e.showFolders(!e.panel.classList.contains('fx-show-side')));
   append('pages','tab','Folder tabs',b=>{
     pop(b,[
       ['New tab',pages.length<12?()=>newTab():null,'add'],
       ['Close tab',()=>closeTab(current),'dismiss'],null,
       ...pages.map((v,i)=>[(i+1)+'. '+e.title(v.path),()=>visit(i),'folder',i===current])
     ])
   });
   append('new','add','New',create,true,true);divider();
   append('cut','cut','Cut',()=>e.copy(true));
   append('copy','copy','Copy',()=>e.copy(false));
   append('paste','clipboard-paste','Paste',()=>e.paste());
   append('rename','rename','Rename',()=>e.nameForm('rename'));
   append('delete','delete','Delete',()=>e.remove());
   append('restore-file','arrow-undo','Restore',()=>e.restore(e.state().selected.token),true);
   append('empty','delete','Empty Recycle Bin',()=>workspace.empty(),true);
   divider();
   append('sort','arrow-sort','Sort',sorting,true,true);
   append('view','grid','View',viewMenu,true,true);
   append('downloads','arrow-download','Download manager',()=>call('browserDownloads'));
   append('more','more-horizontal','More options',b=>{
     const r=b.getBoundingClientRect();e.organize(r.left,r.bottom)
   });
   const gap=node('div','w11-flex');cmd.append(gap);
   append('details','info','Properties',()=>e.properties(e.state().selected),true);
   function buttons(s){
     const selected=s.selected,folder=!!s.path&&s.path!=='favorites'&&s.path!=='libraries';
     const locked=s.pending||s.overlay||s.denied||!s.listing;
     const available={new:!s.path||s.canAdd,cut:s.canWrite,copy:selected&&!s.trash&&folder&&!selected.root,
       paste:s.canAdd&&workspace.clip,rename:s.canWrite,delete:s.canWrite,sort:folder,view:folder,
       'restore-file':s.trash&&selected,empty:s.trash&&s.listing?.items?.length,details:selected,nav:true,pages:true,more:true,downloads:true};
     for(const [k,b] of Object.entries(tools)){
       b.disabled=!!((locked&&k!=='nav'&&k!=='pages')||!available[k]);
       if(k==='restore-file'||k==='empty')b.hidden=!s.trash;
       else if(k==='downloads')b.hidden=s.path!=='downloads';
       else if(['cut','copy','paste','rename','delete','new'].includes(k))b.hidden=s.trash
     }
     tools.new.title=s.path?'New':'New folder on Desktop'
   }
   function sidebar(s){
     if(!s.listing||lastSide===e.sidebar.firstChild)return;
     lastSide=e.sidebar.firstChild;
     const heads=e.sidebar.querySelectorAll('.fx-group');
     heads.forEach((b,i)=>{
       const title=['Home','Libraries','This PC'][i];if(!title)return;
       b.querySelector('span').textContent=title;b.title=title;b.setAttribute('aria-label',title);
       b.querySelector('img').src=root+['home.png','library.png','computer.png'][i]
     });
     const label=e.crumbs.querySelector('button');
     if(label&&!s.path&&!label.querySelector('.w11-crumb'))label.append(node('span','w11-crumb','This PC'));
     if(s.path==='')for(const [i,h] of [...e.rows.querySelectorAll('.fx-section')].entries()){
       const p=h.nextElementSibling?.dataset.drop;
       h.textContent=p==='shared'?'Other locations':['system','library'].includes(p)?'Devices and drives':'Folders'
     }
   }
   function detach(){
     if(!mounted)return;
     w.el.removeEventListener('keydown',key,true);mounted=false;strip.remove();cmd.remove();
     tabStamp='';path=null;lastSide=null;w.el.classList.remove('w11-explorer');
     if(w.shellTask===prior){delete w.shellTask;if(w.el.isConnected)tasks()}
     prior=null;
     e.crumbs.querySelector('.w11-crumb')?.remove()
   }
   function update(){
     if(!active()||!e.panel.isConnected||wins.get('computer')!==w){detach();return false}
     if(!mounted){
       mounted=true;w.el.classList.add('w11-explorer');
       delete w.shellFolder;prior=w.shellTask={name:'File Explorer',icon:'folder'};
       cap.insertBefore(strip,controls);e.panel.insertBefore(cmd,e.bar);
       w.el.addEventListener('keydown',key,true);tasks()
     }
     const s=e.state();
     if(w.shellTask!==prior){w.shellTask=prior;tasks()}
     if(path!==s.path){path=s.path;cmd.scrollLeft=0}
     if(s.listing){sidebar(s);drawTabs()}
     buttons(s);return true
   }
   return currentExplorer={update,detach,w,newTab,hasRoom:()=>mounted&&pages.length<12}
 }

 function folderOption(action,item){
   if(!active()||!currentExplorer?.hasRoom()||!item.dir||item.locked||!item.path)return;
   const view=currentExplorer;
   const b=action('Open in new tab',()=>{if(view===currentExplorer)view.newTab(item.path)});
   b.prepend(glyph('tab'))
 }
 return {active,sync,system,powerChanged,back,dismiss,results,location,personal,explorer,pinOption,sidebar,folderOption,catalogChanged}
})();
