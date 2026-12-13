'use strict';
// Approximate local ephemerides for desktop widgets. City centers only. No location or network calls.
// Method references, dates and independent checks are in handoff/mac/Sources.md.
const macSky=(()=>{
 const points=[[51.5074,-.1278],[40.7128,-74.006],[35.6762,139.6503],[39.9042,116.4074],
  [48.8566,2.3522],[-33.8688,151.2093],[37.323,-122.0322],[25.2048,55.2708],
  [52.52,13.405],[37.5665,126.978],[28.6139,77.209],[1.3521,103.8198]];
 const rad=Math.PI/180,day=86400000,{cos,sin}=Math;
 function solar(date,city,zone){
   // The local civil day at the chosen city can differ from the device's date.
   const ymd=Object.fromEntries(new Intl.DateTimeFormat('en-US',{timeZone:zone,year:'numeric',month:'numeric',day:'numeric'})
     .formatToParts(date).map(p=>[p.type,+p.value]));
   const {year,month}=ymd,mid=Date.UTC(year,month-1,ymd.day),first=Date.UTC(year,0,1);
   const g=2*Math.PI*(mid-first)/(Date.UTC(year+1,0,1)-first);
   const shift=229.18*(.000075+.001868*cos(g)-.032077*sin(g)-.014615*cos(2*g)-.040849*sin(2*g));
   const dec=.006918-.399912*cos(g)+.070257*sin(g)-.006758*cos(2*g)+.000907*sin(2*g)-.002697*cos(3*g)+.00148*sin(3*g);
   const [lat,lon]=points[city],phi=lat*rad;
   const c=(cos(90.833*rad)-sin(phi)*sin(dec))/(cos(phi)*cos(dec));
   const half=Math.acos(Math.max(-1,Math.min(1,c)))/rad*4,noon=720-4*lon-shift;
   return {rise:new Date(mid+Math.round(noon-half)*60000),set:new Date(mid+Math.round(noon+half)*60000)}
 }
 const phases=['New Moon','Waxing Crescent','First Quarter','Waxing Gibbous','Full Moon','Waning Gibbous','Last Quarter','Waning Crescent'];
 function lunar(date){
   const d=(+date-Date.UTC(1999,11,31))/day;
   const solarAnomaly=(356.047+.9856002585*d)*rad,lunarAnomaly=(115.3654+13.0649929509*d)*rad;
   const meanSun=solarAnomaly+(282.9404+.0000470935*d)*rad;
   const meanMoon=lunarAnomaly+(125.1228-.0529538083*d+318.0634+.1643573223*d)*rad;
   const sep=meanMoon-meanSun,m=lunarAnomaly,s=solarAnomaly;
   const correction=6.289*sin(m)+.214*sin(2*m)+1.274*sin(2*sep-m)+.658*sin(2*sep)
     -.186*sin(s)+.059*sin(2*sep-2*m)-1.915*sin(s)-.020*sin(2*s);
   const angle=((sep/rad+correction)%360+360)%360;
   const idx=Math.round(angle/45)%8;
   return {name:phases[idx],index:idx,percent:Math.round(50*(1-cos(angle*rad)))}
 }
 return {solar,lunar}
})();


