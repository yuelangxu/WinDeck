'use strict';
// One Explorer per desktop, sharing the same asynchronous Android file bridge.
window.explorer = (() => {
  let current, sequence = 0, undo, after;
  function watchFolder(path){
    if(typeof Desk!=='undefined'&&typeof Desk.watchFolder==='function')Desk.watchFolder(path)
  }
  const pointing=new Set();
  document.addEventListener('pointerdown',e=>{
    if(e.target.closest?.('.fx'))pointing.add(e.pointerId)
  },true);
  for(const type of ['pointerup','pointercancel'])document.addEventListener(type,e=>{
    if(pointing.delete(e.pointerId))current?.released()
  },true);
  window.addEventListener('blur',()=>{pointing.clear();current?.released()});
  const locations = new Map([
    ['', ['Computer','computer']], ['libraries',['Libraries','library']],['favorites',['Favorites','folder']],
    ['desktop',['Desktop','folder']],['system',['Local Disk (C:)','disk']], ['library', ['Library (D:)','disk']],
    ['downloads', ['Downloads','downloads']], ['documents', ['WinDeck Documents','documents']],
    ['shared', ['Android storage','disk']], ['shared/Download', ['Device downloads','downloads']],
    ['shared/Documents',['Documents','documents']], ['shared/Pictures',['Pictures','pictures']],
    ['shared/DCIM',['Camera','pictures']], ['shared/Music',['Music','music']],
    ['shared/Movies',['Videos','video']], ['recycle',['Recycle Bin','recycle']]
  ]);
  const leaf = p => p.slice(p.lastIndexOf('/') + 1);
  const parent = p => p.includes('/') ? p.slice(0, p.lastIndexOf('/')) : '';
  const title = p => window.luna?.location(p) || locations.get(p)?.[0] || leaf(p);
  const folderIcon = p => locations.get(p)?.[1] || 'folder';
  // Drive letters are reserved for real Wine mappings. The other locations
  // have shell names, because assigning a drive would mislead Windows apps.
  const names=new Map([
    ['system','C:'],['library','D:'],['desktop','D:\\Desktop'],
    ['downloads','Downloads'],['documents','WinDeck Documents'],['shared','Android storage']
  ]);
  const aliases=new Map([
    ['my computer',''],['my documents','documents'],['computer',''],['desktop','desktop'],['windeck downloads','downloads'],['documents','documents'],
    ['device downloads','shared/Download'],['device documents','shared/Documents'],
    ['libraries','libraries'],['favorites','favorites'],['recycle bin','recycle']
  ]);
  for(const [id,name] of names)aliases.set(name.toLowerCase(),id);
  function addressFor(path){
    const [root,...parts]=path.split('/');
    if(!names.has(root))return title(path);
    return names.get(root)+(parts.length||root==='system'||root==='library'?'\\'+parts.join('\\'):'');
  }
  function addressTarget(value,base){
    let s=value.trim().replace(/\\/g,'/');
    if(s.startsWith('"')&&s.endsWith('"'))s=s.slice(1,-1);
    if(!s||s.startsWith('//')||/[\u0000-\u001f"]/.test(s))return null;
    s=s.replace(/^\/sdcard(?=\/|$)/i,'Android storage');
    const parts=s.split(/\/+/),first=parts[0].toLowerCase();
    let root;
    if(window.win11?.active()&&(first==='this pc'||first==='home')){root=first==='home'?'favorites':'';parts.shift()}
    else if(aliases.has(first)){root=aliases.get(first);parts.shift()}
    else if(names.has(base.split('/')[0])){
      root=s.startsWith('/')?base.split('/')[0]:base;
    }else return null;
    const result=root?root.split('/'):[];
    if(!names.has(result[0]))return parts.some(Boolean)?null:root;
    for(const part of parts){
      if(!part||part==='.')continue;
      if(part==='..'){if(result.length===1)return null;result.pop()}
      else if(part.startsWith('.')||part.includes(':'))return null;
      else result.push(part);
    }
    return result.join('/');
  }
  const ext = item => item.name.toLowerCase().split('.').pop();
  const labCandidate = item => !item.root && !item.locked && !item.token &&
    (item.dir ? /\.app$/i : /\.(?:mach-?o|app\.zip)$/i).test(item.name);
  const reads = new Set(['roots','list','trashList','stat','read','linuxInfo']);
  const runnable = item => !item.dir && /\.(exe|msi|apk|xapk|apkx|apkm|apks|aexe)$/i.test(item.name);
  const textFile = item => !item.dir && /(?:\.(txt|ini|conf|log|cfg|json|xml|md|csv|bat|cmd|js|html|css|yaml|yml|reg|nfo)|^readme|^license)$/i.test(item.name);
  function graphic(item) {
    if(item.dir) return item.bundle?'app':folderIcon(item.path);
    const art=window.desktopArt?.file(item.path);
    if(art)return art;
    const type = ext(item);
    if(['exe','apk','xapk','apkx','apkm','apks','aexe','lexe','macexe','iosexe','msi','com','wdl','deb','ipa','pkg','dmg','appimage','macho','mach-o'].includes(type)) return 'app';
    if(['zip','rar','7z','tar','gz'].includes(type)) return 'archive';
    if(['png','gif','bmp','jpg','jpeg','webp'].includes(type)) return 'wallpaper';
    if(['mp3','wav','flac','ogg','m4a'].includes(type)) return 'music';
    if(['mp4','avi','webm','mkv'].includes(type)) return 'video';
    return 'notepad';
  }
  function size(bytes) {
    if(!Number.isFinite(bytes) || bytes < 0) return '';
    let n=0;
    while(bytes >= 1024 && n<4){ bytes/=1024; n++; }
    return (n===0 ? bytes : bytes.toFixed(bytes<10 ? 1 : 0))+' '+['B','KB','MB','GB','TB'][n];
  }
  function kind(item) {
    if(item.root) return 'Location';
    if(item.dir){
      if(item.bundle==='IOS')return 'iOS app bundle';
      if(item.bundle==='MACOS')return 'macOS app bundle';
      return item.bundle==='BOTH'?'Application bundle':'File folder';
    }
    if(workspace.isLink(item))return 'Shortcut';
    if(labCandidate(item))return /\.app\.zip$/i.test(item.name)?'Mac app archive':'Mach-O file';
    if(ext(item)==='ipa')return 'iOS app package';
    if(ext(item)==='qoi')return 'QOI image';
    if(ext(item)==='aexe')return 'Android application';
    if(ext(item)==='lexe')return 'Linux application';
    if(ext(item)==='macexe')return 'macOS application';
    if(ext(item)==='iosexe')return 'iOS application';
    if(ext(item)==='deb')return 'Debian package (inspect)';
    if(ext(item)==='elf')return 'Linux ELF (inspect)';
    if(ext(item)==='appimage')return 'AppImage (inspect)';
    const format={dmg:'Mac disk image',pkg:'Installer package'};
    if(Object.prototype.hasOwnProperty.call(format,ext(item)))return format[ext(item)]+' (file only)';
    if(runnable(item))return ['apk','xapk','apkx','apkm','apks'].includes(ext(item))?'Android package':ext(item)==='msi'?'Windows Installer':'Application';
    if(ext(item)==='txt') return 'Text document';
    return item.name.includes('.') ? ext(item).toUpperCase()+' file' : 'File';
  }
  const modified = time => time>0 ? new Date(time).toLocaleDateString() : '';
  const collator = new Intl.Collator(undefined,{numeric:true, sensitivity:'base'});

  function mount(client, initial='') {
    if(current?.alive() && current.client===client){ current.go(initial); return; }
    current?.unwatch();
    let path='', listing, pending, selected, overlay, denied=false, history=[], index=-1;
    // Drives and named locations open on one click. Consume only a matching
    // second click after the old row has been replaced under the pointer.
    let landingClick=null;
    function repeatedLocationClick(e,now){
      const last=landingClick;landingClick=null;
      if(!last||!e.detail||last.target!==path||now-last.at>430)return false;
      return Math.hypot(e.clientX-last.x,e.clientY-last.y)<=22;
    }
    let sortKey='name', direction=1, tiles=false, visible=[], shown=0, lastRow;
    const panel=node('div','fx'), nav=node('div','fx-nav'), crumbs=node('div','fx-path'),
      bar=node('div','fx-bar'), sidebar=node('div','fx-side'), area=node('div','fx-area'),
      scroll=node('div','fx-scroll'), rows=node('div','fx-rows'), head=node('div','fx-head'),
      footer=node('div','fx-footer'), notice=node('div','fx-notice'), search=node('input','fx-search');
    const back=button('←',()=>travel(-1),'fx-orb','Back'),
      forward=button('→',()=>travel(1),'fx-orb','Forward'),
      up=button('↑',()=>go(parent(path)),'fx-up','Up one level'),
      reload=button('⟳',refresh,'fx-up','Refresh');
    const alive=()=>panel.isConnected && current?.client===client;
    const trash=()=>path==='recycle';
    const canAdd=()=>!!(path && !trash() && !denied && listing?.writable);
    const selectedWrite=()=>!!(selected && !selected.root && selected.writable && !trash() && path);
    const statusText=node('span');
    search.type='search'; search.autocomplete='off'; search.setAttribute('aria-label','Search this folder');
    search.oninput=()=>{selected=null; renderRows();};
    notice.setAttribute('role','status'); notice.hidden=true;
    const address=node('input','fx-address');
    address.hidden=true;address.maxLength=4096;address.spellcheck=false;address.autocomplete='off';
    address.autocapitalize='off';address.enterKeyHint='go';address.setAttribute('aria-label','Folder address');
    const editPath=button('✎',()=>address.hidden?editAddress():submitAddress(),'fx-edit-path','Edit address (Ctrl+L)');
    const location=box('div','fx-location',crumbs,address,editPath);
    const folders=button('Folders',()=>showFolders(!panel.classList.contains('fx-show-side')),'fx-tool fx-folders','Navigation pane');
    folders.prepend(pic('folder'));
    const shade=button('',()=>showFolders(false),'fx-shade','Close navigation pane');
    function showFolders(show){
      panel.classList.toggle('fx-show-side',show);folders.setAttribute('aria-expanded',String(show));
    }
    function editAddress(){
      if(pending||overlay)return;
      showFolders(false);
      if(address.hidden)address.value=addressFor(path);
      crumbs.hidden=true;address.hidden=false;
      editPath.textContent='→';editPath.title=editPath.ariaLabel='Go to address';
      address.focus({preventScroll:true});address.select();
    }
    function endAddress(){
      if(address.hidden)return;
      address.hidden=true;crumbs.hidden=false;crumbs.scrollLeft=crumbs.scrollWidth;
      editPath.textContent='✎';editPath.title=editPath.ariaLabel='Edit address (Ctrl+L)';
    }
    function submitAddress(){
      if(pending||overlay)return;
      const target=addressTarget(address.value,path);
      if(target===null){notify('Enter a folder on C: or D:, or a location such as Android storage.');address.focus();return}
      endAddress();
      if(!target.includes('/'))return go(target);
      // Resolve typed files through the same storage checks as a double-click.
      // Selecting a file by address never starts an installer on its own.
      const resolved=res=>{
        if(res.entry.dir)go(target);
        else go(parent(target),null,false,res.entry);
      };
      if(target.startsWith('shared/'))resolved.needAccess=()=>go('shared');
      send('stat',{path:target},resolved);
    }
    crumbs.onclick=e=>{if(!e.target.closest('button'))editAddress()};
    location.onfocusout=e=>{if(!location.contains(e.relatedTarget))endAddress()};
    editPath.onpointerdown=e=>{if(!address.hidden)e.preventDefault()};
    panel.tabIndex=-1;
    scroll.append(head, rows); area.append(scroll);
    nav.append(back,forward,up,location,reload,box('div','fx-find',search,pic('search')));
    panel.append(nav,bar,box('div','fx-split',sidebar,shade,area),notice,footer);
    client.replaceChildren(panel);
    const skin=window.luna?.explorer({
      panel,nav,bar,sidebar,scroll,rows,search,back,forward,up,reload,location,crumbs,address,editPath,
      go,refresh,showFolders,editAddress,submitAddress,organize,nameForm,copy,paste,remove,properties,openItem,restore,
      popup,closePopup,title,folderIcon,kind,size,graphic,modified,addressFor,
      view:()=>{tiles=!tiles;drawBar();renderRows()},
      capture:()=>({path,stack:history.slice(),index,tiles,sortKey,direction,filter:search.value,top:scroll.scrollTop,shown,
        mark:selected?{path:selected.path,token:selected.token,version:selected.version}:null}),
      visit:(view,select)=>go(view.path,null,false,null,{view,select}),
      sort:(key,dir)=>{sortKey=key;direction=dir;renderRows()},
      state:()=>({path,selected,tiles,listing,denied,undo,sortKey,direction,canAdd:canAdd(),canWrite:selectedWrite(),trash:trash(),pending,overlay})
    });
    function notify(text='') {
      notice.hidden=!text;
      notice.replaceChildren(node('span','',text),button('×',()=>notify(),'','Dismiss'));
    }
    // Android may reparent this WebView while the file bridge is hidden. A
    // dropped request must not leave the old Explorer window permanently busy.
    // Refresh filesystem changes without putting the foreground navigation and
    // write channel into "busy" state. A stale read must not replace another
    // tab, clear a selection during a drag or dismiss a file-in-use prompt.
    let verifyWrites=false,watchPath='',watchTimer=0,probe,again=false,quietUntil=0;
    function idle(ms=650){quietUntil=performance.now()+ms}
    scroll.addEventListener('scroll',()=>idle(300),{passive:true});
    function cancelProbe(){
      clearTimeout(watchTimer);clearTimeout(probe?.timeout);
      watchTimer=0;again=false;probe=null;
    }
    function unwatch(){
      cancelProbe();
      if(watchPath){watchPath='';watchFolder('')}
    }
    function occupied(){
      return !!(pending||overlay||!address.hidden||pointing.size||workspace.overlay?.()||
        performance.now()<quietUntil||panel.closest('.dragging'))
    }
    function schedule(delay=120){
      if(!again||probe||watchTimer||!alive())return;
      watchTimer=setTimeout(()=>{
        watchTimer=0;
        if(!again||!alive()||!watchPath||watchPath!==path)return;
        if(occupied()){schedule(450);return}
        if(listing.items.length>2048){
          again=false;notify('This folder changed. Refresh to load the latest files.');return
        }
        again=false;
        const slot=probe={requestId:++sequence,source:listing};
        slot.timeout=setTimeout(()=>{if(slot===probe){probe=null;schedule()}},15000);
        call('fs',JSON.stringify({op:'list',path,limit:Math.max(1024,listing.items.length),requestId:slot.requestId}))
      },Math.max(delay,quietUntil-performance.now()+5))
    }
    function folderChanged(route){
      if(!alive()||!watchPath||route!==path||route!==watchPath)return;
      again=true;schedule()
    }
    function observed(result){
      const old=probe.source;
      clearTimeout(probe.timeout);probe=null;
      if(!alive()||listing!==old||watchPath!==path){schedule();return}
      if(occupied()||again){again=true;schedule();return}
      if(!result.ok||result.path!==path||!Array.isArray(result.items))return;
      const same=(a,b)=>a.path===b.path&&a.version===b.version&&a.dir===b.dir&&a.writable===b.writable&&a.bundle===b.bundle;
      if(old.items.length===result.items.length&&old.next===result.next&&old.total===result.total&&
          old.writable===result.writable&&old.items.every((it,i)=>same(it,result.items[i])))return;
      const previous=selected,position=scroll.scrollTop,shownBefore=shown;
      listing=result;
      // A changed revision is a new selection for write purposes.
      selected=previous?result.items.find(i=>same(i,previous))||null:null;
      if(canAdd())scroll.dataset.drop=path;else delete scroll.dataset.drop;
      drawBar();renderRows();
      while(shown<Math.min(shownBefore,visible.length))appendRows();
      scroll.scrollTop=position;
    }
    function release(){
      clearTimeout(pending.timeout);
      pending=null;panel.classList.remove('fx-busy');panel.removeAttribute('aria-busy');
    }
    function send(op,data={},done,retried=false) {
      if(!alive() || pending)return;
      const read=reads.has(op);
      if(!read && verifyWrites){
        const message='Refresh the folder before making another change.';
        return overlay?.error ? invalid(message) : notify(message);
      }
      const requestId=++sequence;
      const req=pending={op,requestId,done,started:performance.now()};
      panel.classList.add('fx-busy');panel.setAttribute('aria-busy','true');
      if(!done.background)statusText.textContent=op==='import'?'Importing…':op==='copy'||op==='move'?'Transferring…':'Working…';
      // Replay reads once with a fresh ID. A mutation might already have
      // completed, so never submit one twice, even when focus returns.
      if(read && !retried)req.retry=()=>{
        if(pending!==req||!alive())return;
        release();send(op,data,done,true);
      };
      req.timeout=setTimeout(()=>{
        if(pending!==req||!alive())return;
        if(req.retry)return req.retry();
        if(!read)verifyWrites=true;
        reply({ok:false,requestId,message:read?'The folder did not respond. Try Refresh.':
          'No confirmation received. The change may still finish. Refresh the folder before trying again.'});
      },req.retry?3000:read?18000:90000);
      try { call('fs',JSON.stringify({...data,op,requestId})); }
      catch(e){reply({ok:false,requestId,message:'The file service is unavailable.'});}
    }
    function reply(result) {
      if(probe&&probe.requestId===result?.requestId){observed(result);return}
      if(!alive() || !pending || result?.requestId!==pending.requestId)return;
      const {done,op}=pending;
      release();
      if(done.isList && result.ok)verifyWrites=false;
      if((op==='read'||op==='linuxInfo') && listing)updateFooter();
      if(!result.ok) {
        if(done.isList)after=null;
        if(result.error==='exists' && done.renameConflict){
          updateFooter();return done.renameConflict();
        }
        if(result.error==='permission' && done.needAccess)return done.needAccess();
        if(result.error==='permission' && done.isList) {
          showList({path:done.target,items:[],writable:false},done.index,true);
          return;
        }
        const error=result.message || 'Could not complete that operation.';
        if(!done.background)call('cue','error');
        if(overlay?.error){overlay.error.hidden=false;overlay.error.textContent=error;}
        else notify(error);
        if(!listing){
          showList({path:'',items:[],writable:false});
          notify(error);
        }else updateFooter();
        return;
      }
      done(result);
    }
    function go(target='', destination=null, preserve=false, locate=null, tab=null) {
      if(overlay?.querySelector('.fx-menu'))closePopup();
      if(overlay)return;
      if(pending?.done.isList){release();after=null}
      if(pending)return;
      showFolders(false);endAddress();
      target=String(target || '');
      function commit(res,merged=false,blocked=false){
        if(!tab){showList(res,destination,blocked,merged);return}
        const v=tab.view;
        history=v.stack.slice();index=v.index;tiles=v.tiles;sortKey=v.sortKey;direction=v.direction;
        tab.select();showList(res,index,blocked);
        if(v.filter&&!blocked){search.value=v.filter;search.oninput()}
        if(v.top>0&&!blocked){
          while(shown<Math.min(v.shown||0,visible.length)&&scroll.scrollHeight-scroll.clientHeight<v.top)appendRows();
          scroll.scrollTop=v.top
        }
        if(v.mark&&!blocked){
          const m=v.mark,pos=visible.findIndex(i=>m.token?i.token===m.token:i.path===m.path&&i.version===m.version);
          const row=pos>=0&&pos<shown&&rows.querySelectorAll('.fx-row')[pos];
          if(row)select(row,visible[pos])
        }
      }
      if(['libraries','favorites'].includes(target)){
        const keys=target==='libraries'?['documents','shared/Documents','shared/Music','shared/Pictures','shared/Movies','shared/DCIM']:['desktop','downloads','shared/Download','recycle'];
        commit({path:target,writable:false,items:keys.map(p=>({dir:true,root:true,name:title(p),path:p}))});return;
      }
      const done=res=>{
        const merged=preserve && res.path===path;
        if(locate&&res.next>0&&!res.items.some(i=>i.path===locate.path))res.items.push(locate);
        commit({...res,path:target},merged);
        if(locate){
          const pos=visible.findIndex(i=>i.path===locate.path);
          if(pos<0)return notify('This file is no longer in the folder.');
          while(shown<=pos)appendRows();
          const row=rows.querySelectorAll('.fx-row')[pos];
          select(row,visible[pos]);row.focus({preventScroll:true});row.scrollIntoView({block:'center'});
        }
      };
      if(tab)done.needAccess=()=>commit({path:target,items:[],writable:false},false,true);
      done.target=target;done.isList=true;done.index=destination;done.background=preserve;
      send(target==='recycle'?'trashList':target?'list':'roots',{path:target},done);
    }
    function travel(delta){const i=index+delta;if(i>=0&&i<history.length)go(history[i],i);}
    function refresh(){
      if(!alive() || overlay)return;
      if(!pending)go(path,index,true);
      else if(pending.done.isList && performance.now()-pending.started>=300)pending.retry?.();
    }
    function showList(res,destination=null,permission=false,preserve=false) {
      const target=res.path || '';
      if(destination!=null && destination>=0)index=destination;
      else if(history[index]!==target){history.splice(index+1);history.push(target);index=history.length-1;}
      if(!target && !res.granted && !res.items.some(i=>i.path==='shared')){
        res.items.push({path:'shared',name:'Android storage',dir:true,root:true,locked:true});
      }
      const last=preserve ? selected:null,top=preserve ? scroll.scrollTop:0;
      if(listing&&path!==target&&!permission&&!preserve)call('cue','navigate');
      path=target;listing=res;denied=permission;
      const watched=permission||!target||['favorites','libraries','recycle'].includes(target)?'':target;
      if(watched!==watchPath){
        cancelProbe();watchPath=watched;watchFolder(watched)
      }
      if(canAdd())scroll.dataset.drop=path;else delete scroll.dataset.drop;
      const win=wins.get('computer');
      if(win){
         const t=title(path);win.cap.querySelector('span').textContent=t;
         win.cap.querySelector('img').src=pic(folderIcon(path)).src;
      }
      selected=last ? res.items.find(i=>last.token ? i.token===last.token : i.path===last.path):null;
      if(!preserve)search.value='';
      search.placeholder='Search '+title(path);search.disabled=permission;
      notify(); closePopup();
      back.disabled=index<=0; forward.disabled=index>=history.length-1; up.disabled=!path;
      crumbs.replaceChildren();
      crumbs.title=addressFor(path);
      let route='';
      function crumb(p) {
        if(p)crumbs.append(node('span','fx-sep','›'));
        const b=button(p?title(p):'',()=>p===path?editAddress():go(p),'',addressFor(p));
        if(!p)b.append(pic('computer'));
        if(p&&!['recycle','favorites','libraries'].includes(p))b.dataset.drop=p;
        if(p===path)b.setAttribute('aria-current','page');
        crumbs.append(b);
      }
      crumb('');
      if(path)for(const part of path.split('/')){route+=(route?'/':'')+part;crumb(route);}
      crumbs.scrollLeft=crumbs.scrollWidth;
      drawSide(); drawBar(); renderRows(); scroll.scrollTop=top;
      if(!preserve&&topId==='computer'&&menu.hidden&&ctx.hidden)panel.focus({preventScroll:true});
      if(after&&target===parent(after.path)){
         const next=after,file=listing.items.find(n=>n.path===next.path);after=null;
         if(file){
            if(next.properties)properties(file);
            else if(next.verb)invoke(next,next.verb);
            else openItem(file)
         }else if(next.verb)notify('The file has moved. Refresh the folder and try again.')
      }
    }
    function drawSide() {
      sidebar.replaceChildren();
      function place(p,text,group=false){
        const b=button('',()=>go(p),(group?'fx-group ':'')+(p===path?'fx-current':''),title(p));
        b.append(pic(folderIcon(p)),node('span','',text||title(p)));
        if(p&&!['favorites','libraries'].includes(p))b.dataset.drop=p;
        sidebar.append(b)
      }
      place('favorites','Favorites',true);place('desktop');place('downloads');place('shared/Download');place('recycle');
      place('libraries','Libraries',true);place('documents','Documents');place('shared/Documents','Device documents');place('shared/Music');place('shared/Pictures');place('shared/Movies');place('shared/DCIM');
      place('','Computer',true);place('system');place('library');place('shared');
    }
    function tool(label,fn,icon='') {
      const b=button(label,fn,'fx-tool');
      if(icon)b.prepend(pic(icon));
      return b;
    }
    function drawBar(){
      bar.replaceChildren(tool('Organize ▾',()=>organize()),folders);
      if(!path){bar.append(tool('New folder on Desktop',()=>workspace.newFolder(),'folder'))}
      if(trash()&&listing.items.length)bar.append(tool('Empty Recycle Bin',()=>workspace.empty(),'recycle'));
      if(canAdd()) {
        bar.append(tool('New folder',()=>nameForm('mkdir'),'folder'));
        bar.append(tool('New text',()=>nameForm('create'),'notepad'));
        if(workspace.clip)bar.append(tool('Paste',paste));
      }
      if(trash()&&selected)bar.append(tool('Restore',()=>restore(selected.token),'recycle'));
      if(path==='downloads')bar.append(tool('Download manager',()=>call('browserDownloads'),'downloads'));
      if(!path)bar.append(tool('Recycle Bin',()=>go('recycle'),'recycle'));
      bar.append(node('span','fx-fill'),tool(tiles?'Details':'Tiles',()=>{tiles=!tiles;drawBar();renderRows();}));
    }
    function updateFooter(){
      footer.replaceChildren();
      const count=visible.length;
      let text=selected?selected.name:(count+' item'+(count===1?'':'s'));
      const detail=selected ? [kind(selected),selected.dir?'':size(selected.size),modified(selected.mtime)].filter(Boolean).join('  ·  ')
          : workspace.clip ? (workspace.clip.cut?'Moving ':'Copying ')+workspace.clip.item.name
          : denied?'File access required':search.value?'Search results':title(path);
      statusText.textContent=text;
      footer.append(pic(selected?graphic(selected):folderIcon(path)),box('div','fx-info',statusText,node('small','',detail)));
      skin?.update();
      if(undo)footer.append(button('Undo',()=>restore(undo),'fx-btn','Undo move to Recycle Bin'));
      if(workspace.clip && canAdd())footer.append(button('Paste',paste,'fx-btn'));
      if(selected)footer.append(button(trash()?'Restore':runnable(selected)?'Run':'Open',()=>openItem(selected),'fx-btn fx-primary'));
    }
    function select(row,item) {
      if(lastRow)lastRow.classList.remove('fx-selected');
      row.classList.add('fx-selected');selected=item;lastRow=row;
      updateFooter(); if(trash())drawBar();
    }
    function rowFor(item) {
      const b=button('',null,'fx-row',item.name);
      const name=box('span','fx-name',pic(graphic(item)),node('span','',item.root?title(item.path):workspace.label(item)));
      skin?.file(name,item);
      if(workspace.isLink(item))name.classList.add('shortcut');
      const summary=item.locked?'Allow access…':item.root && item.capacity && ['system','library'].includes(item.path)?size(item.free)+' free of '+size(item.capacity):kind(item);
      b.append(name,node('span','fx-date',modified(item.mtime)),node('span','fx-type',summary),
        node('span','fx-size',item.dir?'':size(item.size)));
      if(item===selected){b.classList.add('fx-selected');lastRow=b;}
      if(workspace.clip?.cut && workspace.clip.item.path===item.path)b.classList.add('fx-cut');
      if(item.dir&&!trash()&&!['favorites','libraries'].includes(item.path))b.dataset.drop=item.path;
      if(item.root&&item.capacity&&['system','library'].includes(item.path)){
        const meter=node('div','capacity');const fill=node('div');fill.style.width=clamp((1-item.free/item.capacity)*100,0,100)+'%';
        meter.append(fill);b.append(meter);b.classList.add('volume')
      }
      let previous=-Infinity;
      const hold=e=>{if(!overlay&&!pending){
        previous=-Infinity;select(b,item);organize(e.clientX,e.clientY);
        return closePopup;
      }};
      if(!item.root)workspace.drag(b,item,graphic(item),item.name,hold,null,()=>{previous=-Infinity});
      else b.oncontextmenu=e=>{e.preventDefault();hold(e)};
      b.onclick=e=>{if(pending||overlay)return;const now=performance.now();
         if(repeatedLocationClick(e,now)){previous=-Infinity;return}
         if(item.root&&e.detail)landingClick={at:now,x:e.clientX,y:e.clientY,target:item.path};
         if(item.root||!e.detail||(selected===item&&now-previous<720)){previous=-Infinity;openItem(item)}
         else{previous=now;select(b,item)}
      };
      return b;
    }
    function appendRows() {
      const fragment=document.createDocumentFragment();
      const end=Math.min(shown+100,visible.length);
      while(shown<end){
        const it=visible[shown++];
        if(!path){
           const disk=['system','library'].includes(it.path);
           if(shown===1||disk!==['system','library'].includes(visible[shown-2].path))
             fragment.append(node('div','fx-section',disk?'Hard Disk Drives':'Folders and devices'));
        }
        fragment.append(rowFor(it))
      }
      rows.append(fragment);
    }
    scroll.onscroll=()=>{
      if(shown<visible.length && scroll.scrollHeight-scroll.scrollTop-scroll.clientHeight<180)appendRows();
    };
    function renderRows(){
      scroll.querySelector('.fx-more')?.remove();
      rows.replaceChildren(); head.replaceChildren(); lastRow=null;shown=0;scroll.scrollTop=0;
      head.hidden=denied||tiles||!path||path==='libraries'||path==='favorites';
      rows.classList.toggle('fx-tiles',tiles||!path||path==='libraries'||path==='favorites');
      if(!head.hidden)for(const [key,label,cls] of [['name','Name','fx-name'],['mtime','Date modified','fx-date'],['type','Type','fx-type'],['size','Size','fx-size']]){
        head.append(button(label+(sortKey===key?(direction===1?' ▴':' ▾'):''),()=>{
          direction=sortKey===key?-direction:1;sortKey=key;renderRows();
        },cls));
      }
      const q=search.value.toLowerCase().trim();
      visible=listing.items.filter(item=>q.startsWith('*.')?item.name.toLowerCase().endsWith(q.slice(1)):
          item.name.toLowerCase().includes(q)||item.root&&title(item.path).toLowerCase().includes(q));
      if(!path&&window.macShell?.active())visible.sort((a,b)=>Number(['system','library'].includes(a.path))-Number(['system','library'].includes(b.path)));
      if(path)visible.sort((a,b)=>{
        if(a.dir!==b.dir)return a.dir?-1:1;
        const diff=sortKey==='type'?collator.compare(kind(a),kind(b)):sortKey==='name'?0:(a[sortKey]||0)-(b[sortKey]||0);
        return direction*(diff||collator.compare(a.name,b.name));
      });
      if(denied){
        rows.append(box('div','fx-empty',pic('disk'),node('b','','Android storage'),
          node('span','','Allow access to browse files in shared storage.'),
          button('Allow file access',()=>call('grantFiles'),'fx-btn fx-primary')));
      }else if(!visible.length){
        rows.append(node('div','fx-empty',q?'No matching items.':trash()?'The Recycle Bin is empty.':'This folder is empty.'));
      }else appendRows();
      if(Number(listing.next)>0) {
        const more=button('Load more files ('+listing.items.length+' of '+listing.total+')',()=>send('list',{path,offset:listing.next},res=>{
          const page=new Map(listing.items.map(i=>[i.path,i]));
          for(const i of res.items)page.set(i.path,i);
          listing={...res,items:[...page.values()]};renderRows();
        }),'fx-btn fx-more');
        scroll.append(more);
      }
      updateFooter();
    }

    function closePopup() {
      if(!overlay || pending)return;
      workspace.clearFly();overlay.remove();overlay=null;
    }
    function popup(cls) {
      if(overlay || pending)return;
      const layer=node('div','fx-layer');
      const pane=node('div',cls);
      layer.append(pane);panel.append(layer);overlay=layer;
      layer.onpointerdown=e=>{if(e.target===layer && cls==='fx-menu')closePopup();};
      return pane;
    }
    function organize(x,y) {
      const menu=popup('fx-menu'); if(!menu)return;
      const item=selected;
      const action=workspace.actions(menu,closePopup);
      if(item){
        action(trash()?'Restore':'Open',()=>openItem(item),graphic(item));
        if(!trash())workspace.openWith(item,action,()=>openItem(item));
        window.macShell?.fileOptions(action,item);
        if(!trash()&&item.dir&&!labCandidate(item))window.win11?.folderOption(action,item);
        if(!trash()&&item.dir&&labCandidate(item))action('Show package contents',()=>go(item.path),'folder');
        if(!trash()&&labCandidate(item))action('Try in Compatibility Lab',()=>window.compatibilityLab.openBundle(item));
        if(item.dir&&!trash()&&names.has(item.path.split('/')[0])&&!item.locked)
          action('Open command window here',()=>workspace.terminalHere(item.path));
        if(!trash()&&path&&!item.root){
          if(selectedWrite()&&!item.dir&&ext(item)==='zip')action('Extract All…',()=>invoke(item,'EXTRACT'),'folder');
          action.line();workspace.sendTo(item,action);action.line();
          if(selectedWrite())action('Cut',()=>copy(true));
          action('Copy',()=>copy(false));
          if(item.dir&&workspace.clip)action('Paste',()=>workspace.transfer(workspace.clip.item,item.path,!workspace.clip.cut));
          action.line();
          if(workspace.canLink(item))action('Create shortcut',()=>workspace.makeLink(item,canAdd()?path:null,true));
          if(selectedWrite()){
            action('Delete',remove);action('Rename',()=>nameForm('rename'))
          }
        }
        action.line();action('Properties',()=>properties(item));
      }else{
        action('Refresh',refresh);
        if(undo)action('Undo Delete',()=>restore(undo));
        if(canAdd()){
          action('Open command window here',()=>workspace.terminalHere(path));
          if(workspace.clip){
            action.line();action('Paste',paste);
            if(workspace.canLink(workspace.clip.item))action('Paste shortcut',()=>workspace.makeLink(workspace.clip.item,path))
          }
          action.line();action.sub('New',n=>{
             n('Folder',()=>nameForm('mkdir'),'folder');n.line();
             n('Text Document',()=>nameForm('create'),'notepad')
          })
        }
        if(trash()&&listing.items.length)action('Empty Recycle Bin',()=>workspace.empty(),'recycle')
      }
      const bounds=panel.getBoundingClientRect();
      menu.style.left=Math.max(2,Math.min(x==null?1:x-bounds.left,bounds.width-menu.offsetWidth-3))+'px';
      menu.style.top=Math.max(2,Math.min(y==null?bar.offsetTop+bar.offsetHeight:y-bounds.top,bounds.height-menu.offsetHeight-3))+'px';
      menu.querySelector('button')?.focus({preventScroll:true});
    }
    function dialog(titleText,description,submitLabel,submit,field,icon='folder'){
      const pane=popup('fx-dialog'); if(!pane)return;
      pane.setAttribute('role','dialog');pane.setAttribute('aria-label',titleText);
      pane.append(box('div','fx-caption',pic(icon),node('span','',titleText)));
      if(description)pane.append(node('div','fx-description',description));
      if(field){pane.append(field);if(field.tagName==='TEXTAREA')pane.classList.add('fx-editor');}
      const error=node('div','fx-error');error.hidden=true;overlay.error=error;
      const controls=node('div','fx-controls');
      const submitButton=button(submitLabel,()=>{if(!pending){error.hidden=true;submit();}},'fx-btn fx-primary');
      controls.append(submitButton);
      if(submit)controls.append(button('Cancel',closePopup,'fx-btn'));
      else submitButton.onclick=closePopup;
      pane.append(error,controls);
      if(submit&&!field)call('cue','question');
      const focus=field || submitButton;focus.focus({preventScroll:true});
      if(field?.tagName==='INPUT'){
        const extAt=field.value.lastIndexOf('.');
        field.setSelectionRange(0,extAt>0?extAt:field.value.length);
        field.onkeydown=e=>{if(e.key==='Enter'&&!e.isComposing)submitButton.click();};
      }
    }
    function invalid(text){overlay.error.textContent=text;overlay.error.hidden=false;}
    function changed(res,fallback=path,info='') {
      closePopup();
      if(Array.isArray(res.items)) {
        showList({...res,path:res.path??fallback});
        if(info)notify(info);
      }else go(fallback);
    }
    function nameForm(op) {
      const item=selected, input=node('input','fx-field');
      input.autocomplete='off';input.maxLength=255;
      input.value=op==='rename'?item.name:op==='mkdir'?'New folder':'New Text Document.txt';
      const label=op==='rename'?'Rename':op==='mkdir'?'New folder':'New text document';
      input.setAttribute('aria-label',label);
      dialog(label,title(path),op==='rename'?'Rename':'Create',()=>{
        const name=input.value;
        if(!name.trim() || name==='.' || name==='..' || /[\\\/\u0000-\u001f]/.test(name))return invalid('Enter a valid file name.');
        const target=op==='rename'?item.path:path;
        send(op,{path:target,name,...(op==='create'?{text:''}:op==='rename'?{version:item.version}:{})},res=>{
          changed(res);
          if(op==='create' && res.entry && !pending)edit(res.entry);
        });
      },input,op==='create'?'notepad':'folder');
    }
    function edit(item){
      send('read',{path:item.path},res=>{
        const field=node('textarea','fx-field');
        field.setAttribute('aria-label',item.name);field.spellcheck=false;
        field.readOnly=!res.writable;
        const original=res.text||'';
        const newline=original.includes('\r\n')?'\r\n':original.includes('\r')?'\r':'\n';
        field.value=original;
        const save=()=>{
          const text=field.value.replace(/\n/g,newline);
          if(new Blob([text]).size>1048576 || JSON.stringify(text).length>2290000)return invalid('This document is too large to save here.');
          send('save',{path:item.path,version:res.version,text},r=>changed(r,path,'Saved '+item.name));
        };
        dialog(item.name,field.readOnly?'Read-only':'',field.readOnly?'Close':'Save',field.readOnly?null:save,field,'notepad');
        field.onkeydown=e=>{if((e.ctrlKey||e.metaKey)&&e.key.toLowerCase()==='s'&&!field.readOnly){e.preventDefault();save();}};
      });
    }
    function properties(item) {
      const info=[kind(item),!item.dir?size(item.size):'',addressFor(item.path),item.mtime?new Date(item.mtime).toLocaleString():'',item.writable?'':'Read-only'];
      if(item.root&&item.capacity)info.push(size(item.free)+' free of '+size(item.capacity));
      dialog(item.name,info.filter(Boolean).join('\n'),'Close',null,null,graphic(item));
    }
    function invoke(item,verb){
      if(!alive()||path!==parent(item.path))return false;
      if(pending||overlay){notify('Finish the current action first.');return true}
      const live=listing.items.find(f=>f.path===item.path);
      if(!live||item.version&&item.version!==live.version){notify('The file changed. Refresh the folder and try again.');return true}
      if(topId!=='computer')bring('computer');
      if(verb==='TEXT')edit(live);
      else if(verb==='EXTRACT')dialog('Extract all','Extract '+live.name+' into a new folder here?','Extract',()=>{
         send('extract',live,r=>changed(r,path,'Archive extracted.'));
      },null,'archive');
      else properties(live);
      return true;
    }
    function openItem(item){
      if(!item||pending||overlay)return;
      if(trash())return restore(item.token);
      if(item.dir&&!labCandidate(item))return go(item.path);
      workspace.openPath(item);
    }
    function copy(cut){
      if(!selected || !path || trash() || (cut && !selectedWrite()))return;
      workspace.clip={cut,item:selected};
      notify((cut?'Cut ':'Copied ')+selected.name+'. Choose a destination and select Paste.');
      drawBar();renderRows();
    }
    function paste(){
      if(!workspace.clip || !canAdd() || pending || overlay)return;
      const {item,cut}=workspace.clip;
      if(item.dir && (item.path===path || path.startsWith(item.path+'/')))return notify('Choose a folder outside '+item.name+'.');
      const same=parent(item.path)===path;
      if(same&&cut)return notify('Choose a different destination folder.');
      const execute=name=>{
        if(!name.trim()||/[\\\/\u0000-\u001f]/.test(name) || name==='.' || name==='..')return invalid('Enter a valid name.');
        send(cut?'move':'copy',{path:item.path,dest:path,name,version:item.version},res=>{
          if(cut)workspace.clip=null;
          changed(res,path,res.copiedOnly || res.token ? res.message : (cut?'Moved ':'Copied ')+name);
        });
      };
      if(same || listing.items.some(i=>i.name===item.name)){
        const input=node('input','fx-field');
        input.value='Copy of '+item.name;input.setAttribute('aria-label','New name');
        dialog('Choose another name','This folder already contains '+item.name+'.',cut?'Move':'Copy',()=>execute(input.value),input,graphic(item));
      }else execute(item.name);
    }
    function remove(){
      if(!selectedWrite())return;
      const item=selected;
      dialog('Move to Recycle Bin','Move “'+item.name+'” to the Recycle Bin? You can restore it later.','Move',()=>{
        send('trash',{path:item.path,version:item.version},res=>{undo=res.token;changed(res,path,'Moved to the Recycle Bin.');});
      },null,'recycle');
    }
    // Keep the bin open during a drop. Use its normal write guard and
    // acknowledgement handling. A move must never be replayed after a timeout.
    function restoreDrop(item,dest,placed){
      if(!trash()||!item.token||!dest||dest==='recycle'||pending||overlay||!alive())return;
      const {token}=item;
      const done=res=>{
        closePopup();
        if(!res.copiedOnly&&token===undo)undo=null;
        const target=res.restoredPath||res.entry?.path;
        if(target)placed(leaf(target));
        if(res.copiedOnly)hint(res.message||'A copy was restored. The original remains in the Recycle Bin.');
        workspace.sync();refresh();
      };
      done.renameConflict=()=>{
        if(overlay)return invalid('That name is already taken. Choose another name.');
        const input=node('input','fx-field');input.value=item.name;input.maxLength=255;
        input.autocomplete='off';input.setAttribute('aria-label','New name');
        dialog('Name already in use','“'+item.name+'” already exists in '+addressFor(dest)+'. Enter another name to keep both items.','Restore',()=>{
          const name=input.value;
          if(!name.trim() || name==='.' || name==='..' || /[\\\/\u0000-\u001f]/.test(name))return invalid('Enter a valid file name.');
          send('restore',{token,dest,name},done);
        },input,graphic(item));
      };
      send('restore',{token,dest},done);
    }
    function restore(token){
      if(!token)return;
      send('restore',{token},res=>{
        if(token===undo)undo=null;
        changed(res,res.parent || '', 'Item restored.');
      });
    }
    panel.addEventListener('keydown',e=>{
      if(e.key==='Escape' && overlay){e.preventDefault();e.stopPropagation();closePopup();return;}
      if(overlay || pending || e.isComposing)return;
      const key=e.key.toLowerCase();
      if((e.ctrlKey&&key==='l')||(e.altKey&&key==='d'))editAddress();
      else if(e.ctrlKey&&key==='f'){endAddress();skin?.find();search.focus();search.select()}
      else if(key==='escape'&&panel.classList.contains('fx-show-side'))showFolders(false);
      else if(key==='escape'&&!address.hidden){endAddress();notify();panel.focus({preventScroll:true})}
      else if(key==='enter'&&e.target===address)submitAddress();
      else if(key==='escape'&&e.target===search){search.value='';search.oninput();panel.focus({preventScroll:true})}
      else if(e.target.matches('input,textarea'))return;
      else if(e.ctrlKey&&e.shiftKey&&key==='n'&&canAdd())nameForm('mkdir');
      else if(e.altKey&&key==='enter'&&selected)properties(selected);
      else if(e.ctrlKey && key==='c')copy(false);
      else if(e.ctrlKey && key==='x')copy(true);
      else if(e.ctrlKey && key==='v')paste();
      else if(e.ctrlKey && key==='z' && undo)restore(undo);
      else if(key==='delete')remove();
      else if(key==='f2' && selectedWrite())nameForm('rename');
      else if(key==='f5')refresh();
      else if(e.altKey && key==='arrowup' && path)go(parent(path));
      else if(e.altKey && key==='arrowleft')travel(-1);
      else if(e.altKey && key==='arrowright')travel(1);
      else if(key==='enter' && selected && e.target.classList.contains('fx-row'))openItem(selected);
      else return;
      e.preventDefault();e.stopPropagation();
    });
    let timer;
    function background(e){
      if(overlay||pending||e.target.closest('button,.fx-head,input'))return;
      if(e.type==='pointerdown')workspace.guardRelease(e);
      selected=null;lastRow?.classList.remove('fx-selected');updateFooter();
      organize(e.clientX,e.clientY)
    }
    scroll.addEventListener('contextmenu',e=>{e.preventDefault();clearTimeout(timer);background(e)});
    scroll.addEventListener('pointerdown',e=>{
       if(e.target.closest('button,.fx-head')||e.button!==0)return;
       const x=e.clientX,y=e.clientY;clearTimeout(timer);timer=setTimeout(()=>background(e),530);
       scroll.onpointermove=m=>{if(Math.hypot(m.clientX-x,m.clientY-y)>9)clearTimeout(timer)};
    });
    for(const ev of ['pointerup','pointercancel','pointerleave'])scroll.addEventListener(ev,()=>clearTimeout(timer));
    current={client,alive,go,reply,refresh,restoreDrop,invoke,unwatch,folderChanged,released:idle};
    go(initial);
  }
  return {mount,graphic,labCandidate,unwatch:()=>current?.unwatch(),folderChanged:route=>current?.folderChanged(route),invoke:(...args)=>current?.invoke(...args),restoreDrop:(...args)=>current?.restoreDrop(...args),clearUndo:()=>undo=null,afterList:item=>after=item,reply:res=>current?.reply(res),refresh:()=>current?.refresh()};
})();
