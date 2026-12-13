'use strict';
const $=s=>document.getElementById(s), cfg=JSON.parse(Desk.manifest());
const call=(k,v='')=>Desk.act(k,String(v)), wins=new Map(), records=new Map();
let state={},started=false,apps=[],discovered=[],topId='',z=3,framed=-1,places=[],gesture=null,lastRect='';
const windowsEl=$('windows'), icons=$('icons'),menu=$('startmenu'),ctx=$('context'),screenEl=$('screen');
const clamp=(x,a,b)=>Math.max(a,Math.min(x,b));
function node(tag,cls='',text=''){let a=document.createElement(tag);if(cls)a.className=cls;if(text)a.textContent=text;return a}
function pic(key){if(key==='recycle'&&window.workspace?.full())key='recycleFull';let i=node('img');i.src='icons/'+key+'.png';i.alt='';return i}
function button(txt,fn,cls='',title=''){let b=node('button',cls,txt);b.type='button';if(title){b.title=title;b.ariaLabel=title}b.onclick=fn;return b}
function box(tag,cls,...children){let n=node(tag,cls);n.append(...children);return n}
function metric(s){return parseInt(getComputedStyle(document.body).getPropertyValue(s))}
function bounds(){return [screenEl.clientWidth,screenEl.clientHeight]}
function register(id,name,icon,detail,action){records.set(id,{id,name,icon,detail,action})}
for(const [k,v] of Object.entries(cfg.items))register(k,...v);
register('sarek','Direct3D translation','settings','DXVK 1.10.3 or Sarek 1.14.1','sarek');
register('turnip','Vulkan driver','monitor','System or Turnip 26.3.1 · Adreno','turnip');
register('drivers','Graphics drivers','monitor','Import a trusted driver ZIP','drivers');
register('configure','Workspace options','settings','Graphics driver and settings','configure');
let active='guest',stamp=0;
// A late map belongs to the guest, but the desktop owns user focus.
// A newer click, foreground change or Show Desktop cancels the old request.
let wineFocusUntil=0,wineFocusJob=0;
function releaseWineFocus(){wineFocusUntil=wineFocusJob=0}
for(const type of ['pointerdown','keydown','visibilitychange','wheel'])
   document.addEventListener(type,releaseWineFocus,{capture:true,passive:true});
window.addEventListener('blur',releaseWineFocus);
function workspaceOpened([job,foreground]){
 const w=wins.get(active);
 if(!job||!state.guest||state.target||!w||w.opening||w.xid||
    !pendingLaunches.some(row=>row[0]===job&&row[2]))return;
 const reveal=job===wineFocusJob&&foreground&&wineFocusUntil>performance.now()&&
   !document.hidden&&ctx.hidden&&menu.hidden&&!workspace.overlay();
 if(job===wineFocusJob)releaseWineFocus();
 if(topId===active&&!w.el.hidden)return;
 if(reveal)restore();
 else {w.attention=true;tasks()}
}
const isWine=id=>id==='guest'||id.startsWith('wine_');
register('guest','Windows','monitor','','guest');
register('lab','Compatibility Lab','app','Run iOS and Mac samples locally');
register('clock','Calendar','calendar','Date and time');
const storeIds=[];
for(const [key,name,icon,detail] of cfg.downloads){storeIds.push('get_'+key);register('get_'+key,name,icon,detail,'get')}
function look(id){return records.get(id)||records.get('guest')}
function idForTarget(t){if(!t)return 'desktop';if(t.endsWith('/notepad.exe'))return 'notepad';if(t.endsWith('/winefile.exe'))return 'winefile';
 return ({'Puzzles/Fifteen.exe':'fifteen','Puzzles/Mines.exe':'mines','Bench/Orbit.exe':'orbit','Bench/D3D11.exe':'shader'})[t]||apps.find(x=>x.path===t)?.id||''}
function title(){let f=wins.get(active);if(f?.liveTitle)return f.liveTitle;let a=idForTarget(state.target||'');return a?look(a):{icon:'app',name:(state.target||'Windows').split('/').pop()}}
function hint(text){if(text)window.deskDialogs?.warn(look(topId)?.name&&topId?look(topId).name:'Desktop',text)}
function mobile(){return innerWidth<590||innerHeight<459}
function closePop(){window.win11?.dismiss();window.macShell?.dismiss();workspace.clearFly();menu.hidden=ctx.hidden=true;$('start').classList.remove('on');frame()}
const toolIds=new Set(['linuxapps','sharedfiles','linuxlite','linuxxl','linuxdeb','linuxtouch','linuxink','linuxbreakout']);
let toolRect='';
let androidRect='',folder='',category='panel',browserRect='',downloadPanel=false;
function open(id){
 closePop();
 const a=records.get(id);if(!a)return;
 if(isWine(id)){bring(id);return}
 if(id.startsWith('file:')){workspace.open(id);return}
 if(id.startsWith('program:')){programShelf.open(id);return}
 if(id.startsWith('apk:')){call('androidLaunch',id.substring(4));return}
 if(id==='android'){spawn(id);call('androidApps');return}
 if(id==='androidspace'){spawn(id);call('playCheck');return}
 if(id==='googleplay'){call('playOpen');return}
 if(['computer','downloads','documents','shared','drive','recycle','system','homefolder','deviceDownloads'].includes(id)){
    folder=({downloads:'downloads',deviceDownloads:'shared/Download',homefolder:'desktop',system:'system',documents:'documents',shared:'shared',drive:'library',recycle:'recycle'})[id]||'';
    const w=wins.get('computer');if(w){bring('computer');explorer.mount(w.client,folder)}else spawn('computer');return
 }
 if(['panel','settings','volume','wifi','bluetooth','storage','display'].includes(id)){
    category=id==='settings'?'panel':id;const w=wins.get('panel');if(w){bring('panel');control.mount(w.client,category)}else spawn('panel');return
 }
 if(id==='calendar'){spawn('clock');return}
 if(state.guest&&a.action==='run'){
    let existing=[...wins.values()].find(w=>w.app===id);
    if(existing){bring(existing.id);return}
    if(wins.get(active)?.opening && id===idForTarget(state.target)){restore();return}
 }
 if(!a.action){spawn(id);return}
 switch(a.action){
 case 'run':call('run',id);break;
 case 'get':{let found=apps.find(x=>x.name===a.name);if(found){open(found.id);return}call('get',id.slice(4));break}
 default:call(a.action);
 }
}
function item(id,small=false){let a=look(id),b=button('',()=>open(id),'item',a.name);
 let label=node('span','',a.name);if(!small)label.append(node('small','',a.action==='get'&&apps.some(v=>v.name===a.name)?'Open · In your library':a.detail));
 const art=pic(a.icon);
 if(id.startsWith('apk:')&&workspace.hostIcon?.(id)){
   art.loading='lazy';art.decoding='async';art.src='appicon/'+id.slice(4)
 }
 b.append(art,label);if(workspace.launcher(b,id))return b;
 let hold,x,y,consumed=false;
 b.onpointerdown=e=>{if(e.button!==0)return;consumed=false;x=e.clientX;y=e.clientY;clearTimeout(hold);
   hold=setTimeout(()=>{if(b.isConnected){consumed=true;context(e,id)}},520)};
 b.onpointermove=e=>{if(Math.hypot(e.clientX-x,e.clientY-y)>9)clearTimeout(hold)};
 b.onpointerup=b.onpointercancel=b.onlostpointercapture=()=>clearTimeout(hold);
 b.oncontextmenu=e=>{clearTimeout(hold);consumed=true;context(e,id)};
 b.onclick=()=>{if(!consumed)open(id);consumed=false};return b}
