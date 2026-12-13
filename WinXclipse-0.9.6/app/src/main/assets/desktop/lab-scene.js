'use strict';
// AppKit content only. lab.js owns the window, picker and run lifecycle.
window.labScene=(()=>{
  const views=new WeakMap(),cursors=new WeakMap(),baselines=new WeakMap();
  const outOfEdits='This session cannot accept another edit. Copy the draft before reopening.';
  const outOfActions='No more actions are available. Copy your draft before reopening.';
  const declined='The edit was not confirmed. Your draft is still here.';
  const tags={PREVIEW:'div',FIELD:'input',EDITOR:'textarea',BUTTON:'button',LABEL:'div'};
  const editable=item=>item.kind==='FIELD'||item.kind==='EDITOR';
  const current=v=>v.root.isConnected && v.root.parentElement===v.stage;
  const live=(v,item)=>current(v)&&v.items.get(item.id)===item;
  const display=text=>text.replace(/\r\n?/g,'\n');
  function draft(item){
    const value=item.el.value;
    if(item.kind!=='EDITOR')return value;
    if(value===item.text)return item.raw;
    if(item.baseline!==undefined&&value===display(item.baseline))return item.baseline;
    // Textareas expose LF. Preserve an existing document's uniform line ending.
    return item.newline==='\n'?value:value.replace(/\n/g,item.newline);
  }
  function problem(item,text){
    if(/[\0\uD800-\uDFFF]/u.test(text))return 'Remove invalid characters before continuing.';
    if(item.kind==='FIELD'&&text.length>item.limit)
      return 'This statement exceeds '+item.limit+' UTF-16 units. Shorten it before running.';
    if(item.kind==='EDITOR'&&(text.length>8192||new TextEncoder().encode(text).length>8192))
      return 'This document exceeds 8 KiB of UTF-8. Shorten the text to continue.';
    return '';
  }
  function limit(v,key){
    if(!v.document)return Infinity;
    if(!v.document.binary&&v.editor&&v.document.editorId!==v.editor.id)return 0;
    const n=v.document[key];
    return Number.isInteger(n)&&n>=0?n:0;
  }
  function editError(v,item,text){
    if(item.kind!=='EDITOR')return !limit(v,'actionsRemaining')?outOfActions:problem(item,text);
    if(item.declined&&text!==item.raw)return declined;
    const pending=v.pending?.item===item;
    if(text===(pending?v.pending.text:item.raw))return '';
    if(limit(v,'editsRemaining')<=(pending?1:0))return outOfEdits;
    return problem(item,text);
  }
  function notify(v){
    if(!(v.editor||v.document?.binary)||v.notifying)return;
    v.notifying=true;
    queueMicrotask(()=>{
      v.notifying=false;
      if(current(v))v.stage.dispatchEvent(new Event('labdraft'));
    });
  }
  function warn(v,message,item){
    v.button=null;v.edits.clear();
    if(item)item.el.setAttribute('aria-invalid','true');
    if(!v.warning.hidden&&v.warning.textContent===message)return;
    v.warning.textContent=message;v.warning.hidden=false;
    notify(v);
  }
  function editorView(stage){
    const v=views.get(stage?.firstElementChild);
    return v&&current(v)&&(v.editor||v.document?.binary)?v:null;
  }
  function saveButton(v){
    let button;
    for(const item of v.items.values()){
      if(item.kind!=='BUTTON'||!/^save as(?:…|\.{3})?$/i.test(item.el.textContent.trim()))continue;
      if(button)return null;
      button=item;
    }
    return button?.el.disabled?null:button;
  }
  function state(stage){
    const v=editorView(stage);
    if(!v)return null;
    if(v.document?.binary){
      const field=[...v.items.values()].find(i=>i.kind==='FIELD');
      const composing=!!(field?.composing||field?.settling);
      const busy=!!(v.pending||v.button||v.edits.size);
      const more=limit(v,'actionsRemaining')>0;
      const error=!more?outOfActions:'';
      return {binary:true,dirty:!!v.document.dirty,busy,composing,error,unsubmitted:false,
              canSaveAs:!!(more&&!busy&&!composing&&saveButton(v))};
    }
    const item=v.editor,text=draft(item),unsubmitted=text!==item.raw;
    const dirty=item.baseline===undefined||text!==item.baseline;
    const composing=!!(item.composing||item.settling);
    const busy=!!(v.pending||v.button||v.edits.size);
    const editsRemaining=limit(v,'editsRemaining'),actionsRemaining=limit(v,'actionsRemaining');
    const error=editError(v,item,text)||(!actionsRemaining&&(dirty||unsubmitted)?outOfActions:'');
    const canSaveAs=!!(actionsRemaining&&!error&&!composing&&!v.button&&
      v.pending?.item.kind!=='BUTTON'&&saveButton(v));
    return {text,dirty,unsubmitted,busy,composing,error,editorId:item.id,revision:v.revision,
      editsRemaining,actionsRemaining,canSaveAs};
  }
  function flush(stage){
    const v=editorView(stage);
    if(!v)return null;
    if(v.editor&&!v.editor.el.readOnly){
      v.edits.add(v.editor);
      pump(v);
    }
    return state(stage);
  }
  function saveAs(stage){
    const v=editorView(stage);
    if(!v||!state(stage).canSaveAs)return false;
    return click(v,saveButton(v));
  }
  function remember(v){
    // A file picker replaces the stage contents. Retain selection only for an
    // unchanged note from the same run, with no references to detached controls.
    const saved=new Map();
    for(const item of v.items.values())if(item.kind==='EDITOR'){
      const el=item.el;
      saved.set(item.id,{value:el.value,start:el.selectionStart,end:el.selectionEnd,
        dir:el.selectionDirection,top:el.scrollTop,left:el.scrollLeft});
    }
    if(saved.size)cursors.set(v.stage,{run:v.run,revision:v.revision,saved});
  }
  function pump(v){
    if(!current(v)||v.pending)return;
    for(const item of v.items.values())if(item.composing||item.settling)return;
    if(v.button&&!limit(v,'actionsRemaining'))return warn(v,outOfActions);
    if(v.button)for(const item of v.items.values())if(editable(item))v.edits.add(item);
    // Resolve the latest value when sending, including input typed while an
    // earlier edit was in flight. Every edit must be acknowledged before click.
    for(const item of v.edits){
      v.edits.delete(item);
      if(!live(v,item)||item.el.value===item.text)continue;
      const text=draft(item),error=editError(v,item,text);
      if(error)return warn(v,error,item);
      item.el.removeAttribute('aria-invalid');v.warning.hidden=true;
      v.pending={item,text};notify(v);
      v.submit({revision:v.revision,index:item.id,text});
      return;
    }
    const target=v.button;v.button=null;
    if(!target||!live(v,target)||target.el.disabled){notify(v);return}
    remember(v);
    v.pending={item:target};notify(v);
    for(const item of v.items.values())if(editable(item))item.el.readOnly=true;
    v.submit({revision:v.revision,index:target.id});
  }
  function click(v,item){
    if(!live(v,item)||item.el.disabled||v.button||v.pending?.item.kind==='BUTTON')return false;
    if(!limit(v,'actionsRemaining')){warn(v,outOfActions);return false}
    // Set the target first so a synchronous blur reply cannot bypass validation.
    v.button=item;
    for(const field of v.items.values()){
      if(editable(field)&&field.el===document.activeElement)field.el.blur();
    }
    if(live(v,item))pump(v);
    return true;
  }
  function create(v,c){
    const el=document.createElement(tags[c.kind]),item={id:c.id,kind:c.kind,el};
    el.className='wd-scene-'+c.kind.toLowerCase();
    if(editable(item)){
      const single=c.kind==='FIELD';
      if(single){
        el.type='text';item.limit=v.limit;
        // A partial paste must not run as SQL. Keep the entire field and
        // reject an oversized statement before sending any part of it.
        if(!v.document?.binary)el.maxLength=item.limit;
        el.enterKeyHint=v.document?.binary?'go':'done';
      }
      else{el.wrap='soft';el.enterKeyHint='enter'}
      el.spellcheck=false;el.autocomplete='off';el.autocapitalize='off';
      el.addEventListener('compositionstart',()=>{item.composing=true;notify(v)});
      el.addEventListener('compositionend',()=>{
        item.composing=false;
        // Android can deliver the final input event after compositionend.
        item.settling=true;
        setTimeout(()=>{item.settling=false;if(live(v,item)){pump(v);notify(v)}},0);
      });
      el.oninput=()=>{
        if(!live(v,item))return;
        item.declined=false;notify(v);
        if(el.hasAttribute('aria-invalid')){
          el.removeAttribute('aria-invalid');v.warning.hidden=true;
        }
      };
      el.onchange=el.onblur=()=>{
        if(live(v,item)&&!el.readOnly){v.edits.add(item);pump(v)}
      };
      el.onkeydown=e=>{
        if(item.composing||e.isComposing||e.keyCode===229){e.stopPropagation();return}
        if(single&&e.key==='Enter'){
          e.preventDefault();e.stopPropagation();
          if(e.repeat)return;
          const primary=[...v.items.values()].find(i=>i.defaultAction&&!i.el.disabled);
          if(primary)click(v,primary);else el.blur();
        }
      };
    }else if(c.kind==='PREVIEW'){
      el.tabIndex=0;el.setAttribute('role','textbox');el.setAttribute('aria-readonly','true');
      el.setAttribute('aria-multiline','true');el.setAttribute('aria-label','Read-only text');
    }else if(c.kind==='BUTTON'){
      el.type='button';
      el.onclick=()=>click(v,item);
    }
    v.canvas.append(el);
    return item;
  }
  function updateText(v,item,text,ack,saved){
    const el=item.el,multi=item.kind==='EDITOR';
    const value=multi?display(text):text;
    const expected=ack?.item===item?display(ack.text):item.text;
    // Do not reset the selection, scroll offset, undo stack or IME for an
    // unchanged value. A newer local draft wins over an older edit receipt.
    const dirty=item.text!==undefined&&el.value!==expected;
    const mismatch=multi&&ack?.item===item&&ack.text!==text;
    if(mismatch){
      // A refused whole-document edit must never fall through to a queued Save.
      item.declined=true;warn(v,declined,item);
    }else if(!dirty&&!item.composing&&!item.settling&&el.value!==value)el.value=value;
    if(el.readOnly)el.readOnly=false;
    el.setAttribute('aria-label',(v.canvas.getAttribute('aria-label')||'Application')+
      (multi?' document':' text field '+item.id));
    if(multi){
      v.editor=item;item.raw=text;
      const doc=v.document, baseline=baselines.get(v.stage);
      if(!doc||doc.editorId===item.id){
        if(!doc?.dirty && (doc||!baseline||baseline.run!==v.run))
          baselines.set(v.stage,{run:v.run,version:doc?.version,text});
        const known=baselines.get(v.stage);
        item.baseline=known?.run===v.run&&known?.version===doc?.version?known?.text:undefined;
      }else{
        item.baseline=undefined;warn(v,declined,item);
      }
      item.newline=text.includes('\r\n')&&!/[\r\n]/.test(text.replace(/\r\n/g,''))?'\r\n':
        text.includes('\r')&&!text.includes('\n')?'\r':'\n';
      if(saved&&saved.value===value){
        el.setSelectionRange(saved.start,saved.end,saved.dir);
        el.scrollTop=saved.top;el.scrollLeft=saved.left;
      }
    }
    item.text=value;
  }
  function render(stage,o,submit){
    const {width:w,height:h,revision}=o;
    if(!(w>0&&h>0&&Number.isFinite(w)&&Number.isFinite(h))||!Array.isArray(o.controls))return;
    let v=views.get(stage.firstElementChild),saved;
    const previous=cursors.get(stage);
    if(!v||v.run!==o.run){
      const root=document.createElement('div'),canvas=document.createElement('div');
      const warning=document.createElement('div');
      warning.className='wd-scene-warning';warning.hidden=true;warning.setAttribute('role','alert');
      root.className='wd-scene';canvas.className='wd-scene-canvas';
      canvas.setAttribute('role','group');root.append(canvas,warning);
      v={root,canvas,stage,warning,items:new Map(),edits:new Set(),run:o.run};
      views.set(root,v);stage.replaceChildren(root);
      if(previous&&previous.run===o.run&&revision>previous.revision)saved=previous.saved;
    }else if(revision<=v.revision){
      // A rejected event can return the original revision with an exhausted
      // budget. Never replay the rejected edit or the button waiting for it.
      const pending=v.pending?.item;
      if(revision===v.revision&&pending&&(v.document?.binary||v.editor&&o.document?.editorId===v.editor.id)){
        const key=pending.kind==='EDITOR'?'editsRemaining':'actionsRemaining';
        if(o.document[key]===0){
          v.document={...v.document,[key]:0};v.pending=null;
          for(const item of v.items.values()){
            if(editable(item))item.el.readOnly=false;
            if(item.kind==='BUTTON'&&key==='actionsRemaining')item.el.disabled=true;
          }
          warn(v,key==='editsRemaining'?outOfEdits:outOfActions);
        }
      }
      return;
    }
    cursors.delete(stage);
    const ack=v.pending;
    v.revision=revision;v.submit=submit;v.pending=null;
    v.document=o.document||null;v.editor=null;
    v.limit=v.document?.binary&&o.fieldLimit===2048?2048:128;
    v.root.toggleAttribute('data-table',!!v.document?.binary);
    // A local bundle with the same title must keep its own layout.
    const query=o.queryDesk===true&&o.controls.map(c=>c.kind).join(' ')==='LABEL BUTTON PREVIEW LABEL FIELD BUTTON LABEL BUTTON PREVIEW BUTTON BUTTON';
    v.root.toggleAttribute('data-query',query);
    v.canvas.setAttribute('aria-label',o.title||'Application');
    const scale=points=>'min('+(100*points/w)+'cqw, '+(100*points/h)+'cqh)';
    v.canvas.style.width=scale(w);v.canvas.style.height=scale(h);
    const seen=new Set();
    for(const c of o.controls){
      if(!Object.hasOwn(tags,c.kind)||seen.has(c.id))continue;
      seen.add(c.id);
      let item=v.items.get(c.id);
      if(item&&item.kind!==c.kind){v.items.delete(c.id);item.el.remove();item=null}
      if(!item){item=create(v,c);v.items.set(c.id,item)}
      const el=item.el;
      item.defaultAction=c.kind==='BUTTON'&&(c.defaultAction===true||query&&o.controls[5]===c);
      if(query&&c.kind==='PREVIEW')el.setAttribute('aria-label',o.controls[2]===c?'JSON input':'Query result');
      el.toggleAttribute('data-default',item.defaultAction);
      if(c.kind==='BUTTON')el.disabled=c.enabled===false||!limit(v,'actionsRemaining');
      Object.assign(el.style,{left:100*c.x/w+'%',top:100*c.y/h+'%',
        width:100*c.width/w+'%',height:100*c.height/h+'%',
        fontSize:scale(Math.min(c.kind==='LABEL'?20:16,c.height*.57))});
      const text=String(c.text??'');
      if(editable(item)){
        updateText(v,item,text,ack,saved?.get(item.id));
        if(c.enabled===false)el.readOnly=true;
        if(v.document?.binary)el.setAttribute('aria-label','SQL statement');
        if(query)el.setAttribute('aria-label','jq filter');
      }
      else if(el.textContent!==text){el.textContent=text;el.title=text}
    }
    for(const [id,item] of v.items)if(!seen.has(id)){
      v.items.delete(id);item.el.remove();
    }
    if(v.editor){
      // Keep the real guest layout on large windows. Collapse stacked note
      // controls into a fluid grid only when their point size gets too small.
      const rows=o.controls.slice(2);
      const flow=o.controls[0]?.kind==='EDITOR'&&o.controls[1]?.kind==='LABEL'&&
        rows.length>0&&rows.every(c=>c.kind==='BUTTON');
      v.root.toggleAttribute('data-flow',flow);
      if(flow)v.canvas.style.setProperty('--wd-note-cols',String(Math.min(4,rows.filter(c=>c.y===rows[0].y).length)));
      if(!limit(v,'actionsRemaining'))warn(v,outOfActions);
    }else v.root.removeAttribute('data-flow');
    pump(v);notify(v);
  }
  return {render,draft:state,flush,saveAs};
})();

