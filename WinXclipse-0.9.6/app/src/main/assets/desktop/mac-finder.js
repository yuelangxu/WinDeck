'use strict';
// The native viewer supplies opaque, single-session URLs. Decode away from the visible stage.
window.createMacPhotos=({active})=>{
 const pending=new WeakMap();
 function cancel(view){
   const job=pending.get(view);if(!job)return;
   clearTimeout(job.timer);
   if(job.img){job.img.onload=job.img.onerror=null;job.img.removeAttribute('src')}
   pending.delete(view)
 }
 function watch(view,item,retry){
   if(!active())return;
   const job={name:item.name,src:'',retry,phase:'waiting'};
   pending.set(view,job);view.area.classList.add('mac-photo-stage');
   view.info.textContent='Opening '+item.name+'…';view.info.setAttribute('role','status');
   view.area.replaceChildren(node('span','mac-spin'));job.timer=setTimeout(()=>fail(view,job),12000)
 }
 const alive=(view,job)=>pending.get(view)===job&&view.area.isConnected;
 function fail(view,job,text){
   if(!alive(view,job))return;
   clearTimeout(job.timer);job.phase='error';
   if(job.img)job.img.onload=job.img.onerror=null;
   view.area.replaceChildren(node('p','mac-photo-error',text||'The image could not be loaded.'));
   const retry=button('Try Again',()=>{if(alive(view,job)){cancel(view);job.retry()}},'fx-btn fx-primary');
   view.info.textContent=job.name;view.tools.replaceChildren(view.info,retry)
 }
 function accept(view,q){
   const job=pending.get(view);
   if(!job||!alive(view,job))return false;
   if(q.state==='error'){fail(view,job,q.detail);return true}
   if(q.state!=='photo'||job.phase==='error')return true;
   if(!q.detail){fail(view,job);return true}
   if(job.src===q.detail)return true;
   const img=new Image();img.alt=job.name;img.decoding='async';
   if(job.img)job.img.onload=job.img.onerror=null;
   job.img=img;job.src=q.detail;job.phase='loading';clearTimeout(job.timer);
   const current=()=>alive(view,job)&&job.img===img&&job.phase==='loading';
   const bad=()=>{if(current())fail(view,job)};
   const ready=()=>{
     if(!current())return;
     if(!img.naturalWidth||!img.naturalHeight)return bad();
     clearTimeout(job.timer);job.phase='ready';img.onload=img.onerror=null;
     const width=q.time||img.naturalWidth,height=q.total||img.naturalHeight;
     const caption=width===img.naturalWidth&&height===img.naturalHeight?'Actual Size':'Preview Size';
     view.area.classList.remove('wd-original');view.area.replaceChildren(img);
     view.info.textContent=width+' × '+height;
     const zoom=button(caption,()=>{zoom.textContent=view.area.classList.toggle('wd-original')?'Fit to Window':caption},'fx-btn');
     view.tools.replaceChildren(zoom,view.info)
   };
   img.onload=()=>{if(img.decode)img.decode().then(ready,()=>img.naturalWidth?ready():bad());else ready()};
   img.onerror=bad;job.timer=setTimeout(bad,12000);img.src=q.detail;return true
 }
 return {watch,accept,cancel}
};

