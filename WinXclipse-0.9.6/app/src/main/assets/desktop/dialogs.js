'use strict';
// The desktop owns prompts. Web pages and runtime windows receive neither
// callbacks nor the controls underneath a modal sheet.
window.deskDialogs=(()=>{
 const queue=[];
 let current=null;
 const layer=node('div','wd-dialog-layer');
 layer.id='system-dialog';layer.hidden=true;document.body.append(layer);
 const titles={DESKTOP:'Desktop',WINDOWS:'Windows',ANDROID:'Android',LINUX:'Linux',IOS:'iOS',MACOS:'macOS'};
 function finish(yes){
    const entry=current;
    if(!entry||yes&&entry.yes.disabled)return;
    current=null;layer.hidden=true;layer.replaceChildren();
    for(const el of entry.blocked)el.removeAttribute('inert');
    const previous=entry.previous;
    if(previous?.isConnected&&previous!==document.body)previous.focus({preventScroll:true});
    frame();
    try{entry.action?.(yes,entry.value,entry.check?.checked===true)}finally{pump()}
 }
 function pump(){
    if(current||!queue.length)return;
    const d=current=queue.shift();
    d.previous=document.activeElement;
    closePop();
    const close=button('×',()=>finish(false),'x','Close');
    const pane=node('section','wd-dialog glass'),title=node('span','',d.title);
    pane.dataset.kind=d.kind||'warning';
    title.id='dialog-caption';pane.setAttribute('role',d.kind==='warning'?'alertdialog':'dialog');
    pane.setAttribute('aria-modal','true');pane.setAttribute('aria-labelledby',title.id);
    const header=box('header','wd-dialog-title',pic('computer'),title,close);
    const copy=node('div','wd-dialog-copy'),icon=pic(d.icon||'app');
    if(d.heading)copy.append(node('strong','',d.heading));
    if(d.text){
       const p=node('p','',d.text);
       p.id='dialog-description';pane.setAttribute('aria-describedby',p.id);copy.append(p)
    }
    if(d.reports)reportBody(copy,d.reports);
    const main=box('div','wd-dialog-main',icon,copy),footer=node('footer');
    const cancel=button('Cancel',()=>finish(false));
    const ok=d.yes=button(d.approve||'OK',()=>finish(true),'primary');
    if(d.action)footer.append(cancel);
    footer.append(ok);
    if(d.options){
       const list=node('div','wd-dialog-options');
       list.setAttribute('role','group');list.setAttribute('aria-label',d.listLabel||'Applications');
       const choices=[];
       d.value=d.selected||'';
       ok.disabled=!d.value;
       for(const h of d.options){
          const option=button('',()=>{
             d.value=h.key;ok.disabled=false;
             for(const b of choices)b.setAttribute('aria-pressed',String(b===option));
          });
          option.setAttribute('aria-pressed',String(h.key===d.value));
          if(d.preference){
             const radio=node('i','wd-radio');radio.setAttribute('aria-hidden','true');
             option.append(radio,box('span','',node('b','',h.name),node('small','',h.note)))
          }else{
             option.append(pic(h.icon||'app'),node('span','',h.name+'  ·  '+(titles[h.platform]||h.platform)));
             option.ondblclick=()=>{if(current===d&&d.value===h.key)finish(true)}
          }
          choices.push(option);list.append(option)
       }
       copy.append(list);
       if(d.remember){
          const checkbox=d.check=node('input');checkbox.type='checkbox';checkbox.checked=!!d.selected;
          copy.append(box('label','',checkbox,'Always use this app for this type of file'))
       }
    }
    pane.append(header,main,footer);
    d.blocked=[...document.body.children].filter(n=>n!==layer&&!n.hasAttribute('inert'));
    for(const el of d.blocked)el.setAttribute('inert','');
    layer.replaceChildren(pane);layer.hidden=false;frame();
    window.deskCues?.dialog(d);
    d.initial=d.action?cancel:ok;
    (d.action?cancel:ok).focus({preventScroll:true});
    pane.querySelector('[aria-pressed=true]')?.scrollIntoView({block:'nearest'});
 }
 function show(d){
    if(!d.action&&[current,...queue].some(q=>q&&!q.action&&q.title===d.title&&q.text===d.text&&q.heading===d.heading))return;
    if(!d.action&&queue.length>=6)return;
    queue.push(d);pump();
 }
 function back(){if(!current)return false;finish(false);return true}
 // A blurred WebView can target body when physical keyboard focus returns.
 // Intercept the entire key sequence before shell-level shortcuts can run.
 function focusInDialog(last=false){
    if(!current)return;
    const buttons=layer.querySelectorAll('button:not(:disabled),input:not(:disabled)');
    const target=last?buttons[buttons.length-1]:current.initial;
    target?.focus({preventScroll:true})
 }
 window.addEventListener('focusin',e=>{
    if(current&&!layer.contains(e.target)){e.stopImmediatePropagation();focusInDialog()}
 },true);
 window.addEventListener('keydown',e=>{
    if(!current)return;
    if(e.key==='Escape'||e.altKey&&e.key==='F4'){
       e.preventDefault();e.stopImmediatePropagation();if(!e.repeat)back();return
    }
    if(!layer.contains(e.target)){
       e.preventDefault();e.stopImmediatePropagation();focusInDialog(e.key==='Tab'&&e.shiftKey);return
    }
    if(e.key==='Tab'){
       const items=[...layer.querySelectorAll('button:not(:disabled),input:not(:disabled)')],i=items.indexOf(document.activeElement);
       e.preventDefault();e.stopImmediatePropagation();
       items[(i+(e.shiftKey?-1:1)+items.length)%items.length]?.focus({preventScroll:true})
    }
 },true);
 layer.onkeydown=e=>e.stopPropagation();
 layer.onkeyup=e=>e.stopPropagation();
 layer.oncontextmenu=e=>e.preventDefault();
 layer.onpointerdown=e=>{
    e.stopPropagation();
    if(e.target===layer){e.preventDefault();focusInDialog()}
 };
 function question([token,title,text,approve,icon,rows,selected]){
    const options=rows?.map(([name,note],i)=>({name,note,key:String(i)}));
    show({kind:'question',title,text,approve,icon:['power','monitor','computer'].includes(icon)?icon:'downloads',
       options,preference:!!options,listLabel:title,selected:options?.[selected]?.key,
       action:(yes,key)=>call('answer',token+'/'+(yes?(options?key:'yes'):'no'))})
 }
 function choose(plan,action){
    show({kind:'question',title:'Open with',heading:plan.entry.name,text:'Choose an application to open this file.',
          options:plan.handlers,approve:'Open',icon:explorer.graphic(plan.entry),remember:plan.remember,selected:plan.selected,
          action:(yes,value,remember)=>{if(yes)action(value,remember,!!plan.selected&&!remember)}})
 }
 // A saved report can be edited. Never treat it as trusted markup or as a runtime decision.
 function summarize(raw,shader){
    const lines=raw.trim().split(/\r?\n/);
    if(!raw.trim()||raw.trim()==='No result yet.')return ['No saved result',null];
    if(lines.shift()!==(shader?'WinDeck D3D11 1.1':'WinDeck Orbit 1.2'))return ['See saved report',raw];
    const f=Object.create(null);
    for(const line of lines){
       const m=/^([A-Za-z0-9]+)=(.*)$/.exec(line);
       if(!m)continue;
       if(m[1] in f)return ['Check the saved report',raw];
       f[m[1]]=m[2];
    }
    const incomplete=['Incomplete result',raw];
    const stamp=/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$/.test(f.UTC)?Date.parse(f.UTC):NaN;
    const date=Number.isFinite(stamp)?new Date(stamp).toLocaleString('en-GB',{dateStyle:'medium',timeStyle:'short'}):'';
    if(f.Result==='FAIL')return ['Failed',raw,(f.Failure||f.FailedStep||'').slice(0,115),date];
    if(f.Result!=='PASS')return incomplete;
    if(shader){
       if(f.Pixels!=='4096'||f.Mismatched!=='0'||f.TileCentersMatched!=='4/4'||f.DeviceStatus!=='0x00000000')return incomplete;
       return ['4,096 / 4,096 pixels matched',raw,'All four tile centres matched',date];
    }
    if(!/^\d{1,8}$/.test(f.PresentCount)||+f.PresentCount<1||
       ![f.ElapsedSeconds,f.PresentsPerSecond].every(s=>/^\d{1,7}(\.\d{1,6})?$/.test(s)&&+s>0))return incomplete;
    const seconds=+f.ElapsedSeconds,rate=+f.PresentsPerSecond;
    if(Math.abs(+f.PresentCount/seconds-rate)>.01)return incomplete;
    return [rate.toFixed(1)+' submissions/s',raw,f.PresentCount+' frames submitted in '+seconds.toFixed(2)+' s',date];
 }
 function reportBody(copy,rows){
    const more=[];
    for(const [i,label] of ['Direct3D 9 · Orbit','Direct3D 11 · Shader test'].entries()){
       const [value,raw,detail,date]=summarize(rows[i]||'',i===1);
       const card=box('section','wd-result',node('b','',label),node('strong','',value));
       if(detail)card.append(node('span','',detail));
       if(date)card.append(node('small','',date));
       copy.append(card);
       if(raw)more.push(label+'\n'+raw.trim())
    }
    if(!more.length)return;
    copy.append(node('small','','Orbit measures application submissions. Display and game frame rates can differ.'));
    const detail=node('pre','wd-raw',more.join('\n\n'));
    detail.hidden=true;detail.id='saved-graphics';
    const toggle=button('Show details',()=>{
        detail.hidden=!detail.hidden;
        toggle.textContent=detail.hidden?'Show details':'Hide details';
        toggle.setAttribute('aria-expanded',String(!detail.hidden))
    },'wd-more');
    toggle.setAttribute('aria-expanded','false');
    toggle.setAttribute('aria-controls',detail.id);
    copy.append(toggle,detail)
 }
 function graphics(data){show({kind:'info',title:'Graphics reports',icon:'monitor',reports:data})}
 function warn(title,text){show({kind:'warning',title,text})}
 function info(title,text,icon='computer'){show({kind:'info',title,text,icon})}
 return {active:()=>!!current,back,show,question,choose,graphics,warn,info};
})();