function items(ids){let list=node('div','list');for(let id of ids)if(records.has(id))list.append(item(id));return list}
function ribbon(ids){let r=node('div','ribbon');for(let id of ids)r.append(button(look(id).name,()=>open(id)));return r}
function page(head,sub=''){let n=node('div','page');n.append(node('h2','',head));if(sub)n.append(node('p','',sub));return n}
function content(id,client){
 if(id==='lab'||id.startsWith('lab_')){compatibilityLab.mount(client,id);return}
 if(id==='media'){deskMedia.mount(client);return}
 if(id==='jobs'){deskJobs.render(client);return}
 if(id==='ipa'){deskIos.mount(client);return}
 if(id.startsWith('ios:')){client.classList.add('browse');client.append(pic('app'),node('span','',look(id).name));return}
 if(id.startsWith('isolated:')){
    client.append(page(look(id).name,'Isolated Android session in WinDeck'));return
 }
 if(id.startsWith('native:')){
   const p=page(look(id).name,'Connecting to an independent Android display…');
   p.append(node('p','','Waiting for the Android display. You can minimize this window while it connects.'));
   client.append(p);return
 }
 let names=apps.map(a=>a.id),gameIds=apps.filter(a=>['arena','games','powder'].includes(look(a.id).icon)).map(a=>a.id);
 let p;
 switch(id){
 case 'computer':explorer.mount(client,folder);break;
 case 'browser':client.classList.add('browse');client.append(pic('browser'),node('span','','Internet Explorer'));break;
 case 'androidspace':workspace.space(client);break;
 case 'android':workspace.android(client);break;
 case 'sharedfiles':
 case 'linuxink':case 'linuxbreakout':case 'linuxtouch':case 'linuxdeb':case 'linuxxl':case 'linuxlite':case 'linuxapps':client.classList.add('browse');client.append(pic(look(id).icon),node('span','',look(id).name));break;
 case 'linux':workspace.linux(client);break;
 case 'library':programShelf.mount(client,names);break;
 case 'games':client.append(ribbon(['store','downloads','profile']),items([...gameIds,'fifteen','mines','linuxbreakout',...storeIds.slice(3).filter(k=>!apps.some(x=>x.name===look(k).name))]));break;
 case 'store':p=page('Get apps and games','Use the browser for any platform. Open a saved file in Downloads to choose an application.');
 p.append(items(['browser','downloads','deviceDownloads','library']),node('hr'),node('h3','','Android'),items(['googleplay','androidspace']),node('h3','','iOS, Linux and macOS'),items(['lab','linuxapps','linuxxl','linuxtouch']),node('h3','','Windows downloads'),items(storeIds));client.append(p);break;
 case 'tests':p=page('Graphics and performance', (state.box?'Proton · Box64':'Proton · FEX')+'   /   Android Vulkan '+state.api+'   /   '+state.profile+'   /   '+state.driver+'   /   '+(state.box&&state.sarek?'Sarek 1.14.1':'DXVK 1.10.3'));p.append(items(['orbit','shader','reports','profile',...(state.old?['turnip']:[]),...(state.box?['sarek']:[]),'drivers','configure']),node('p','','Graphics drivers run inside WinDeck. Only install a compatible package from a source you trust. Choose System in Workspace options to revert.'));client.append(p);break;
 case 'panel':control.mount(client,category);break;
 case 'wallpaper':desktopWall.mount(client);break;
 case 'personal':
 p=page('Change the look of your desktop','Select a theme. Your programs and files will stay in place.');
 let themes=node('div','themes');if(window.luna)luna.picker(themes);else for(let [key,txt] of [['aero','Aero'],['meadow','XP · Meadow']]){
 let b=button(txt,()=>call('theme',key),state.skin===key?'chosen':'');let img=node('img');img.src=key==='aero'?'aero.jpg':'meadow.svg';img.alt=txt;b.prepend(img);themes.append(b)}
 if(window.win11?.personal(p,themes)||window.macShell?.personal(p,themes)){client.append(p);break}
 p.append(themes,node('h3','','Desktop'),button('Wallpaper',()=>open('wallpaper'),'plain'),button('Arrange icons automatically',arrange,'plain'));
 const barOption=node('input');barOption.type='checkbox';barOption.disabled=state.skin!=='aero';barOption.checked=state.nativeBar===true;
 barOption.onchange=()=>call('nativeBar',barOption.checked?'1':'0');
 p.append(node('h3','','Taskbar'),box('label','bar-setting',barOption,node('span','','Use the native Aero desktop and taskbar')),
    node('p','',state.skin!=='aero'?'This theme uses its own taskbar.':'The taskbar changes now. The desktop changes the next time you open WinDeck.'));
 client.append(p);break;
 case 'clock':
 {let now=new Date();p=page(now.toLocaleDateString('en-US',{weekday:'long',month:'long',year:'numeric',day:'numeric'}));let table=node('div');table.style.cssText='display:grid;grid-template-columns:repeat(7,1fr);text-align:center;gap:5px';
 let y=now.getFullYear(),m=now.getMonth(),start=new Date(y,m,1).getDay(),end=new Date(y,m+1,0).getDate();
 for(let name of ['Su','Mo','Tu','We','Th','Fr','Sa'])table.append(node('b','',name));for(let i=0;i<start;i++)table.append(node('span'));
 for(let d=1;d<=end;d++){let n=node('span','',String(d));n.style.padding='6px 2px';if(d===now.getDate())n.style.cssText+=';background:#136acc;color:white;border-radius:3px';table.append(n)}
 p.append(table,node('hr'),node('p','',now.toLocaleTimeString('en-US',{timeStyle:'short'})+'  ·  '+Intl.DateTimeFormat().resolvedOptions().timeZone));client.append(p);break}
 case 'help':
 p=page('WinDeck 1.7.3','This desktop runs Windows programs locally through Wine. Android remains in control of files, Wi-Fi and device settings.');
 for(let text of ['Tap to open. Hold an icon to see its menu, then slide to drag it. Drag items out of the Recycle Bin to restore them. Hold the wallpaper to change themes.',
 'Open Downloads, then double-click a trusted EXE or MSI. Hold a ZIP file and choose Extract all. APK files offer an isolated WinDeck trial or the tablet installer. Use Android Apps to launch installed applications.',
 'Drag a title to move a window. Pinch anywhere on a floating window or drag an edge or corner to resize. Tap a taskbar button to hide or restore it. Windows apps share one workspace. Save before ending the session.',
 'Minimize a starting program to keep using the desktop. Close cancels its launch. Once the program opens, Close asks just that window to quit. Tap the top-left app icon for full screen and Android Back to return.',
 'Compatibility Lab opens four independent test windows. Hold a trusted .app folder or .macho file in Explorer to inspect it before running. The iOS examples use a limited set of APIs.',
 'Internet Explorer uses Android WebView. Use Control Panel to adjust volume and brightness. Shut down closes only WinDeck.'])p.append(node('p','',text));p.append(items(['license','tests']));client.append(p);break;
 }
}
function redraw(id){let w=wins.get(id);if(!w||isWine(id))return;let t=w.client.scrollTop;w.client.replaceChildren();content(id,w.client);w.client.scrollTop=t}
function readRect(w){
 if(w.max)return [0,0,...bounds()];
 return w.rect.slice();
}
// An opening guest still contains a Web progress card. Keep preview-only
// moves local. Normal placement, release, cancel and ready always publish.
function localLaunchPreview(w){
 return w.opening&&!w.xid&&w.id===active&&topId===active&&!w.el.hidden&&
    !w.moving&&w.el.classList.contains('dragging')
}
// A minimize or a session ending can precede the platform pointer-up.
// Release the launch preview while it is still visible and in the window map.
function finishLaunchPreview(w){
 if(!w?.opening||w.xid)return;
 if(resizeStart?.id===w.id)resizeWindow([w.id,resizeStart.edge,3]);
 w.endDrag?.(false)
}
function place(w,preview=false){
 w.el.classList.toggle('maximized',!!w.max);
 let [W,H]=bounds(),r=readRect(w);
 // Guest client metrics fluctuate before and after native decorations are
 // removed. Fit each report to the last requested slot, not the prior fit.
 // Moving, resizing, tiling and snapping each provide a new rectangle.
 if(w.xid&&!w.max&&!w.whole){
    if(w.fitted===w.rect&&w.slot)r=w.slot.slice();
    else w.slot=r.slice();
 }
 // Shared with resizeWindow and DeskSheetGeometry. A guest's layout
 // constraints apply to the backing surface, never to its desktop frame.
 r[2]=clamp(r[2],Math.min(104,W),W);r[3]=clamp(r[3],Math.min(82,H),H);
 r[0]=clamp(r[0],0,W-r[2]);r[1]=clamp(r[1],0,H-r[3]);
 if(w.aspect && !w.whole){
 const style=getComputedStyle(w.el),dx=parseFloat(style.paddingLeft)+parseFloat(style.paddingRight),dy=metric('--cap')+parseFloat(style.paddingBottom);
 let wid=Math.min(r[2]-dx,(r[3]-dy)*w.aspect),ht=wid/w.aspect;
 // A launch card may have reached 104 x 82 before the app reports its ratio.
 // Fit the smallest valid frame about the same centre, including at screen edges.
 const minW=Math.min(104,W),minH=Math.min(82,H);
 if(wid+dx<minW||ht+dy<minH){
    const required=Math.max((minW-dx)/w.aspect,minH-dy);
    ht=Math.min(required,H-dy,(W-dx)/w.aspect);
    wid=ht*w.aspect;
 }
 const outerW=clamp(wid+dx,minW,W),outerH=clamp(ht+dy,minH,H);
 r=[clamp(r[0]+(r[2]-outerW)/2,0,W-outerW),clamp(r[1]+(r[3]-outerH)/2,0,H-outerH),outerW,outerH];
 }
 w.el.classList.toggle('narrow',r[2]<215);
 w.el.classList.toggle('tiny',r[2]<148);
 if(w.id&&!w.aspect&&!isWine(w.id)&&!toolIds.has(w.id)&&!w.id.startsWith('native:')&&
    !w.id.startsWith('isolated:')&&w.id!=='browser'&&w.id!=='media'){
   const height=r[3]-metric('--cap')-7;
   const scale=Math.min(1,Math.max(.16,Math.min((r[2]-12)/355,height/186)));
   w.client.style.zoom=scale===1?'':String(scale);
 }
 if(!w.max){
    w.rect=r;
    w.fitted=w.xid&&!w.whole?r:null;
 }
 ['left','top','width','height'].forEach((p,i)=>w.el.style[p]=Math.round(r[i])+'px');
 if(!preview)frame();
}
let hitMap='',resizeStart,inFullScreen=false;
function publishFrames(pop){
 const q=devicePixelRatio||1;
 const list=[...wins.values()].filter(w=>!w.el.hidden).sort((a,b)=>b.z-a.z);
 const out=[q];
 if(!pop&&!list[0]?.el.classList.contains('full'))for(const w of list){
    const r=w.el.getBoundingClientRect();
    const row=[w.id,Math.round(r.left*q),Math.round(r.top*q),Math.round(r.right*q),Math.round(r.bottom*q),w.max];
    // Android needs only the active local window's caption and padding.
    // The other rows retain the Wine / Android gesture protocol.
    if(out.length===1&&!w.max&&!w.aspect&&!isWine(w.id)&&w.id!=='media'&&
       !w.id.startsWith('native:')&&!w.id.startsWith('isolated:')&&w.cap?.querySelector){
       const c=w.client.getBoundingClientRect(),controls=w.cap.querySelector('.controls')?.getBoundingClientRect();
       if(controls&&c.width>0&&c.height>0){
           const screen=screenEl.getBoundingClientRect(),onLeft=controls.left+controls.right<r.left+r.right;
           const tabs=w.el.classList.contains('w11-explorer')?w.cap.querySelector('.w11-tabs')?.getBoundingClientRect():null;
           const hitLeft=onLeft?controls.right-r.left+1:Math.max(c.left,tabs?.width?tabs.right+1:c.left)-r.left;
           const hitRight=onLeft?r.right-c.right:r.right-controls.left+1;
           row.push([screen.bottom,hitLeft,hitRight,c.left-r.left,c.top-r.top,r.right-c.right,r.bottom-c.bottom,
              screen.top].map(v=>Math.max(0,Math.round(v*q))));
       }
    }
    // An inactive Wine frame forwards only a short tap on an actual
    // preview. The host checks its generation, focus and physical bounds.
    if(w.xid&&w.tapOwner&&!w.dialog&&!w.whole&&!w.moving&&!w.endDrag){
       const front=w.id===active&&w.id===topId;
       if(front||w.client.querySelector('img[src^="preview/"]')){
          const c=w.client.getBoundingClientRect();
          row.push([w.xid,w.tapOwner,Math.round(c.left*q),Math.round(c.top*q),
            Math.round(c.width*q),Math.round(c.height*q),w.tapWidth,w.tapHeight,front?0:1])
       }
    }
    out.push(row);
 }
 const text=JSON.stringify(out);if(text!==hitMap){hitMap=text;Desk.frames(text)}
}
// Distances are measured in screen space. Anchor an opposite edge or the fingers' centroid.
// Keep the Wine client aspect fixed while leaving its title and padding unscaled.
let movingSeq=0;
function signalMotion(w,seq,phase){
 if(w.id.startsWith('native:'))Desk.appMotion(w.id.slice(7),seq,phase);
 else Desk.motion(seq,phase)
}
function startMotion(w){
 if(!(isWine(w.id)&&w.id===active||w.id.startsWith('native:')&&!w.failed)||w.opening||w.moving)return;
 const m=w.moving={seq:++movingSeq,ready:false};
 if(w.lastMotion&&!w.lastNative&&performance.now()-w.lastMotion<750&&w.client.querySelector('img.held')){
   signalMotion(w,m.seq,3);m.ready=true;return
 }
 if(typeof Desk.armMotion==='function'&&topId===w.id&&!w.el.classList.contains('full')){
   const q=devicePixelRatio||1,outer=w.el.getBoundingClientRect(),c=w.client.getBoundingClientRect();
   m.outer=[outer.x,outer.y,outer.width,outer.height];
   Desk.armMotion(m.seq,...[...m.outer,c.x-outer.x,c.y-outer.y,outer.bottom-c.bottom].map(t=>Math.round(t*q)))
 }
 signalMotion(w,m.seq,0);
 m.fallback=setTimeout(()=>showStill(w,m,null),125)
}
function nativeBounds(w,rect){
 const m=w.moving;if(!m?.native)return false;
 const q=devicePixelRatio||1;
 Desk.moveMotion(m.seq,...rect.map(t=>Math.round(t*q)));
 return true
}
function showStill(w,m,img){
 if(w.moving!==m)return;
 // An overloaded decoder can miss the initial deadline. Accept the still
 // only for this gesture, without detaching the native layer a second time.
 if(img&&!m.image){m.image=true;img.className='held';w.client.replaceChildren(img)}
 if(m.signaled)return;
 m.signaled=true;
 clearTimeout(m.fallback);
 signalMotion(w,m.seq,1);
 requestAnimationFrame(()=>{
   if(w.moving!==m)return;
   m.ready=true;if(m.paint)m.paint();
 })
}
function finishMotion(w){
 const m=w.moving;if(!m)return;
 clearTimeout(m.fallback);if(m.native)w.el.style.opacity='';
 w.moving=null;w.lastNative=!!m.native;w.lastMotion=performance.now();
 const rect=w.client.getBoundingClientRect(),q=devicePixelRatio||1;
 const pkg=w.id.startsWith('native:')?w.id.slice(7):'';
 const r=w.el.hidden||topId!==w.id?[0,0,0,0]:[rect.left,rect.top,rect.width,rect.height].map(v=>Math.round(v*q));
 Desk.commitFrame(pkg,m.seq,...r);
 // Android may have ignored beginMotion while the Wine surface was hidden.
 // Re-publish its real bounds after focus changes instead of caching a rejected commit.
 if(pkg)androidRect=[pkg,...r].join(',');else lastRect='';
 if(pkg&&w.nextAngle!=null){const a=w.nextAngle;delete w.nextAngle;shell.androidRotation([pkg,a])}
 frame();
}
function requestSize(w){
 if(!w?.xid||w.id!==active||w.whole||w.dialog||w.opening||w.el.hidden)return;
 const r=w.client.getBoundingClientRect(),q=devicePixelRatio||1;
 // Wine measures its menus in drawable pixels. At 1.75x, the old 265 CSS
 // cutoff skipped an otherwise usable 452 x 249 Notepad client. Very small
 // previews should sample a readable minimum layout, not a maximized buffer.
 const pw=Math.round(r.width*q),ph=Math.round(r.height*q);
 if(w.exe==='notepad.exe'&&pw>0&&ph>0){
   const scale=Math.max(1,352/pw,184/ph);
   if(pw*scale<=8192&&ph*scale<=8192){
     Desk.resizeWine(w.xid,Math.round(pw*scale),Math.round(ph*scale));return
   }
 }
 // Other apps may have fixed layouts. Cancel any delayed resize on a thumbnail.
 if(r.width<265||r.height<138){Desk.resizeWine(w.xid,0,0);return}
 Desk.resizeWine(w.xid,pw,ph);
}
function resizeWindow([id,edge,phase,x,y,x2,y2]){
 const w=wins.get(id);if(!w||w.el.hidden||w.el.classList.contains('full'))return;
 const q=devicePixelRatio||1,X=x/q,Y=y/q,U=x2/q,V=y2/q;
 if(phase===0){
   // The second finger may arrive before WebView delivers lostpointercapture.
   // Commit the old layout exactly once and retain the same still and sequence.
   if(w.endDrag)w.endDrag(true);
   if(resizeStart?.id===id){
     w.el.style.transform='';place(w);
     if(w.moving)w.moving.paint=null;
   }
   const r=w.el.getBoundingClientRect(),c=w.client.getBoundingClientRect();
   if(w.id){w.el.classList.add('dragging');document.body.classList.add('moving')}
   resizeStart={id,edge,limit:bounds(),x:X,y:Y,mx:(X+U)/2,my:(Y+V)/2,dist:Math.max(6,Math.hypot(X-U,Y-V)),
     l:r.x,t:r.y,W:r.width,H:r.height,bx:c.x-r.x,by:c.y-r.y,px:r.width-c.width,py:r.height-c.height};
   w.touched=true;if(id!==topId)bring(id);if(w.id)startMotion(w);return
 }
 const a=resizeStart;if(!a||a.id!==id||edge!==a.edge)return;
 if(phase===3){
   if(w.id){
     w.el.style.transform='';w.el.classList.remove('dragging');
     if(!document.querySelector('.dragging'))document.body.classList.remove('moving');
     place(w);finishMotion(w)
   }
   resizeStart=null;return
 }
 const [sw,sh]=a.limit,cw=a.W-a.px,ch=a.H-a.py;
 let l=a.l,t=a.t,W=a.W,H=a.H,dx=X-a.x,dy=Y-a.y;
 let minW=Math.min(sw,104),minH=Math.min(sh,82);
 if(cw<=0||ch<=0)return;
 const factor=(s,mw,mh)=>{
   const hi=Math.min((mw-a.px)/cw,(mh-a.py)/ch);
   return clamp(s,Math.min(hi,Math.max((minW-a.px)/cw,(minH-a.py)/ch)),hi)
 };
 if(edge===16){
    let s=factor(Math.hypot(X-U,Y-V)/a.dist,sw,sh);
    W=a.px+cw*s;H=a.py+ch*s;
    l=(X+U)/2-a.bx-(a.mx-a.l-a.bx)*s;
    t=(Y+V)/2-a.by-(a.my-a.t-a.by)*s;
 }else{
    const sx=edge&1?-1:edge&2?1:0,sy=edge&4?-1:edge&8?1:0;
    const mw=sx<0?a.l+a.W:sx>0?sw-a.l:sw,mh=sy<0?a.t+a.H:sy>0?sh-a.t:sh;
    if(w.aspect&&!w.whole){
       const d=(sx*dx*cw+sy*dy*ch)/((sx?cw*cw:0)+(sy?ch*ch:0));
       const s=factor(1+d,mw,mh);
       W=a.px+cw*s;H=a.py+ch*s;
    }else{
       W=clamp(a.W+sx*dx,minW,mw);H=clamp(a.H+sy*dy,minH,mh)
    }
    l=a.l+(a.W-W)*(sx<0?1:sx>0?0:.5);t=a.t+(a.H-H)*(sy<0?1:sy>0?0:.5)
 }
 w.max=false;w.rect=[clamp(l,0,sw-W),clamp(t,0,sh-H),W,H];
 if(phase===2){
   resizeStart=null;
   if(w.id){
     w.el.style.transform='';w.el.classList.remove('dragging');
     if(!document.querySelector('.dragging'))document.body.classList.remove('moving')
   }
   place(w);
   if(w.id){finishMotion(w);requestSize(w)}
 }else if(w.moving){
   // Geometry is cached at DOWN. No DOM reads or native relayout until release.
   const paint=()=>{
     if(resizeStart!==a||!w.moving)return;
     if(w.moving.native&&nativeBounds(w,w.rect))return;
     const [left,top,width,height]=w.rect;
     w.el.style.transform='translate3d('+Math.round(left-a.l)+'px,'+Math.round(top-a.t)+'px,0)';
     w.el.style.width=Math.round(width)+'px';w.el.style.height=Math.round(height)+'px'
   };
   if(w.moving.ready)paint();else w.moving.paint=paint
 }else if(localLaunchPreview(w)){
   // Coalesce the latest rect without changing the pinch anchor or edge math.
   // A release, cancellation or replacement invalidates this callback.
   if(!a.launchPaint)a.launchPaint=requestAnimationFrame(()=>{
     a.launchPaint=0;
     if(resizeStart===a&&wins.get(id)===w&&!w.el.hidden)place(w,localLaunchPreview(w))
   })
 }else place(w)
}
let guestArea='';
function frame(){
 if(framed>=0)return;
 framed=requestAnimationFrame(()=>{
 framed=-1;
 let pop=!menu.hidden||!ctx.hidden||workspace.overlay(), browser=wins.get('browser');publishFrames(pop);
 let area=(!browser||browser.el.hidden||topId!=='browser'||pop)?[0,0,0,0]:(()=>{
   let t=browser.client.getBoundingClientRect();return [t.left,t.top,t.width,t.height].map(v=>Math.round(v*devicePixelRatio))
 })();
 if(area.join(',')!==browserRect){browserRect=area.join(',');Desk.browser(...area)}
 const win=wins.get(topId);
 if(typeof Desk.pane==='function'){
    let pane=['',0,0,0,0];
    if(!pop&&win&&!win.el.hidden&&toolIds.has(topId)){
       let t=win.client.getBoundingClientRect();
       pane=[topId,...[t.left,t.top,t.width,t.height].map(v=>Math.round(v*devicePixelRatio))]
    }
    if(pane.join(',')!==toolRect){toolRect=pane.join(',');Desk.pane(...pane)}
 }
 if(typeof Desk.guestRect==='function'){
    let gr=['',0,0,0,0];
    if(!pop&&win&&!win.el.hidden&&!win.failed&&topId.startsWith('isolated:')){
       const r=win.client.getBoundingClientRect();
       gr=[topId.slice(9),...[r.left,r.top,r.width,r.height].map(x=>Math.round(x*devicePixelRatio))];
    }
    if(guestArea!==gr.join(',')){guestArea=gr.join(',');Desk.guestRect(...gr)}
 }
 let ar=['',0,0,0,0];
 if(!pop&&win&&!win.el.hidden&&!win.failed&&topId.startsWith('native:')){
    const r=win.client.getBoundingClientRect();
    ar=[topId.slice(7),...[r.left,r.top,r.width,r.height].map(x=>Math.round(x*devicePixelRatio))];
 }
 if(!win?.moving&&androidRect!==ar.join(',')){androidRect=ar.join(',');Desk.androidRect(...ar)}
 if(downloadPanel&&area[2]){downloadPanel=false;call('showBrowserDownloads')}
 let g=wins.get(active),full=!!g?.el.classList.contains('full')&&!g.el.hidden&&topId===active;
 if(full!==inFullScreen){inFullScreen=full;window.desktopWall?.foreground();call('fullscreen',full?1:0)}
 if(typeof deckBar!=='undefined')deckBar.sync();
 if(!g||(g.moving&&!g.el.hidden&&topId===active&&!pop))return;
 if(g.el.classList.contains('full')&&!pop)g.client.querySelector('img[src^="preview/"]')?.remove();
 let b=g.client.getBoundingClientRect(),q=window.devicePixelRatio||1;
 let r=(g.el.hidden||topId!==active||pop)?[0,0,0,0]:[b.x,b.y,b.width,b.height].map(v=>Math.round(v*q));
 let line=r.join(',');if(line!==lastRect){lastRect=line;Desk.window(...r);
 if(!r[2]&&!g.el.hidden&&g.xid)shell.repaint(g.xid)
 }
 })
}
function next(){
 const visible=Array.from(wins.values()).filter(w=>!w.el.hidden).sort((a,b)=>b.z-a.z);
 topId=visible.length?visible[0].id:'';
 for(const w of wins.values())w.el.classList.toggle('front',w.id===topId);
 tasks();frame();
}
function hide(id){let w=wins.get(id);if(!w)return;finishLaunchPreview(w);finishMotion(w);w.el.hidden=true;w.el.classList.remove('full');next()}
function close(id,confirmed=false){
 if(id==='ipa')deskIos.dismiss?.();
 if(toolIds.has(id)&&!confirmed){call('closeTool',id);return}
 if(confirmed&&id.startsWith('ios:')){toolIds.delete(id);records.delete(id)}
 if(id.startsWith('isolated:')){call('guestClose',id.slice(9));records.delete(id);guestArea=''}
 if(id.startsWith('lab_')){
  if(!compatibilityLab.canClose(id))return;
  compatibilityLab.stop(id);
 }if(id==='wallpaper')window.desktopWall?.detach();if(id==='media')deskMedia.stop();if(wins.get(id)?.moving)finishMotion(wins.get(id));if(id.startsWith('native:')){call('androidClose',id.slice(7));records.delete(id)}if(id==='browser'){downloadPanel=false;browserRect='';call('closeBrowser')}
 if(!confirmed&&id==='computer'&&wins.get(id)?.client.querySelector('.fx-dialog textarea')){
    const original=wins.get(id);
    deskDialogs.show({title:'File Explorer',kind:'question',heading:'Close without saving?',text:'Your changes to this document will be lost.',approve:'Close without saving',icon:'notepad',
       action:yes=>{if(yes&&original===wins.get(id))close(id,true)}});
    return
 }
 if(isWine(id)){call('end',wins.get(id)?.xid||0);return}
 if(id==='computer')explorer.unwatch();
 wins.get(id)?.el.remove();wins.delete(id);next()}