window.createMacFinder=(e,kit)=>{
 const {active,sym,glyph}=kit,{panel,nav,search,rows}=e;
 const win=wins.get('computer'),isAlive=()=>panel.isConnected&&wins.get('computer')===win;
 let mounted=false,sideHidden=false,readyAddress=false,oldPath='',lastKey='';
 const searchBox=search.parentNode;
 const head=node('div','mac-finder-bar'),side=node('aside','mac-side');
 const status=node('span','mac-caption');
 const back=glyph('chevron.left','Back',()=>e.back.click()),next=glyph('chevron.right','Forward',()=>e.forward.click());
 const grid=glyph('square.grid.2x2','Icons',()=>view(true)),list=glyph('list.bullet','List',()=>view(false));
 const folder=glyph('folder.badge.plus','New Folder',()=>{if(free()&&e.state().canAdd)e.nameForm('mkdir')},'mac-create');
 const more=glyph('ellipsis.circle','More Actions',()=>{const r=more.getBoundingClientRect();e.organize(r.left,r.bottom)},'mac-more');
 const sideToggle=glyph('sidebar.left','Toggle Sidebar',toggleSide,'mac-side-toggle');
 const smallSearch=glyph('magnifyingglass','Search',find,'mac-mini-search');
 const searchClear=glyph('chevron.left','Close Search',clearSearch,'mac-close-search');
 const prevGroup=box('div','mac-tool-group mac-nav-group',back,next);
 const views=box('div','mac-tool-group mac-view-group',grid,list);
 const actions=box('div','mac-tool-group mac-act-group',folder,more);
 head.append(sideToggle,prevGroup,status,views,actions,smallSearch,searchClear);
 function toggleSide(){
   if(panel.clientWidth<590)e.showFolders(!panel.classList.contains('fx-show-side'));
   else{sideHidden=!sideHidden;panel.classList.toggle('mac-no-side',sideHidden)}
 }
 function find(){
   if(!free()||search.disabled)return;
   panel.classList.add('mac-finding');e.showFolders(false);search.focus({preventScroll:true});search.select()
 }
 function clearSearch(){
   search.value='';search.oninput();panel.classList.remove('mac-finding');panel.focus({preventScroll:true})
 }
 function address(){
   if(!e.state().listing||e.state().pending){readyAddress=true;return}
   readyAddress=false;e.editAddress()
 }
 function view(isGrid){
   const s=e.state();
   if(free()&&!!s.tiles!==isGrid&&!fixed(s))e.view()
 }
 const fixed=s=>!s.path||s.path==='libraries'||s.path==='favorites';
 const free=()=>{const s=e.state();return s.listing&&!s.pending&&!s.overlay};
 function drawSide(){
   const group=title=>side.append(node('small','',title));
   function link(path,name,image,action){
     const b=button('',action||(()=>e.go(path)),'mac-side-link',name);
     b.append(sym(image),node('span','',name));
     if(!action){b.dataset.route=path;if(path)b.dataset.drop=path}
     side.append(b)
   }
   group('Favorites');
   link(null,'Applications','square.grid.2x2',()=>open('library'));
   link('desktop','Desktop','desktopcomputer');link('documents','Documents','note.text');
   link('downloads','Downloads','arrow.down.circle.fill');link('shared/Pictures','Pictures','photo.fill');
   link('shared/Music','Music','music.note');link('shared/DCIM','Camera','camera.fill');
   group('Locations');link('','WinDeck','display');link('system','Local Disk (C:)','internaldrive.fill');
   link('library','Library (D:)','internaldrive.fill');link('shared','Android Storage','folder');
   link('shared/Download','Device Downloads','arrow.down.circle.fill');link('recycle','Trash','trash')
 }
 function attach(){
   mounted=true;lastKey='';oldPath='';win.el.classList.add('mac-finder');
   if(!side.childNodes.length)drawSide();
   panel.append(side,head);head.append(searchBox);
   panel.classList.toggle('mac-no-side',sideHidden);
   searchBox.querySelector('.mac-symbol')?.remove();searchBox.prepend(sym('magnifyingglass'));
   win.shellTask={name:'Finder',icon:'computer'};
   frame() // Async mount can change the Leopard caption height.
 }
 function detach(){
   if(!mounted)return;
   mounted=readyAddress=false;win.el.classList.remove('mac-finder');
   panel.classList.remove('mac-no-side','mac-finding','fx-show-side');
   searchBox.querySelector('.mac-symbol')?.remove();nav.append(searchBox);head.remove();side.remove();
   delete win.shellTask;
   frame()
 }
 function update(){
   if(!active()||!isAlive()){detach();return false}
   if(!mounted)attach();
   const s=e.state(),title=e.title(s.path);
   if(!s.listing){status.textContent='Finder';return true}
   if(oldPath!==s.path&&kit.current().startsWith('menu:')&&topId==='computer')closePop();
   if(oldPath!==s.path&&!search.value)panel.classList.remove('mac-finding');
   if(search.value)panel.classList.add('mac-finding');
   oldPath=s.path;
   if(readyAddress&&!s.pending)queueMicrotask(()=>{if(mounted&&isAlive()&&readyAddress)address()});
   const stateKey=[s.path,title,s.tiles,!!s.pending,s.canAdd,s.denied,e.back.disabled,e.forward.disabled].join('|');
   search.placeholder='Search';
   if(lastKey===stateKey)return true;lastKey=stateKey;
   status.textContent=title;status.title=title;
   back.disabled=e.back.disabled;next.disabled=e.forward.disabled;
   const isGrid=fixed(s)||s.tiles;
   for(const b of [list,grid]){
     b.disabled=fixed(s)||s.denied;b.setAttribute('aria-pressed',String(isGrid===(b===grid)))
   }
   folder.disabled=!s.canAdd;smallSearch.disabled=s.denied;
   for(const b of side.querySelectorAll('[data-route]')){
     if(b.dataset.route===s.path)b.setAttribute('aria-current','page');else b.removeAttribute('aria-current')
   }
   return true
 }
 function canPreview(s){
   return !s.trash&&s.selected&&!s.selected.dir&&!s.selected.locked&&/\.(jpeg|jpg|png|webp|bmp|gif|heic|heif|avif|mp3|wav|aac|m4a|ogg|flac|opus)$/i.test(s.selected.name)
 }
 function quick(){
   const s=e.state();if(!free()||!canPreview(s))return;
   workspace.openMedia(s.selected)
 }
 function menu(name,add,line){
   const s=e.state(),a=s.selected;
   // Keep commands tied to the listing and selection which produced the menu.
   function command(title,can,fn,key='',checked=false){
     add(title,free()&&can?()=>{
       const t=e.state();
       if(!isAlive()||!free()||t.listing!==s.listing||t.selected!==a){hint('The folder changed. Choose the command again.');return}
       fn()
     }:null,key,checked)
   }
   if(name==='File'){
     command('New Folder',s.canAdd,()=>e.nameForm('mkdir'),'⇧⌘N');
     command('New Text Document',s.canAdd,()=>e.nameForm('create'));line();
     command(s.trash?'Put Back':'Open',a,()=>e.openItem(a),'↵');
     command('Open With…',a&&!a.root&&!s.trash&&(!a.dir||/\.app$/i.test(a.name)),()=>workspace.openPath(a,true));
     command('Quick Look',canPreview(s),quick,'Space');command('Get Info',a,()=>e.properties(a),'⌘I');
     line();command('Rename…',s.canWrite,()=>e.nameForm('rename'),'F2');
     if(s.trash)command('Empty Trash…',s.listing?.items.length,workspace.empty);
     else command('Move to Trash…',s.canWrite,e.remove,'Delete')
   }else if(name==='Edit'){
     command('Undo Move to Trash',s.undo,()=>e.restore(s.undo),'⌘Z');line();
     command('Cut',s.canWrite,()=>e.copy(true),'⌘X');
     command('Copy',a&&!a.root&&!s.trash&&s.path,()=>e.copy(false),'⌘C');
     command('Paste Item',workspace.clip&&s.canAdd,e.paste,'⌘V');line();command('Find',!s.denied,find,'⌘F')
   }else if(name==='View'){
     command('as Icons',!fixed(s),()=>view(true),'⌘1',s.tiles||fixed(s));
     command('as List',!fixed(s),()=>view(false),'⌘2',!s.tiles&&!fixed(s));line();
     command('Toggle Sidebar',true,toggleSide);command('Refresh',true,e.refresh,'F5')
   }else if(name==='Go'){
     command('Back',!e.back.disabled,()=>e.back.click(),'⌘[');
     command('Forward',!e.forward.disabled,()=>e.forward.click(),'⌘]');
     command('Enclosing Folder',s.path,()=>e.up.click(),'⌘↑')
   }
 }
 function key(event){
   const s=e.state();if(!free())return false;
   const k=event.key.toLowerCase(),mod=event.metaKey||event.ctrlKey;
   if(k===' '&&canPreview(s))quick();
   else if(mod&&k==='1')view(true);else if(mod&&k==='2')view(false);
   else if(mod&&k==='f')find();else if(mod&&k==='i'&&s.selected)e.properties(s.selected);
   else if(mod&&k==='[')e.back.click();else if(mod&&k===']')e.forward.click();
   else if(mod&&k==='arrowup')e.up.click();
   else if(mod&&k==='n'&&event.shiftKey&&s.canAdd)e.nameForm('mkdir');
   else if(mod&&k==='c'&&s.selected&&!s.selected.root)e.copy(false);
   else if(mod&&k==='x'&&s.canWrite)e.copy(true);
   else if(mod&&k==='v'&&s.canAdd&&workspace.clip)e.paste();
   else if(mod&&k==='z'&&s.undo)e.restore(s.undo);
   else if(k==='escape'&&panel.classList.contains('mac-finding'))clearSearch();
   else return false;
   return true
 }
 search.addEventListener('keydown',event=>{
   if(mounted&&event.key==='Escape'&&!event.isComposing){event.preventDefault();event.stopPropagation();clearSearch()}
 });
 function reveal(item){
   if(!free())return;
   if(item.dir)e.go(item.path);else e.go(e.state().path,null,false,item)
 }
 return {update,detach,menu,key,alive:isAlive,address,reveal,go:e.go,title:e.title,state:e.state}
};
