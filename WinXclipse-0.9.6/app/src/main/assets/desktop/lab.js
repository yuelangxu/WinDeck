'use strict';
// Each guest has its own task, window, input state and reply sequence.
window.compatibilityLab=(()=>{
  const catalog=[
    ['TableDesk.app','Table Desk','tables','Open SQLite databases · ARM64 macOS',''],
    ['QueryDesk.app','Query Desk','search','Query JSON with jq · ARM64 macOS',''],
    ['TabKit.app','TabKit','documents','Convert tabs and spaces',''],
    ['PocketNotes.app','Pocket Notes','notepad','Open and save UTF-8 documents',''],
    ['TextStats.app','Text Statistics','notepad','Count characters and bytes','A🌱中'],
    ['Confirm.app','Confirmation','app','Choose an action',''],
    ['hello-macos','MarketKernel','monitor','Universal binary','--help'],
    ['go-hello','Hello World','run','Clang program · Intel 64',''],
    ['rotate','ROT13','documents','Transform a phrase','WinDeck'],
    ['bsd-echo','NetBSD Echo','computer','Print arguments','-n\nBSD\nAndroid'],
    ['Tally.app','Tally','test','Edit a live counter',''],
    ['llvm-hello','LLVM Hello','run','Mach-O test · Intel 64',''],
    ['llvm-global','LLVM Global','monitor','Read a variable · ARM64',''],
    ['xv6-wc','Word Count','documents','Count lines, words and bytes','','one two\n3'],
    ['xv6-cat','Cat','run','Read from standard input','','one two\n3'],
    ['bsd-colrm','Column Filter','monitor','Remove columns 2 through 4','2\n4','abcdef\nxyz\n'],
    ['expand','Expand','run','Convert tabs to spaces','-t\n4','A\tB\n'],
    ['unexpand','Unexpand','run','Convert spaces to tabs','-t\n4','A   B\n'],
    ['duet','Duet','paint','Choose a pair of colors'],
    ['pace','Pace','timer','Stopwatch with split times'],
    ['chroma','Chroma','paint','Mix three color channels'],
    ['panel','Touch Panel','settings','Tap the switch'],
    ['clip','Clipping Test','paint','View clipped shapes']
  ];
  const windows=new Map();
  let next=0;
  const command=(s,action,more={})=>call('lab',JSON.stringify({window:s.id,run:s.run,action,...more}));
  function stop(id){
    const s=windows.get(id);
    if(!s)return;
    clearTimeout(s.timer);s.watch?.disconnect();
    if(s.visible)document.removeEventListener('visibilitychange',s.visible);
    windows.delete(id);
    records.delete(id);
    command(s,'stop');
  }
  function launch(entry,path='',documentFile=null,seed=null){
    if(windows.size>=4){hint('Close a lab program before opening another.');return}
    const [sample,name,icon,description,args,stdin]=entry;
    const id='lab_'+(++next);
    windows.set(id,{id,sample,path,name,icon,description,args,stdin,documentFile,seed,mobile:args===undefined,run:0});
    register(id,name,icon,description);
    spawn(id);
  }
  function openDocument(file,program){
    if(!['PocketNotes.app','TabKit.app','QueryDesk.app','TableDesk.app','xv6-wc'].includes(program)||!file?.path||!file.version||file.dir||file.token)return;
    const item=catalog.find(e=>e[0]===program);
    launch([program,item[1]+' – '+file.name,...item.slice(2)],'',file);
  }
  function openVerified(file,name){
    const item=catalog.find(e=>e[0]===name.toLowerCase()&&['duet','pace','chroma','panel'].includes(e[0]));
    if(item)launch([item[0],file.name,item[2],item[3]],file.path);
  }
  function openBundle(file,mac=false){
    if(!file||!file.path)return;
    if(!mac&&['Basic','Temperature','Pressure','Tip','HydrateMate','Rating','Track','Meter','PixelDesk','Duet','Pace','Chroma','Panel'].some(name=>file.name===name+'.app')){deskIos.open(file);return}
    launch(['',file.name||file.path.split('/').pop(),'app','External application',''],file.path);
  }
  function home(client){
    const page=node('section','wd-lab wd-catalog');
    const items=node('div','wd-lab-list');
    const category=title=>items.append(node('h3','',title));
    function sample(name,icon,detail,documentName){
      const title=documentName?name+' · '+documentName:name;
      const tile=button('',()=>call('ios',JSON.stringify({action:'sample',name,document:documentName||''})),'wd-lab-item',title);
      tile.dataset.program=title;
      tile.append(pic(window.desktopArt?.picture(name,icon)||icon),box('span','',node('b','',title),node('small','',detail)));
      items.append(tile)
    }
    category('iOS applications');
    sample('Basic','app','Calculator with a number pad');
    sample('Pressure','monitor','Convert pressure units');
    sample('Temperature','test','Celsius and Fahrenheit');
    sample('Tip','app','Split a bill with a tip');
    sample('HydrateMate','app','Water log saved locally · no reminders');
    for(const name of ['Rating','Track','Meter'])sample(name,'settings','Interactive controls');
    for(const name of ['Beacon','Orbit','Six','One'])sample('PixelDesk','paint','Read a QOI image',name);
    for(const [index,entry] of catalog.entries()){
      const [sample,name,icon,desc]=entry;
      if(index===0)category('Mac applications');
      if(sample==='duet')category('iOS examples');
      const tile=button('',()=>launch(entry),'wd-lab-item',sample);
      tile.dataset.program=sample;
      tile.append(pic(icon),box('span','',node('b','',name),node('small','',desc)));
      items.append(tile);
    }
    const toolbar=node('div','wd-lab-bar');
    const filter=node('input','wd-find');filter.type='search';filter.placeholder='Search programs';
    filter.setAttribute('aria-label','Search programs');
    filter.oninput=()=>{
      const q=filter.value.toLowerCase().trim();
      for(const t of items.querySelectorAll('.wd-lab-item'))t.hidden=!!q&&!(t.dataset.program+' '+t.textContent).toLowerCase().includes(q);
      for(const h of items.querySelectorAll('h3')){
        let any=false;
        for(let t=h.nextElementSibling;t&&t.tagName!=='H3';t=t.nextElementSibling)if(!t.hidden)any=true;
        h.hidden=!any;
      }
    };
    toolbar.append(filter);
    toolbar.append(button('Browse files',()=>open('computer')),button('About these programs',()=>{
      const help=node('div','wd-lab-info');
      help.append(node('h3','','About these programs'),node('p','','These small local programs run with a limited set of macOS and iOS APIs. Up to four lab windows can run at once.'),
        node('p','','MarketKernel and Hello World use original binaries from html-disasm and the Go source tree. The two LLVM tests run their original machine code. Echo, wc, cat and colrm are built from source. Use Input to try your own text.'),
        node('p','','Double-click a verified Duet, Pace, Chroma or Panel IPA to open it locally. To inspect a trusted Mac file, hold a .app folder, .app.zip archive or .macho file in Explorer. To check an iPhone game for touchHLE, double-click its IPA.'),
        node('p','','Duet uses UIColor+FlatColors. TabKit links adapted text_cmds routines. Expand and Unexpand use the original open-source command sources. All four examples were built for this lab.'),
        button('Licenses',()=>call('license')),button('Back',()=>home(client)));
      page.replaceChildren(help);
    }));
    page.append(toolbar,items,node('div','wd-lab-footer','Choose a program to open it in a new window.'));
    client.replaceChildren(page);
  }
  function caption(s,name){
    const task=records.get(s.id);
    if(!task||task.name===name)return;
    task.name=name;
    const title=s.stage.closest('.win')?.querySelector('.title span');
    if(title)title.textContent=name;
    if(typeof tasks==='function')tasks();
  }
  const localDraft=s=>window.labScene?.draft?.(s.stage);
  function syncEditor(s){
    const d=localDraft(s);
    if(d){s.dirty=d.dirty;s.draftText=d.text}
    if(s.baseName)caption(s,(s.dirty?'* ':'')+s.baseName);
    return d;
  }
  function canClose(id){
    const s=windows.get(id);
    if(!s||s.discarded)return true;
    if(s.confirming)return false;
    if(s.choosing){hint('Finish or cancel the file selection first.');return false}
    const draft=syncEditor(s);
    if(draft?.composing||draft?.busy){
      s.waitingClose=true;
      return false;
    }
    if(!s.dirty)return true;
    const overlay=node('div','wd-close-note'),panel=node('div','wd-close-box');
    const dismiss=()=>{
      overlay.remove();s.confirming=false;s.stage.inert=false;
      s.runButton.closest('.wd-lab-bar').inert=false;
    };
    const cancel=button('Keep Editing',()=>{dismiss();s.stage.querySelector('textarea')?.focus()});
    const save=button('Save As…',()=>{
      dismiss();
      s.closeAfter=s.doc?.completions;
      if(!window.labScene.saveAs(s.stage)){s.closeAfter=null;hint('Finish editing before saving.')}
    },'wd-run');
    save.disabled=!draft?.canSaveAs;
    const discard=button("Don't Save",()=>{
      dismiss();s.discarded=true;close(id);
    });
    panel.setAttribute('role','alertdialog');panel.setAttribute('aria-modal','true');
    panel.setAttribute('aria-label','Unsaved document');
    panel.append(node('h2','','Save changes before closing?'),node('p','',s.baseName||s.name));
    if(draft?.error)panel.append(node('p','wd-lab-error',draft.error));
    panel.append(box('div','wd-confirm-actions',save,discard,cancel));
    overlay.append(panel);s.confirming=true;s.stage.inert=true;
    s.runButton.closest('.wd-lab-bar').inert=true;
    s.stage.parentElement.append(overlay);
    overlay.onkeydown=e=>{if(e.key==='Escape'){e.preventDefault();cancel.click()}};
    cancel.focus({preventScroll:true});
    return false;
  }
  function showRecovery(s,message,text){
    const field=node('textarea','wd-salvage');field.value=text;field.spellcheck=false;
    field.setAttribute('aria-label','Recovered document');
    const send=button('Recover in Pocket Notes',()=>{
      if(new TextEncoder().encode(field.value).length>8192||field.value.includes('\0')){
        hint('Copy or shorten the text to 8 KiB before recovery.');return
      }
      launch(catalog.find(t=>t[0]==='PocketNotes.app'),'',null,field.value);
    },'wd-run');
    s.dirty=true;s.draftText=text;s.footer.textContent='Unsaved draft  ·  Copy or recover this text before closing.';
    s.stage.replaceChildren(node('p','wd-lab-error',message),field,send);
    caption(s,'* Recovered document');
  }
  function mount(client,id){
    if(id==='lab'){home(client);return}
    const s=windows.get(id);if(!s)return;
    const page=node('section','wd-lab'),bar=node('div','wd-lab-bar');
    const cpu=node('select'),args=node('textarea','wd-arguments');
    for(const [value,name] of [['AUTO','Auto'],['ARM64','ARM64'],['X86_64','Intel 64']]){
      const option=node('option','',name);option.value=value;cpu.append(option);
    }
    cpu.setAttribute('aria-label','Processor');
    args.value=s.args||'';args.maxLength=4096;args.rows=3;args.spellcheck=false;
    args.placeholder='One argument per line';args.setAttribute('aria-label','Arguments, one per line');
    args.hidden=true;
    const stdin=node('textarea','wd-arguments');
    stdin.value=s.stdin||'';stdin.hidden=true;stdin.rows=3;stdin.maxLength=8192;
    stdin.placeholder='Standard input';stdin.setAttribute('aria-label','Standard input');
    const start=(inspect,blank=false,discard=false)=>{
      if(new TextEncoder().encode(stdin.value).length>8192){hint('Use up to 8192 UTF-8 bytes.');return}
      if(args.value.split('\n').length>32){hint('Use up to 32 arguments.');return}
      const draft=syncEditor(s);
      if(s.choosing||s.confirming||draft?.busy||draft?.composing){
        cpu.value=s.cpu||'AUTO';hint('Finish the current action first.');return
      }
      if(s.dirty&&!discard){
        const before=s.run,content=s.draftText;
        s.confirming=true;
        window.deskDialogs.show({kind:'question',title:s.baseName||s.name,heading:'Discard unsaved changes?',
          text:'Your saved file will stay unchanged.',approve:'Discard',icon:'documents',action:yes=>{
            s.confirming=false;
            if(windows.get(id)!==s||s.run!==before)return;
            syncEditor(s);
            if(yes&&s.draftText===content)start(inspect,blank,true);
            else cpu.value=s.cpu||'AUTO'
          }});
        return
      }
      s.cpu=cpu.value;caption(s,s.name);s.baseName='';s.doc=null;s.draftText=null;s.waitingClose=false;s.closeAfter=null;
      s.dirty=false;s.fileName='';s.delay=-1;
      clearTimeout(s.timer);stdin.hidden=true;
      s.run++;args.hidden=true;s.image=null;s.pending=[];s.painting=false;
      s.stage.replaceChildren(node('p','',inspect?'Reading the file…':'Starting…'));
      s.footer.textContent=s.sample||s.name;
      command(s,inspect?'inspect':'run',{blank:blank||undefined,path:s.path,sample:s.sample,arch:cpu.value,args:args.value,stdin:stdin.value,document:blank?undefined:s.documentFile?.path,version:blank?undefined:s.documentFile?.version,seed:s.seed??undefined});
    };
    const run=button(s.mobile?'Restart':'Run',()=>start(false),'wd-run');
    if(!s.mobile){
      cpu.onchange=()=>start(true);
      const options=button('Arguments',()=>{stdin.hidden=true;args.hidden=!args.hidden;if(!args.hidden)args.focus()});
      if(s.path)run.disabled=true;
      if(s.sample==='QueryDesk.app'||s.sample==='TableDesk.app'){
        const db=s.sample==='TableDesk.app';
        cpu.value='ARM64';run.textContent=db?(s.documentFile?'Reopen original':'Stock sample'):'Reset';
        bar.append(run);
        if(db)bar.append(button('New database',()=>start(false,true)));
        bar.append(button('Stop query',()=>command(s,'cancelTool',{ticket:s.ticket||0})));
      }else bar.append(cpu,run,button('Inspect',()=>start(true)),options);
      if(s.stdin!==undefined&&!s.documentFile)bar.append(button('Input',()=>{
        args.hidden=true;stdin.hidden=!stdin.hidden;if(!stdin.hidden)stdin.focus()
      }));
    }else bar.append(run);
    bar.append(button('Programs',()=>open('lab'),'wd-index'));
    s.runButton=run;s.stage=node('div','wd-lab-stage');s.footer=node('div','wd-lab-footer');
    s.stage.setAttribute('aria-live','polite');
    page.append(bar,args,stdin,s.stage,s.footer);client.replaceChildren(page);
    s.stage.addEventListener('labdraft',()=>{
      const d=syncEditor(s);
      if(s.waitingClose&&d&&!d.busy&&!d.composing&&windows.get(s.id)===s){
        s.waitingClose=false;close(s.id);
      }
    });
    if(s.sample==='pace'){
      s.stage.setAttribute('aria-live','off');
      const win=client.closest('.win');
      s.visible=()=>{
        const wasHidden=s.hidden;
        s.hidden=document.visibilityState==="hidden"||!!win?.hidden;
        if(s.hidden)clearTimeout(s.timer);
        else if(wasHidden&&s.delay>=0)wake(s,0);
      };
      s.watch=new MutationObserver(s.visible);
      if(win)s.watch.observe(win,{attributes:true,attributeFilter:['hidden']});
      document.addEventListener('visibilitychange',s.visible);s.visible();
    }
    start(!!s.path&&!s.mobile);
  }
  function showDialog(s,o){
    const panel=node('div','wd-lab-dialog'),fields=node('div','wd-lab-fields');
    const buttons=node('div','wd-lab-choices');
    fields.append(node('h2','',o.title),node('p','',o.text));
    let input;
    if(typeof o.initial==='string'){
      input=node('input');input.type='text';input.value=o.initial;input.maxLength=8192;
      input.setAttribute('aria-label',o.title);input.autocomplete='off';input.spellcheck=false;
      input.onkeydown=e=>{
        if(e.key==='Enter'&&!e.isComposing){e.preventDefault();buttons.firstElementChild?.click()}
      };
      fields.append(input);
    }
    for(const [index,name] of o.buttons.entries()){
      const choice=button(name,()=>{
        const text=input?.value||'';
        if(new TextEncoder().encode(text).length>8192){hint('Use up to 8192 UTF-8 bytes.');return}
        for(const option of buttons.children)option.disabled=true;
        if(input)input.disabled=true;
        command(s,'choose',{index,prompt:o.prompt,text});
      },index===0?'wd-run':'');
      buttons.append(choice);
    }
    panel.append(pic(s.icon),fields,buttons);s.stage.replaceChildren(panel);
    s.footer.textContent=(s.sample||s.name)+'  ·  Waiting for input';
  }
  // Acknowledge each displayed frame. Merge only consecutive moves, never a down/up pair.
  function pump(s){
    if(s.painting||!s.pending.length||windows.get(s.id)!==s)return;
    s.painting=true;command(s,'tap',s.pending.shift());
  }
  function bindTouch(s,img){
    let pointer=null,last=null;
    const point=e=>{
      const r=img.getBoundingClientRect();
      if(!r.width||!r.height||e.clientX<r.left||e.clientY<r.top||e.clientX>=r.left+r.width||e.clientY>=r.top+r.height)return null;
      return {x:clamp((e.clientX-r.left)*320/r.width,0,319.999),y:clamp((e.clientY-r.top)*180/r.height,0,179.999)};
    };
    const queue=(phase,pos)=>{
      if(!pos)return;
      last=pos;
      if(phase===1&&s.pending[s.pending.length-1]?.phase===1)s.pending.pop();
      s.pending.push({phase,...pos});pump(s);
    };
    const cancel=()=>{if(pointer!==null){pointer=null;queue(4,last)}};
    img.classList.add('wd-lab-touch');
    img.onpointerdown=e=>{
      const pos=point(e);
      if(pointer!==null||!pos||e.button!==0||s.pending.length>24)return;
      e.preventDefault();pointer=e.pointerId;img.setPointerCapture(pointer);queue(0,pos);
    };
    img.onpointermove=e=>{
      if(e.pointerId!==pointer)return;
      const pos=point(e);if(pos)queue(1,pos);else cancel();
    };
    img.onpointerup=e=>{
      if(e.pointerId!==pointer)return;
      const pos=point(e);if(!pos){cancel();return}
      pointer=null;queue(3,pos);
    };
    img.onpointercancel=img.onlostpointercapture=e=>{if(e.pointerId===pointer)cancel()};
  }
  // Wait until the previous image has been consumed. Only the guest's monotonic clock advances time.
  function wake(s,delay){
    clearTimeout(s.timer);s.delay=delay;
    if(delay<0||s.hidden)return;
    const run=s.run;
    s.timer=setTimeout(()=>{
      if(windows.get(s.id)===s&&run===s.run&&!s.hidden)command(s,'tick');
    },Math.max(0,delay));
  }
  function showFiles(s,o){
    const chooser=node('div','wd-chooser'),nav=node('div','wd-folders'),items=node('div','wd-choices'),
      bar=node(o.save?'form':'div','wd-filebar'),field=node('input');
    const send=(pick,index=-1)=>{
      if(chooser.parentElement!==s.stage||chooser.inert)return;
      const name=field.value.trim();
      if(pick==='save'&&!name){field.focus();return}
      s.fileName=name;
      chooser.inert=true;
      s.ticket=(s.ticket||0)+1;
      if(pick==='checkpoint'||pick==='recover')s.footer.textContent='Verifying the backup and checking database integrity…';
      else if(pick==='select'&&o.table)s.footer.textContent='Reading the selected snapshot…';
      command(s,'document',{prompt:o.prompt,pick,index,name,ticket:s.ticket});
    };
    if(['DECIDE','SINGLE','PAIR'].includes(o.step)){
      const pair=o.step==='PAIR',first=o.step==='DECIDE';
      const cancel=button('Cancel',()=>send('cancel'));
      const card=node('div','wd-db-question');
      chooser.classList.add('wd-backup');
      card.append(pic('documents'),node('h3','',first?'Open a WAL database':pair?'Recover this backup?':'Open without a log?'),
        node('strong','wd-db-file',o.name));
      if(pair)card.append(node('strong','wd-db-file',o.log));
      card.append(node('p','',first?
        'SQLite can keep recent changes in a separate write-ahead log (WAL). Choose the log from the same closed backup as this database.':
        pair?'Confirm both files came from the same backup after writing stopped. A valid log can still belong to another database. Recovery opens a new copy.':
        'Continue only if all changes were written back to the database before it was closed. A missing log can mean missing records.'));
      if(first){
        bar.append(button('Choose WAL…',()=>send('chooseLog'),'wd-run'));
        if(o.canOpenAlone)bar.append(button('Already checkpointed…',()=>send('single')));
      }else{
        bar.append(button(pair?'Recover copy':'Open checkpointed copy',()=>send(pair?'recover':'checkpoint'),'wd-run'),
          button('Back',()=>send('before')));
      }
      bar.append(cancel);card.append(bar);chooser.append(card);
      s.stage.replaceChildren(chooser);cancel.focus({preventScroll:true});
      s.footer.textContent=o.text||'The source files stay unchanged.';
      return;
    }
    const title=o.save?'Save As':'Open',suffix=o.extension||'txt';
    if(s.pendingType!==suffix){s.fileName='';s.pendingType=suffix}
    nav.append(button('Computer',()=>send('computer')),button('Documents',()=>send('documents')),
      button('Desktop',()=>send('desktop')),button('Downloads',()=>send('downloads')));
    const up=button('↑',()=>send('up'),'','Up one folder');up.disabled=o.root;
    const path=box('div','wd-location',up,pic('folder'),node('strong','',o.name));
    if(o.back)path.append(button('Previous',()=>send('back')));
    if(o.next)path.append(button('Next',()=>send('next')));
    for(const row of o.items){
      const choose=button('',()=>send('select',row.index),'',row.name);
      choose.disabled=row.disabled;
      choose.append(pic(row.dir?'folder':'notepad'),node('span','',row.name),
        node('small','',row.dir?'Folder':row.size+' B'));
      items.append(choose);
    }
    if(!o.items.length)items.append(node('p','',o.save?'No matching files in this folder.':o.step==='LOG'?'No WAL snapshots here.':o.binary?'No database files in this folder.':'No matching files in this folder.'));
    if(o.save){
      field.type='text';field.maxLength=128;field.placeholder='File name (.'+suffix+')';
      field.autocomplete='off';field.value=s.fileName||'';field.setAttribute('aria-label','File name');
      const save=button(title,e=>{e?.preventDefault?.();send('save')},'wd-run');save.disabled=!o.writable;
      field.enterKeyHint='done';field.autocapitalize='none';field.spellcheck=false;
      field.setAttribute('autocorrect','off');
      save.type='submit';
      bar.onsubmit=e=>{e.preventDefault();if(!save.disabled)send('save')};
      field.onkeydown=e=>{
        if(e.key==='Enter'&&!e.isComposing&&e.keyCode!==229){e.preventDefault();save.click()}
      };
      bar.append(field,save);
    }else bar.append(node('span','',o.step==='LOG'?'Matching .wal or -wal file':o.table?'SQLite backup, ZIP or zlib':o.binary?'Select a closed SQLite database.':'Select a text file to open it.' ));
    const cancel=button('Cancel',()=>send('cancel'));cancel.type='button';bar.append(cancel);
    // Keep the field above the split soft keyboard, even with adjustNothing.
    // Stable placement also avoids moving the Save button under a held finger.
    if(o.save){
      chooser.classList.add('wd-saving');
      chooser.append(nav,path,bar);
      if(o.text)chooser.append(node('div','wd-file-error',o.text));
      chooser.append(items);
    }else chooser.append(nav,path,items,bar);
    s.stage.replaceChildren(chooser);
    s.footer.textContent=o.text||(o.step==='LOG'?'Choose a log for '+o.source+'  ·  1 MiB maximum':title+'  ·  '+
      (o.export?suffix.toUpperCase():o.binary?'SQLite':'UTF-8')+(o.binary?'  ·  512 KiB maximum':'  ·  8 KiB maximum')+(o.save?'  ·  New files only':''));
  }
  function update(o){
    const s=windows.get(o.window);if(!s||s.run!==o.run||!s.stage?.isConnected)return;
    const stage=s.stage;
    if(o.type==='wake'){wake(s,o.delay);return}
    if(o.type==='refresh'){window.workspace?.sync();window.explorer?.refresh();return}
    if(o.type==='document'){
      s.choosing=true;s.waitingClose=false;showFiles(s,o);return;
    }
    s.choosing=false;
    if(o.type==='scene'){
      const editor=o.controls?.find(c=>c.kind==='EDITOR');
      if(editor&&o.document){
        s.doc=o.document;s.dirty=s.doc.dirty;s.draftText=editor.text;
        s.baseName=(o.title||s.name)+(s.doc.name?' – '+s.doc.name:'');
        if(s.doc.outcome==='SAVED')s.fileName='';
      }else if(o.document?.binary){
        s.doc=o.document;s.dirty=s.doc.dirty;s.draftText=null;
        s.baseName='Table Desk'+(s.doc.name?' – '+s.doc.name:'');
        if(['SAVED','EXPORTED'].includes(s.doc.outcome))s.fileName='';
      }
      s.footer.textContent=o.document?.binary?
        (o.document.dirty?'Unsaved changes':'Private copy')+'  ·  '+o.document.runsRemaining+' runs left':
        o.queryDesk?'Read-only input  ·  UTF-8':o.text;
      s.footer.title=o.text;
      const current=s.run;
      window.labScene.render(stage,o,e=>{
        if(windows.get(s.id)===s&&current===s.run){
          s.ticket=(s.ticket||0)+1;
          if((o.document?.binary||o.queryDesk)&&e.text===undefined)s.footer.textContent='Working…';
          command(s,'control',{...e,ticket:s.ticket});
        }
      });
      const draft=syncEditor(s);
      if(s.closeAfter!=null&&s.doc&&s.doc.completions>s.closeAfter){
        s.closeAfter=null;
        if(s.doc.outcome==='SAVED'&&!s.dirty&&!draft?.busy&&!draft?.unsubmitted)close(s.id);
      }
      return;
    }
    if(!o.drag&&!o.clock)stage.scrollTop=0;
    if(o.type==='frame'){
      const decodedAt=performance.now();
      const img=s.image||node('img');img.alt=s.name;img.draggable=false;
      if(o.drag&&!s.image)bindTouch(s,img);
      s.image=img;
      if(o.touch){
        img.tabIndex=0;img.setAttribute('role','button');img.alt=o.clock?'Stopwatch · start, split or reset':s.sample==='duet'?'Choose a color panel and a swatch':'Toggle switch';
        img.onclick=e=>{
          const r=img.getBoundingClientRect();if(!r.width||!r.height)return;
          clearTimeout(s.timer);command(s,'tap',{x:clamp((e.clientX-r.left)*320/r.width,0,319.999),
            y:clamp((e.clientY-r.top)*180/r.height,0,179.999)});
        };
        img.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();clearTimeout(s.timer);command(s,'tap',{x:70,y:o.clock?150:120})}};
      }
      s.frame=o.src;
      img.onload=()=>{
        if(windows.get(s.id)!==s||s.run!==o.run||s.frame!==o.src)return;
        if(img.parentElement!==stage)stage.replaceChildren(img);
        s.footer.textContent=o.text;
        if(o.clock)wake(s,o.delay<0?-1:Math.max(0,o.delay-(performance.now()-decodedAt)));
        s.painting=false;pump(s);
      };
      img.onerror=()=>{if(s.run===o.run&&s.frame===o.src){s.painting=false;s.footer.textContent='Frame unavailable. Select Restart.';pump(s)}};
      img.src=o.src;return;
    }
    if(o.type==='dialog'){showDialog(s,o);return}
    if(o.type==='error'){
      clearTimeout(s.timer);s.delay=-1;s.closeAfter=null;s.waitingClose=false;
      const draft=localDraft(s)?.text??s.draftText??o.draft;
      if(typeof draft==='string'&&(s.dirty||draft.length)){showRecovery(s,o.text,draft);return}
      stage.replaceChildren(node('p','wd-lab-error',o.text));s.footer.textContent='Stopped';return
    }
    if(o.type==='info'){
      s.runButton.disabled=false;
      stage.replaceChildren(node('h2','','File information'),node('p','',o.text),
        node('p','','Only run programs you trust. This interpreter supports a limited set of instructions and APIs.'),
        node('pre','wd-lab-code',o.detail));
      s.footer.textContent='Inspected only  ·  '+(s.sample||s.name);return;
    }
    s.dirty=false;
    stage.replaceChildren(node('h2','','Program output'),node('pre','wd-lab-code',o.text||(s.sample==='llvm-global'?'The global variable is returned as exit code 255.':'(No output)')));
    if(['expand','unexpand','xv6-cat','bsd-colrm'].includes(s.sample)&&typeof o.text==='string'&&
        !/[\0\uFFFD]/.test(o.text)&&new TextEncoder().encode(o.text).length<=8192&&/\bexit 0\b/.test(o.summary||'')){
      stage.append(button('Edit in Pocket Notes',()=>launch(catalog.find(t=>t[0]==='PocketNotes.app'),'',null,o.text),'wd-run'));
    }
    const trace=node('details');trace.append(node('summary','','API calls'),node('pre','wd-lab-code',o.detail||'(None)'));
    stage.append(trace);s.footer.textContent=o.summary;
  }
  function openProgram(id){
    const app=catalog.find(row=>row[0]===id&&id.endsWith('.app'));
    if(app)launch(app);else hint('This macOS application is unavailable.');
  }
  return {openProgram,openBundle,openVerified,openDocument,mount,stop,canClose,update,dirty:id=>!!windows.get(id)?.dirty};
})();
