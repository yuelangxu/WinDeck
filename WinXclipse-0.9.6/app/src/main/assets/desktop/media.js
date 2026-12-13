'use strict';
// The active viewer has one opaque preview token. Never navigate the desktop to a file.
window.deskMedia=(()=>{
 let seq=0,record,view,timer=0;
 const format=n=>Math.floor(n/60000)+':'+String(Math.floor(n/1000)%60).padStart(2,'0');
 function command(action,extra={}){call('media',JSON.stringify({action,seq,...extra}))}
 function stop(){window.macShell?.cancelPhoto(view);clearInterval(timer);timer=0;if(record)command('close');view=record=null}
 function open(item){
    stop();++seq;
    const audio=/\.(mp3|m4a|aac|wav|ogg|flac|opus)$/i.test(item.name);
    const title=item.name+' – '+(audio?'Media Player':'Photo Viewer');
    record={item,audio};register('media',title,audio?'music':'wallpaper','','');
    const w=wins.get('media');
    if(w){w.cap.querySelector('span').textContent=title;w.cap.querySelector('img').src=pic(look('media').icon).src;mount(w.client);bring('media')}
    else spawn('media');
    command('open',{path:item.path})
 }
 function mount(client){
    if(!record)return;
    const body=node('section','wd-viewer'),area=node('div','wd-stage'),tools=node('div','wd-media-tools');
    const info=node('span','','Opening…');tools.append(info);
    body.append(area,tools);client.replaceChildren(body);view={area,tools,info};
    if(!record.audio)window.macShell?.watchPhoto(view,record.item,()=>open(record.item));
    if(record.audio){
       const icon=pic('music'),name=node('b','',record.item.name);
       area.classList.add('wd-audio');area.append(icon,name);
       const toggle=button('Play',()=>command('toggle'),'fx-btn'),seek=node('input');
       seek.type='range';seek.min=0;seek.max=100;seek.value=0;seek.setAttribute('aria-label','Position');
       seek.oninput=()=>{view.drag=true};seek.onchange=()=>{view.drag=false;command('seek',{time:+seek.value})};
       seek.onpointercancel=()=>{view.drag=false};seek.disabled=toggle.disabled=true;
       tools.prepend(toggle,seek);Object.assign(view,{toggle,seek});
    }
 }
 function update(q){
    if(!view||q.seq!==seq||!view.area.isConnected)return;
    const {info,area,tools,toggle,seek}=view;
    if(!record.audio&&window.macShell?.photo(view,q))return;
    if(q.state==='error'){clearInterval(timer);timer=0;tools.replaceChildren(node('span','',q.detail));call('cue','error');return}
    if(q.state==='photo'){
       const photo=node('img');photo.alt=record.item.name;photo.src=q.detail;
       info.textContent=q.time+' × '+q.total;area.append(photo);
       const toggle=button('Actual size',()=>{
          const actual=area.classList.toggle('wd-original');toggle.textContent=actual?'Fit to window':'Actual size';
       },'fx-btn');
       photo.onload=()=>{if(photo.naturalWidth!==q.time||photo.naturalHeight!==q.total){toggle.textContent='Preview size';toggle.onclick=()=>{toggle.textContent=area.classList.toggle('wd-original')?'Fit to window':'Preview size'}}};
       tools.prepend(toggle);return
    }
    if(!toggle)return;
    const playing=q.state==='playing';
    toggle.disabled=false;toggle.textContent=playing?'Pause':'Play';seek.disabled=false;
    if(q.total>0)seek.max=q.total;
    if(!view.drag)seek.value=q.time;
    info.textContent=format(q.time)+' / '+format(+seek.max);
    if(playing&&!timer)timer=setInterval(()=>command('time'),600);
    if(!playing){clearInterval(timer);timer=0}
 }
 return {open,stop,mount,update}
})();

window.deskIos=(()=>{
 let seq=0,item,body,report;
 function request(action,more={}){if(item)call('ios',JSON.stringify({seq,action,path:item.path,version:item.version||'',...more}))}
 function mount(client){
   body=page('iPhone application',item.name);body.classList.add('wd-ios');
   report=node('p','','Checking application bundle…');body.append(report);client.replaceChildren(body);
   request('inspect')
 }
 function open(file){
    item=file;++seq;register('ipa','iOS application','app','','');
    if(wins.has('ipa')){bring('ipa');mount(wins.get('ipa').client)}
    else spawn('ipa')
 }
 function update(data){
   if(seq!==data.seq||!body?.isConnected)return;
   if(data.review){
      report.textContent='This build matches the WinDeck compatibility catalog. Only the selected copy will run.';
      body.append(node('h3','',data.name+'  ·  '+data.app),node('p','','SHA-256  '+data.digest));
      if(data.profile==='PROGRAM_UI_1')body.append(node('p','','This build saves data privately on this device. The bundled copy and matching imports share one log. Notifications and external sharing are unavailable.'));
      const grant=documentName=>{
        if(seq!==data.seq)return;
        request('select',{selection:data.selection,document:documentName});
        for(const b of body.querySelectorAll('button'))b.disabled=true
      };
      if(data.profile==='IMAGE_READER_1'&&!data.document){
        body.append(node('p','','Choose an image for PixelDesk.'));
        for(const name of ['Beacon','Orbit','Six','One'])body.append(button(name,()=>grant(name),'fx-btn'))
      }else{
        if(data.document)body.append(node('p','','QOI  '+data.document));
        body.append(button('Open in WinDeck',()=>grant(''),'fx-btn fx-primary'))
      }
      return
   }
   if(data.approved||data.mac){
      close('ipa');
      if(data.mac)compatibilityLab.openBundle(item,true);
      else compatibilityLab.openVerified(item,data.approved);
      return;
   }
   if(data.message){report.textContent=data.message;if(data.verified)call('cue','notify');return}
   const name=node('h3','',data.name+'   ·   '+data.arch);
   body.insertBefore(name,report);report.textContent=data.explanation;
   if(!data.candidate)return;
   body.append(node('p','','touchHLE supports a selection of early iPhone apps. The picker runs separately and requires a second tap to start the app.'));
   if(!data.installed){
      body.append(node('p','','Install the official touchHLE Android app, open it once and check again.'),button('Check again',()=>open(item),'fx-btn'));return
   }
   body.append(node('p','','For a new file choose Copy, then select touchHLE / touchHLE_apps in Android. Existing files are never overwritten.'),
      button('Copy to touchHLE…',()=>request('import'),'fx-btn'),button('Open touchHLE in a window',()=>call('androidLaunch','org.touchhle.android'),'fx-btn'))
 }
 return {open,mount,update,dismiss:()=>request('dismiss'),matches:n=>seq===n&&body?.isConnected}
})();
