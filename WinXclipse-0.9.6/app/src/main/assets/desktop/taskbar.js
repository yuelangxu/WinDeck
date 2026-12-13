'use strict';
// The window map is authoritative. Present the same groups and commands in either
// renderer. Only opaque indices and labels cross the taskbar bridge, never paths.
const deckBar=(()=>{
 let groups=[],last='',serial=0,keys='',rendered='',native=false,disabled=false;
 let pending=0,clockTimer=0,mode='',revision=0;
 const tray={more:'panel',net:'wifi',volume:'volume',time:'clock'};

 function model(){
   const map=new Map();
   for(const id of new Set([...cfg.pinned,...wins.keys()])){
     const w=wins.get(id),key=w?.exe?'exe:'+w.exe:id;
     if(!map.has(key))map.set(key,[]);
     map.get(key).push(id)
   }
   const order=[...new Set([...(state.taskOrder||[]),...map.keys()])].filter(k=>map.has(k));
   return order.map(key=>{
     const ids=map.get(key),id=ids.includes(topId)?topId:ids[0],a=(state.skin==='meadow'&&wins.get(id)?.shellTask)||look(id);
     return {key,ids,id,active:id===topId,live:wins.has(id),name:a.name||'Application',
             attention:id!==topId&&ids.some(k=>!!wins.get(k)?.attention),
             icon:a.icon||'app',pinned:cfg.pinned.includes(id)}
   })
 }

 function activate(index,x){
   const g=groups[index];if(!g)return;
   closePop();
   const {id,ids}=g;
   if(ids.length===1){
     if(id===topId)hide(id);else if(wins.has(id))bring(id);else open(id);
     return
   }
   ctx.replaceChildren(...ids.map(t=>{
     const b=button('',()=>{closePop();if(wins.has(t))bring(t)},'taskselect');
     b.append(pic(look(t).icon),node('span','',look(t).name));return b
   }));
   ctx.hidden=false;
   ctx.style.left=clamp(x,4,innerWidth-ctx.offsetWidth-4)+'px';
   ctx.style.top=Math.max(4,bounds()[1]-ctx.offsetHeight-3)+'px';frame()
 }
 function move(from,to){
   if(!Number.isInteger(to)||!groups[from]||!groups[to]||from===to)return;
   const order=groups.map(g=>g.key);
   order.splice(to,0,...order.splice(from,1));
   state.taskOrder=order;call('taskOrder',JSON.stringify(order));tasks()
 }

 function drawWeb(){
   const bar=$('tasks');
   if(rendered===keys)return;
   rendered=keys;
   const scroll=bar.scrollLeft;
   bar.replaceChildren();
   groups.forEach(({id,name,icon,live,pinned,active,ids,attention},i)=>{
     const b=button('',e=>activate(i,e.currentTarget.getBoundingClientRect().left),
       (live?'live ':'')+(active?'top ':'')+(ids.length>1?'stack':''),name);
     if(attention){b.classList.add('wd-attention');b.title=b.ariaLabel=name+' · App ready'}
     b.append(pic(icon));
     if(live)b.append(node('span','',name));
     bar.append(b);
     b.onpointerdown=e=>{
       if(e.button!==0||bar.scrollWidth>bar.clientWidth+1)return;
       const left=e.clientX;
       b.setPointerCapture(e.pointerId);
       let moving=false;
       b.onpointermove=event=>{
          const dx=event.clientX-left;
          if(Math.abs(dx)>12)moving=true;
          if(moving){b.style.transform='translateX('+dx+'px)';b.style.zIndex='2'}
       };
       b.onpointerup=event=>{
          b.onpointermove=null;if(!moving)return;
          b.onclick=null;rendered='';
          const hit=[...bar.children].findIndex(target=>event.clientX<bar.getBoundingClientRect().left+target.offsetLeft+target.offsetWidth);
          const dest=hit<0?groups.length-1:hit;
          if(dest===i)drawWeb();else move(i,dest)
       };
       b.onpointercancel=()=>{rendered='';drawWeb()}
     }
   });
   bar.scrollLeft=scroll;
   const sel=bar.querySelector('.top');
   if(sel){
      if(sel.offsetLeft<scroll)bar.scrollLeft=sel.offsetLeft;
      else if(sel.offsetLeft+sel.offsetWidth>scroll+bar.offsetWidth)bar.scrollLeft=sel.offsetLeft+sel.offsetWidth-bar.offsetWidth
   }
 }

 function tick(){
    clearTimeout(clockTimer);clockTimer=0;
    if(native||document.hidden)return;
    clock();
    clockTimer=setTimeout(tick,60030-Date.now()%60000)
 }
 function present(ready){
    if(native!==ready||$('bar').hidden!==ready){
      native=ready;$('bar').hidden=ready;
      if(ready){$('tasks').replaceChildren();rendered=''}
      tick()
    }
    if(!ready){drawWeb();if(!clockTimer)tick()}
 }
 function eligible(){
    return !disabled&&state.nativeBar===true&&state.skin!=='meadow'&&typeof Desk.taskbar==='function'&&innerWidth>=300
 }
 function fallback(){
    if(pending)clearTimeout(pending);
    pending=0;disabled=true;last='';mode='';
    present(false);
    try{Desk.taskbar(JSON.stringify({seq:++serial,off:true}))}catch(_){}
 }
 function sync(force=false){
    if(!started)return;
    if(!eligible()){
       if(last){
          last='';mode='';
          clearTimeout(pending);pending=0;
          try{Desk.taskbar(JSON.stringify({seq:++serial,off:true}))}catch(_){}
       }
       present(false);return
    }
    const full=inFullScreen,blocked=!!workspace.overlay();
    const flags=[full,blocked,!menu.hidden,innerWidth,innerHeight,devicePixelRatio].join(':');
    if(!force&&mode===flags)return;
    mode=flags;
    const q=devicePixelRatio||1;
    const height=innerHeight-screenEl.clientHeight;
    if(height<28||height>92)return;
    const system=state.system||{};
    const sound=clamp(Math.ceil((system.volume||0)*3/Math.max(1,system.volumeMax||0)),0,3);
    const network=system.network==='ethernet'?2:system.network==='offline'||system.wifi==='off'?0:1;
    const data={rev:revision,sound,network,density:q,height:Math.round(height*q),full,blocked,start:!menu.hidden,
       compact:innerWidth<=600||innerHeight<=510,narrow:innerWidth<=475,
       tasks:groups.map(g=>[g.name.slice(0,180),g.icon,g.live?g.ids.length:0,g.active,g.attention])};
    const packed=JSON.stringify(data);
    if(last===packed)return;
    last=packed;
    if(!native)present(false);
    clearTimeout(pending);
    pending=setTimeout(fallback,2500);
    try{Desk.taskbar(JSON.stringify({...data,seq:++serial}))}catch(_){fallback()}
 }
 function update(){
    const list=model(),next=JSON.stringify(list);
    if(keys!==next){
       keys=next;groups=list;revision++;
    }
    for(const w of wins.values())w.el.classList.toggle('front',w.id===topId);
    sync(true)
 }
 function ready([seq,ok]){
    if(seq!==serial||!last)return;
    clearTimeout(pending);pending=0;
    if(!ok){fallback();return}
    present(true)
 }
 function event([rev,kind,i,value]){
    if(!native||!eligible()||inFullScreen||workspace.overlay())return;
    if(kind==='start'){start();return}
    if(kind==='peek'){toggleDesktop();return}
    if(Object.prototype.hasOwnProperty.call(tray,kind)){open(tray[kind]);return}
    if(rev!==revision||!Number.isInteger(i)||!groups[i])return;
    if(kind==='task')activate(i,value/(devicePixelRatio||1));
    else if(kind==='move')move(i,value)
 }
 function preference(value){
    state.nativeBar=!!value;
    disabled=false;
    update();redraw('personal')
 }
 document.addEventListener('visibilitychange',tick);
 return {update,sync,ready,event,preference};
})();
