'use strict';
// Four Mac appearances on the existing Web host. Keep the native app/window and file bridges authoritative.
window.macShell=(()=>{
 const body=document.body;
 const prefsKey='WinDeck.mac.desktop.v1';
 let enabled=false, shown='', owner=null, dockKey='',  focusReturn=null, finderApi;
 let panelGeneration=0,style='tahoe';
 const active=()=>enabled;
 function read(key,def){
   try{return JSON.parse(Desk.themeData(key)||'null')??def}catch(_){return def}
 }
 let warned=false;
 function save(key,data){
   try{if(!Desk.saveThemeData(key,JSON.stringify(data)))throw Error('storage');return true}
   catch(_){if(!warned){warned=true;hint('Storage is unavailable. Changes will last for this session.')}return false}
 }
 const stored=read(prefsKey,{}),prefs={
   dark:stored.dark===true,icons:stored.icons!==false,
   size:[38,50,61].includes(stored.size)?stored.size:50,
   zoom:stored.zoom!==false,
   positions:stored.positions&&typeof stored.positions==='object'?stored.positions:{}
 };
 const persist=()=>save(prefsKey,prefs);
 const alias={computer:'finder',panel:'settings',settings:'settings',browser:'safari',library:'folder',
   linux:'terminal',clock:'calendar',calendar:'calendar',store:'store',personal:'photos',volume:'music',wifi:'settings',
   documents:'documents',downloads:'downloads',deviceDownloads:'downloads',homefolder:'desktop',drive:'cloud',shared:'home',
   games:'games',recycle:'trash',recycleFull:'trashFull',android:'launchpad',notepad:'text',taskmgr:'monitor',
   media:'preview',help:'finder',lab:'monitor',winefile:'folder',tests:'monitor',storage:'folder',
   disk:'home',file:'text',wallpaper:'preview',pictures:'pictures',archive:'folder',monitor:'monitor',run:'terminal',
   app:'launchpad',music:'music',video:'video',folder:'folder',test:'monitor',puzzle:'games',mines:'games'};
 const labels={computer:'Finder',panel:'System Settings',settings:'System Settings',browser:'Web Browser',
   library:'Applications',clock:'Calendar',recycle:'Trash',linux:'Terminal',store:'Get Apps',personal:'Appearance',
   media:'Preview',android:'Android Apps',help:'WinDeck Help',widgetNotes:'Notes',widgetReminders:'Reminders',widgetMusic:'Music',mission:'Mission Control'};
 const label=id=>id==='media'?(look(id).icon==='music'?'Music':'Preview'):labels[id]||look(id).name;
 const vectorCache=new Map();
 function sym(name){
   const n=node('i','mac-symbol');n.setAttribute('aria-hidden','true');
   let svg=vectorCache.get(name);
   if(!svg){
     const shape=window.macVectors?.[name]||window.macVectors?.['info.circle.fill'];
     if(!shape)return n;
     const [box,transform,d]=shape,ns='http://www.w3.org/2000/svg';
     svg=document.createElementNS(ns,'svg');svg.setAttribute('viewBox',box);svg.setAttribute('focusable','false');
     const path=document.createElementNS(ns,'path');path.setAttribute('transform',transform);path.setAttribute('d',d);
     path.setAttribute('fill','currentColor');path.setAttribute('stroke','currentColor');svg.append(path);
     vectorCache.set(name,svg)
   }
   n.append(svg.cloneNode(true));return n
 }
 function art(name,fallback='app'){
   const i=node('img','mac-art');i.alt='';i.decoding='auto';
   i.onload=()=>i.classList.add('mac-ready');
   i.onerror=()=>{i.onerror=null;i.classList.add('mac-fallback');i.src='icons/'+fallback+'.png'};
   i.src='mac/'+(window.macArtwork?.[style]?.includes(name)?style+'/':'')+name+'.png';return i
 }
 function icon(id){
   const a=look(id);
   if(id==='clock'||id==='calendar'){
     const el=node('span','mac-date-icon');el.setAttribute('aria-hidden','true');
     el.append(node('small'),node('b'));dateIcon(el,new Date());return el
   }
   if(id==='library'&&style==='leopard')return art('applications','library');
   if(id==='media'&&a.icon==='music')return art('music','music');
   if(id==='recycle'&&workspace.full())return art('trashFull','recycleFull');
   if(id==='widgetNotes')return art('notes','notepad');
   if(id==='widgetReminders')return art('reminders','notepad');
   if(id==='widgetMusic')return art('music','music');
   const name=alias[id]||alias[a.icon];
   return name?art(name,a.icon):pic(a.icon)
 }
 function dateIcon(el,now){
   const stamp=now.toDateString();if(el.dataset.date===stamp)return;
   el.dataset.date=stamp;el.firstChild.textContent=now.toLocaleDateString('en-US',{weekday:'short'});
   el.lastChild.textContent=now.getDate()
 }
 function glyph(name,title,fn,cls=''){
   const b=button('',fn,'mac-glyph '+cls,title);b.append(sym(name));return b
 }
 const top=node('header');top.id='mac-top';top.setAttribute('aria-label','Menu bar');
 const left=node('nav','mac-menus'),status=node('nav','mac-status');
 top.append(left,status);
 const dock=node('nav');dock.id='mac-dock';dock.setAttribute('aria-label','Dock');
 const strip=button('',showDesktop,'','Show Desktop');strip.id='mac-dock-strip';
 let stripHold=0;
 const releaseStrip=()=>{clearTimeout(stripHold);stripHold=0};
 strip.oncontextmenu=e=>{releaseStrip();context(e)};
 strip.onpointerdown=e=>{
   if(e.button===0&&e.pointerType!=='mouse')stripHold=setTimeout(()=>{stripHold=0;context(e)},620)
 };
 strip.onpointerup=strip.onpointerleave=strip.onpointercancel=releaseStrip;
 const pop=node('section');pop.id='mac-panel';pop.tabIndex=-1;
 const tip=node('div','mac-tip');tip.hidden=true;tip.setAttribute('role','tooltip');
 let clockButton,clockLabel,clockTime,appButton,network,sound;
 const kit={active,read,save,art,sym,glyph,show,dismiss,panel:pop,screen:screenEl,
   launch:id=>launch(id),current:()=>shown,token:()=>panelGeneration};
 const widgets=window.createMacWidgets(kit);
 const photos=window.createMacPhotos(kit);
 function location(path){
   if(enabled)return ({'':'WinDeck',recycle:'Trash',documents:'Documents',desktop:'Desktop',system:'Local Disk (C:)',
     library:'Library (D:)',shared:'Android Storage','shared/Download':'Device Downloads'})[path]
 }
 function finder(e){
   const api=window.createMacFinder(e,kit);
   finderApi=api;return api
 }
 const currentFinder=()=>topId==='computer'&&finderApi?.alive()?finderApi:null;
 const currentApp=()=>topId?label(topId):'Finder';
 function launch(id){
   if(id==='launchpad'){launchpad();return}
   closePop();
   if(id==='widgetNotes'||id==='widgetReminders'){widgets.edit(id==='widgetNotes'?'notes':'reminders');return}
   if(id==='widgetMusic')return widgets.edit('music');
   if(id==='mission')return overview();
   if(wins.has(id)){bring(id);return}
   open(id)
 }
 function keys(){
   if(!prefs.icons)return [];
   return [...new Set(['documents','downloads','shared',...workspace.fileKeys(),...(state.pins||[])])].filter(id=>records.has(id))
 }
 function move(k,n,other,index){
   if(!enabled)return false;
   if(other)prefs.positions[other]=index;prefs.positions[k]=n;
   persist();desktop();return true
 }
 function arrangeMac(by=''){
   let ids=keys();
   if(by)ids.sort((a,b)=>look(a)[by].localeCompare(look(b)[by])||label(a).localeCompare(label(b)));
   prefs.positions=Object.fromEntries(ids.map((k,n)=>[k,n]));persist();desktop()
 }
 function toggleIcons(){prefs.icons=!prefs.icons;persist();body.classList.toggle('mac-no-icons',!prefs.icons);widgets.layout();desktop()}
 function sizing(size){prefs.size=size;persist();applyScale();desktop()}
 function applyScale(){body.style.setProperty('--mac-icon',prefs.size+'px')}
 function applyLook(){
   body.classList.toggle('mac-dark',prefs.dark&&style!=='leopard')
 }
 function setDark(dark){if(style==='leopard')return;prefs.dark=dark;persist();applyLook();desktopWall.refresh();redraw('personal');widgets.tick(true);system()}
 function showDesktop(){closePop();if(topId||places.length)toggleDesktop()}
 function blank(opt){
   if(!enabled)return false;
   opt('New Folder',workspace.newFolder,'folder');opt('New Text Document',workspace.newDocument,'notepad');
   if(workspace.clip)opt('Paste Item',()=>workspace.transfer(workspace.clip.item,'desktop',!workspace.clip.cut));
   opt.line();opt('Edit Widgets…',widgets.gallery);desktopWall.context(opt);
   opt(prefs.icons?'Hide Desktop Icons':'Show Desktop Icons',toggleIcons);
   opt.line();opt('Clean Up',()=>arrangeMac());opt.sub('Clean Up By',o=>{o('Name',()=>arrangeMac('name'));o('Kind',()=>arrangeMac('icon'))});
   opt.sub('Icon Size',o=>{for(const [name,n] of [['Small',38],['Medium',50],['Large',61]])o((prefs.size===n?'✓  ':'')+name,()=>sizing(n))});
   opt('Refresh',()=>{workspace.sync();call('refresh')});return true
 }
 function personal(p,themes){
   if(!enabled)return false;
   p.classList.add('mac-appearance');p.replaceChildren(node('h2','','Appearance'),themes,node('h3','','Desktop & Appearance'));
   const choices=node('div','mac-wall-choice');
   if(style!=='leopard')for(const dark of [false,true]){
     const b=button(dark?'Dark':'Light',()=>setDark(dark),dark===prefs.dark?'chosen':'');
     b.setAttribute('aria-pressed',String(prefs.dark===dark));
     const i=node('span','mac-style-preview '+(dark?'preview-dark':'preview-light'));i.setAttribute('aria-hidden','true');b.prepend(i);choices.append(b)
   }
   const flags=node('div','mac-flags');
   function flag(text,checked,change){
     const check=node('input');check.type='checkbox';check.checked=checked;check.onchange=change;
     flags.append(box('label','',check,node('span','',text)))
   }
   flag('Show desktop icons',prefs.icons,toggleIcons);
   flag('Magnify Dock icons',prefs.zoom,()=>{prefs.zoom=!prefs.zoom;persist();resetZoom()});
   p.append(button('Wallpaper',()=>open('wallpaper'),'plain'),choices,node('h3','','Desktop & Dock'),flags,button('Edit Widgets…',widgets.gallery,'plain'),
     button('Clean Up Icons',()=>arrangeMac(),'plain'),button('Reset Dock',resetDock,'plain'));return true
 }
 // One transient surface shares Start's native-surface exclusion and Back semantics.
 function dismiss(){
   if(!shown)return;
   panelGeneration++;owner?.classList.remove('is-open');owner?.setAttribute('aria-expanded','false');
   owner=null;shown='';pop.replaceChildren();pop.className='';tip.hidden=true;
   widgets.closed();focusReturn=null;refreshMatches=null
 }
 function back(){
   if(!enabled||!shown)return false;
   const prev=focusReturn;closePop();if(prev?.isConnected)prev.focus({preventScroll:true});return true
 }
 function show(id,anchor,style,build){
   if(!enabled)return;
   const repeat=shown===id&&anchor&&anchor===owner;
   const prev=owner||document.activeElement,anchorRect=anchor?.getBoundingClientRect();closePop();if(repeat)return;
   focusReturn=anchor||prev;shown=id;owner=anchor;
   if(anchor){anchor.classList.add('is-open');anchor.setAttribute('aria-expanded','true')}
   const tok=++panelGeneration;pop.className='mac-pane '+style;
   pop.style.removeProperty('left');pop.style.removeProperty('top');
   pop.setAttribute('role',style==='mac-list'?'menu':'dialog');
   pop.setAttribute('aria-label',anchor?.getAttribute('aria-label')||anchor?.textContent||id);
   menu.hidden=false;tip.hidden=true;
   try{build(pop)}catch(err){closePop();hint('Could not open this menu. Please try again.');throw err}
   if(tok!==panelGeneration)return;
   if(anchor&&(style==='mac-list'||style==='mac-small')){
      const r=anchorRect,pw=pop.offsetWidth;
      const px=r.left>innerWidth*.57?r.right-pw:r.left;
      pop.style.left=clamp(px,5,innerWidth-pw-5)+'px';
      const y=r.top>innerHeight*.65?r.top-pop.offsetHeight-7:r.bottom+3;
      pop.style.top=clamp(y,top.offsetHeight+3,innerHeight-pop.offsetHeight-4)+'px'
   }
   pop.scrollTop=0;
   const first=pop.querySelector('[data-autofocus]');
   (first||pop).focus({preventScroll:true});frame()
 }
 function row(p,text,fn,key='',checked=false){
   const b=button('',()=>{if(b.disabled)return;closePop();fn()},'mac-action');
   b.setAttribute('role','menuitem');b.disabled=!fn;
   b.append(node('span','mac-mark',checked?'✓':''),node('span','mac-action-text',text),node('span','mac-key',key));
   p.append(b);return b
 }
 const sep=p=>p.append(node('hr'));
 function menuFor(name,anchor){
   show('menu:'+name,anchor,'mac-list',p=>{
     const add=(...a)=>row(p,...a),line=()=>sep(p),f=currentFinder(),win=wins.get(topId);
     const id=topId,app=currentApp();
     const to=k=>()=>open(k),go=k=>()=>{if(f)f.go(k);else workspace.show(k)};
     if(name==='Apple'){
       add('About WinDeck',about);line();
       add('System Settings…',to('panel'));add('Appearance…',to('personal'));add('Wallpaper…',to('wallpaper'));add('Edit Widgets…',widgets.gallery);
       line();add('Applications',launchpad);add('Control Center',controlCenter);add('Show Desktop',showDesktop,'⌘D');
       line();add('Close WinDeck…',to('power'));return
     }
     if(name==='App'){
       add('About '+app,about);line();
       if(app==='Finder'){add('New Finder Window',to('computer'));add('Go to Folder…',goTo,'⇧⌘G')}
       add('Appearance…',to('personal'));add('System Settings…',to('panel'));
       if(id){line();add('Hide '+app,()=>hide(id),'⌘H');add('Close '+app,()=>close(id),'⌘W')}
       return
     }
     if(['File','Edit','View'].includes(name)&&f){
        f.menu(name,add,line);
        if(name==='View'){line();add('Edit Widgets…',widgets.gallery)}
        if(name==='File'){line();add('Close Window',()=>close(id),'⌘W')}
        return
     }
     if(name==='File'){
       add('Open Finder',to('computer'));add('New Folder on Desktop',workspace.newFolder);
       add('New Text Document',workspace.newDocument);add('Open Downloads',to('downloads'));
       line();add('Close Window',id?()=>close(id):null,'⌘W');return
     }
     if(name==='Edit'){
       const clip=workspace.clip;
       add('Paste Item on Desktop',clip?()=>workspace.transfer(clip.item,'desktop',!clip.cut):null);
       add('Edit Widgets…',widgets.gallery);line();add('Quick Note…',()=>widgets.edit('notes'));add('Reminders…',()=>widgets.edit('reminders'));return
     }
     if(name==='View'){
       add('Show Desktop Icons',toggleIcons,'',prefs.icons);add('Clean Up by Name',()=>arrangeMac('name'));
       add('Edit Widgets…',widgets.gallery);add('Wallpaper…',to('wallpaper'));line();
       if(style!=='leopard')add('Dark Appearance',()=>setDark(!prefs.dark),'',prefs.dark);
       add('Dock Magnification',()=>{prefs.zoom=!prefs.zoom;persist();resetZoom()},'',prefs.zoom);return
     }
     if(name==='Go'){
       if(f){f.menu(name,add,line);line()}
       add('Applications',launchpad);add('Desktop',go('desktop'));add('Documents',go('documents'));
       add('Downloads',go('downloads'));add('WinDeck',go(''));add('Android Storage',go('shared'));add('Trash',go('recycle'));
       line();add('Go to Folder…',goTo,'⇧⌘G');return
     }
     if(name==='Window'){
       add('Minimize',id?()=>hide(id):null,'⌘M');add(win?.max?'Restore':'Zoom',win?()=>win.cap.querySelector('[title="Maximize or restore"]').click():null);
       add(topId?'Show Desktop':'Restore Windows',topId||places.length?showDesktop:null,'⌘D');
       add('Mission Control',overview);
       if(wins.size)line();
       for(const [k,w] of wins)add(w.cap.querySelector('span')?.textContent||label(k),()=>bring(k),'',k===id);
       return
     }
     add('WinDeck Help',to('help'));add('Keyboard Shortcuts',shortcuts);add('Find Applications',spotlight,'⌘Space');line();add('Credits',to('license'))
   })
 }
 function topButton(name,text,symbol){
    const b=button('',()=>menuFor(name,b),'mac-menu-button mac-menu-'+name,text);
    b.dataset.menu=name;b.append(symbol?sym(symbol):node('span','',text));b.setAttribute('aria-haspopup','menu');b.setAttribute('aria-expanded','false');
    b.onpointerenter=e=>{if(e.pointerType==='mouse'&&shown.startsWith('menu:')&&owner!==b)menuFor(name,b)};
    left.append(b);return b
 }
 topButton('Apple','Apple menu','apple.logo');appButton=topButton('App','Finder');
 for(const name of ['File','Edit','View','Go','Window','Help'])topButton(name,name);
 const compact=button('•••',()=>show('compact',compact,'mac-list',p=>{
   for(const n of left.children){if(n.getBoundingClientRect().width||n===compact)continue;
     row(p,n.textContent,()=>menuFor(n.dataset.menu,compact))
   }
 }),'mac-menu-button mac-compact','More menus');left.append(compact);
 network=glyph('wifi','Wi-Fi',()=>open('wifi'),'mac-net');
 sound=glyph('speaker.wave.2.fill','Sound',()=>open('volume'),'mac-volume');
 const searchBtn=glyph('magnifyingglass','Spotlight',spotlight,'mac-search-button');
 const controlsBtn=glyph('switch.2','Control Center',controlCenter,'mac-control-button');
 clockButton=button('',()=>widgets.center(clockButton),'mac-date','Widget Center');
 clockLabel=node('span','mac-date-label');clockTime=node('span','mac-time');clockButton.append(clockLabel,clockTime);
 status.append(sound,network,searchBtn,controlsBtn,clockButton);
 function system(){
   if(!enabled)return;
   const s=state.system||{};
   network.replaceChildren(sym(s.wifi==='off'?'wifi.slash':'wifi'));
   sound.replaceChildren(sym(s.volume===0?'speaker.slash.fill':'speaker.wave.2.fill'));
   if(shown==='controls')refreshControls();
   widgets.system()
 }
 function tick(){
   if(!enabled||document.hidden)return;
   const now=new Date(),time=now.toLocaleTimeString('en-US',{hour:'numeric',minute:'2-digit'});
   if(clockTime.textContent!==time){
     clockTime.textContent=time;clockLabel.textContent=now.toLocaleDateString('en-US',{weekday:'short',month:'short',day:'numeric'}).replace(/,/g,'');
   }
   for(const n of document.querySelectorAll('.mac-date-icon'))dateIcon(n,now);
   widgets.tick()
 }
 function resetZoom(){
   for(const b of dock.querySelectorAll('button'))b.style.removeProperty('--lift');
   tip.hidden=true
 }
 // Persist local launch identities rather than list indexes. The catalog can arrive after the shell.
 const defaultPins=['browser','widgetMusic','clock','widgetNotes','widgetReminders','linux','store','panel'];
 const fixedDock=new Set(['computer','launchpad','downloads','recycle','mission']);
 const widgetIds=new Set(['widgetNotes','widgetReminders','widgetMusic']);
 prefs.pinned=Array.isArray(stored.pinned)?[...new Set(stored.pinned.filter(k=>typeof k==='string'&&k.length<1024&&!fixedDock.has(k)))].slice(0,32):defaultPins.slice();
 let dockDrag,refreshMatches;
 function identity(id){
   const app=apps.find(a=>a.id===id);
   return app?.path?'win:'+(app.installed?'installed:':'library:')+app.path:id
 }
 function resolvePin(key){
   if(key.startsWith('win:'))return apps.find(a=>identity(a.id)===key)?.id;
   return records.has(key)||widgetIds.has(key)?key:null
 }
 function pinnable(id){
   if(fixedDock.has(id)||isWine(id)||id.startsWith('native:')||id.startsWith('isolated:'))return false;
   return widgetIds.has(id)||id.startsWith('apk:')||id.startsWith('file:')||apps.some(a=>a.id===id)||
     ['browser','clock','panel','library','linux','android','games','notepad','mines','fifteen','store','taskmgr',
      'winefile','personal','lab','tests','help','documents','shared','homefolder','desktop','system','drive','deviceDownloads'].includes(id)
 }
 const dockIndex=id=>prefs.pinned.indexOf(identity(id));
 function togglePin(id){
    const i=dockIndex(id);
    if(i>=0)prefs.pinned.splice(i,1);
    else if(prefs.pinned.length>=32){hint('Remove a Dock item before adding another.');return}
    else if(pinnable(id))prefs.pinned.unshift(identity(id));
    persist();update()
 }
 function dockOption(add,id){
   if(enabled&&pinnable(id))add(dockIndex(id)>=0?'Remove from Dock':'Keep in Dock',()=>togglePin(id))
 }
 function reorder(id,other){
   const a=dockIndex(id),b=dockIndex(other);
   if(a<0||b<0||a===b)return;
   prefs.pinned.splice(b,0,...prefs.pinned.splice(a,1));persist();update()
 }
 function resetDock(){
   prefs.pinned=defaultPins.slice();persist();update()
 }
 function dockItems(){
   const pins=prefs.pinned.map(resolvePin).filter(Boolean);
   const extra=[...wins.keys()].filter(id=>!pins.includes(id)&&!fixedDock.has(id));
   const all=[...pins,...extra];
   // Reserve usable tap areas. Every hidden app remains available in Launchpad or Mission Control.
   const capacity=Math.max(2,Math.floor((innerWidth-45)/(innerWidth<590?42:43))-4);
   if(all.length>capacity){
     const visible=all.slice(0,capacity-1);
     if(topId&&all.includes(topId)&&!visible.includes(topId))visible[visible.length-1]=topId;
     return {ids:['computer','launchpad',...visible,'mission','downloads','recycle'],extra:[]}
   }
   return {ids:['computer','launchpad',...all,'downloads','recycle'],extra}
 }
 function dockMenu(b,id){
   show('dock:'+id,b,'mac-list',p=>{
     const w=wins.get(id);
     row(p,w?'Show '+label(id):'Open '+b.title,()=>launch(id));
     if(id==='computer'){
       row(p,'Open Documents',()=>open('documents'));row(p,'Open Downloads',()=>open('downloads'));
       row(p,'Go to Folder…',goTo)
     }
     if(id==='recycle'&&workspace.full())row(p,'Empty Trash…',workspace.empty);
     if(w){sep(p);row(p,'Minimize',w.el.hidden?null:()=>hide(id));row(p,'Close Window',()=>close(id))}
     if(pinnable(id)){
       sep(p);dockOption((title,fn)=>row(p,title,fn),id);
       const i=dockIndex(id);
       if(i>=0){
         if(i>0)row(p,'Move Left',()=>reorder(id,resolvePin(prefs.pinned[i-1])));
         if(i<prefs.pinned.length-1)row(p,'Move Right',()=>reorder(id,resolvePin(prefs.pinned[i+1])))
       }
     }
     sep(p);row(p,'Add Applications…',launchpad);row(p,'Desktop & Dock…',()=>open('personal'))
   })
 }
 function catalogMenu(id,b){
   if(!pinnable(id))return;
   let t,x,y,used=false;
   const cancel=()=>clearTimeout(t);
   function showOptions(){
     used=true;cancel();
     show('app:'+id,b,'mac-list',p=>{
       row(p,'Open '+label(id),()=>launch(id));dockOption((text,fn)=>row(p,text,fn),id);
       if(id.startsWith('file:'))row(p,'Show Desktop Folder',()=>open('homefolder'));
       if(id.startsWith('apk:'))row(p,'Show in Finder',()=>workspace.androidFolder(id))
     })
   }
   b.oncontextmenu=e=>{e.preventDefault();if(!used)showOptions()};
   b.onpointerdown=e=>{
     used=false;cancel();if(e.button!==0)return;
     x=e.clientX;y=e.clientY;t=setTimeout(()=>{if(b.isConnected){workspace.guardRelease(e);showOptions()}},540)
   };
   b.onpointermove=e=>{if(Math.hypot(e.clientX-x,e.clientY-y)>8)cancel()};
   b.onpointerup=b.onpointercancel=b.onpointerleave=cancel;
   b.addEventListener('click',e=>{if(used)e.stopImmediatePropagation()},true)
 }
 function dockGesture(b,id){
   let held=false;
   b.oncontextmenu=e=>{e.preventDefault();dockDrag?.();if(!held){held=true;dockMenu(b,id)}};
   b.onpointerdown=e=>{
     held=false;if(e.button!==0)return;
     dockDrag?.();resetZoom();
     const {pointerId:pid,clientX:x,clientY:y}=e;
     let moved=false,target=null;
     const hold=setTimeout(()=>{if(!moved&&b.isConnected){workspace.guardRelease(e);end(false);held=true;dockMenu(b,id)}},550);
     b.setPointerCapture(pid);
     function end(commit){
       clearTimeout(hold);dockDrag=null;
       b.onpointermove=b.onpointerup=b.onpointercancel=b.onlostpointercapture=null;
       dock.classList.remove('mac-reorder');b.classList.remove('mac-floating');b.style.transform='';
       target?.classList.remove('mac-drop-before','mac-drop-after');
       if(commit&&moved&&target)reorder(id,target.dataset.app)
     }
     dockDrag=()=>end(false);
     b.onpointermove=m=>{
       if(m.pointerId!==pid)return;
       const dx=m.clientX-x,dy=m.clientY-y;
       if(!moved&&Math.hypot(dx,dy)<7)return;
       clearTimeout(hold);
       if(dockIndex(id)<0)return;
       moved=held=true;dock.classList.add('mac-reorder');b.classList.add('mac-floating');
       b.style.transform='translate('+dx+'px,'+clamp(dy,-24,8)+'px)';
       target?.classList.remove('mac-drop-before','mac-drop-after');target=null;
       let best=Infinity;
       for(const other of dock.querySelectorAll('[data-app]')){
         if(other===b||dockIndex(other.dataset.app)<0)continue;
         const r=other.getBoundingClientRect(),d=Math.abs(r.left+r.width/2-m.clientX);
         if(d<best&&d<r.width*.82){best=d;target=other}
       }
       if(target)target.classList.add(dockIndex(target.dataset.app)<dockIndex(id)?'mac-drop-before':'mac-drop-after')
     };
     b.onpointerup=m=>{if(m.pointerId===pid)end(true)};
     b.onpointercancel=b.onlostpointercapture=dockDrag
   };
   b.onclick=e=>{if(!held||!e.detail)launch(id);held=false}
 }
 function addDock(id,name){
   const b=button('',null,'mac-dock-item',name);
   b.dataset.app=id;b.dataset.initial=name.slice(0,1);
   if(['downloads','recycle'].includes(id))b.dataset.drop=id;
   b.append(id==='launchpad'?art('launchpad','library'):id==='mission'?sym('macwindow.on.rectangle'):icon(id));
   b.onpointerenter=e=>{
     if(e.pointerType!=='mouse'||shown||dockDrag)return;
     const r=b.getBoundingClientRect();tip.textContent=name;tip.hidden=false;
     const x=clamp(r.left+r.width/2,tip.offsetWidth/2+5,innerWidth-tip.offsetWidth/2-5);
     tip.style.left=x+'px';tip.style.bottom=(innerHeight-r.top+(prefs.zoom?24:6))+'px'
   };
   b.onpointerleave=()=>{tip.hidden=true};dockGesture(b,id);dock.append(b)
 }
 dock.onpointermove=e=>{
   if(e.pointerType!=='mouse'||dockDrag||!prefs.zoom||shown||innerWidth<600||matchMedia('(prefers-reduced-motion: reduce)').matches)return;
   for(const b of dock.querySelectorAll('button')){
     const r=b.getBoundingClientRect(),distance=Math.abs(r.left+r.width/2-e.clientX);
     b.style.setProperty('--lift',(1+.27*Math.max(0,1-distance/(r.width*1.8))**2).toFixed(3))
   }
 };
 dock.onpointerleave=resetZoom;
 dock.onwheel=e=>{if(dock.scrollWidth>dock.clientWidth){e.preventDefault();dock.scrollLeft+=e.deltaY||e.deltaX}};
 function styleTitles(){
   for(const id of ['panel','personal','browser','library']){
     const w=wins.get(id);
     if(w)w.cap.querySelector('span').textContent=enabled?label(id):look(id).name
   }
 }
 function settingArt(key){
   if(!enabled||style==='leopard')return null;
   const map={wifi:['wifi','#007aff'],volume:['speaker.wave.2.fill','#fa364c'],display:['display','#147efb'],
     wallpaper:['photo.fill','#10aa7b'],storage:['internaldrive.fill','#647081'],bluetooth:['network','#007aff']};
   if(!Object.hasOwn(map,key))return null;
   const [icon,color]=map[key],b=box('i','mac-setting-symbol',sym(icon));
   b.style.setProperty('--symbol-color',color);return b
 }
 function settings(root,go,id){
   const nav=node('aside','mac-settings-side');
   function group(title){nav.append(node('small','',title))}
   function dest(key,name,icon,fn){
     const b=button('',fn||(()=>go(key)),'mac-pref-item',name);
     b.dataset.setting=key;b.append(sym(icon),node('span','',name));nav.append(b);
     if(id===key)b.setAttribute('aria-current','page')
   }
   group('System Settings');
   dest('panel','Overview','square.grid.2x2');dest('wifi','Wi-Fi','wifi');
   dest('bluetooth','Bluetooth','network');dest('volume','Sound','speaker.wave.2.fill');
   group('Desktop');
   dest('personal','Appearance','circle.lefthalf.filled',()=>open('personal'));
   dest('wallpaper','Wallpaper','photo.fill',()=>open('wallpaper'));
   dest('display','Display','display');dest('widgets','Widgets','rectangle.3.group',widgets.gallery);
   group('WinDeck');
   dest('storage','Storage','internaldrive.fill');dest('settings','General','gearshape.fill');
   dest('about','About','info.circle.fill',about);
   root.append(nav)
 }
 function update(){
   if(!enabled)return;
   styleTitles();
   const app=currentApp();appButton.firstChild.textContent=app;
   appButton.title=app;appButton.ariaLabel=app;
   const {ids,extra}=dockItems();
   const key=JSON.stringify([ids.map(k=>[k,label(k),look(k).icon]),workspace.full()]);
   if(key!==dockKey){
     dockKey=key;dockDrag?.();resetZoom();
     if(shown.startsWith('dock:'))closePop();
     dock.replaceChildren();
     for(const id of ids){
       if(id==='downloads'||id===extra[0])dock.append(node('span','mac-divider'));
       addDock(id,id==='launchpad'?'Launchpad':label(id))
     }
     dock.style.setProperty('--n',ids.length);
   }
   for(const b of dock.querySelectorAll('button')){
     const id=b.dataset.app;
     b.classList.toggle('running',wins.has(id));b.classList.toggle('is-active',topId===id);
     b.classList.toggle('wd-attention',topId!==id&&!!wins.get(id)?.attention)
   }
   if(shown==='overview')renderOverview(pop);
   widgets.system()
 }
 function fileOptions(add,item){
   if(!enabled||item.root||item.locked||item.token)return;
   if(!item.dir&&/\.(jpe?g|png|webp|bmp|gif|heic|heif|avif|mp3|wav|aac|m4a|ogg|flac|opus)$/i.test(item.name))add('Quick Look',()=>workspace.openMedia(item));
   if(item.writable)add('Compress…',()=>workspace.operation('zip',item),'archive')
 }
 function catalogChanged(){if(!enabled)return;update();if(refreshMatches)refreshMatches()}
 function goTo(){
   const f=currentFinder();
   if(f){f.address();return}
   closePop();
   if(wins.has('computer'))bring('computer');else open('computer');
   finderApi?.address()
 }
 function appIds(all){
   const base=['computer','browser','clock','widgetNotes','widgetReminders','widgetMusic','store','panel','personal','wallpaper','library','linux',
    'lab','android','games','notepad','taskmgr','winefile','desktop','mines','fifteen','help','tests'];
   const other=all?[...workspace.fileKeys(),...Object.keys(cfg.items).filter(k=>k!=='engine'||state.old),'drivers','configure']:[];
   return [...new Set([...base,...apps.map(a=>a.id),...workspace.androidKeys(),...other])].filter(id=>
     records.has(id)||widgetIds.has(id))
 }
 function detail(id){
   return id==='widgetMusic'?'Music folder and playback':id==='widgetNotes'?'Quick note':id==='widgetReminders'?'Local checklist':id==='browser'?'Android WebView':look(id).detail||''
 }
 function launcherPanel(grid){
   const sheet=grid?'launchpad':'spotlight';
   show(sheet,grid?dock.querySelector('[data-app="launchpad"]'):searchBtn,grid?'mac-launchpad':'mac-spotlight',p=>{
     const q=node('input'),list=node('div','mac-matches'),header=box('div','mac-lookup',sym('magnifyingglass'),q);
     q.type='search';q.placeholder=grid?'Search applications':'Spotlight Search';q.setAttribute('aria-label',q.placeholder);
     q.autocomplete='off';q.dataset.autofocus='';q.spellcheck=false;
     const close=button('×',closePop,'mac-done','Close');header.append(close);p.append(header,list);
     let focus=0;
     function mark(n){
       const buttons=list.querySelectorAll('button');if(!buttons.length)return;
       list.querySelector('.mac-hit')?.classList.remove('mac-hit');
       focus=(n+buttons.length)%buttons.length;const target=buttons[focus];
       target.classList.add('mac-hit');target.scrollIntoView({block:'nearest'})
     }
     function render(){
       const phrase=q.value.toLocaleLowerCase().trim(),entries=appIds(!grid);
       const result=[];
       for(const id of entries){
         const name=label(id),subtitle=detail(id);
         if(phrase&&!(name+' '+subtitle+' '+look(id).name).toLowerCase().includes(phrase))continue;
         result.push({name,subtitle,id,fn:()=>launch(id)})
       }
       if(!grid&&phrase){
         const f=currentFinder(),ls=f?.state();
         if(ls?.listing&&!ls.pending&&!ls.overlay&&!ls.trash){
           for(const a of ls.listing.items.filter(v=>v.name.toLowerCase().includes(phrase)).slice(0,40)){
             result.push({name:a.name,subtitle:'In '+f.title(ls.path),image:a.dir?'folder':'text',fn:()=>{
               if(f.alive()&&f.state().listing===ls.listing){closePop();f.reveal(a)}
               else{closePop();hint('The folder has changed. Search again.')}
             }})
           }
         }
       }
       if(phrase)result.sort((a,b)=>Number(b.name.toLowerCase().startsWith(phrase))-Number(a.name.toLowerCase().startsWith(phrase)));
       list.replaceChildren();focus=0;list.scrollTop=0;
       for(const {id,image,name,subtitle,fn} of result.slice(0,grid?500:80)){
         const b=button('',fn,'mac-match',name);
         const text=node('span','',name);if(!grid)text.append(node('small','',subtitle));
         const imageEl=image?art(image):icon(id);
         if(imageEl.tagName==='IMG'&&list.children.length>=24)imageEl.loading='lazy';
         if(id)catalogMenu(id,b);b.append(imageEl,text);list.append(b)
       }
       if(!result.length)list.append(node('div','mac-empty','No matches'));
       if(!grid&&result.length)mark(0)
     }
     refreshMatches=render;q.oninput=render;
     q.onkeydown=e=>{
       if(e.isComposing)return;
       if(e.key==='Enter'){list.querySelectorAll('button')[focus]?.click()}
       else if(e.key==='ArrowDown'||e.key==='ArrowUp')mark(focus+(e.key==='ArrowDown'?1:-1));
       else return;
       e.preventDefault();e.stopPropagation()
     };
     render()
   })
 }
 function spotlight(){launcherPanel(false)}
 function launchpad(){launcherPanel(true)}
 function renderOverview(p){
   p.replaceChildren(node('h2','','Mission Control'));
   const cards=node('div','mac-cards');
   for(const [id,w] of wins){
     const b=button('',()=>{closePop();bring(id)},'mac-card',label(id));
     b.append(icon(id),node('b','',w.cap.querySelector('span')?.textContent||label(id)),node('small','',w.el.hidden?'Minimized':label(id)));cards.append(b)
   }
   const desktop=button('',showDesktop,'mac-card','Desktop');desktop.append(art('desktop','folder'),node('b','','Desktop'));cards.append(desktop);
   p.append(cards,button('Done',closePop,'mac-pill'))
 }
 function overview(){show('overview',null,'mac-overview',renderOverview)}
 function shortcuts(){
   show('shortcuts',null,'mac-small mac-info',p=>{
     p.append(node('h2','','Keyboard Shortcuts'));
     for(const [name,key] of [['Spotlight','⌘ Space'],['Applications','⌘ ⇧ A'],['Show Desktop','⌘ D'],['Go to Folder','⌘ ⇧ G'],
       ['Quick Look in Finder','Space'],['Find in Folder','⌘ F'],['New Folder','⌘ ⇧ N'],['Minimize Window','⌘ M'],
       ['Close Window','⌘ W'],['Dismiss a menu','Esc']])p.append(box('div','mac-pair',node('span','',name),node('b','',key)));
     p.append(node('p','','Ctrl can replace ⌘ where the host allows it.'),button('Done',closePop,'mac-pill'))
   })
 }
 function about(){
   show('about',null,'mac-small mac-info mac-about',p=>{
     p.append(art('finder','computer'),node('h2','','WinDeck'),node('p','','Version 1.7.3 · '+(winClassic.options.find(x=>x[0]===winClassic.current())?.[1]||'macOS')),node('p','','Finder uses WinDeck folders. Programs and device services run through the existing Android and Wine hosts.'),
       button('Credits…',()=>open('license'),'mac-pill'),button('Done',closePop,'mac-pill'))
   })
 }
 function controlCenter(){
   show('controls',controlsBtn,'mac-controls',p=>{
     function tile(key,title,symbol,fn){
       const b=button('',fn,'mac-cc-tile',title);b.dataset.control=key;
       b.append(sym(symbol),box('span','',node('b','',title),node('small')));p.append(b)
     }
     tile('wifi','Wi-Fi','wifi',()=>open('wifi'));tile('audio','Sound','speaker.wave.2.fill',()=>open('volume'));
     if(style!=='leopard')tile('dark','Appearance','circle.lefthalf.filled',()=>setDark(!prefs.dark));
     else tile('wallpaper','Wallpaper','photo.fill',()=>open('wallpaper'));
     tile('widgets','Widgets','rectangle.3.group',widgets.gallery);
     for(const [key,title,symbol] of [['brightness','Display','sun.max'],['volume','Sound','speaker.wave.2.fill']]){
       const track=node('input');track.type='range';track.dataset.slider=key;track.setAttribute('aria-label',title);
       const amount=node('span');
       track.oninput=()=>{amount.textContent=Math.round(100*(+track.value-+track.min)/Math.max(1,+track.max-+track.min))+'%'};
       track.onchange=()=>{if(track.disabled)return;
         if(key==='volume')window.deskCues?.volume(track.value);
         call('setting',key+'='+track.value)};
       p.append(box('div','mac-slider',box('div','',button(title,()=>open(key==='volume'?'volume':'display')),amount),box('label','',sym(symbol),track)))
     }
     p.append(button('System Settings…',()=>open('panel'),'mac-link'),button('Show Desktop',showDesktop,'mac-link'));refreshControls();call('readControls')
   })
 }
 function refreshControls(){
   const s=state.system||{};
   for(const b of pop.querySelectorAll('[data-control]')){
     const k=b.dataset.control,ok=s.volumeMax>0&&Number.isFinite(s.volume);
     const v={wifi:({on:'On',off:'Off',connected:'Connected',offline:'Offline'})[s.wifi]||'Network settings',
       audio:ok?Math.round(100*s.volume/s.volumeMax)+'%':'Audio settings',dark:prefs.dark?'Dark':'Light',widgets:'Edit Widgets…',wallpaper:'Desktop'}[k];
     b.querySelector('small').textContent=v;
     b.classList.toggle('checked',k==='wifi'&&['on','connected'].includes(s.wifi)||k==='audio'&&ok&&s.volume>0||k==='dark'&&prefs.dark)
   }
   for(const input of pop.querySelectorAll('[data-slider]')){
     const key=input.dataset.slider,a=key==='volume';
     input.min=a?s.volumeMin||0:1;input.max=a?Math.max(1,s.volumeMax||0):100;
     const ok=Number.isFinite(s[key])&&s[key]>=0&&(!a||s.volumeMax>+input.min);
     input.disabled=!ok||(a?s.volumeFixed!==false:!s.brightnessScope);
     if(!input.matches(':active'))input.value=ok?s[key]:input.min;
     if(ok)input.oninput();
     else input.closest('.mac-slider').querySelector('span').textContent='Unavailable'
   }
 }
 function key(e){
   if(!enabled||e.defaultPrevented||e.isComposing||workspace.overlay()||!ctx.hidden)return;
   const k=e.key.toLowerCase(),mod=e.metaKey||e.ctrlKey,editing=e.target?.matches?.('input,textarea,[contenteditable=true]');
   if(k==='escape'&&shown){back()}
   else if(shown==='shortcuts'||shown==='about'||shown.startsWith('widget-edit:'))return;
   else if(shown.startsWith('menu:')||shown.startsWith('dock:')||shown==='compact'){
     if(k==='arrowdown'||k==='arrowup'){
       const items=[...pop.querySelectorAll('button:not(:disabled)')];if(!items.length)return;
       const n=items.indexOf(document.activeElement),delta=k==='arrowdown'?1:-1;
       items[n===-1?(delta>0?0:items.length-1):(n+delta+items.length)%items.length].focus()
     }else if((k==='arrowright'||k==='arrowleft')&&left.contains(owner)){
       const all=[...left.children].filter(b=>b.offsetWidth);
       all[(all.indexOf(owner)+(k==='arrowright'?1:-1)+all.length)%all.length].click()
     }else return
   }else if(mod&&k===' ')spotlight();
   else if(editing||shown||currentFinder()?.state().overlay)return;
   else if(mod&&k==='d')showDesktop();
   else if(mod&&k==='a'&&e.shiftKey)launchpad();
   else if(mod&&k==='g'&&e.shiftKey)goTo();
   else if(mod&&(k==='m'||k==='h')&&topId)hide(topId);
   else if(mod&&k==='w'&&topId)close(topId);
   else if(k==='f3'&&!mod)overview();
   else if(currentFinder()?.key(e)){}
   else return;
   e.preventDefault();e.stopPropagation()
 }
 document.addEventListener('keydown',key,true);
 let ticker=0;
 function onVisibility(){
   clearInterval(ticker);ticker=0;
   if(enabled&&!document.hidden){tick();ticker=setInterval(tick,1000)}
 }
 document.addEventListener('visibilitychange',onVisibility);
 window.addEventListener('resize',()=>{
   if(!enabled)return;
   if(shown&&!shown.startsWith('widget-edit:')&&!(pop.contains(document.activeElement)&&document.activeElement.matches('input,textarea')))closePop();
   resetZoom();widgets.layout();desktop();update()
 });
 function sync(mode){
   enabled=mode.startsWith('mac');style=enabled?mode.slice(4)||'tahoe':'tahoe';
   if(enabled)body.dataset.macStyle=style;else delete body.dataset.macStyle;
   dockKey='';body.classList.toggle('wd-mac',enabled);body.classList.toggle('mac-no-icons',enabled&&!prefs.icons);
   if(!enabled){
     dockKey='';body.classList.remove('mac-dark');
     for(const k of ['--mac-wall','--mac-icon','--mac-zone'])body.style.removeProperty(k);
     dockDrag?.();dismiss();resetZoom();widgets.unmount();finderApi?.detach();
     releaseStrip();for(const n of [top,dock,pop,tip,strip])n.remove()
   }else{
     body.append(top,strip,dock,tip);menu.append(pop);applyScale();applyLook();update();widgets.mount();system();finderApi?.update()
   }
   styleTitles();control.restyle?.();onVisibility()
 }
 return {active,sync,update,system,dismiss,back,launchpad,blank,personal,keys,positions:()=>prefs.positions,
    move,finder,location,settings,settingArt,dockOption,catalogChanged,fileOptions,watchPhoto:photos.watch,photo:photos.accept,cancelPhoto:photos.cancel}
})();
