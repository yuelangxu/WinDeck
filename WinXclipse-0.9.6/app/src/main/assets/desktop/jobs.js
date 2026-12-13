'use strict';
// The job list is desktop-owned. It is an ordinary non-modal window. It
// never steals the foreground from a program that has just become ready.
const deskJobs=(()=>{
 let next=0,opening='',setup='',previous='';
 const jobs=new Map();
 register('jobs','Activity','run','File operations and application startup');
 function render(client){
    client.replaceChildren();
    const pageEl=page('Activity');
    client.append(pageEl);
    function row(name,status,cancel){
      const block=box('div','wd-job',pic('run'),box('div','',node('strong','',name),node('small','',status)));
      if(cancel)block.append(button('Cancel',cancel,'fx-btn'));
      pageEl.append(block)
    }
    for(const [id,name,sent,preparing] of pendingLaunches)
       row(name,sent?'Opening':preparing?'Preparing':'Queued',sent?null:()=>call('cancelLaunch',id));
    for(const [title,text] of jobs.values())row(title,text);
    if(opening)row(opening,'Reading the installation package…');
    if(setup)row('Setup',setup);
    if(!pageEl.querySelector('.wd-job'))pageEl.append(node('p','','No pending operations.'))
 }
 function refresh(){
    const w=wins.get(active);
    if(w?.opening){
       const section=w.client.querySelector('.open-info');
       let queue=section?.querySelector('.open-queue');
       const text=pendingLaunches.map(a=>a[1]).join(', ');
       if(text&&section){
          if(!queue){queue=button('',()=>open('jobs'),'open-queue','View startup queue');section.append(queue)}
          queue.textContent='View queue  ·  '+text;
       }else queue?.remove();
    }
    const host=wins.get('jobs');
    if(host)render(host.client);
    const title=[opening,setup,...[...jobs.values()].map(row=>row[1])].filter(Boolean).join(' · ');
    const target=wins.get(topId)?.client;
    for(const previous of document.querySelectorAll('.wd-owned-status'))previous.remove();
    if(title&&target&&['store','library','tests','computer'].includes(topId))
       target.append(button(title,()=>open('jobs'),'wd-owned-status','View activity'));
 }
 function begin(op,text){
    const id=++next;
    jobs.set(id,[({copy:'Copy files',move:'Move files',zip:'Compress files',extract:'Extract files'})[op]||op,text]);refresh();
    return id
 }
 function end(id){jobs.delete(id);refresh()}
 function file(name){opening=name;refresh()}
 function status(text){
    if(text===previous)return;
    previous=text;
    if(!text||/added to Library|is in your library/i.test(text)){
       setup='';refresh();if(text)open('library');return
    }
    if(/failed|could not|cannot|unable|not available|invalid|denied|please|error|not enough|^wait |^close |^finish /i.test(text)){
       setup='';refresh();deskDialogs.warn('Desktop',text);return
    }
    setup=text;refresh()
 }
 return {render,refresh,begin,end,file,status};
})();

