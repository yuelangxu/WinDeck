'use strict';
// A shared local wallpaper layer. Nothing in this module writes the Android or Windows system wallpaper.
window.desktopWall=(()=>{
 const source=window.wallpaperCatalog,items=new Map(source.map(it=>[it.id,it]));
 const pref='WinDeck.wallpaper.v1',defaultId='theme';
 const record=['Wallpaper','wallpaper','Desktop pictures, colors, schedules and video'];
 cfg.items.wallpaper=record;register('wallpaper',...record);
 const view=node('div');view.id='wd-wallpaper';view.hidden=true;view.setAttribute('aria-hidden','true');
 document.body.prepend(view);
 let loaded={};try{loaded=JSON.parse(Desk.themeData(pref)||'{}')||{}}catch(_){}
 const modes={cover:'Fill Screen',contain:'Fit to Screen',fill:'Stretch',none:'Center'};
 const speeds=[.5,.75,1,1.25,1.5,2];
 let selected=items.has(loaded.id)?loaded.id:defaultId;
 const favorites=new Set(Array.isArray(loaded.favorites)?loaded.favorites.filter(k=>items.has(k)):[]);
 let fit=Object.hasOwn(modes,loaded.fit)?loaded.fit:'cover';
 const videoOptions={};
 for(const {id,video} of source)if(video){
   const entry=loaded.video?.[id];
   videoOptions[id]={paused:entry?.paused===true,speed:speeds.includes(entry?.speed)?entry.speed:1}
 }
 let mode='',screenKey='',generation=0,scheduled=0,imgTimeout=0,videoTimeout=0,video=null,pending=null;
 let phase='idle',mounted=null,warned=false;
 function save(){
   try{if(!Desk.saveThemeData(pref,JSON.stringify({id:selected,fit,favorites:[...favorites],video:videoOptions})))throw Error('storage')}
   catch(_){if(!warned){warned=true;hint('Wallpaper changes will last for this session.')}}
 }
 const defaultKey=()=>{
   const dark=document.body.classList.contains('mac-dark');
   return ({mac:dark?'tahoe-dark':'tahoe','mac-golden':dark?'golden-dark':'bridge','mac-sequoia':'sequoia',
     'mac-leopard':'aurora',aero:'aero',xp:'bliss',win11:'bloom',win95:'teal',win98:'teal',win2000:'blue'})[mode]
 };
 const wallpaper=()=>items.get(selected===defaultId?defaultKey():selected);
 const isMac=()=>mode.startsWith('mac');
 function at(frames,date){
   const now=date.getHours()*60+date.getMinutes();
   let pos=frames.length-1;
   for(let i=0;i<frames.length&&frames[i][0]<=now;i++)pos=i;
   const next=frames[(pos+1)%frames.length][0];
   return {src:frames[pos][1],pos,next}
 }
 function schedule(frames,now){
   const result=at(frames,now);
   // Check the local clock once per minute, including clock changes and daylight-saving boundaries.
   scheduled=setTimeout(()=>apply(),Math.max(200,60100-now.getSeconds()*1000-now.getMilliseconds()));
   return result.src
 }
 function detach(){mounted=null}
 function repaint(){
   if(!mounted?.root.isConnected){detach();return}
   mounted.update()
 }
 function stopVideo(){
   clearTimeout(videoTimeout);
   if(!video)return;
   video.onplaying=video.onerror=video.oncanplay=null;video.pause();video.removeAttribute('src');video.load();video.remove();video=null
 }
 function stopImage(){
   clearTimeout(imgTimeout);
   if(!pending)return;
   pending.onload=pending.onerror=null;pending.removeAttribute('src');pending=null
 }
 function failVideo(token){
   if(token!==generation||!video)return;
   stopVideo();phase='video-error';repaint()
 }
 function animate(entry,token){
   if(token!==generation||!entry?.video||document.hidden)return;
   const options=videoOptions[entry.id];
   if(options.paused||inFullScreen){
     if(video)video.pause();
     clearTimeout(videoTimeout);
     phase=options.paused?'paused':'suspended';repaint();return
   }
   if(video&&!video.paused&&phase==='playing'){video.playbackRate=options.speed;return}
   const v=video||node('video','wd-wall-motion');
   if(!video){
     video=v;
     v.muted=v.defaultMuted=true;v.playsInline=v.loop=true;v.preload='auto';
     v.setAttribute('playsinline','');v.setAttribute('disablepictureinpicture','');
     v.onplaying=()=>{
       if(token!==generation||v!==video||options.paused)return;
       const reveal=()=>{
         if(token!==generation||v!==video||v.paused)return;
         v.classList.add('wd-playing');phase='playing';if(typeof Desk.wallpaperFrame==='function')Desk.wallpaperFrame(v.videoWidth,v.videoHeight);clearTimeout(videoTimeout);repaint()
       };
       if(v.requestVideoFrameCallback)v.requestVideoFrameCallback(reveal);else requestAnimationFrame(reveal)
     };
     v.onerror=()=>failVideo(token);
     view.append(v);v.src=entry.video
   }
   v.playbackRate=options.speed;phase='video-loading';
   clearTimeout(videoTimeout);videoTimeout=setTimeout(()=>failVideo(token),15000);
   try{v.play()?.catch(()=>{if(v===video&&!document.hidden&&!options.paused&&!inFullScreen)failVideo(token)})}
   catch(_){failVideo(token)}
   repaint()
 }
 function apply(force=false){
   clearTimeout(scheduled);
   if(!mode)return;
   const entry=wallpaper(),useDefault=selected===defaultId&&!isMac()&&mode!=='win11';
   const path=entry?.frames?schedule(entry.frames,new Date()):entry?.poster;
   const key=useDefault?'native:'+mode:entry?.id+'|'+(path||entry?.color);
   view.style.setProperty('--fit',fit);
   document.body.dataset.wallpaper=selected;
   if(!force&&screenKey===key){repaint();return}
   screenKey=key;const token=++generation;
   stopImage();stopVideo();
   if(useDefault||!entry){
     view.replaceChildren();view.hidden=true;view.style.background='';delete view.dataset.wallId;
     document.body.style.removeProperty('--mac-wall');phase='default';repaint();return
   }
   if(entry.color){
     view.replaceChildren();view.hidden=false;view.style.background=entry.color;view.dataset.wallId=entry.id;
     phase='ready';repaint();return
   }
   // A poster is mandatory and remains underneath a live wallpaper. Never blank the current image on a slow read.
   phase='loading';repaint();
   const i=new Image();i.alt='';i.decoding='async';i.fetchPriority='high';pending=i;
   const current=()=>generation===token&&pending===i;
   const fail=()=>{
     if(!current())return;
     stopImage();phase='error';repaint();hint('Wallpaper unavailable. Choose Try Again in Wallpaper.')
   };
   const ready=()=>{
     if(!current())return;
     if(!i.naturalWidth||!i.naturalHeight){fail();return}
     clearTimeout(imgTimeout);pending=null;i.onload=i.onerror=null;
     view.style.background='#11151c';view.replaceChildren(i);view.hidden=false;view.dataset.wallId=entry.id;
     if(isMac()&&selected===defaultId)document.body.style.setProperty('--mac-wall','url("'+path+'")');
     else document.body.style.removeProperty('--mac-wall');
     phase='ready';repaint();if(entry.video)animate(entry,token)
   };
   i.onload=()=>{if(i.decode)i.decode().then(ready,()=>i.naturalWidth?ready():fail());else ready()};
   i.onerror=fail;imgTimeout=setTimeout(fail,12000);i.src=path
 }
 function select(id){
   if(id!==defaultId&&!items.has(id))return;
   selected=id;save();apply(phase==='error'||phase==='video-error')
 }
 function toggle(){
   const e=wallpaper();if(!e?.video)return;
   const options=videoOptions[e.id];options.paused=!options.paused;save();
   if(phase==='error'||phase==='video-error')apply(true);
   else if(!pending)animate(e,generation);
   repaint()
 }
 function foreground(){
   if(!mode)return;
   if(document.hidden){clearTimeout(scheduled);clearTimeout(videoTimeout);video?.pause();return}
   const token=generation;apply();
   if(token===generation&&wallpaper()?.video&&!pending&&phase!=='error'&&phase!=='video-error')animate(wallpaper(),generation)
 }
 document.addEventListener('visibilitychange',foreground);
 window.addEventListener('pageshow',foreground);
 function sync(theme){
   const changed=mode!==theme;mode=theme;apply();
   if(changed&&mounted?.root.isConnected)mounted.render()
 }
 // Widget Center rotates existing thumbnails. It never starts a second decoder or changes the desktop.
 function card(now){
   const fav=[...favorites];
   const entry=fav.length?items.get(fav[Math.floor(+now/300000)%fav.length]):wallpaper();
   return entry?{id:entry.id,src:entry.thumb,color:entry.color,name:entry.name,favorite:fav.length>0}:null
 }
 function context(option){
   option('Wallpaper…',()=>open('wallpaper'),'wallpaper');
   const e=wallpaper();
   if(e?.video)option(videoOptions[e.id].paused?'Play Wallpaper':'Pause Wallpaper',toggle);
 }
 function preview(entry){
   if(entry.color){const n=node('div','wdw-swatch');n.style.background=entry.color;return n}
   const i=node('img');i.alt='';i.loading='lazy';i.decoding='async';i.src=entry.thumb;
   i.onerror=()=>{i.onerror=null;i.classList.add('wdw-fallback');i.src='icons/wallpaper.png'};return i
 }
 const tag=e=>e.video?'Live':e.frames?'Dynamic':e.color?'Color':'Picture';
 const timeLabel=n=>String(Math.floor(n/60)).padStart(2,'0')+':'+String(n%60).padStart(2,'0');
 function selectControl(name,choices,value,fn){
   const s=node('select');s.setAttribute('aria-label',name);
   for(const [k,v] of choices){const o=node('option','',v);o.value=k;s.append(o)}
   s.value=value;s.onchange=()=>fn(s.value);return s
 }
 function mount(client){
   const root=node('section','wdw'),hero=node('div','wdw-current'),controls=node('div','wdw-options');
   const grid=node('div','wdw-grid'),bar=node('div','wdw-filters'),gallery=node('div','wdw-gallery');
   const letter=node('p','wdw-status');letter.setAttribute('role','status');
   const head=node('div','wdw-info'),title=node('b'),description=node('small');
   const reset=button('Use Theme Default',()=>select(defaultId),'wdw-reset');
   const picBox=node('div','wdw-preview');
   const tabs=['All','Live','Dynamic','Windows','macOS','Scenery','Colors','Favorites'];
   let category='All',stamp='',expanded=false;
   head.append(title,description,letter,controls);hero.append(picBox,head);
   const tools=box('div','wdw-actions',reset,button('Themes',()=>open('personal'),'wdw-themes'));
   root.append(hero,tools,bar,gallery);gallery.append(grid);client.replaceChildren(root);
   function filter(k){
     category=k;
     for(const b of bar.children)b.setAttribute('aria-pressed',String(b.textContent===k));
     render();gallery.scrollTop=0
   }
   for(const n of tabs){
      const b=button(n,()=>{filter(n);b.scrollIntoView({inline:'nearest',block:'nearest'})});
      b.setAttribute('aria-pressed',String(n===category));bar.append(b)
   }
   function render(){
     const top=gallery.scrollTop;grid.replaceChildren();
     const filtered=source.filter(e=>category==='All'||category===e.category||category==='Live'&&e.video||
        category==='Dynamic'&&e.frames||category==='Favorites'&&favorites.has(e.id));
     for(const entry of filtered){
       const cell=node('div','wdw-cell');
       const b=button('',()=>select(entry.id),'wdw-tile',entry.name);b.dataset.wall=entry.id;
       const image=box('div','wdw-image',preview(entry));
       if(entry.video||entry.frames)image.append(node('small','wdw-badge',tag(entry)));
       b.append(image,node('span','wdw-label',entry.name));
       const star=button('',()=>{
         if(favorites.has(entry.id))favorites.delete(entry.id);else favorites.add(entry.id);
         save();if(category==='Favorites')render();else updateStar()
       },'wdw-star');
       function updateStar(){
         const fav=favorites.has(entry.id);star.textContent=fav?'★':'☆';
         star.title=star.ariaLabel=(fav?'Remove from Favorites: ':'Add to Favorites: ')+entry.name;
         star.setAttribute('aria-pressed',String(fav))
       }
       updateStar();cell.append(b,star);grid.append(cell)
     }
     if(!filtered.length)grid.append(node('p','wdw-none','Use the star on a wallpaper to add it here.'));
     update();gallery.scrollTop=top
   }
   function update(){
     const it=wallpaper();if(!it||!root.isConnected)return;
     const now=new Date(),dynamic=it.frames?at(it.frames,now):null;
     const opt=videoOptions[it.id],base=selected===defaultId;
     const message={
       'default':'Follows your desktop theme.','loading':'Loading picture…','video-loading':'Starting video…',
       'ready':dynamic?'Follows local time · Next change at '+timeLabel(dynamic.next):'',
       'playing':'Playing · Silent loop','suspended':'Paused in full screen','paused':'Paused',
       'error':'Picture unavailable. The previous background is retained.',
       'video-error':'Video unavailable. Showing the still picture.'
     }[phase]||'';
     title.textContent=it.name;
     description.textContent=(base?'Theme default':'All themes')+' · '+tag(it)+(dynamic?' · '+it.frames.length+' frames':'');
     letter.textContent=message;letter.hidden=!message;
     for(const b of grid.querySelectorAll('[data-wall]'))b.setAttribute('aria-pressed',String(!base&&b.dataset.wall===it.id));
     reset.disabled=base;
     const key=[it.id,selected,fit,opt?.paused,opt?.speed,phase.endsWith('error'),dynamic?.pos].join('/');
     if(stamp===key)return;
     stamp=key;picBox.replaceChildren();
     const previewPic=preview(it);
     if(dynamic)previewPic.src=dynamic.src;
     picBox.append(previewPic);
     controls.replaceChildren();
     if(!it.color&&!base){
       controls.append(selectControl('Picture position',Object.entries(modes),fit,n=>{fit=n;save();view.style.setProperty('--fit',fit)}))
     }
     if(phase.endsWith('error'))controls.append(button('Try Again',()=>apply(true),'wdw-retry'));
     if(it.video){
       controls.append(button(opt.paused?'Play':'Pause',toggle,'wdw-toggle'),
         selectControl('Playback speed',speeds.map(v=>[v,v+'×']),String(opt.speed),v=>{
           opt.speed=Number(v);if(video)video.playbackRate=opt.speed;save()
         }))
     }
   }
   mounted={root,render,update};render()
 }
 return {sync,context,card,toggle,mount,detach,foreground,refresh:()=>apply(),at}
})();
