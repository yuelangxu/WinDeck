'use strict';
// Desktop files and the Explorer window share logical paths and the same Android store.
// A separate request space lets folder navigation and a desktop refresh run concurrently.
window.workspace=(()=>{
 const files=new Map(), pending=new Map(), packages=new Map();
 let seq=0, bin=false, ghost, hover, popup, syncTimer, activeDrag, terminal, lastClick, clipboard;
 const folderOf=p=>p.slice(0,p.lastIndexOf('/'));
 const desktopKey=name=>'file:'+name;
 const targets={homefolder:'desktop',recycle:'recycle',downloads:'downloads',deviceDownloads:'shared/Download',documents:'documents',drive:'library',system:'system',shared:'shared'};
 function request(op,data,done){
    const requestId=--seq;
    pending.set(requestId,done);
    call('fs',JSON.stringify({op,requestId,...data}));
 }
 function reply(r){
    if(!(r?.requestId<0))return false;
    const fn=pending.get(r.requestId);pending.delete(r.requestId);if(fn)fn(r);return true;
 }
 // Signal the first complete directory and recycle snapshot exactly once.
 let prime=0;
 function indexed(bit){
    if(prime===3)return;
    prime|=bit;
    if(prime===3&&typeof Desk!=='undefined'&&typeof Desk.homeReady==='function')Desk.homeReady()
 }
 function sync(){
    clearTimeout(syncTimer);
    syncTimer=setTimeout(()=>{
      if(activeDrag){sync();return}
      request('list',{path:'desktop'},r=>{
        if(!r.ok){indexed(1);return}
        if(activeDrag){sync();return}
        const old=[...files.keys()].join('\n');
        for(const k of files.keys())records.delete(k);
        files.clear();
        for(const item of r.items){
          const key=desktopKey(item.name);files.set(key,item);
          register(key,label(item),explorer.graphic(item),item.path,'file');
        }
        if(old!==[...files.keys()].join('\n')){desktop();window.macShell?.catalogChanged()}
        indexed(1)
      });
      request('trashList',{},r=>{
        if(!r.ok){indexed(2);return}
        bin=!!(r.items.length||r.remaining);window.macShell?.update();
        for(const img of document.querySelectorAll('img[src="icons/recycle.png"],img[src="icons/recycleFull.png"]')){
          const src=bin?'icons/recycleFull.png':'icons/recycle.png';if(img.getAttribute('src')!==src)img.src=src;
        }
        indexed(2)
      })
    },85)
 }
 function dismiss(){
    if(!popup)return false;
    popup.remove();popup=null;frame();return true;
 }
 function prompt(title,body,action,fn,value,icon='folder'){
    closePop();dismiss();const layer=node('div','desk-layer fx'),pane=node('div','fx-dialog');
    popup=layer;layer.append(pane);document.body.append(layer);
    pane.append(box('div','fx-caption',pic(icon),node('span','',title)),node('div','fx-description',body));
    const field=value===undefined?null:node('input','fx-field');
    if(field){field.value=value;field.maxLength=255;field.autocomplete='off';pane.append(field)}
    const ok=button(action,()=>{const v=field?.value;if(field&&!v.trim())return;dismiss();fn(v)},'fx-btn fx-primary');
    pane.append(box('div','fx-controls',ok,button('Cancel',dismiss,'fx-btn')));
    layer.onkeydown=e=>{if(e.key==='Escape'){e.preventDefault();dismiss()}else if(e.key==='Enter'&&e.target===field&&!e.isComposing)ok.click()};
    frame();
    if(field){field.focus();field.setSelectionRange(0,field.value.lastIndexOf('.')>0?field.value.lastIndexOf('.'):field.value.length)}
    else pane.lastChild.lastChild.focus();
 }
 function operation(op,data,done){
   if(['copy','move','zip','extract'].includes(op))hint('Working…',30000);
   request(op,data,r=>{
     if(!r.ok){hint(r.message||'File operation failed.',5200);return}
     if(done)done(r);hint(r.message||'');sync();explorer.refresh();
   });
 }
 function empty(){
   prompt('Empty Recycle Bin','Permanently delete the items in this Recycle Bin? This cannot be undone.','Empty',()=>{
     operation('emptyTrash',{},()=>explorer.clearUndo())
   },undefined,'recycle')
 }
 function transfer(item,dest,copy=false,pos){
   if(!item||item.root||!dest)return;
   if(dest==='recycle'){
     if(item.token||!item.writable)return;
     operation('trash',{path:item.path,version:item.version});return
   }
   if(item.token){
     explorer.restoreDrop(item,dest,name=>{
       if(dest==='desktop'&&pos!=null)savePosition(desktopKey(name),pos);
     });
     return;
   }
   const normalized=p=>p.replace(/^desktop(?=\/|$)/,'library/Desktop');
   const source=normalized(item.path),target=normalized(dest);
   if(source===target||target.startsWith(source+'/')){hint('Choose a folder outside this item.');return}
   if(folderOf(source)===target&&!copy)return;
   const op=copy||!item.writable?'copy':'move';
   operation(op,{path:item.path,version:item.version,dest,name:item.name},r=>{
     if(clipboard?.cut&&clipboard.item.path===item.path)clipboard=null;
     if(dest==='desktop'&&pos!=null)savePosition(desktopKey(item.name),pos);
   });
 }
 function newItem(isFolder){
    prompt(isFolder?'New folder':'New text document','Desktop','Create',name=>
      operation(isFolder?'mkdir':'create',{path:'desktop',name,text:''}),isFolder?'New folder':'New Text Document.txt',isFolder?'folder':'notepad');
 }
 let fly;
 function clearFly(){
   if(!fly)return false;
   fly.owner?.setAttribute('aria-expanded','false');fly.remove();fly=null;return true
 }
 function actions(root,close){
    const choose=(name,fn,icon)=>{
       const b=button(name,()=>{clearFly();close();fn()},'fx-tool');
       if(icon)b.prepend(pic(icon));root.append(b);return b
    };
    choose.line=()=>root.append(node('hr'));
    choose.sub=(name,fill)=>{
       const b=button(name,null,'fx-tool folder-menu');
       b.setAttribute('aria-haspopup','menu');b.setAttribute('aria-expanded','false');
       function expand(){
         if(fly?.owner===b)return;
         clearFly();fly=node('div','wd-fly');fly.owner=b;
         b.setAttribute('aria-expanded','true');
         fly.setAttribute('role','menu');document.body.append(fly);fill(actions(fly,close));
         const r=b.getBoundingClientRect(),width=fly.offsetWidth;
         fly.style.left=clamp(r.right+width<innerWidth?r.right-2:r.left-width+2,2,innerWidth-width-2)+'px';
         fly.style.top=clamp(r.top-4,2,bounds()[1]-fly.offsetHeight-3)+'px';
       }
       b.onclick=expand;
       b.onpointerenter=e=>{if(e.pointerType==='mouse')expand()};
       b.onkeydown=e=>{if(e.key==='ArrowRight'){e.preventDefault();expand();fly.querySelector('button')?.focus()}};
       root.append(b)
    };
    return choose;
 }
 function blankMenu(option){
    option.sub('View',v=>{
      for(const [title,size] of [['Large icons',55],['Medium icons',46],['Small icons',32]])
        v(title,()=>{icons.style.setProperty('--user-icon',size+'px');desktop()});
      v.line();v('Auto arrange icons',arrange)
    });
    option.sub('Sort by',s=>{
      function sort(type){
        const keys=[...icons.children].map(b=>b.dataset.key).filter(k=>records.has(k));
        keys.sort((a,b)=>type==='name'?look(a).name.localeCompare(look(b).name):look(a).icon.localeCompare(look(b).icon)||look(a).name.localeCompare(look(b).name));
        state.positions=Object.fromEntries(keys.map((k,i)=>[k,i]));call('positions',JSON.stringify(state.positions));desktop()
      }
      s('Name',()=>sort('name'));s('Item type',()=>sort('type'))
    });
    option('Refresh',()=>{sync();call('refresh')});option.line();
    if(clipboard){
      option('Paste',()=>transfer(clipboard.item,'desktop',!clipboard.cut));
      if(canLink(clipboard.item))option('Paste shortcut',()=>makeLink(clipboard.item,'desktop'));
      option.line()
    }
    option.sub('New',n=>{n('Folder',()=>newItem(true),'folder');n.line();n('Text Document',()=>newItem(false),'notepad')});
    option.line();window.desktopWall?.context(option);option('Screen resolution',()=>open('display'),'monitor');option('Personalize',()=>open('personal'),'settings')
 }
 function sendTo(item,option){
    option.sub('Send to',send=>{
       if(item.writable)send('Compressed (zipped) folder',()=>operation('zip',item),'archive');
       if(canLink(item))send('Desktop (create shortcut)',()=>makeLink(item,'desktop'),'monitor');
       send('Documents',()=>transfer(item,'documents',true),'folder')
    })
 }
 function openWith(item,option,ordinary){
   if(!item.dir&&!item.root&&!item.locked&&!item.token&&item.version&&item.size<=16384&&/\.(txt|md|log|csv)$/i.test(item.name)){
     option.sub('Open with',choose=>{
       choose('Text Editor',ordinary,'notepad');
       choose('Linux Tools',()=>request('linuxText',{path:item.path,version:item.version},res=>{
         if(res.ok&&typeof res.text==='string')call('linuxInput',res.text);
         else hint(res.message||'Choose another document.',4300)
       }),'run');
       if(item.size>8192)return;
       choose('Pocket Notes',()=>window.compatibilityLab.openDocument(item,'PocketNotes.app'),'notepad');
       choose('TabKit',()=>window.compatibilityLab.openDocument(item,'TabKit.app'),'notepad');
       choose('Word Count',()=>window.compatibilityLab.openDocument(item,'xv6-wc'),'documents');
     });
   }
 }
 function menu(id,option){
   const item=files.get(id);if(!item)return;
   option('Open',()=>openFile(id),explorer.graphic(item));
   openWith(item,option,()=>openFile(id));window.macShell?.fileOptions(option,item);
   if(explorer.labCandidate(item))option('Try in Compatibility Lab',()=>window.compatibilityLab.openBundle(item));
   if(item.dir)option('Open command window here',()=>terminalHere(item.path));
   if(!item.dir&&/\.zip$/i.test(item.name))option('Extract All…',()=>operation('extract',item),'folder');
   option.line();sendTo(item,option);option.line();
   option('Cut',()=>{clipboard={item,cut:true};hint('Choose a folder and select Paste.')});
   option('Copy',()=>{clipboard={item,cut:false};hint('Choose a folder and select Paste.')});
   if(item.dir&&clipboard)option('Paste',()=>transfer(clipboard.item,item.path,!clipboard.cut));
   option.line();
   if(canLink(item))option('Create shortcut',()=>makeLink(item,'desktop',true));
   option('Delete',()=>prompt('Delete '+(item.dir?'Folder':'File'),'Move “'+item.name+'” to the Recycle Bin?','Yes',()=>transfer(item,'recycle'),undefined,'recycle'));
   option('Rename',()=>prompt('Rename','Desktop','Rename',name=>operation('rename',{path:item.path,version:item.version,name}),item.name,explorer.graphic(item)));
   option.line();
   option('Properties',()=>show('desktop',{...item,properties:true}))
 }
 const isLink=item=>!item.dir&&/\.wdl$/i.test(item.name);
 const label=item=>isLink(item)?item.name.slice(0,-4):item.name;
 const builtIn=id=>Object.prototype.hasOwnProperty.call(cfg.items,id)&&records.has(id)&&
    (!look(id).action||look(id).action==='run');
 function canLink(item){
   return !item.root&&!item.token&&!isLink(item)&&(item.dir||!/\.(lnk|url|js|mjs|cjs|jse|vbs|vbe|wsf|wsh|hta|html?|bat|cmd|ps1|sh)$/i.test(item.name))
 }
 function makeLink(subject,dest,here=false,pos=null){
    let item=subject,kind,target,platform,icon,name;
    if(typeof subject==='string'){
      const id=subject,a=look(id),app=apps.find(v=>v.id===id);name=a.name;icon=a.icon;
      if(id.startsWith('apk:')){
        target=packages.get(id)?.path;
        if(!target)return hint('Open a Windows app first to initialize C:, then refresh Android Apps.',4500);
        kind='file';platform='Android'
      }
      else if(app){kind='file';target=app.installed?'system/'+app.path.slice(3):'library/'+app.path;platform='Windows'}
      else if(builtIn(id)){kind='app';target=id;platform=['android','androidspace','googleplay'].includes(id)?'Android':['linux','linuxapps'].includes(id)?'Linux':a.action==='run'?'Windows':'WinDeck'}
      else return;
    }else{
      if(item.root||item.token||isLink(item)||(!item.dir&&/\.(lnk|url|js|mjs|cjs|jse|vbs|vbe|wsf|wsh|hta|html?|bat|cmd|ps1|sh)$/i.test(item.name)))return;
      name=item.dir?item.name:item.name.replace(/\.(exe|msi|apk|aexe)$/i,'');icon=explorer.graphic(item);
      target=item.path;kind=item.dir?'folder':'file';
      platform=item.dir?'WinDeck':/\.(exe|msi)$/i.test(item.name)?'Windows':/\.(apk|aexe)$/i.test(item.name)?'Android':'WinDeck';
    }
    name=name.replace(/[\\/:*?"<>|\x00-\x1f]/g,'_').trim().replace(/[. ]+$/,'')||'Shortcut';
    if(!dest)return prompt('Shortcut','A shortcut cannot be placed in this folder. Create it on the desktop instead?','Yes',()=>makeLink(subject,'desktop'),undefined,'app');
    operation('shortcut',{name:name+(here?' - Shortcut':'')+'.wdl',path:dest,link:{kind,target,platform,icon}},
      r=>{
        if(dest==='programs')show('system/Programs');
        if(dest==='desktop'&&pos!=null&&r.entry?.name)savePosition(desktopKey(r.entry.name),pos);
      });
 }
 function catalogLink(){
    const w=wins.get('library');if(!w)return;
    const choices=apps.map(a=>a.id).concat(['notepad','winefile','fifteen','mines','linux','linuxapps']);
    const list=page('Add to Programs','Choose an application to index in C:\\Programs.');
    const grid=node('div','list');
    for(const id of choices) {
       const b=item(id);b.onclick=()=>{redraw('library');makeLink(id,'programs')};grid.append(b)
    }
    list.append(button('Cancel',()=>redraw('library')),grid);w.client.replaceChildren(list)
 }
 function follow(item){
    const fail=()=>hint('This shortcut is invalid or its target has moved.',4800);
    request('read',{path:item.path},r=>{
      if(!r.ok)return fail();
      let link;try{link=JSON.parse(r.text)}catch{return fail()}
      if(link?.version!==1||typeof link.target!=='string'||!link.target||link.target.length>4096)return fail();
      const {target,kind}=link;
      // Treat files as data. Only allow documented destinations, never commands or URLs.
      function proceed(){
        if(kind==='app'&&builtIn(target))return open(target);
        if(kind==='android'&&/^[a-z]\w*(\.[a-z]\w*)+$/i.test(target))return call('androidLaunch',target);
        if(!['folder','file'].includes(kind)||/\.(wdl|lnk|url|js|mjs|cjs|jse|vbs|vbe|wsf|wsh|hta|html?|bat|cmd|ps1|sh)$/i.test(target))return fail();
        request('stat',{path:target},s=>{
          if(!s.ok||!s.entry||s.entry.dir!==(kind==='folder'))return fail();
          const entry=s.entry;
          if(entry.dir)return show(entry.path);
          if(openMedia(entry))return;
          if(/\.(exe|msi|apk|aexe)$/i.test(entry.name))return call('runFile',entry.path);
          show(s.parent,entry);
        })
      }
      if(/^(shared|downloads|library\/Downloads)\//.test(item.path))prompt('Open shortcut?',target,'Open',proceed,undefined,'app');
      else proceed()
    })
 }
 function programFolders(){
   request('stat',{path:'system/Programs'},r=>{
     if(r.ok&&r.entry.dir)show('system/Programs');
     else hint('Select Add to Programs to create your first shortcut.',5000)
   })
 }
 function show(path,item){
   folder=path;let w=wins.get('computer');
   if(!w)spawn('computer');else{bring('computer');explorer.mount(w.client,path)}
   if(item)explorer.afterList(item)
 }
 // Cold native actions use stable catalog keys. Never replay a tap by position.
 function fromHome(o){
    if(!o||typeof o!=='object')return;
    const {kind,id,to}=o;
    if(kind==='dismiss'){closePop();return}
    if(!['open','menu','drop','link'].includes(kind)||typeof id!=='string')return;
    const valid=(key,version)=>{
       if(typeof key!=='string'||!records.has(key))return false;
       if(!key.startsWith('file:'))return true;
       const f=files.get(key);
       return !!(f&&typeof f.version==='string'&&f.version&&f.version===version)
    };
    if((id||kind!=='menu')&&!valid(id,o.version)||to&&!valid(to,o.targetVersion)){
       hint('The desktop changed. Select the item again.');sync();return
    }
    if(kind==='menu'){
       context({clientX:o.x,clientY:o.y,preventDefault(){},stopPropagation(){}},id);return
    }
    closePop();
    if(kind==='open'){open(id);return}
    const source=files.get(id),target=files.get(to);
    let dest=target?.dir?target.path:Object.prototype.hasOwnProperty.call(targets,to)?targets[to]:null;
    if(kind==='link'){
       if(to&&!dest||dest==='recycle')return;
       if(source?canLink(source):linkableApp(id))makeLink(source||id,dest||'desktop',false,!to&&Number.isInteger(o.slot)&&o.slot>=0?o.slot:null);
       return
    }
    if(!dest||id===to)return;
    if(source)transfer(source,dest,!!o.copy);
    else if(dest==='recycle')hint('Only files and folders can be recycled.');
    else if(dest!=='desktop'&&linkableApp(id))makeLink(id,dest);
 }
 function openFile(id){
   const item=files.get(id);if(!item)return;
   if(item.dir)return show(item.path);
   if(isLink(item))return follow(item);
   if(openMedia(item))return;
   if(/\.(exe|msi|apk|aexe)$/i.test(item.name))return call('runFile',item.path);
   show('desktop',item)
 }
 function savePosition(key,position){
    if(window.macShell?.move(key,position))return;
    state.positions=state.positions||{};
    state.positions[key]=position;call('positions',JSON.stringify(state.positions));
 }
 function position(x,y){
   const rect=icons.getBoundingClientRect(),cw=metric('--cw'),ch=metric('--ch'),rows=Math.max(1,Math.floor(icons.clientHeight/ch));
   const localX=window.macShell?.active()?rect.right-x-icons.scrollLeft:x-rect.left+icons.scrollLeft;
   return clamp(Math.floor(localX/cw),0,Math.max(0,Math.floor(icons.clientWidth/cw)-1))*rows+clamp(Math.floor((y-rect.top)/ch),0,rows-1)
 }
 function endDrag(){
    hover?.classList.remove('drop-target');hover=null;ghost?.remove();ghost=null;activeDrag=null;frame();
 }
 function dropAt(e){
    const hit=document.elementFromPoint(e.clientX,e.clientY);
    const el=hit?.closest('[data-drop]');
    let dest=el?.dataset.drop;
    if(!el&&hit&&(hit===icons||hit===screenEl||hit===windowsEl))dest='desktop';
    return {dest,el}
 }
 // A menu consumes the compatibility click, not the rest of the pointer
 // stream. Track the same pointer until release even if the menu takes focus.
 // A WebView may retarget the compatibility click to the menu under a lifted finger.
 // Guard that single release, never an independent pointer press or a keyboard command.
 let heldTap=null;
 function guardRelease(e){
    if(!e||!['touch','pen'].includes(e.pointerType))return;
    heldTap={id:e.pointerId,x:e.clientX,y:e.clientY,until:Infinity}
 }
 document.addEventListener('pointerdown',()=>{heldTap=null},true);
 for(const type of ['pointerup','pointercancel'])document.addEventListener(type,e=>{
    if(heldTap?.id===e.pointerId){heldTap.until=performance.now()+650;heldTap.x=e.clientX;heldTap.y=e.clientY}
 },true);
 document.addEventListener('click',e=>{
    if(!heldTap||!e.detail)return;
    const tap=heldTap;heldTap=null;
    if(performance.now()<=tap.until&&(e.pointerId===tap.id||Math.hypot(e.clientX-tap.x,e.clientY-tap.y)<16)){
       e.preventDefault();e.stopImmediatePropagation()
    }
 },true);
 function drag(source,item,art,name,hold,release,resetClick){
    source.draggable=false;
    source.querySelectorAll('img').forEach(i=>i.draggable=false);
    let suppress=false,press;
    source.addEventListener('click',e=>{
      if(suppress){e.preventDefault();e.stopImmediatePropagation()}
    },true);
    source.addEventListener('keydown',()=>{suppress=false});
    source.oncontextmenu=e=>{
      e.preventDefault();e.stopPropagation();
      if(activeDrag)return;
      if(press){if(!press.holdOnly)press.reveal(e)}
      else if(!suppress){suppress=true;hold(e)}
    };
    // Touch-action permits a quick vertical swipe in a list. Block native
    // scrolling after a hold so Chromium doesn't cancel the drag midstream.
    source.addEventListener('touchmove',e=>{
      if((press?.held||activeDrag===source)&&e.cancelable)e.preventDefault();
    },{passive:false});
    source.onpointerdown=e=>{
      if(!e.isPrimary||activeDrag||press)return;
      suppress=false;
      if(e.button!==0||source.closest('.fx-busy'))return;
      const id=e.pointerId;
      // Lists always belong to native scrolling until the user holds still.
      // Neither selection, scroll direction nor reaching the end arms a drag.
      const holdOnly=(e.pointerType==='touch'||e.pointerType==='pen')&&!source.classList.contains('icon');
      const x=e.clientX,y=e.clientY;
      let closeMenu;
      function consume(){
        suppress=true;lastClick=null;resetClick?.();
      }
      function reveal(event){
        if(!press||press.held||activeDrag||!source.isConnected)return;
        clearTimeout(timer);
        press.held=true;guardRelease(event);consume();
        closeMenu=hold(event);
      }
      const timer=setTimeout(()=>reveal(e),535);
      press={held:false,holdOnly,reveal};
      function stop(){
        clearTimeout(timer);press=null;
        document.removeEventListener('pointermove',move,true);
        document.removeEventListener('pointerup',up,true);
        document.removeEventListener('pointercancel',cancel,true);
        source.removeEventListener('lostpointercapture',cancel);
        window.removeEventListener('blur',cancel);
      }
      function move(m){
        if(m.pointerId!==id)return;
        if(!source.isConnected){cancel(m);return}
        if(!activeDrag){
          if(Math.hypot(m.clientX-x,m.clientY-y)<8)return;
          if(holdOnly&&!press.held){consume();stop();return}
          clearTimeout(timer);consume();activeDrag=source;
          closeMenu?.();closeMenu=null;closePop();
          ghost=box('div','drag-preview',pic(art),node('span','',name));
          document.body.append(ghost);frame()
        }
        if(activeDrag!==source)return;
        ghost.style.transform='translate3d('+m.clientX+'px,'+m.clientY+'px,0)';
        const hit=dropAt(m);
        if(hit.el!==hover){hover?.classList.remove('drop-target');hover=hit.el;hover?.classList.add('drop-target')}
      }
      function cancel(m){
        if(m.pointerId!=null&&m.pointerId!==id)return;
        consume();stop();closeMenu?.();
        if(activeDrag===source)endDrag();
      }
      function up(m){
        if(id!==m.pointerId)return;
        if(!activeDrag&&Math.hypot(m.clientX-x,m.clientY-y)>=8)consume();
        stop();if(activeDrag!==source)return;
        const {dest,el}=dropAt(m);
        endDrag();
        if(!source.isConnected)return;
        const pos=dest==='desktop'&&!el?position(m.clientX,m.clientY):null;
        if(item&&dest&&!(release&&dest==='desktop'&&!item.token&&folderOf(item.path)==='desktop'))
          transfer(item,dest,m.ctrlKey,pos);
        else if(release)release(m,dest,pos);
      }
      document.addEventListener('pointermove',move,true);
      document.addEventListener('pointerup',up,true);
      document.addEventListener('pointercancel',cancel,true);
      source.addEventListener('lostpointercapture',cancel);
      window.addEventListener('blur',cancel);
      source.setPointerCapture?.(id);
    }
 }
 function linkableApp(id){
    return builtIn(id)||packages.has(id)||apps.some(app=>app.id===id);
 }
 function launcher(b,id){
    const rec=look(id),file=files.get(id);
    if(file?!canLink(file):!linkableApp(id))return false;
    // Catalog entries are references. Dragging one creates a shortcut and
    // must never relocate its executable or move a program into the bin.
    drag(b,null,rec.icon,rec.name,e=>{context(e,id);return closePop},(m,dest,pos)=>{
      if(dest&&dest!=='recycle')makeLink(file||id,dest,false,pos);
    });
    return true;
 }
 function icon(b,k,index,order,grid){
    const f=files.get(k),a=look(k);
    if(f?.dir)b.dataset.drop=f.path;else if(targets[k])b.dataset.drop=targets[k];
    b.dataset.key=k;
    if(f&&isLink(f))b.classList.add('shortcut');
    if(f)b.onclick=()=>{
       const now=performance.now();if(lastClick?.key===k&&now-lastClick.time<650){lastClick=null;open(k);return}
       lastClick={key:k,time:now};icons.querySelector('.active')?.classList.remove('active');b.classList.add('active')
    };
    drag(b,f,a.icon,a.name,e=>{context(e,k);return closePop},(m,dest)=>{
       if(dest==='recycle'&&!f){
          if(k.startsWith('run_')){const app=apps.find(v=>v.id===k);if(app&&!app.installed)show('library');else hint('This is an installed program shortcut.');}
          else hint('Only files and folders can be recycled.');return;
       }
       if(m.target&&!m.target.isConnected)return;
       if(!f&&dest&&dest!=='desktop'){
          if(linkableApp(k)&&dropAt(m).el!==b)makeLink(k,dest);
          return;
       }
       if((!dest&&document.elementFromPoint(m.clientX,m.clientY)?.closest('.win'))||dest==='recycle')return;
       const n=position(m.clientX,m.clientY);const swap=order[n];
       if(window.macShell?.move(k,n,swap,index))return;
       if(swap){state.positions=state.positions||{};state.positions[swap]=index}savePosition(k,n);desktop();
    })
 }
 let play=null,packageKey='';
 function paths(rows){
    for(const row of rows){
       const old=packages.get('apk:'+row.pkg);
       if(old&&old.name===row.name&&row.path)old.path=row.path
    }
 }
 const hostIcon=id=>packages.has(id)&&!packages.get(id).isolated;
 function updatePackages(rows){
    const cache=JSON.stringify(rows.map(({pkg,name,isolated})=>[pkg,name,!!isolated]));
    if(packageKey===cache){paths(rows);return}
    packageKey=cache;
    for(const k of packages.keys())records.delete(k);
    packages.clear();
    for(const r of rows){const k='apk:'+r.pkg;packages.set(k,r);register(k,r.name,'app',r.isolated?(r.packageName||'Private session'):r.pkg,'android')}
    if(wins.has('android'))redraw('android');window.macShell?.catalogChanged();
    desktop()
 }
 function android(client){
    const list=page('Android Apps','Apps marked (WinDeck) run in isolated sessions. Other apps use the tablet display bridge. Long-press to locate the .aexe file.');
    list.append(ribbon(['googleplay','androidspace','sharedfiles']));
    if(!packages.size)list.append(node('p','','Reading installed applications…'));
    else list.append(items([...packages.keys()]));
    client.append(list)
 }
 let checkSpace;
 function playStatus(status){
   clearTimeout(checkSpace);
   const previous=play;play=status;
   if(!wins.has('androidspace'))return;
   if(!previous||JSON.stringify(previous)!==JSON.stringify(status))redraw('androidspace');
   const refresh=()=>{
      const panel=wins.get('androidspace');if(!panel)return;
      if(topId==='androidspace'&&!document.hidden&&!panel.moving&&!panel.el.hidden)call('playCheck');
      else checkSpace=setTimeout(refresh,4200)
   };
   checkSpace=setTimeout(refresh,4200)
 }
 function space(client){
   const body=page('Android Space','Choose where Android applications open and browse their files.');
   const tools=ribbon(['android','googleplay','sharedfiles']);
   tools.append(button('Refresh',()=>call('playCheck')));
   body.append(tools,node('h3','','Google Play'));
   if(!play){body.append(node('p','','Checking installed components…'));client.append(body);return}
   const labels={ABSENT:'Missing',DISABLED:'Disabled',NOT_LAUNCHABLE:'Unavailable',UNVERIFIED:'Unverified',AVAILABLE:'Available'};
   const instance=play.linked?'Android Space':'Not connected';
   const target=play.target==='TABLET'?'This device':play.target==='ANDROID_SPACE'?instance:'No compatible environment';
   body.append(node('p','',play.reason));
   const info=node('dl','space-details');
   for(const [title,value] of [['Open with',target],['Play Store',labels[play.store]],['Play services',labels[play.services]],['Google Services Framework',labels[play.framework]],['USB connection',play.linked?'Connected':'Not connected']]){
      info.append(node('dt','',title),node('dd','',value||'Unknown'))
   }
   body.append(info);
   if(play.linked){
      const actions=box('div','space-actions');
      if(play.local)actions.append(button(play.preferLinked?'Use this device':'Use '+instance,()=>call('playSource',play.preferLinked?'device':'linked'),'fx-btn'));
      actions.append(button('Disconnect',()=>call('playSource','disconnect'),'fx-btn'));
      body.append(actions,node('p','','If this device lacks Google services, Google Play uses Android Space. Apps and accounts stay on the connected PC.'))
   }else{
      body.append(node('p','','You can connect a separate Android space on a PC using USB.'))
   }
   const details=node('details','space-provider');
   details.append(node('summary','','Connection details'),
      node('p','',play.linked?'Provider: LDPlayer '+play.instance+' on the connected PC. Only the separate Play window is displayed.':
        'To connect, open LDPlayer on the PC, run Start-AndroidSpace.ps1 and select Refresh.'),
      node('p','',play.linked&&play.folders?'File sharing is enabled for Download / WinDeck. Confirm each copy in Shared folders.':'To enable file sharing, start the helper with -Files.'),
      node('p','','The Play Store manages sign-in and certification. The USB link does not install Google services.'));
   body.append(details,
      node('h3','','Files and programs'),
      node('p','','C:\\Programs holds Android launchers. Apps installed on this device keep their own Android data. WinDeck files are in the D: library.'),
      button('C:\\Programs',()=>show('system/Programs'),'fx-btn'),
      button('D:\\',()=>show('library'),'fx-btn'),
      button('Android storage',()=>show('shared'),'fx-btn'));
   client.append(body)
 }
 function openMedia(item){
    if(item&&!item.dir&&/\.(ipa|qoi)$/i.test(item.name)){deskIos.open(item);return true}
    if(!item||item.dir||!/\.(jpeg|jpg|png|webp|bmp|gif|heic|heif|avif|mp3|m4a|aac|wav|ogg|flac|opus)$/i.test(item.name))return false;
    deskMedia.open(item);return true
 }
 let startFolder='desktop';
 function terminalHere(path){
    if(terminal?.log.isConnected){
       if(terminal.input.disabled)return hint('Wait for the current command to finish.');
       const w=wins.get('linux');if(w){bring('linux');terminal.change(path);return}
    }
    startFolder=path;open('linux')
 }
 function linux(client){
    let cwd;
    const log=node('pre','','ARM64 Linux\n$WD_C   $WD_D   $WD_DESKTOP   $WD_DOWNLOADS   $WD_DOCUMENTS\nCommands use WinDeck permissions. Only run commands you trust.\n');
    const change=path=>{
        cwd=path;const [root,...parts]=path.split('/');
        let label=({system:'C:\\',library:'D:\\',desktop:'D:\\Desktop',downloads:'Downloads',documents:'Documents',shared:'Android storage'})[root]||root;
        if(parts.length)label+=(label.endsWith('\\')?'':'\\')+parts.join('\\');
        log.textContent+='\nWorking folder   '+label+'\n';log.scrollTop=log.scrollHeight;
    };
    change(startFolder);startFolder='desktop';
    const input=node('input');input.placeholder='Enter a command';input.spellcheck=false;input.autocomplete='off';
    const run=e=>{if(!e.isTrusted)return;const cmd=input.value.trim();if(!cmd||input.disabled)return;input.value='';input.disabled=true;
      log.textContent+='\n$ '+cmd+'\n';log.scrollTop=log.scrollHeight;call('linux',JSON.stringify({command:cmd,path:cwd}))};
    input.onkeydown=e=>{if(e.key==='Enter'&&!e.isComposing){e.preventDefault();run(e)}};
    client.append(box('section','terminal',log,box('div','',node('b','','$'),input,button('Run',run))));
    terminal={log,input,change};
 }
 function output(text){
    if(!terminal?.log.isConnected)return;
    terminal.log.textContent=(terminal.log.textContent+text+'\n').slice(-65536);
    terminal.log.scrollTop=terminal.log.scrollHeight;terminal.input.disabled=false;terminal.input.focus();
 }
 function backend(name){
    if(terminal?.log.isConnected&&name&&!terminal.backend){
      terminal.log.textContent=name+'\n'+terminal.log.textContent;terminal.backend=name;
    }
 }
 function androidFolder(id){
   const p=packages.get(id)?.path;
   if(p)show(folderOf(p));else hint('C: is unavailable. Start a Windows program first and refresh Android Apps.',5000)
 }
 return {guardRelease,fromHome,openWith,paths,hostIcon,space,playStatus,openMedia,terminalHere,androidFolder,isLink,label,actions,clearFly,makeLink,canLink,sendTo,catalogLink,follow,backend,programFolders,newFolder:()=>newItem(true),newDocument:()=>newItem(false),sync,reply,overlay:()=>!!(activeDrag||popup),dismiss,full:()=>bin,empty,open:openFile,show,fileMenu:menu,blankMenu,drag,icon,launcher,operation,transfer,fileKeys:()=>[...files.keys()],androidKeys:()=>[...packages.keys()],android,apps:updatePackages,linux,output,
  get clip(){return clipboard},set clip(c){clipboard=c}};
})();

