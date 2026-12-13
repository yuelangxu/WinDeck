'use strict';
// WinDeck Web desktop. Keep all file mutations and gesture handling in Explorer/workspace.
window.luna=(()=>{
 const body=document.body, isXP=()=>body.classList.contains('xp');
 const art=key=>{const i=node('img');i.src='xp/'+key+'.png';i.alt='';return i};
 const paths=new Map([['','My Computer'],['documents','My Documents'],['shared/Music','My Music'],
   ['shared/Pictures','My Pictures'],['shared/Movies','My Videos']]);
 const location=p=>isXP()?paths.get(p):window.win11?.location(p)||window.macShell?.location(p);
 const names={computer:'My Computer',documents:'My Documents',settings:'Control Panel'};
 const originals=Object.fromEntries(Object.keys(names).map(k=>[k,look(k).name]));
 const all=$('all'),query=$('query'),list=$('results'),power=$('power');
 const show=path=>{closePop();workspace.show(path)};
 function switchSearch(run=false){
   query.value='';results(false);menu.classList.add('wd-search');
   menu.classList.toggle('xp-run',run===true);
   query.placeholder=run===true?'Run a program by name':'Search programs and settings';
   query.focus();query.select()
 }
 menu.addEventListener('keydown',e=>{
   if(!isXP()||classic()||e.key!=='Escape'||menu.hidden)return;
   if(menu.classList.contains('xp-expanded')||menu.classList.contains('wd-search')){
     e.preventDefault();e.stopPropagation();query.value='';all.focus();results(false)
   }
 });
 const head=box('div','xp-head',box('div','xp-user',art('user')),node('b','','WinDeck'));
 const foot=box('div','xp-foot',button('Show Desktop',toggleDesktop,'xp-show'));
 foot.firstChild.prepend(art('show'));
 const right=menu.querySelector('.right');
 const classic=()=>window.winClassic?.current()||'';
 let last='';
 function sync(o){
   const old=last;
   last=o.skin==='meadow'?classic()||'xp':'aero';
   body.classList.toggle('xp',!last.startsWith('mac')&&last!=='aero'&&last!=='win11');
   if(old===last)return;
   body.dataset.wdTheme=last;
   if(!menu.hidden)closePop();
   menu.querySelector('.left').hidden=false;
   menu.classList.remove('wd-search','xp-expanded','xp-run');
   menu.querySelector('.xp-recent')?.remove();
   query.placeholder='Search programs and settings';
   for(const [key,text] of Object.entries(names))look(key).name=isXP()?text:originals[key];
   if(isXP()){
     menu.prepend(head);menu.append(foot);foot.append(power);
     power.lastChild.textContent='Turn Off WinDeck';
   }else{
     right.append(power);power.lastChild.textContent='Shut down';head.remove();foot.remove();
   }
   window.winClassic?.sync(last);
   window.sevenPlus?.sync(last);
   window.win11?.sync(last);
   window.macShell?.sync(last);
   window.desktopWall?.sync(last);
   for(const w of wins.values())place(w);
   if(started)clock();
 }
 function picker(root){
   const options=[['aero','Windows 7','aero.jpg'],['meadow','Windows XP','xp/bliss.jpg'],...(window.winClassic?.options||[])];
   const active=classic()||state.skin;
   for(const [key,text,src] of options){
     const selected=active===key;
     const b=button(text,()=>{if(window.winClassic)winClassic.choose(key);else call('theme',key)},selected?'chosen':'');
     const img=node('img');img.src=src;img.alt='';b.prepend(img);b.setAttribute('aria-pressed',String(selected));root.append(b)
   }
 }
 function results(expanded){
   if(window.win11?.active())return win11.results(expanded);
   if(!isXP())return false;
   if(classic())return winClassic.results(expanded);
   if(!expanded&&document.activeElement!==query&&!query.value)menu.classList.remove('wd-search','xp-run');
   const run=menu.classList.contains('xp-run');
   const input=query.value.trim().toLowerCase(),q=run?input.replace(/\.exe$/,''):input;
   menu.classList.toggle('xp-expanded',!!expanded);
   menu.querySelector('.xp-recent')?.remove();
   if(expanded){
      const recent=node('div','xp-recent');
      for(const id of new Set(['browser','downloads',...cfg.start]))if(records.has(id))recent.append(item(id,true));
      list.before(recent)
   }
   list.replaceChildren();
   const extended=q||expanded;
   const ids=extended?[...workspace.fileKeys(),...workspace.androidKeys(),...apps.map(a=>a.id),...Object.keys(cfg.items),'lab','drivers','configure']:['browser','downloads',...cfg.start];
   const alias=new Map([['explorer','computer'],['taskmgr','taskmgr'],['notepad','notepad'],['control','panel'],['iexplore','browser'],['winefile','winefile']]);
   const match=run?alias.get(q):null;
   if(match)ids.unshift(match);
   for(const id of new Set(ids)){
     if(!records.has(id)||id==='engine'&&!state.old)continue;
     const a=look(id);if(q&&id!==match&&!(a.name+' '+a.detail+' '+(originals[id]||'')).toLowerCase().includes(q))continue;
     const b=item(id,true);b.dataset.program=id;
     if(!extended&&['browser','downloads'].includes(id)){
       const span=b.querySelector('span');span.textContent=id==='browser'?'Internet':'Downloads';
       span.append(node('small','',id==='browser'?a.name:'Downloaded files'));
       b.classList.add('xp-pinned')
     }
     list.append(b);
     if(!extended&&id==='downloads')list.append(node('hr'))
   }
   if(!list.children.length)list.append(node('div','page','No matches'));
   list.scrollTop=0;
   all.textContent=expanded?'Back':'All Programs';all.classList.toggle('xp-back',expanded);
   all.onclick=()=>{query.value='';menu.classList.remove('wd-search','xp-run');results(!expanded)};
   return true;
 }
 function places(area){
   if(window.win11?.active())return true;
   if(!isXP()){all.classList.remove('xp-back');window.sevenPlus?.places(area);return !!window.sevenPlus}
   if(classic())return true;
   const add=(text,key,fn,bold=false)=>{
     const b=button('',fn,bold?'xp-bold':'',text);
     b.append(pic(key),node('span','',text));area.append(b)
   };
   const app=(id,bold=false)=>add(look(id).name,look(id).icon,()=>open(id),bold);
   app('documents',true);
   add('My Pictures','pictures',()=>show('shared/Pictures'),true);
   add('My Music','music',()=>show('shared/Music'),true);
   app('computer',true);area.append(node('hr'));
   app('panel');app('personal');app('tests');area.append(node('hr'));
   app('help');add('Search','search',()=>switchSearch());add('Run…','run',()=>switchSearch(true));app('native');
   area.scrollTop=0;
   return true;
 }
 // A second set of XP controls calls the very same closures as the Web Explorer.
 // The original controls stay mounted for Aero and for keyboard shortcuts.
 function explorer(e){
   const {panel,nav,bar,sidebar,search,crumbs,address,rows,go}=e;
   const line=node('div','xp-menuline'),tools=node('div','xp-tools'),side=node('div','xp-side');
   const split=sidebar.parentNode;
   const seven=window.sevenPlus?.explorer(sidebar);
   const mac=window.macShell?.finder(e),modern=window.win11?.explorer(e);
   panel.insertBefore(line,nav);panel.insertBefore(tools,nav);split.prepend(side);
   const closed=new Set();
   const wide=()=>panel.clientWidth>525;
   const fold=()=>{
     if(wide())panel.classList.toggle(classic()?'classic-tree':'xp-tree');
     else e.showFolders(!panel.classList.contains('fx-show-side'));
     refreshTools()
   };
   const find=()=>{
     if(!isXP())return;
     panel.classList.add('xp-finding');e.showFolders(false);search.focus();search.select();
   };
   const endFind=()=>{search.value='';search.oninput();panel.classList.remove('xp-finding');panel.focus({preventScroll:true})};
   const findClose=button('×',endFind,'xp-find-close','Close search');
   search.parentNode.append(findClose);
   search.addEventListener('keydown',ev=>{if(ev.key==='Escape')panel.classList.remove('xp-finding')});
   function tool(id,text,title,fn){
     const b=button('',fn,'xp-tool xp-'+id,title);
     b.append(art('tool-'+id),node('span','',text));tools.append(b);return b
   }
   const back=tool('back','Back','Back',()=>e.back.click());
   const forward=tool('forward','','Forward',()=>e.forward.click());
   const up=tool('up','','Up one level',()=>e.up.click());
   const findBtn=tool('find','Search','Search this folder',()=>panel.classList.contains('xp-finding')?endFind():find());
   const folders=tool('folders','Folders','Folders',fold);
   const view=tool('views','','Change view',()=>e.view());
   const fileBtn=button('File',ev=>{const r=ev.currentTarget.getBoundingClientRect();e.organize(r.left,r.bottom)},'xp-file');
   const commands=(label,build)=>{
     const b=button(label,()=>{
       const pop=e.popup('fx-menu');if(!pop)return;
       const cmd=workspace.actions(pop,e.closePopup);
       build(cmd,e.state());
       const r=panel.getBoundingClientRect(),p=b.getBoundingClientRect();
       pop.style.left=Math.max(2,Math.min(p.left-r.left,r.width-pop.offsetWidth-3))+'px';
       pop.style.top=Math.max(2,Math.min(p.bottom-r.top,r.height-pop.offsetHeight-3))+'px';
       pop.querySelector('button')?.focus({preventScroll:true})
     });
     line.append(b)
   };
   line.append(fileBtn);
   commands('Edit',(cmd,s)=>{
     if(s.selected&&!s.trash&&s.path&&!s.selected.root){
       if(s.canWrite)cmd('Cut',()=>e.copy(true));cmd('Copy',()=>e.copy(false));
       if(s.canWrite){cmd('Rename',()=>e.nameForm('rename'));cmd('Delete',e.remove,'recycle')}
     }
     if(s.canAdd&&workspace.clip)cmd('Paste',e.paste);
     if(s.undo)cmd('Undo Delete',()=>e.restore(s.undo));
     if(s.canAdd){cmd('New Folder',()=>e.nameForm('mkdir'),'folder');cmd('New Text Document',()=>e.nameForm('create'),'notepad')}
     cmd('Find…',find,'search')
   });
   commands('View',(cmd,s)=>{
     if(s.path&&!['favorites','libraries'].includes(s.path))cmd(s.tiles?'Details':'Tiles',e.view);
     cmd('Folders',fold,'folder');cmd('Refresh',e.refresh);cmd('Address Bar',e.editAddress)
   });
   commands('Favorites',cmd=>{
     for(const path of ['desktop','documents','downloads','shared/Download','shared/Pictures','shared/Music','recycle',''])
       cmd(e.title(path),()=>go(path),e.folderIcon(path))
   });
   commands('Tools',cmd=>{cmd('Control Panel',()=>open('panel'),'settings');cmd('Personalize',()=>open('personal'),'wallpaper');cmd('File Manager',()=>open('winefile'),'folder')});
   commands('Help',cmd=>{cmd('Help and support',()=>open('help'),'help');cmd('Credits',()=>open('license'))});
   line.append(art('folder-throbber'));
   const addressLabel=button('Address',e.editAddress,'xp-address-label','Edit address');
   const goBtn=button('Go',()=>address.hidden?e.refresh():e.submitAddress(),'xp-go','Go to address or refresh');
   goBtn.prepend(art('folder-go'));
   goBtn.onpointerdown=ev=>ev.preventDefault();
   nav.insertBefore(addressLabel,e.location);nav.insertBefore(goBtn,e.reload);
   function refreshTools(){
     back.disabled=e.back.disabled;forward.disabled=e.forward.disabled;up.disabled=e.up.disabled;
     folders.setAttribute('aria-pressed',String(panel.classList.contains(wide()?(classic()?'classic-tree':'xp-tree'):'fx-show-side')));
     findBtn.disabled=search.disabled;
   }
   function group(title,fill){
     const part=node('section','xp-group'),links=node('div','xp-links');
     const h=button(title,()=>{
       if(closed.has(title))closed.delete(title);else closed.add(title);
       expand()
     },'xp-group-title');
     function expand(){links.hidden=closed.has(title);h.setAttribute('aria-expanded',String(!links.hidden))}
     expand();
     const add=(name,icon,fn,drop)=>{
       const b=button('',fn,'',name);
       b.append(pic(icon),node('span','',name));
       if(drop)b.dataset.drop=drop;
       links.append(b)
     };
     fill(add,links);
     if(links.children.length){part.append(h,links);side.append(part)}
   }
   function update(){
     const finder=mac?.update();
     if(modern?.update()||finder)return;
     if(!isXP()){const w=wins.get('computer');if(w){delete w.shellFolder;delete w.shellTask}seven?.();return}
     refreshTools();
     const s=e.state(),{path,selected,trash,canAdd,canWrite}=s;
     if(!s.listing)return;
     if(!search.value&&document.activeElement!==search)panel.classList.remove('xp-finding');
     view.disabled=!path||['libraries','favorites'].includes(path);
     const top=side.scrollTop;side.replaceChildren();
     const win=wins.get('computer');
     if(win&&win.shellFolder!==path){win.shellFolder=path;win.shellTask={name:e.title(path),icon:e.folderIcon(path)};tasks()}
     const shortcut=(add,p)=>add(e.title(p),e.folderIcon(p),()=>go(p),p==='recycle'?'':p);
     group(trash?'Recycle Bin Tasks':path?'File and Folder Tasks':'System Tasks',add=>{
       if(!path){
         add('View system settings','settings',()=>open('panel'));
         add('View installed programs','library',()=>open('library'));
         add('Change a setting','monitor',()=>open('personal'));
         add('New folder on Desktop','folder',()=>workspace.newFolder());
       }else if(trash){
         if(selected)add('Restore this item','recycle',()=>e.restore(selected.token));
         if(s.listing.items.length)add('Empty the Recycle Bin','recycle',()=>workspace.empty());
       }else if(!selected){
         if(canAdd){add('Make a new folder','folder',()=>e.nameForm('mkdir'));add('New text document','notepad',()=>e.nameForm('create'))}
         if(path==='downloads')add('Download manager','downloads',()=>call('browserDownloads'));
       }else if(!selected.root){
         const type=selected.dir?'folder':'file';
         if(canWrite)add('Rename this '+type,'notepad',()=>e.nameForm('rename'));
         if(canWrite)add('Move this '+type,'import',()=>e.copy(true));
         add('Copy this '+type,'documents',()=>e.copy(false));
         if(canWrite)add('Delete this '+type,'recycle',e.remove)
       }
       if(canAdd&&workspace.clip)add('Paste here','folder',e.paste);
       if(selected)add('Properties',e.graphic(selected),()=>e.properties(selected))
     });
     group('Other Places',add=>{
       for(const p of ['','desktop','documents','downloads','shared','recycle'])if(p!==path)shortcut(add,p)
     });
     group('Details',(_,links)=>{
       const name=selected?selected.name:e.title(path);
       links.append(node('b','',name),node('div','',selected?e.kind(selected):s.listing.items.length+' items'));
       if(selected&&!selected.dir)links.append(node('div','',e.size(selected.size)));
       if(selected?.mtime)links.append(node('div','',e.modified(selected.mtime)));
     });
     side.scrollTop=top;
     if(crumbs.firstElementChild)crumbs.firstElementChild.dataset.label=path?'':'My Computer';
     // First root headings follow the backing locations instead of assuming a fixed drive count.
     for(const heading of rows.querySelectorAll('.fx-section')){
       const dest=heading.nextElementSibling?.dataset.drop;
       if(dest==='shared')heading.textContent='Other Storage';
       else if(dest==='desktop'||dest==='documents'||dest==='downloads')heading.textContent='Files Stored on This Computer'
     }
     window.winClassic?.explorer(panel,e,s);refreshTools()
   }
   function file(imgBox,item){
     if(!item.dir&&e.graphic(item)==='notepad')imgBox.classList.add(/\.(txt|ini|json|bat|js|md|log|csv|cfg|xml|html|css)$/i.test(item.name)?'xp-text':'xp-unknown')
   }
   return {update,file,find}
 }
 return {sync,picker,results,places,location,explorer,art,show}
})();