// The desktop and Widget Center render one model. Only intentional edits enter local storage.
window.createMacWidgets=kit=>{
 const {active,show,save,read,sym,glyph,art,panel,screen}=kit;
 const key='WinDeck.mac.widgets.v1';
 const catalog={
   calendar:['Calendar','calendar','The current month'],clock:['Clock','clock','Local time'],
   world:['World Clock','clock','Times in three cities'],notes:['Notes','notes','A quick note'],
   reminders:['Reminders','reminders','An editable checklist'],timer:['Timer','clock','A countdown'],
   storage:['Storage','monitor','Free space on this device'],music:['Music','music','Current audio session'],
   digital:['Digital Clock','clock','Local time, 12 or 24 hours'],sun:['Sunrise & Sunset','weather','Local times by city'],
   moon:['Moon Phase','weather','Today’s illumination'],battery:['Battery','settings','Device battery level'],
   pictures:['Wallpapers','photos','Favorites every five minutes']
 };
 const ids=Object.keys(catalog),known=id=>ids.includes(id),stored=read(key,{});
 const data={
   order:Array.isArray(stored.order)?[...new Set(stored.order.filter(known))]:['calendar','clock','world'],
   slots:stored.slots&&typeof stored.slots==='object'?stored.slots:{},
   note:typeof stored.note==='string'?stored.note.slice(0,4096):'',
   tasks:Array.isArray(stored.tasks)?stored.tasks.filter(n=>n&&typeof n.text==='string').map(n=>({text:n.text.slice(0,160),done:!!n.done})).slice(0,100):[],
   duration:Number.isInteger(stored.duration)?clamp(stored.duration,1,359940):300,
   due:Number.isFinite(stored.due)?stored.due:0,
   remaining:Number.isFinite(stored.remaining)?clamp(stored.remaining,0,359940):0,
   cities:Array.isArray(stored.cities)?stored.cities:[]
 };
 const cities=[['London','Europe/London'],['New York','America/New_York'],['Tokyo','Asia/Tokyo'],['Beijing','Asia/Shanghai'],
   ['Paris','Europe/Paris'],['Sydney','Australia/Sydney'],['Cupertino','America/Los_Angeles'],['Dubai','Asia/Dubai'],
   ['Berlin','Europe/Berlin'],['Seoul','Asia/Seoul'],['New Delhi','Asia/Kolkata'],['Singapore','Asia/Singapore']];
 const localZone=Intl.DateTimeFormat().resolvedOptions().timeZone;
 data.sun=Number.isInteger(stored.sun)&&cities[stored.sun]?stored.sun:Math.max(0,cities.findIndex(([,z])=>z===localZone));
 data.digital12=stored.digital12===true;
 data.cities=[0,1,2].map(i=>cities[+data.cities[i]]?+data.cities[i]:i);
 const formats=cities.map(([,tz])=>new Intl.DateTimeFormat('en-GB',{timeZone:tz,hour:'2-digit',minute:'2-digit',hourCycle:'h23'}));
 const persist=()=>save(key,data),body=document.body;
 const board=node('section');board.id='mac-widgets';board.setAttribute('aria-label','Desktop widgets');
 let elements=[],editing=false,dragCancel,boardStamp='',lastStatus='',lastMedia='',mounted=false;
 function month(el,now){
   if(el.dataset.day===now.toDateString())return;
   el.dataset.day=now.toDateString();const y=now.getFullYear(),m=now.getMonth(),n=now.getDate();
   const first=new Date(y,m,1).getDay(),days=new Date(y,m+1,0).getDate();
   const title=node('strong','',now.toLocaleDateString('en-US',{month:'long'}));
   const grid=node('div','mac-month');
   for(const k of 'SMTWTFS')grid.append(node('small','',k));
   for(let i=0;i<first;i++)grid.append(node('i'));
   for(let i=1;i<=days;i++)grid.append(node('span',n===i?'today':'',String(i)));
   el.replaceChildren(title,grid)
 }
 function makeClock(){
   const face=node('div','mac-face');
   for(let n=1;n<=12;n++){
     const digit=node('span','',String(n)),rad=Math.PI*n/6;
     digit.style.left=(50+Math.sin(rad)*39)+'%';digit.style.top=(50-Math.cos(rad)*39)+'%';face.append(digit)
   }
   for(const part of ['hour','minute','second','hub'])face.append(node('i','hand '+part));
   return face
 }
 function dial(face,now){
   const m=now.getMinutes(),s=now.getSeconds();
   face.style.setProperty('--h',((now.getHours()%12)*30+m*.5)+'deg');
   face.style.setProperty('--m',(m*6+s*.1)+'deg');face.style.setProperty('--s',s*6+'deg')
 }
 function world(el,now,force){
   const stamp=now.toDateString()+' '+now.getMinutes();
   if(!force&&el.dataset.world===stamp)return;
   el.dataset.world=stamp;el.replaceChildren();
   for(const c of data.cities){
     const time=formats[c].format(now),h=parseInt(time,10),light=h>=6&&h<18;
     const cell=box('div','mac-city',sym(light?'sun.max':'moon.fill'),node('b','',time),node('span','',cities[c][0]));
     cell.classList.toggle('is-day',light);el.append(cell)
   }
 }
 function note(el){
   const lines=data.note.trim().split('\n');
   el.replaceChildren(box('strong','',sym('note.text'),node('span','','Notes')),node('b','',lines[0]||'New Note'),
       node('p','',lines.slice(1).join('\n')||(lines[0]?'':'Tap to start writing')))
 }
 function reminders(el){
   const todo=data.tasks.filter(t=>!t.done);el.replaceChildren(box('strong','',node('span','','Reminders'),node('b','',String(todo.length))));
   if(!todo.length)el.append(node('p','',data.tasks.length?'All done':'Add a reminder'));
   for(const t of todo.slice(0,3))el.append(node('div','mac-reminder',t.text))
 }
 function memory(el){
   const s=state.system||{},ok=s.storageTotal>0&&Number.isFinite(s.storageFree)&&s.storageFree>=0;
   const fraction=ok?clamp(1-s.storageFree/s.storageTotal,0,1):0;
   const ring=node('div','mac-storage-ring');ring.style.setProperty('--used',(fraction*360)+'deg');
   ring.append(sym('internaldrive.fill'));
   const gb=ok?(s.storageFree/(2**30)).toFixed(1)+' GB free':'Storage Settings';
   el.replaceChildren(ring,node('b','',gb),node('span','',ok?Math.round(fraction*100)+'% used':'Device storage'))
 }
 function currentMedia(){
   const win=wins.get('media');return win?.client.querySelector('.wd-audio')?win:null
 }
 function music(el){
   const w=currentMedia(),title=w?.client.querySelector('.wd-audio b')?.textContent,tool=w?.client.querySelector('.wd-media-tools button');
   el.replaceChildren(art('music','music'),node('b','',title||'Music'),node('span','',w?tool?.textContent==='Pause'?'Now Playing':'Paused':'Browse Music'))
 }
 const clockText=n=>[...(n>=3600?[Math.floor(n/3600)]:[]),Math.floor(n/60)%60,n%60].map(v=>String(v).padStart(2,'0')).join(':');
 function remain(){return data.due?Math.max(0,Math.ceil((data.due-Date.now())/1000)):data.remaining||data.duration}
 function timer(el){
   const v=remain();if(el.dataset.seconds===String(v)&&el.dataset.due===String(data.due))return;
   el.dataset.seconds=v;el.dataset.due=data.due;el.replaceChildren(sym('timer'),node('b','',clockText(v)),node('span','',data.due?'Running':data.remaining?'Paused':'Start Timer'))
 }
 const dateShort=new Intl.DateTimeFormat('en-US',{weekday:'short',month:'short',day:'numeric'});
 const time24=new Intl.DateTimeFormat('en-GB',{hour:'2-digit',minute:'2-digit',hourCycle:'h23'});
 const time12=new Intl.DateTimeFormat('en-US',{hour:'numeric',minute:'2-digit',hour12:true});
 function digital(el,now,force){
   const stamp=Math.floor(+now/60000);
   if(!force&&el.dataset.minute===String(stamp))return;
   el.dataset.minute=stamp;
   const pieces=(data.digital12?time12:time24).formatToParts(now);
   const numbers=pieces.filter(p=>['hour','literal','minute'].includes(p.type)).map(p=>p.value).join('').trim();
   const period=pieces.find(p=>p.type==='dayPeriod')?.value||'24-hour';
   el.replaceChildren(node('span','',dateShort.format(now)),node('b','',numbers),node('small','',period))
 }
 function sunlight(el,now,force){
   const stamp=Math.floor(+now/60000),i=data.sun;
   if(!force&&el.dataset.minute===String(stamp))return;
   el.dataset.minute=stamp;
   const {rise,set}=macSky.solar(now,i,cities[i][1]);
   const day=now>=rise&&now<set;el.classList.toggle('is-night',!day);
   const row=(label,event)=>box('div','mac-sun-row',node('span','',label),node('strong','',formats[i].format(event)));
   el.replaceChildren(box('div','mac-sun-city',sym(day?'sun.max.fill':'moon.fill'),node('b','',cities[i][0])),
     row('Sunrise',rise),row('Sunset',set))
 }
 const moonIcons=['🌑','🌒','🌓','🌔','🌕','🌖','🌗','🌘'];
 function moon(el,now,force){
   const stamp=Math.floor(+now/3600000);
   if(!force&&el.dataset.hour===String(stamp))return;
   el.dataset.hour=stamp;
   const m=macSky.lunar(now),globe=node('i','',moonIcons[m.index]);globe.ariaHidden='true';
   el.replaceChildren(globe,node('b','',m.name),node('span','',m.percent+'% illuminated'))
 }
 function battery(el){
   const power=control.power(),pct=power.level;
   el.parentNode.title=power.title;el.parentNode.setAttribute('aria-label',power.title);
   const ring=node('div','mac-storage-ring');ring.style.setProperty('--used',((pct??0)*3.6)+'deg');
   ring.style.setProperty('--hot',pct!==null&&pct<=20&&power.mode==='battery'?'#ff453a':'#26c955');
   ring.append(sym('battery.'+Math.round((pct??0)/25)*25+'percent'));
   el.replaceChildren(ring,node('b','',pct===null?'Unavailable':pct+'%'),node('span','',power.label||'Device battery'))
 }
 function pictures(el,now){
   const card=window.desktopWall?.card(now);
   if(!card)return;
   const stamp=card.id+'|'+card.favorite;
   if(el.dataset.card===stamp)return;
   el.dataset.card=stamp;
   const picture=card.src?node('img'):node('div');
   if(card.src){
     picture.alt='';picture.decoding='async';
     picture.onerror=()=>{picture.onerror=null;picture.src='icons/wallpaper.png'};
     picture.src=card.src
   }else picture.style.background=card.color;
   el.replaceChildren(picture,box('div','mac-picture-title',node('small','',card.favorite?'Favorites':'Wallpaper'),node('b','',card.name)))
 }
 function skyEditor(p,id){
   if(id==='sun'){
     const select=node('select');select.setAttribute('aria-label','Sunrise city');
     cities.forEach(([city],i)=>{const option=node('option','',city);option.value=i;select.append(option)});
     select.value=data.sun;
     const detail=node('p');
     function describe(){
       const i=data.sun,{rise,set}=macSky.solar(new Date(),i,cities[i][1]);
       detail.textContent='Sunrise '+formats[i].format(rise)+' · Sunset '+formats[i].format(set)+' · '+Math.round((set-rise)/60000)+' minutes of daylight'
     }
     select.onchange=()=>{data.sun=+select.value;persist();tick(true);describe()};
     p.append(box('label','mac-city-option',node('span','','City'),select),detail,
       node('small','','Approximate times for the city center, in its local time zone.'));describe()
   }else if(id==='moon'){
     const m=macSky.lunar(new Date());
     p.append(node('strong','mac-moon-preview',moonIcons[m.index]),node('h3','',m.name),
       node('p','','About '+m.percent+'% illuminated'),node('small','','Calculated offline for the current hour.'))
   }else if(id==='digital'){
     const input=node('input');input.type='checkbox';input.checked=!data.digital12;
     input.onchange=()=>{data.digital12=!input.checked;persist();tick(true)};
     p.append(box('label','mac-city-option',node('span','','Use 24-hour time'),input))
   }
 }


 function refreshOne(id,el,now,force){
   if(id==='calendar')month(el,now);
   else if(id==='clock')dial(el.firstChild,now);
   else if(id==='world')world(el,now,force);
   else if(id==='timer')timer(el);
   else if(id==='digital')digital(el,now,force);
   else if(id==='sun')sunlight(el,now,force);
   else if(id==='moon')moon(el,now,force);
   else if(id==='pictures')pictures(el,now);
   else if(force)({notes:note,reminders,storage:memory,music,battery})[id]?.(el)
 }
 function tick(force=false){
   if(!mounted)return;
   const now=new Date();
   if(data.due&&Date.now()>=data.due){
     data.due=data.remaining=0;persist();deskDialogs.show({kind:'info',title:'Timer',text:'Timer finished',icon:'calendar',cue:'timer'});
     if(kit.current()==='widget-edit:timer')timerEditor(panel)
   }
   for(const [id,el] of elements)if(el.isConnected)refreshOne(id,el,now,force);
   const t=panel.querySelector('.mac-countdown');if(t)t.textContent=clockText(remain());
   system()
 }
 function system(){
   if(!mounted)return;
   const s=state.system||{},stamp=s.storageFree+'/'+s.storageTotal+'/'+state.battery+'/'+state.plugged+'/'+state.charging;
   const w=currentMedia(),ms=(w?.cap.textContent||'')+w?.client.querySelector('.wd-media-tools button')?.textContent;
   if(lastStatus===stamp&&lastMedia===ms)return;
   lastStatus=stamp;lastMedia=ms;
   for(const [id,el] of elements)if(el.isConnected&&['storage','music','battery'].includes(id))refreshOne(id,el,new Date(),true)
 }
 function create(id,target){
   const b=button('',()=>edit(id),'mac-widget mac-widget-'+id,catalog[id][0]);b.dataset.widget=id;
   if(id==='world')b.classList.add('mac-wide');
   const content=node('div','mac-widget-body');
   if(id==='clock')content.append(makeClock());
   b.append(content);refreshOne(id,content,new Date(),true);elements.push([id,content]);
   if(target==='board')attachDrag(b,id);
   return b
 }
 function layout(){
   if(!mounted)return;
   const W=screen.clientWidth,H=screen.clientHeight,margin=W<560?11:20,gap=W<560?10:14;
   const unit=clamp(Math.round(Math.min(W*.15,H*.29)),134,172);
   const usable=W-(body.classList.contains('mac-no-icons')?0:metric('--cw')+10);
   const cols=Math.max(0,Math.floor((usable-2*margin+gap)/(unit+gap)));
   const rows=Math.max(0,Math.floor((H-2*margin+gap)/(unit+gap)));
   const stamp=[unit,W,H,margin,cols,rows,data.order.join(','),JSON.stringify(data.slots)].join('|');
   if(stamp===boardStamp)return;boardStamp=stamp;
   dragCancel?.();elements=elements.filter(([,el])=>!board.contains(el)&&el.isConnected);board.replaceChildren();
   const taken=new Set(),dims=new Map();let maxX=0;
   const fits=(col,row,w)=>col>=0&&row>=0&&col+w<=cols&&row<rows&&!taken.has(row*cols+col)&&!(w>1&&taken.has(row*cols+col+1));
   const place=(id,col,row,w)=>{
     dims.set(id,{col,row,w});taken.add(row*cols+col);if(w>1)taken.add(row*cols+col+1)
   };
   const size=id=>id==='world'?2:1;
   for(const id of data.order){
     const slot=data.slots[id],w=size(id);
     if(slot&&Number.isInteger(slot.x)&&Number.isInteger(slot.y)&&fits(slot.x,slot.y,w))place(id,slot.x,slot.y,w)
   }
   for(const id of data.order){
     if(dims.has(id))continue;
     const w=size(id);
     for(let r=0;r<rows&&!dims.has(id);r++){
       for(let c=0;c<Math.min(2,cols);c++)if(fits(c,r,w)){place(id,c,r,w);break}
     }
     for(let c=2;c<cols&&!dims.has(id);c++)for(let r=0;r<rows;r++)if(fits(c,r,w)){place(id,c,r,w);break}
   }
   board.style.setProperty('--unit',unit+'px');board.style.setProperty('--g',gap+'px');
   for(const id of data.order){
     const d=dims.get(id);if(!d)continue;
     const b=create(id,'board');b.style.left=margin+d.col*(unit+gap)+'px';b.style.top=margin+d.row*(unit+gap)+'px';
     b.slotInfo={...d,step:unit+gap,cols,rows};board.append(b);maxX=Math.max(maxX,margin+(d.col+d.w)*(unit+gap))
   }
   body.style.setProperty('--mac-zone',maxX+'px');board.style.width=maxX+'px'
 }
 function attachDrag(b,id){
   let consumed=false;
   b.onclick=e=>{if(!consumed||!e.detail)edit(id);consumed=false};
   b.oncontextmenu=e=>{e.preventDefault();if(!consumed)options(id,b);consumed=true};
   b.onpointerdown=e=>{
     if(e.button!==0||dragCancel)return;
     consumed=false;const {clientX:x,clientY:y,pointerId:pid}=e;
     const {col,row,step,cols,rows,w}=b.slotInfo;let dx=0,dy=0,moved=false;
     b.setPointerCapture(pid);
     const press=setTimeout(()=>{if(!moved){workspace.guardRelease(e);consumed=true;end(false);options(id,b)}},550);
     function end(commit){
       clearTimeout(press);dragCancel=null;
       b.onpointermove=b.onpointerup=b.onlostpointercapture=b.onpointercancel=null;
       b.classList.remove('mac-dragging');b.style.transform='';
       if(!commit||!moved)return;
       const sx=clamp(col+Math.round(dx/step),0,cols-w),sy=clamp(row+Math.round(dy/step),0,rows-1);
       for(const other of board.children){
         const d=other.slotInfo;
         if(d.row===sy&&d.col<sx+w&&d.col+d.w>sx&&other!==b)data.slots[other.dataset.widget]={x:col,y:row}
       }
       data.slots[id]={x:sx,y:sy};data.order=[id,...data.order.filter(v=>v!==id)];
       persist();boardStamp='';layout();desktop()
     }
     dragCancel=()=>end(false);
     b.onpointermove=m=>{
       if(m.pointerId!==pid)return;
       dx=m.clientX-x;dy=m.clientY-y;
       if(!moved&&Math.hypot(dx,dy)<7)return;
       clearTimeout(press);moved=consumed=true;b.classList.add('mac-dragging');
       b.style.transform='translate('+dx+'px,'+dy+'px) scale(1.035)'
     };
     b.onpointerup=m=>{if(m.pointerId===pid)end(true)};
     b.onpointercancel=b.onlostpointercapture=dragCancel
   }
 }
 function mount(){
   mounted=true;boardStamp='';screen.insertBefore(board,windowsEl);layout()
 }
 function unmount(){
   dragCancel?.();mounted=false;elements=[];board.remove();board.replaceChildren();boardStamp=''
 }
 function closed(){editing=false;elements=elements.filter(([,el])=>board.contains(el))}
 let blankHold;
 board.oncontextmenu=e=>{if(e.target===board)context(e)};
 board.onpointerdown=e=>{if(e.target===board&&e.button===0)blankHold=setTimeout(()=>context(e),620)};
 board.onpointercancel=board.onpointerup=board.onpointerleave=()=>clearTimeout(blankHold);
 function change(id){
   if(data.order.includes(id)){data.order=data.order.filter(v=>v!==id);delete data.slots[id]}
   else data.order.push(id);
   persist();boardStamp='';layout();desktop()
 }
 function options(id,b){
   show('widget-options',b,'mac-list',p=>{
     const item=(text,fn)=>p.append(button(text,()=>{closePop();fn()},'mac-action mac-widget-action'));
     item('Open '+catalog[id][0],()=>edit(id));item('Edit Widgets…',gallery);item('Remove Widget',()=>change(id))
   })
 }
 function gallery(){
   show('gallery',null,'mac-widget-editor mac-gallery',p=>{
     const heading=box('div','mac-editor-head',node('h2','','Edit Widgets'),button('Done',closePop,'mac-pill'));
     const list=node('div','mac-widget-list');
     const status=node('p','mac-gallery-note');
     const render=()=>{
       list.replaceChildren();
       const count=data.order.length-board.children.length;
       status.textContent=count?count+' more in Widget Center. There is limited room on this screen.':'Drag widgets on the desktop to move them.';
       for(const id of ids){
         const [name,image,about]=catalog[id],on=data.order.includes(id);
         const b=button('',()=>{change(id);render();list.querySelector('[data-add="'+id+'"]').focus({preventScroll:true})},'mac-widget-choice',(on?'Remove ':'Add ')+name);
         b.dataset.add=id;b.setAttribute('aria-pressed',String(on));
         b.append(art(image),box('span','',node('b','',name),node('small','',about)),node('i','',on?'−':'+'));list.append(b)
       }
     };
     p.append(heading,status,list,button('Reset Positions',()=>{data.slots={};persist();boardStamp='';layout();desktop();render()},'mac-link'));render()
   })
 }
 function center(anchor){
   show('center',anchor,'mac-center',p=>{
     const now=new Date(),title=now.toLocaleDateString('en-US',{weekday:'long',month:'long',day:'numeric'});
     p.append(box('div','mac-editor-head',node('h2','',title),button('×',closePop,'mac-done','Close')));
     const grid=node('div','mac-center-grid');
     for(const id of data.order)grid.append(create(id,'center'));
     if(!data.order.length)grid.append(node('p','mac-no-widgets','Add widgets to your desktop.'));
     p.append(grid,button('Edit Widgets…',gallery,'mac-pill'))
   })
 }
 function header(p,name){
   p.replaceChildren(box('div','mac-editor-head',node('h2','',name),button('Done',closePop,'mac-pill')))
 }
 function timerEditor(p){
   header(p,'Timer');
   const display=node('strong','mac-countdown',clockText(remain())),input=node('input');
   input.type='number';input.min=1;input.max=5999;input.value=Math.ceil(data.duration/60);input.setAttribute('aria-label','Minutes');
   const actions=node('div','mac-timer-actions');
   const stop=()=>{data.remaining=remain();data.due=0;persist();timerEditor(p);tick(true)};
   const start=()=>{
     if(!data.remaining){
       if(!input.reportValidity())return;
       data.duration=clamp(Math.floor(+input.value||1),1,5999)*60
     }
     data.due=Date.now()+(data.remaining||data.duration)*1000;data.remaining=0;persist();timerEditor(p);tick(true)
   };
   const reset=()=>{data.remaining=data.due=0;persist();timerEditor(p);tick(true)};
   actions.append(button('Reset',reset,'mac-link'),button(data.due?'Pause':data.remaining?'Resume':'Start',data.due?stop:start,'mac-pill'));
   p.append(display);
   if(!data.due&&!data.remaining)p.append(box('label','mac-timer-input',input,node('span','','minutes')));
   p.append(actions)
 }
 function reminderEditor(p){
   header(p,'Reminders');const f=node('form','mac-new-task'),input=node('input'),list=node('div','mac-task-list');
   input.placeholder='New Reminder';input.setAttribute('aria-label',input.placeholder);input.maxLength=160;input.autocomplete='off';input.dataset.autofocus='';
   const add=button('Add',null,'mac-pill');add.type='submit';f.append(input,add);
   const render=()=>{
     list.replaceChildren();
     data.tasks.forEach((t,n)=>{
       const cb=node('input');cb.type='checkbox';cb.checked=t.done;
       cb.onchange=()=>{t.done=cb.checked;persist();tick(true)};
       list.append(box('div','mac-task',box('label','',cb,node('span','',t.text)),button('×',()=>{data.tasks.splice(n,1);persist();render();tick(true)},'mac-done','Delete reminder')))
     });
     add.disabled=data.tasks.length>=100
   };
   f.onsubmit=e=>{
     e.preventDefault();const text=input.value.trim();
     if(!text||data.tasks.length>=100)return;
     data.tasks.unshift({text,done:false});input.value='';persist();render();tick(true);input.focus()
   };
   render();p.append(f,list)
 }
 function edit(id){
   if(id==='calendar'||id==='clock')return open('clock');
   if(id==='storage'||id==='battery')return open('storage');
   if(id==='pictures')return open('wallpaper');
   if(id==='music'){closePop();if(currentMedia())bring('media');else workspace.show('shared/Music');return}
   show('widget-edit:'+id,null,'mac-widget-editor mac-edit-'+id,p=>{
     header(p,catalog[id][0]);
     if(id==='notes'){
       const a=node('textarea');a.value=data.note;a.placeholder='Start typing…';a.maxLength=4096;a.setAttribute('aria-label','Quick Note');a.dataset.autofocus='';
       a.oninput=()=>{data.note=a.value;persist();tick(true)};p.append(a)
     }else if(['moon','sun','digital'].includes(id))skyEditor(p,id);
     else if(id==='reminders')reminderEditor(p);
     else if(id==='timer')timerEditor(p);
     else if(id==='world'){
       for(let i=0;i<3;i++){
         const select=node('select');select.setAttribute('aria-label','City '+(i+1));
         cities.forEach(([city],n)=>{const option=node('option','',city);option.value=n;select.append(option)});
         select.value=data.cities[i];select.onchange=()=>{data.cities[i]=+select.value;persist();tick(true)};
         p.append(box('label','mac-city-option',node('span','','Clock '+(i+1)),select))
       }
     }
   })
 }
 return {mount,unmount,tick,system,layout,gallery,center,closed,edit}
};