function bring(id){
 let w=wins.get(id);if(!w)return;
 if(isWine(id)&&id!==active){
     wineFocusUntil=performance.now()+5000;w.el.hidden=false;call('activate',w.xid);return;
 }
 if(!isWine(id))wineFocusUntil=0;
 topId=id;w.el.hidden=false;w.z=++z;w.el.style.zIndex=w.z;
 for(let f of wins.values())f.el.classList.toggle('front',f===w);
 tasks();place(w)
}
function tile(){
 const [W,H]=bounds(),list=[...wins.values()].filter(w=>w.xid&&!w.dialog&&!w.el.hidden);
 if(list.length<2)return;
 let columns=list.length>2?Math.ceil(Math.sqrt(list.length)):2,rows=Math.ceil(list.length/columns),width=W/columns,height=H/rows;
 list.forEach((w,i)=>{w.max=false;w.touched=false;w.rect=[(i%columns)*width+6,Math.floor(i/columns)*height+8,width-12,height-16];place(w)})
}
function drag(w,handle,size){
 handle.addEventListener('pointerdown',e=>{
 if(w.max||e.button!==0)return;
 const button=e.target.closest('button');
 // Chromium may target a nearby button even when a finger lands on the
 // caption. Leave taps intact and hand a deliberate slide to the window.
 if(button&&(size||!['touch','pen'].includes(e.pointerType)||!e.isPrimary||
      !(button.classList.contains('system-menu')||
        w.el.classList.contains('narrow')&&button.closest('.controls'))))return;
 const x=e.clientX,y=e.clientY,r=w.rect.slice(),[W,H]=bounds();
 if(w.sheet!=null||w.endDrag||handle.onpointermove||resizeStart?.id===w.id)return;
 (button||handle).setPointerCapture(e.pointerId);
 let raf=0,moved=false,dx=0,dy=0;
 if(!button)startMotion(w);
 function paint(){
   raf=0;
   if(w.endDrag!==end)return;
   if(w.moving&&!w.moving.ready){w.moving.paint=paint;return}
   if(size){w.rect=[r[0],r[1],Math.min(W-r[0],r[2]+dx),Math.min(H-r[1],r[3]+dy)];place(w,localLaunchPreview(w));nativeBounds(w,w.rect);return}
   if(w.moving?.native){
     const [l,t,width,height]=w.moving.outer;
     nativeBounds(w,[l+dx,t+dy,width,height]);return
   }
   w.el.style.transform='translate3d('+dx+'px,'+dy+'px,0)';
   if(!w.moving&&!localLaunchPreview(w)&&(toolIds.has(w.id)||w.id==='browser'||w.id.startsWith('native:')||w.id.startsWith('isolated:')||isWine(w.id)))frame();
 }
 handle.onpointermove=t=>{
   if(t.pointerId!==e.pointerId)return;
   if(!moved){
     if(Math.hypot(t.clientX-x,t.clientY-y)<(button?10:2))return;
     if(button){
       // Do not turn an opened long-press or snap palette into a drag.
       if(!ctx.hidden)return;
       workspace.guardRelease(e);
       if(w.id!==topId)bring(w.id);
       startMotion(w);
     }
     if(!ctx.hidden)closePop();
     moved=w.touched=true;
     w.el.classList.add('dragging');document.body.classList.add('moving')
   }
   dx=size?t.clientX-x:clamp(t.clientX-x,-r[0],W-r[0]-r[2]);
   dy=size?t.clientY-y:clamp(t.clientY-y,-r[1],H-r[1]-r[3]);
   if(!raf)raf=requestAnimationFrame(paint)
 };
 function end(handoff){
   if(w.endDrag!==end)return;
   w.endDrag=null;
   handle.onpointermove=handle.onlostpointercapture=handle.onpointercancel=handle.onpointerup=null;
   if(raf)cancelAnimationFrame(raf);
   if(w.moving)w.moving.paint=null;
   if(!moved){if(!button&&!handoff)finishMotion(w);return}
   w.rect=size?[r[0],r[1],Math.min(W-r[0],r[2]+dx),Math.min(H-r[1],r[3]+dy)]:[r[0]+dx,r[1]+dy,r[2],r[3]];
   w.el.style.transform='';
   if(!handoff){
     w.el.classList.remove('dragging');
     if(!document.querySelector('.dragging'))document.body.classList.remove('moving')
   }
   place(w);
   if(!handoff){finishMotion(w);if(size)requestSize(w)}
 }
 w.endDrag=end;
 handle.onlostpointercapture=handle.onpointerup=handle.onpointercancel=t=>{
   if(t.pointerId===e.pointerId)end(false)
 };
 })
}
let pendingLaunches=[];
function launchStatus(rows){
 pendingLaunches=rows;
 deskJobs.refresh()
}
function windowMenu(w,e){
 const r=e.currentTarget.getBoundingClientRect();
 closePop();ctx.replaceChildren();
 function add(name,fn){ctx.append(button(name,()=>{closePop();fn()}))}
 for(const [id,name,sent] of pendingLaunches)if(!sent)add('Cancel '+name,()=>call('cancelLaunch',id));
 if(!w.opening){
    add('Full screen',()=>{w.client.replaceChildren();w.el.classList.add('full');frame()});
    if(w.xid)add('Run in background…',()=>call('background'));
    if([...wins.values()].filter(t=>t.xid).length>1){
       add('Switch window',()=>call('cycle'));
       add('Show side by side',()=>{restore();tile()});
    }
 }
 if(state.target&&(!w.opening||w.recovery))add(w.whole?'Fit active window':'Show full workspace',()=>{
    w.whole=!w.whole;
    if(w.whole){const [W,H]=bounds();w.rect=[W*.08,H*.05,W*.84,H*.9]}
    call('whole',w.whole?'1':'0');place(w);
 });
 add('Minimize',()=>hide(w.id));
 add(w.max?'Restore':'Maximize',()=>{w.touched=true;w.max=!w.max;place(w)});
 add('Close',()=>close(w.id));
 ctx.hidden=false;ctx.style.left=clamp(r.left,3,innerWidth-ctx.offsetWidth-4)+'px';
 ctx.style.top=clamp(r.bottom+2,4,bounds()[1]-ctx.offsetHeight-3)+'px';frame()
}
function opening(w){
 w.opening=true;
 const a=title(), [W,H]=bounds(),width=Math.min(W*.94,454),height=Math.min(H,204);
 w.max=false;w.rect=[(W-width)/2,(H-height)*.43,width,height];
 w.client.replaceChildren(box('div','opening',
   pic(a.icon),box('div','open-info',node('div','open-name',a.name),
     node('div','open-stage','Preparing workspace…'),node('div','open-track'))));
 if(pendingLaunches.length)deskJobs.refresh();
}
function spawn(id,background=false){
 if(!background)closePop();if(wins.has(id)){if(!background)bring(id);return}
 const guest=isWine(id),a=look(id),el=node('article',guest?'win glass guest':'win glass'),cap=node('div','title'),controls=node('div','controls'),client=node('div','client');
 const [W,H]=bounds(),small=id==='clock',wide=toolIds.has(id)||['computer','browser','panel','lab','wallpaper','personal'].includes(id),width=id==='linuxdeb'?Math.min(W*.91,522):guest?Math.min(W*.83,(H-60)*1.64):small?370:wide?Math.min(W*.86,862):Math.min(W*.78,647),height=id==='linuxdeb'?Math.min(H*.86,326):guest?H*.91:small?372:wide?Math.min(H*.87,604):Math.min(H*.84,463);
 const offset=wins.size%4*15,rect=[small?W-width-8:(W-width)*.52+offset,small?H-height-6:(H-height)*.43+offset,width,height];
 let w={id,el,cap,client,rect,max:mobile()&&!small,z:0};wins.set(id,w);
 function max(){w.touched=true;w.max=!w.max;place(w);requestSize(w)}
 cap.append(pic(a.icon),node('span','',a.name),controls);
 if(guest){
 if(id==='guest')opening(w);
 const icon=cap.querySelector('img'),system=button('',e=>windowMenu(w,e),'system-menu','Window menu');
 icon.replaceWith(system);system.append(icon);
 cap.oncontextmenu=e=>{e.preventDefault();if(!el.classList.contains('dragging'))windowMenu(w,e)};
 }
 controls.append(button('–',()=>hide(id),'','Minimize'),button('□',max,'','Maximize or restore'),button('×',()=>close(id),'x','Close'));
 let grip=node('div','grip');el.append(cap,client,grip);windowsEl.append(el);
 drag(w,cap,false);drag(w,grip,true);cap.ondblclick=e=>{if(!e.target.closest('button'))max()};
 el.onpointerdown=e=>{if(topId!==id&&!e.target.closest('.x'))bring(id)};redraw(id);
 if(!background){bring(id);return}
 // Install the background client directly under the current owner. Calling
 // bring() even once would hide a native tool or steal keyboard focus.
 const front=wins.get(topId);
 w.el.hidden=!front;
 w.z=++z;w.el.style.zIndex=w.z;
 if(front){front.z=++z;front.el.style.zIndex=front.z}
 tasks();place(w);
}
function restore(){closePop();if(wins.has(active))bring(active)}
function tasks(){const current=wins.get(topId);if(current)current.attention=false;deckBar.update();window.macShell?.update();window.deskCues?.windows()}
function toggleDesktop(){
 wineFocusUntil=0;closePop();
 if(topId){finishLaunchPreview(wins.get(active));places=[...wins.values()].filter(x=>!x.el.hidden).sort((a,b)=>a.z-b.z).map(x=>x.id);for(let w of wins.values())w.el.hidden=true;next()}
 else {for(const id of places){let w=wins.get(id);if(w){w.el.hidden=false;if(w.xid&&id!==active)shell.repaint(w.xid)}}next();if(topId&&isWine(topId)&&topId!==active)bring(topId)}
}
function arrange(){state.positions={};call('positions','{}');desktop()}
function pin(id){let ids=new Set(state.pins||[]);if(ids.has(id))ids.delete(id);else ids.add(id);state.pins=[...ids];call('pins',JSON.stringify(state.pins));desktop()}
function context(e,id){
 if(e?.type==='pointerdown')workspace.guardRelease(e);
 e?.preventDefault();e?.stopPropagation();closePop();
 ctx.replaceChildren();
 const option=workspace.actions(ctx,closePop);
 if(!id){if(!window.macShell?.blank(option))workspace.blankMenu(option)}
 else if(id.startsWith('file:'))workspace.fileMenu(id,option);
 else {
    const rec=look(id);
    option('Open',()=>open(id),rec.icon);
    if(id==='recycle'&&workspace.full())option('Empty Recycle Bin',()=>workspace.empty(),'recycle');
    if(id.startsWith('apk:')){
       option('Open file location',()=>workspace.androidFolder(id),'folder');
       if(!id.startsWith('apk:local.windeck.')&&workspace.hostIcon(id))
          option('Open in Android Space',()=>call('spaceLaunch',id.slice(4)),'android');
    }
    if(id.startsWith('run_')){
       const a=apps.find(x=>x.id===id);
       if(a)option('Open file location',()=>{const p=a.installed?'system/'+a.path.slice(3):'library/'+a.path;workspace.show(p.slice(0,p.lastIndexOf('/')))},'folder')
    }
    if(id.startsWith('program:'))option('Open file location',()=>workspace.programFolders(programShelf.get(id).path),'folder');
    if(id.startsWith('program:')||id.startsWith('apk:')||id.startsWith('run_')||Object.prototype.hasOwnProperty.call(cfg.items,id)&&(!rec.action||rec.action==='run')){
       option.line();
       option.sub('Send to',send=>send('Desktop (create shortcut)',()=>workspace.makeLink(id,'desktop'),'monitor'))
    }
    if((state.pins||[]).includes(id))option('Unpin from desktop',()=>pin(id));
    if(id==='computer'){option.line();option('Properties',()=>open('panel'),'settings')}
 }
 if(id){window.macShell?.dockOption(option,id);window.win11?.pinOption(option,id)}
 ctx.hidden=false;ctx.style.left=clamp(e?.clientX||8,3,innerWidth-ctx.offsetWidth-4)+'px';ctx.style.top=clamp(e?.clientY||8,4,bounds()[1]-ctx.offsetHeight-3)+'px'
}
function desktop(){
 let keys=[...new Set([...cfg.shortcuts,...workspace.fileKeys(),...(state.pins||[]),'lab'])].filter(k=>records.has(k));
 const mac=window.macShell?.active()&&window.macShell;
 if(mac)keys=mac.keys();
 const cw=metric('--cw'),ch=metric('--ch'),rows=Math.max(1,Math.floor(icons.clientHeight/ch)),cols=Math.max(1,Math.floor(icons.clientWidth/cw));
 let order=Array(Math.max(rows*cols,keys.length)).fill(null);
 for(let k of keys){let pos=(mac?mac.positions():state.positions)?.[k];if(Number.isInteger(pos)&&pos>=0&&pos<order.length&&!order[pos])order[pos]=k}
 for(let k of keys)if(!order.includes(k))order[order.indexOf(null)]=k;
 icons.replaceChildren();
 order.forEach((k,i)=>{
 if(!k)return;
 let a=look(k),b=button('',()=>open(k),'icon',a.name),x=Math.floor(i/rows)*cw,y=i%rows*ch;
 if(window.win11?.active()&&Object.hasOwn(cfg.items,k))b.dataset.app=k;
 b.append(pic(a.icon),node('span','',a.name));b.style[mac?'right':'left']=x+'px';b.style.top=y+'px';
 workspace.icon(b,k,i,order,{rows,cols,cw,ch});
 icons.append(b)
 })
}
function results(all=false){
 if(window.luna?.results(all))return;
 let search=$('query').value.trim().toLowerCase(),keys=search||all?[...workspace.fileKeys(),...workspace.androidKeys(),...apps.map(a=>a.id),...Object.keys(cfg.items),'lab','drivers','configure']:cfg.start;
 $('results').replaceChildren();let n=0;
 for(let id of keys){const itemData=look(id);if(id==='engine'&&!state.old)continue;
 if(search&&!(itemData.name+' '+itemData.detail).toLowerCase().includes(search))continue;
 $('results').append(item(id,true));n++}
 if(!n)$('results').append(node('div','page','No matches'));
 $('all').textContent=all?'◀　Back':'▶　All Programs';$('all').onclick=()=>{$('query').value='';results(!all)}
}
function start(){
 if(window.macShell?.active())return macShell.launchpad();
 let show=menu.hidden;closePop();if(!show)return;
 $('start').classList.add('on');menu.hidden=false;$('query').value='';results();
 let area=$('places');area.replaceChildren();
 if(window.luna?.places(area))return;
 for(let id of ['documents','downloads','computer','panel','personal','profile','tests','help','native']){
 if(id==='panel'||id==='help')area.append(node('hr'));area.append(button(look(id).name,()=>open(id)))}
}
function clock(){
 const d=new Date();$('time').textContent=d.toLocaleTimeString('en-US',{hour:'numeric',minute:'2-digit'})+'\n'+d.toLocaleDateString('en-US');
}
function refreshGuest(){let w=wins.get(active);if(!w)return;let a=title();register(active,a.name,a.icon,'','guest');w.cap.querySelector('span').textContent=a.name;w.cap.querySelector('img').src='icons/'+a.icon+'.png';tasks()}
window.shell={
 fromHome(o){workspace.fromHome(o)},
 barReady:deckBar.ready,
 barEvent:deckBar.event,
 barPreference:deckBar.preference,
 resize:resizeWindow,
 sheet([id,seq,mode,l,t,width,height]){
    const w=wins.get(id);
    const done=()=>{if(typeof Desk.sheetReady==='function')Desk.sheetReady(seq)};
    if(!w||w.el.hidden||w.el.classList.contains('full')){done();return}
    if(mode==='maximize'){w.touched=true;w.max=!w.max;place(w);return}
    if(mode==='hold'||mode==='scale'){
       if(topId!==id)return;
       if(w.endDrag)w.endDrag(false);
       w.sheet=seq;
       if(mode==='hold'){
          w.el.style.opacity='0';
          if(typeof Desk.sheetMasked==='function')Desk.sheetMasked(seq);
          return
       }
       const q=devicePixelRatio||1,[x,y,W,H]=w.rect;
       w.el.style.transformOrigin='0 0';
       w.el.style.transform='translate3d('+(l/q-x)+'px,'+(t/q-y-screenEl.getBoundingClientRect().top)+'px,0) scale('+(width/q/W)+','+(height/q/H)+')';
       return
    }
    if(mode!=='commit'&&mode!=='cancel')return;
    if(w.sheet!=null&&w.sheet!==seq){done();return}
    delete w.sheet;
    w.el.style.opacity=w.el.style.transform=w.el.style.transformOrigin='';
    if(mode==='commit'&&[l,t,width,height].every(Number.isFinite)&&width>0&&height>0){
       const q=devicePixelRatio||1;
       w.rect=[l/q,t/q-screenEl.getBoundingClientRect().top,width/q,height/q];
       w.touched=true;w.max=false;
    }
    // The window and the browser change size once per completed gesture.
    if(id==='browser')browserRect='';
    if(toolIds.has(id))toolRect='';
    hitMap='';place(w);
    requestAnimationFrame(done)
 },
 parked([id,token]){
   const w=wins.get(id);if(!w||w.failed||!(toolIds.has(id)||id==='browser'||id.startsWith('native:')||id.startsWith('isolated:')))return;
   const img=new Image();w.parkedToken=token;
   img.className='parked';img.alt='';
   img.onload=()=>{
     if(wins.get(id)===w&&!w.failed&&!w.moving&&w.parkedToken===token)w.client.replaceChildren(img)
   };
   img.src='parked/'+token
 },
 wallReady([nativeWall,wallFallback]){
   state.nativeWall=nativeWall;state.wallFallback=wallFallback;
   document.body.classList.toggle('native-wall',nativeWall);document.body.classList.toggle('wall-fallback',wallFallback)
 },
 nativeReady(seq){
   const w=wins.get(topId),m=w?.moving;
   if(!m||m.seq!==seq||!m.outer||w.el.hidden||m.native)return;
   m.native=true;
   // Hide the entire WebView window, retaining pointer capture and final layout.
   // The native layer owns both title and content for this gesture.
   w.el.style.opacity='0';
   w.client.querySelector('img.held')?.remove();
   nativeBounds(w,m.signaled?w.rect:m.outer);
   if(m.signaled){if(m.ready&&m.paint)m.paint();return}
   showStill(w,m,null)
 },
 motionReady(seq){
   const w=[...wins.values()].find(t=>t.moving?.seq===seq),m=w?.moving;if(!m)return;
   const img=new Image();img.onload=()=>showStill(w,m,img);img.src='still/'+seq
 },
 lostClient(removed){
  const w=wins.get(active);if(!w)return;
  if(removed){
    finishLaunchPreview(w);
    for(const [id,t] of [...wins])if(isWine(id)){t.el.remove();wins.delete(id);if(id!=='guest')records.delete(id)}
    active='guest';register('guest','Windows','monitor','','guest');
    lastRect='';next();
  }else if(!w.el.hidden){w.waiting=true;hide(active)}
 },
 prepare(target){
  state.target=target;hint('');
  if(!wins.has(active))spawn(active);
  refreshGuest()
 },
 stage(text){
  let w=wins.get(active);
  if(w?.opening){if(text.startsWith('Still starting'))w.recovery=true;let stage=w.client.querySelector('.open-stage');if(stage)stage.textContent=text}
 },
 desktopReady(){
  let w=wins.get(active);if(!w?.opening)return;
  w.opening=false;w.client.replaceChildren();
  const [W,H]=bounds();
  if(!w.touched)w.rect=[W*.085,H*.045,W*.83,H*.91];
  lastRect='';place(w)
 },
 session(starting){
  if(!starting)releaseWineFocus();
  hitMap=toolRect=browserRect=lastRect='';hint('');if(starting&&pendingLaunches.length)launchStatus(pendingLaunches);
  if(starting&&wins.get(active)?.opening){state.guest=true;refreshGuest();frame();return}
  finishLaunchPreview(wins.get(active));
  for(const [id,w] of [...wins])if(isWine(id)){w.el.remove();wins.delete(id);if(id!=='guest')records.delete(id)}
  active='guest';register('guest','Windows','monitor','','guest');state.guest=starting;
  if(starting){spawn(active);refreshGuest()}else next();frame()
 },
 lab(o){compatibilityLab.update(o)},
 ios(o){deskIos.update(o)},
 toolError(text){hint(text,4800)},
 iosWindow([id,name,width,height,seq]){
   if(seq&&!deskIos.matches(seq)){call('closeTool',id);return}
   if(seq)close('ipa');
   if(wins.has(id)){bring(id);return}
   register(id,name,window.desktopArt?.picture(name)||'app','iOS application');
   toolIds.add(id);spawn(id);
   const w=wins.get(id),[W,H]=bounds(),ratio=width/height;
   const h=Math.min(H*.91-metric('--cap')-8,height*1.66,(W-18)/ratio);
   const outerW=Math.max(278,h*ratio+11),outerH=h+metric('--cap')+7;
   const offset=(wins.size%3-1)*18;
   w.rect=[(W-outerW)/2+offset,(H-outerH)/2,outerW,outerH];
   w.max=false;toolRect='';place(w);bring(id)
 },
 media(o){deskMedia.update(o)},
 soundSettings(o){state.soundScheme=o.scheme;state.soundLevel=o.level;state.soundPersonal=o.personal;state.soundExtras=o.extras;state.wineAudioFast=!!o.fast;control.sounds?.()},
 files(o){if(!workspace.reply(o))explorer.reply(o)},
 diskChanged(){workspace.sync()},
 folderChanged([home,path]){if(home)workspace.sync();if(path)explorer.folderChanged(path)},
 wineRequested(job){wineFocusJob=job;wineFocusUntil=performance.now()+45000},
 workspaceOpened,
 launches(rows){launchStatus(rows)},
 openingFile(name){deskJobs.file(name)},
 openDownload([path,choose]){workspace.openPath({path},choose)},
 notice([title,text,kind]){if(kind==='info')deskDialogs.info(title,text);else deskDialogs.warn(title,text)},
 question(data){deskDialogs.question(data)},
 graphics(data){deskDialogs.graphics(data)},
 openDownloads(){open('downloads')},
 androidList(rows){workspace.apps(rows)},
 androidPaths(rows){workspace.paths(rows)},
 shareFolder(path){workspace.show(path)},
 playStatus(data){workspace.playStatus(data)},
 spaceSetup(){spawn('androidspace');redraw('androidspace')},
 spaceClosed(pkg){if(wins.has('native:'+pkg))close('native:'+pkg)},
 guestLayout(){guestArea=toolRect=browserRect='';frame()},
 openTool(id){if(toolIds.has(id)){toolRect='';open(id)}},
 closeTool(id){if(toolIds.has(id)){toolRect='';close(id,true)}},
 guestOpen([key,title]){
    const id='isolated:'+key;
    register(id,title,'app',key,'isolated');
    if(!wins.has(id))spawn(id);
    const w=wins.get(id);
    w.failed=false;w.aspect=512/336;guestArea='';place(w);bring(id)
 },
 guestError([key,reason]){
    const w=wins.get('isolated:'+key);if(!w)return;
    w.failed=true;w.client.replaceChildren(page('This APK could not run in WinDeck',reason||'The app stopped.'));
    frame()
 },
 androidWindow(row){
    const id='native:'+row.pkg;
    register(id,row.name,'app',row.pkg,'native');
    spawn(id);const win=wins.get(id);
    win.failed=false;win.aspect=1.6;redraw(id);androidRect='';place(win);bring(id)
 },
 androidRotation([pkg,angle]){
    const w=wins.get('native:'+pkg);if(!w||w.failed)return;
    const aspect=angle%2?0.625:1.6;
    if(w.moving){w.nextAngle=angle;return}
    if(aspect===w.aspect)return;
    const [W,H]=bounds(),[l,t,width,height]=w.rect;
    w.aspect=aspect;
    const long=Math.min(angle%2?H*.9:W*.85,Math.max(width,height)),short=long*.625;
    const nw=angle%2?short:long,nh=angle%2?long:short+metric('--cap');
    w.rect=[l+(width-nw)/2,t+(height-nh)/2,nw,nh];
    androidRect='';place(w)
 },
 androidError([pkg,detail]){
    const id='native:'+pkg,w=wins.get(id);if(!w)return;
    w.failed=true;
    const p=page('Android display unavailable',detail||'The Android window was disconnected.');
    if(pkg==='local.windeck.space.googleplay'){
       p.append(button('Android Space',()=>{close(id);open('androidspace')},'fx-btn'));
       w.client.replaceChildren(p);frame();return
    }
    p.append(node('p','','This app is installed on the tablet. Its window needs the Android display bridge. Open on device leaves this desktop.'),
      button('Try again',()=>call('androidLaunch',pkg),'fx-btn'),
      button('Open on device',()=>{close(id);call('androidExternal',pkg)},'fx-btn'));
    if(pkg==='com.android.vending')p.append(button('Android Space',()=>open('androidspace'),'fx-btn'));
    w.client.replaceChildren(p);frame()
 },
 linuxBackend(name){workspace.backend(name)},
 linuxResult(text){workspace.output(text)},
 filesUpdated(access){workspace.sync();if(wins.has('android'))call('androidApps');if(typeof access==='boolean')state.access=access;if(wins.has('computer'))explorer.refresh()},
 battery(o){
  if(!o)return;
  state.battery=o.battery;state.plugged=o.plugged;state.charging=o.charging;
  control.powerChanged();window.win11?.powerChanged();window.macShell?.system()
 },
 controls(o){
  if(!o)return;state.system=o;window.deskCues?.controls(o);
  const vol=Math.min(3,Math.ceil(o.volume*3/Math.max(o.volumeMax,1)));
  $('volume').querySelector('img').src='bevel/tray-speaker-'+(vol||'muted')+'-32.png';
  $('net').querySelector('img').src='bevel/tray-net-wireless'+(o.wifi==='off'?'-off':'-4')+'-32.png';
  if(wins.has('panel'))control.update(o);
  deckBar.sync(true);window.macShell?.system();window.win11?.system()
 },
 downloadPanel(){downloadPanel=true;open('browser')},
 resetBrowser(){toolRect=browserRect=''},

 repaint(n){
 const w=[...wins.values()].find(w=>w.xid===n);
 if(!w||w.el.hidden||(w.id===active&&topId===active&&menu.hidden&&ctx.hidden))return;
 const img=new Image();
 img.onload=()=>{if((w.id!==active||topId!==active||!menu.hidden||!ctx.hidden)&&w.el.isConnected&&w.xid===n){
    const newlyVisible=!w.client.querySelector('img[src^="preview/"]');
    w.client.replaceChildren(img);if(newlyVisible)frame()
 }};
 img.src='preview/'+n+'/'+(++stamp);
 },
 viewport([xid,exe,caption,cw,ch,live,dialog,tapOwner]){
 if(!cw||!ch)return;
 const last=wins.get(active),prev=active;
 let g=[...wins.values()].find(w=>w.xid===xid)||(!last?.xid?last:null);
 const firstViewport=!g?.xid,changed=!g||g!==last;
 const background=changed&&wineFocusUntil<=performance.now()&&
   ((topId&&!isWine(topId))||(!topId&&last?.el.hidden&&!last.waiting));
 if(changed||g?.opening)wineFocusUntil=0;
 if(!g){
    active='wine_'+xid;register(active,'Windows','app','','guest');spawn(active,background);g=wins.get(active);
 }else active=g.id;
 if(g.opening){g.opening=false;g.client.replaceChildren();lastRect=''}
 g.tapOwner=tapOwner;g.tapWidth=cw;g.tapHeight=ch;
 g.dialog=dialog;g.el.classList.toggle('prompt',!!dialog);
 g.xid=xid;g.exe=exe;if(g.waiting){g.waiting=false;if(!topId)bring(active)}
 for(let [id,w] of [...wins])if(w.xid&&!live.includes(w.xid)){w.el.remove();wins.delete(id);records.delete(id)}
 if(changed&&last&&live.includes(last.xid)){
    last.el.classList.remove('full');if(!last.client.querySelector('img[src^="preview/"]'))last.client.replaceChildren(pic(last.liveTitle?.icon||'app'));
    shell.repaint(last.xid);
 }
 g.app='';
 const pretty={'notepad.exe':'Notepad','winefile.exe':'File Manager','taskmgr.exe':'Task Manager','mines.exe':'Mines','fifteen.exe':'Fifteen','orbit.exe':'Orbit','d3d11.exe':'Shader check','7zfm.exe':'7-Zip','notepad++.exe':'Notepad++'};
 let item=({'notepad.exe':'notepad','fifteen.exe':'fifteen','mines.exe':'mines','orbit.exe':'orbit','d3d11.exe':'shader','winefile.exe':'winefile','taskmgr.exe':'taskmgr'})[exe]||apps.find(v=>v.path.toLowerCase().endsWith('/'+exe))?.id;
 let base=item?look(item):null;g.app=item||'';
 g.liveTitle={name:caption||pretty[exe]||base?.name||exe.replace(/\.exe$/i,''),icon:base?.icon||'app'};
 if(g.el.hidden||topId===active||changed)g.client.replaceChildren();
 if(g.aspect!==cw/ch){
 const [W,H]=bounds();
 g.aspect=cw/ch;
 // Decoration removal can change 240x309 to 240x308. Only a new window
 // receives a default box. Fit later aspect changes into its existing box.
 if(firstViewport&&!g.touched){
    let width=W*.832,height=H*.916;
    if(dialog){width=Math.min(width,Math.max(326,cw*1.55));height=Math.min(height,Math.max(180,ch*1.55+metric('--cap')+8))}
    g.rect=[(W-width)/2,(H-height)/2,width,height];
 }
 }
 refreshGuest();
 if(topId&&!wins.has(topId))next();
 if(changed&&!g.el.hidden&&!background){
    bring(active);
    // X input focus changes also report a viewport. Only auto-arrange new
    // foreground clients, and never rearrange a third, hand-positioned window.
    if(firstViewport&&!dialog&&last&&!last.dialog&&live.includes(last.xid)&&!last.el.hidden&&!mobile()&&
       ![...wins.values()].some(w=>w.xid&&!w.dialog&&!w.el.hidden&&(w.touched||w.moving||w.endDrag||w.max)))tile()
 }
 place(g);
 if(!g.el.hidden&&topId!==active)shell.repaint(xid)
 },
 state(o){
 state=o;document.body.classList.toggle('native-wall',!!o.nativeWall);document.body.classList.toggle('wall-fallback',!!o.wallFallback);document.body.classList.toggle('hill',o.wall==='meadow');document.body.classList.toggle('xp',o.skin==='meadow');
 window.luna?.sync(o);
 if(!started){started=true;workspace.sync();if(state.guest){spawn('guest');refreshGuest()}}
 desktop();tasks();for(let k of ['personal','tests'])redraw(k);
 shell.controls(o.system);if(wins.has('computer'))explorer.refresh();frame();
 },
 library(rows){
 // Keep stable identities for existing shortcuts. Never turn a scan into a desktop pin.
 for(let a of discovered)records.delete(a.id);
 discovered=rows;
 apps=rows.filter(a=>!a.auxiliary);for(let a of rows){
 let n=a.name.toLowerCase(),icon=n.includes('7-zip')?'archive':n.includes('notepad')?'notepad':n.includes('powder')?'powder':n.includes('armagetron')?'arena':n.includes('lix')?'games':n.includes('jpeg')?'wallpaper':'app';
 register(a.id,a.name,icon,a.detail,'run')}
 desktop();window.macShell?.catalogChanged();window.win11?.catalogChanged();refreshGuest();for(let k of ['library','games','store'])redraw(k)
 },
 status(s){deskJobs.status(s)},
 restore,unfull(){let w=wins.get(active);if(w){w.el.classList.remove('full');frame()}},
 back(){if(window.deskDialogs?.back())return;if(window.win11?.back()||window.macShell?.back())return;if(workspace.clearFly()||workspace.dismiss())return;if(!menu.hidden||!ctx.hidden)closePop();else if(topId)close(topId);else call('leave')}
};
$('start').onclick=start;$('query').oninput=()=>results();$('query').onkeydown=e=>{if(e.key==='Enter')$('results').querySelector('button')?.click()};
$('power').onclick=()=>open('power');$('peek').onclick=toggleDesktop;$('more').onclick=()=>open('panel');$('time').onclick=()=>open('clock');$('net').onclick=()=>open('wifi');$('volume').onclick=()=>open('volume');
document.addEventListener('pointerdown',e=>{if(!e.target.closest('#startmenu,#context,#start,.wd-fly,.fx-menu,#mac-top,#mac-dock'))closePop()});
icons.oncontextmenu=e=>{if(e.target===icons)context(e)};
let hold;icons.addEventListener('pointerdown',e=>{if(e.target===icons&&e.button===0)hold=setTimeout(()=>context(e),650)});
for(let k of ['pointerup','pointercancel'])icons.addEventListener(k,()=>clearTimeout(hold));
document.onkeydown=e=>{if(e.defaultPrevented)return;if(e.key==='Escape')shell.back();if(e.key==='F4'&&e.altKey&&topId)close(topId)};
function releaseGesture(){
 if(resizeStart){const {id,edge}=resizeStart;resizeWindow([id,edge,3]);resizeStart=null}
 for(const w of wins.values()){
    if(w.endDrag)w.endDrag(false);
    if(w.moving)finishMotion(w)
 }
}
document.addEventListener('visibilitychange',()=>{if(document.hidden)releaseGesture()});
window.addEventListener('blur',releaseGesture);
window.onresize=()=>{if(!started)return;releaseGesture();desktop();for(let w of wins.values())place(w)};

